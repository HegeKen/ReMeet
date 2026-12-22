// ReMeet native translation bridge: llama.cpp (JNI)
// Kotlin counterpart: shared/src/androidMain/kotlin/cn/helilab/remeet/shared/inference/NativeBindings.kt
//
// JNI naming: object LlamaNative { private external fun nativeXxx(...) } ->
//   Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeXxx(JNIEnv*, jobject, ...)
//
// The linked llama.cpp static libraries were built for aarch64-linux-android
// (see third_party/llama.cpp-prebuilt/arm64-v8a/). API version: llama.cpp 0.6.0-dev
// (llama-cpp-sys 0.1.160 source tree), where `llama_model_params` uses
// `load_mode` instead of `use_mmap`, and `llama_batch_get_one` takes 2 args.

#include <jni.h>
#include <android/log.h>

#include <llama.h>
#include <ggml.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <exception>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <vector>

#if defined(__ANDROID__)
#include <sys/syscall.h>
#include <unistd.h>
// The prebuilt llama.cpp/ggml static libraries reference memfd_create(), which
// only appeared in bionic at API 30 while ReMeet supports API 28+. Provide a
// hidden local shim backed by the raw syscall (available since Linux 3.17).
extern "C" int memfd_create(const char * name, unsigned int flags) {
    return (int) syscall(__NR_memfd_create, name, flags);
}
#endif

#define LOG_TAG "ReMeetMT"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_backend_mutex;
bool g_backend_ready = false;

// Per-thread error (primary) plus a global fallback, because Kotlin callers may
// read lastError() from a different coroutine dispatcher thread than the one
// that executed generate().
thread_local std::string g_last_error_tls;
std::mutex g_last_error_mutex;
std::string g_last_error_global;

void set_error(const std::string & msg) {
    g_last_error_tls = msg;
    std::lock_guard<std::mutex> lock(g_last_error_mutex);
    g_last_error_global = msg;
}

std::string get_last_error() {
    if (!g_last_error_tls.empty()) {
        return g_last_error_tls;
    }
    std::lock_guard<std::mutex> lock(g_last_error_mutex);
    return g_last_error_global;
}

void clear_error() {
    g_last_error_tls.clear();
    std::lock_guard<std::mutex> lock(g_last_error_mutex);
    g_last_error_global.clear();
}

void llama_log_callback(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text) {
        return;
    }
    if (level == GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        LOGW("%s", text);
    }
    // INFO/DEBUG/CONT are dropped to keep logcat quiet during inference.
}

void ensure_backend_initialized_locked() {
    if (!g_backend_ready) {
        llama_log_set(llama_log_callback, nullptr);
        llama_backend_init();
        g_backend_ready = true;
    }
}

// ---------------------------------------------------------------------------
// UTF-8 <-> JNI string helpers (JNI "modified UTF-8" differs for supplementary
// characters / NUL, so we transcode explicitly to keep emoji & CJK intact).
// ---------------------------------------------------------------------------

std::string jstring_to_utf8(JNIEnv * env, jstring s) {
    if (!s) {
        return std::string();
    }
    const jsize len = env->GetStringLength(s);
    if (len <= 0) {
        return std::string();
    }
    const jchar * chars = env->GetStringChars(s, nullptr);
    if (!chars) {
        return std::string();
    }
    std::string out;
    out.reserve((size_t) len * 3);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF) {
            if (i + 1 < len) {
                const uint32_t lo = chars[i + 1];
                if (lo >= 0xDC00 && lo <= 0xDFFF) {
                    cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    ++i;
                } else {
                    cp = 0xFFFD;
                }
            } else {
                cp = 0xFFFD;
            }
        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }
        if (cp < 0x80) {
            out.push_back((char) cp);
        } else if (cp < 0x800) {
            out.push_back((char) (0xC0 | (cp >> 6)));
            out.push_back((char) (0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back((char) (0xE0 | (cp >> 12)));
            out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
            out.push_back((char) (0x80 | (cp & 0x3F)));
        } else {
            out.push_back((char) (0xF0 | (cp >> 18)));
            out.push_back((char) (0x80 | ((cp >> 12) & 0x3F)));
            out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
            out.push_back((char) (0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(s, chars);
    return out;
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & s) {
    std::u16string u16;
    u16.reserve(s.size());
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        const unsigned char c = (unsigned char) s[i];
        uint32_t cp = 0;
        size_t extra = 0;
        if (c < 0x80) {
            cp = c;
            extra = 0;
        } else if ((c & 0xE0) == 0xC0) {
            cp = c & 0x1F;
            extra = 1;
        } else if ((c & 0xF0) == 0xE0) {
            cp = c & 0x0F;
            extra = 2;
        } else if ((c & 0xF8) == 0xF0) {
            cp = c & 0x07;
            extra = 3;
        } else {
            ++i; // stray continuation/invalid byte: skip
            continue;
        }
        if (i + extra >= n) {
            break; // truncated sequence
        }
        bool ok = true;
        for (size_t k = 1; k <= extra; ++k) {
            const unsigned char cc = (unsigned char) s[i + k];
            if ((cc & 0xC0) != 0x80) {
                ok = false;
                break;
            }
            cp = (cp << 6) | (cc & 0x3F);
        }
        if (!ok) {
            ++i;
            continue;
        }
        i += extra + 1;
        if (cp > 0x10FFFF) {
            continue;
        }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            u16.push_back((char16_t) (0xD800 + (cp >> 10)));
            u16.push_back((char16_t) (0xDC00 + (cp & 0x3FF)));
        } else {
            u16.push_back((char16_t) cp);
        }
    }
    if (u16.empty()) {
        return env->NewString(nullptr, 0);
    }
    return env->NewString(reinterpret_cast<const jchar *>(u16.data()), (jsize) u16.size());
}

// ---------------------------------------------------------------------------

struct MtHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int32_t n_ctx = 0;
    int32_t n_batch = 0;
};

// 句柄表：向 Kotlin 返回小的正整数 id（ARM64 裸指针是负数，会被 `handle <= 0` 误判为失败）。
std::mutex g_handles_mutex;
std::unordered_map<jlong, MtHandle *> g_handles;
jlong g_next_handle_id = 1;

MtHandle * handle_from_jlong(jlong id) {
    if (id <= 0) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_handles_mutex);
    auto it = g_handles.find(id);
    return it == g_handles.end() ? nullptr : it->second;
}

jlong handle_to_jlong(MtHandle * h) {
    if (!h) return 0;
    std::lock_guard<std::mutex> lock(g_handles_mutex);
    jlong id = g_next_handle_id++;
    g_handles[id] = h;
    return id;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeInit(JNIEnv * /*env*/, jobject /*thiz*/) {
    try {
        std::lock_guard<std::mutex> lock(g_backend_mutex);
        ensure_backend_initialized_locked();
        return 0;
    } catch (const std::exception & e) {
        set_error(std::string("nativeInit failed: ") + e.what());
        return -1;
    } catch (...) {
        set_error("nativeInit failed");
        return -1;
    }
}

JNIEXPORT jlong JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeLoadModel(
        JNIEnv * env, jobject /*thiz*/, jstring jpath, jint jthreads, jint jnctx,
        jboolean juse_mmap, jboolean jflash_attn) {
    try {
        clear_error();
        std::string path = jstring_to_utf8(env, jpath);
        if (path.empty()) {
            set_error("model path is empty");
            return -1;
        }

        {
            std::lock_guard<std::mutex> lock(g_backend_mutex);
            ensure_backend_initialized_locked();
        }

        int32_t threads = (int32_t) jthreads;
        if (threads <= 0) {
            threads = 2;
        }
        if (threads > 16) {
            threads = 16;
        }

        int32_t n_ctx = (int32_t) jnctx;
        if (n_ctx <= 0) {
            n_ctx = 2048;
        }
        if (n_ctx < 256) {
            n_ctx = 256;
        }
        if (n_ctx > 32768) {
            n_ctx = 32768;
        }

        llama_model_params mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.load_mode = juse_mmap ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;

        llama_model * model = llama_model_load_from_file(path.c_str(), mp);
        if (!model) {
            set_error("failed to load model: " + path);
            return -1;
        }

        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = (uint32_t) n_ctx;
        cp.n_batch = (uint32_t) std::min<int32_t>(n_ctx, 512);
        cp.n_threads = threads;
        cp.n_threads_batch = threads;
        cp.no_perf = true;
        cp.flash_attn_type = jflash_attn ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                         : LLAMA_FLASH_ATTN_TYPE_AUTO;

        llama_context * ctx = llama_init_from_model(model, cp);
        if (!ctx) {
            llama_model_free(model);
            set_error("failed to create llama context (n_ctx=" + std::to_string(n_ctx) + ")");
            return -2;
        }

        MtHandle * h = new (std::nothrow) MtHandle();
        if (!h) {
            llama_free(ctx);
            llama_model_free(model);
            set_error("out of memory allocating handle");
            return -3;
        }
        h->model = model;
        h->ctx = ctx;
        h->vocab = llama_model_get_vocab(model);
        const uint32_t ctx_n = llama_n_ctx(ctx);
        h->n_ctx = ctx_n > 0 ? std::min<int32_t>(n_ctx, (int32_t) ctx_n) : n_ctx;
        const uint32_t batch_n = llama_n_batch(ctx);
        h->n_batch = batch_n > 0 ? std::min<int32_t>(h->n_ctx, (int32_t) batch_n)
                                 : std::min<int32_t>(h->n_ctx, 512);
        return handle_to_jlong(h);
    } catch (const std::exception & e) {
        set_error(std::string("loadModel failed: ") + e.what());
        return -1;
    } catch (...) {
        set_error("loadModel failed");
        return -1;
    }
}

JNIEXPORT jstring JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeGenerate(
        JNIEnv * env, jobject /*thiz*/, jlong jhandle, jstring jprompt, jint jmax_tokens,
        jboolean jdisable_thinking) {
    clear_error();
    try {
        MtHandle * h = handle_from_jlong(jhandle);
        if (!h || !h->ctx || !h->model || !h->vocab) {
            set_error("invalid handle");
            return utf8_to_jstring(env, std::string());
        }

        std::string prompt = jstring_to_utf8(env, jprompt);
        if (prompt.empty()) {
            set_error("prompt is empty");
            return utf8_to_jstring(env, std::string());
        }

        int32_t max_tokens = (int32_t) jmax_tokens;
        if (max_tokens <= 0) {
            max_tokens = 256;
        }

        // ---- 1. Apply the model's built-in chat template -------------------
        std::string formatted;
        const char * tmpl = llama_model_chat_template(h->model, nullptr);
        if (tmpl && tmpl[0] != '\0') {
            llama_chat_message msg;
            msg.role = "user";
            msg.content = prompt.c_str();
            int32_t need = llama_chat_apply_template(tmpl, &msg, 1, true, nullptr, 0);
            if (need > 0 && need < (1 << 20)) {
                std::vector<char> buf((size_t) need + 1, '\0');
                int32_t got = llama_chat_apply_template(
                        tmpl, &msg, 1, true, buf.data(), (int32_t) buf.size());
                if (got > 0 && got <= need) {
                    formatted.assign(buf.data(), (size_t) got);
                }
            }
        }
        if (formatted.empty()) {
            formatted = prompt;
        }
        // Qwen3.8 的官方模板默认 enable_thinking=true。旧的 llama_chat_apply_template
        // 不支持 chat_template_kwargs，无法传 enable_thinking=false；因此在 assistant 起始
        // 标记后插入空的 think 块，等价于官方模板关闭 thinking 的输出形状。
        // 若不关闭，推理模型的 <think> 会耗尽 max_tokens，清洗后只剩空文本。
        if (jdisable_thinking) {
            const bool thinking_template =
                    tmpl && std::strstr(tmpl, "enable_thinking") != nullptr;
            const std::string assistant_prefix = "<|im_start|>assistant\n";
            if (thinking_template && formatted.size() >= assistant_prefix.size() &&
                formatted.compare(formatted.size() - assistant_prefix.size(),
                                  assistant_prefix.size(), assistant_prefix) == 0) {
                formatted += "<think>\n\n</think>\n\n";
            }
        }

        // ---- 2. Tokenize ---------------------------------------------------
        const int32_t n_ctx = h->n_ctx;
        int32_t n_tok = llama_tokenize(h->vocab, formatted.data(), (int32_t) formatted.size(),
                                       nullptr, 0, true, true);
        if (n_tok < 0) {
            n_tok = -n_tok;
        }
        if (n_tok <= 0) {
            set_error("tokenization failed");
            return utf8_to_jstring(env, std::string());
        }
        if (n_tok >= n_ctx - 8) {
            set_error("prompt too long");
            return utf8_to_jstring(env, std::string());
        }
        std::vector<llama_token> tokens((size_t) n_tok);
        int32_t actual = llama_tokenize(h->vocab, formatted.data(), (int32_t) formatted.size(),
                                        tokens.data(), n_tok, true, true);
        if (actual <= 0) {
            set_error("tokenization failed");
            return utf8_to_jstring(env, std::string());
        }
        tokens.resize((size_t) actual);
        if (actual >= n_ctx - 8) {
            set_error("prompt too long");
            return utf8_to_jstring(env, std::string());
        }
        const int32_t room = n_ctx - 1 - actual;
        if (max_tokens > room) {
            max_tokens = room;
        }
        if (max_tokens <= 0) {
            set_error("prompt too long");
            return utf8_to_jstring(env, std::string());
        }

        // ---- 3. Fresh KV state ---------------------------------------------
        llama_memory_t mem = llama_get_memory(h->ctx);
        llama_memory_clear(mem, true);

        // ---- 4. Decode prompt in n_batch chunks ----------------------------
        const int32_t n_batch = h->n_batch > 0 ? h->n_batch : 512;
        for (size_t off = 0; off < tokens.size();) {
            const int32_t chunk = (int32_t) std::min<size_t>((size_t) n_batch,
                                                             tokens.size() - off);
            llama_batch batch = llama_batch_get_one(tokens.data() + off, chunk);
            const int32_t rc = llama_decode(h->ctx, batch);
            if (rc != 0) {
                llama_memory_clear(mem, true);
                set_error("prompt decode failed (" + std::to_string(rc) + ")");
                return utf8_to_jstring(env, std::string());
            }
            off += (size_t) chunk;
        }

        // ---- 5. Greedy sampling loop ---------------------------------------
        llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
        sparams.no_perf = true;
        llama_sampler * smpl = llama_sampler_chain_init(sparams);
        if (!smpl) {
            llama_memory_clear(mem, true);
            set_error("sampler init failed");
            return utf8_to_jstring(env, std::string());
        }
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

        std::string output;
        output.reserve((size_t) std::min<int64_t>((int64_t) max_tokens * 4, 8192));
        std::vector<char> piece(256);

        for (int32_t i = 0; i < max_tokens; ++i) {
            const llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
            if (tok == LLAMA_TOKEN_NULL || llama_vocab_is_eog(h->vocab, tok)) {
                break;
            }

            int32_t n = llama_token_to_piece(h->vocab, tok, piece.data(),
                                             (int32_t) piece.size(), 0, true);
            if (n < 0) {
                piece.resize((size_t) (-n) + 16);
                n = llama_token_to_piece(h->vocab, tok, piece.data(),
                                         (int32_t) piece.size(), 0, true);
            }
            if (n > 0) {
                output.append(piece.data(), (size_t) n);
            }

            if (i + 1 >= max_tokens) {
                break;
            }
            llama_token next = tok;
            llama_batch batch = llama_batch_get_one(&next, 1);
            const int32_t rc = llama_decode(h->ctx, batch);
            if (rc != 0) {
                // Context full or aborted: stop but keep what we produced.
                break;
            }
        }

        llama_sampler_free(smpl);
        llama_memory_clear(mem, true);
        return utf8_to_jstring(env, output);
    } catch (const std::exception & e) {
        set_error(std::string("generate failed: ") + e.what());
        return utf8_to_jstring(env, std::string());
    } catch (...) {
        set_error("generate failed");
        return utf8_to_jstring(env, std::string());
    }
}

JNIEXPORT void JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeRelease(JNIEnv * /*env*/, jobject /*thiz*/,
                                                           jlong jhandle) {
    try {
        if (jhandle <= 0) return;
        MtHandle * h = nullptr;
        {
            std::lock_guard<std::mutex> lock(g_handles_mutex);
            auto it = g_handles.find(jhandle);
            if (it == g_handles.end()) return;
            h = it->second;
            g_handles.erase(it);
        }
        if (h->ctx) {
            llama_free(h->ctx);
            h->ctx = nullptr;
        }
        if (h->model) {
            llama_model_free(h->model);
            h->model = nullptr;
        }
        delete h;
    } catch (...) {
        // never propagate
    }
}

JNIEXPORT jstring JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeLastError(JNIEnv * env, jobject /*thiz*/) {
    try {
        return utf8_to_jstring(env, get_last_error());
    } catch (...) {
        return utf8_to_jstring(env, std::string());
    }
}

JNIEXPORT jstring JNICALL
Java_cn_helilab_remeet_shared_inference_LlamaNative_nativeVersion(JNIEnv * env, jobject /*thiz*/) {
    try {
        const char * v = llama_version();
        std::string out = "llama.cpp ";
        out += (v ? v : "unknown");
        out += " (prebuilt arm64)";
        return utf8_to_jstring(env, out);
    } catch (...) {
        return utf8_to_jstring(env, std::string("llama.cpp (prebuilt arm64)"));
    }
}

} // extern "C"
