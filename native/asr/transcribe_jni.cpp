// JNI bridge for transcribe.cpp (Qwen3-ASR GGUF offline block transcription)
// Builds libremeet_asr.so via scripts/build_native.sh.
#include <jni.h>
#include <android/log.h>

#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "transcribe.h"

namespace {

constexpr const char* kTag = "ReMeetASR";

std::once_flag g_init_once;
transcribe_status g_init_status = TRANSCRIBE_ERR_NOT_IMPLEMENTED;

std::string statusName(transcribe_status st) {
    switch (st) {
        case TRANSCRIBE_OK: return "OK";
        case TRANSCRIBE_ERR_INVALID_ARG: return "INVALID_ARG";
        case TRANSCRIBE_ERR_NOT_IMPLEMENTED: return "NOT_IMPLEMENTED";
        case TRANSCRIBE_ERR_FILE_NOT_FOUND: return "FILE_NOT_FOUND";
        case TRANSCRIBE_ERR_GGUF: return "GGUF";
        case TRANSCRIBE_ERR_UNSUPPORTED_ARCH: return "UNSUPPORTED_ARCH";
        case TRANSCRIBE_ERR_UNSUPPORTED_VARIANT: return "UNSUPPORTED_VARIANT";
        case TRANSCRIBE_ERR_OOM: return "OOM";
        case TRANSCRIBE_ERR_BACKEND: return "BACKEND";
        case TRANSCRIBE_ERR_SAMPLE_RATE: return "SAMPLE_RATE";
        case TRANSCRIBE_ERR_UNSUPPORTED_LANGUAGE: return "UNSUPPORTED_LANGUAGE";
        case TRANSCRIBE_ERR_UNSUPPORTED_TASK: return "UNSUPPORTED_TASK";
        case TRANSCRIBE_ERR_UNSUPPORTED_TIMESTAMPS: return "UNSUPPORTED_TIMESTAMPS";
        case TRANSCRIBE_ERR_ABORTED: return "ABORTED";
        case TRANSCRIBE_ERR_BAD_STRUCT_SIZE: return "BAD_STRUCT_SIZE";
        case TRANSCRIBE_ERR_INPUT_TOO_LONG: return "INPUT_TOO_LONG";
        case TRANSCRIBE_ERR_OUTPUT_TRUNCATED: return "OUTPUT_TRUNCATED";
        case TRANSCRIBE_ERR_OUTPUT_REPETITION: return "OUTPUT_REPETITION";
        case TRANSCRIBE_ERR_INPUT_TOO_SHORT: return "INPUT_TOO_SHORT";
        default: return "STATUS_" + std::to_string(static_cast<int>(st));
    }
}

std::string jsonEscape(const char* s) {
    if (!s) return "";
    std::string out;
    out.reserve(std::strlen(s));
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(s); *p; ++p) {
        switch (*p) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (*p < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", *p);
                    out += buf;
                } else {
                    out += static_cast<char>(*p);
                }
        }
    }
    return out;
}

std::string errorJson(const std::string& message) {
    return "{\"error\":\"" + jsonEscape(message.c_str()) + "\"}";
}

struct AsrHandle {
    explicit AsrHandle(transcribe_session* s) : session(s) {}
    ~AsrHandle() { if (session) transcribe_session_free(session); }
    transcribe_session* session;
};

// 句柄表：向 Kotlin 返回小的正整数 id（ARM64 上裸指针是负数，会被 `handle <= 0` 误判为失败）。
// id 恒 > 0；失败返回负数（由调用方编码为 -status）。
std::mutex g_handles_mutex;
std::unordered_map<jlong, AsrHandle*> g_handles;
jlong g_next_handle_id = 1;

AsrHandle* toHandle(jlong id) {
    std::lock_guard<std::mutex> lock(g_handles_mutex);
    auto it = g_handles.find(id);
    return it == g_handles.end() ? nullptr : it->second;
}

jstring makeString(JNIEnv* env, const std::string& s) {
    return env->NewStringUTF(s.c_str());
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeInit(JNIEnv* env, jobject) {
    std::call_once(g_init_once, []() {
        g_init_status = transcribe_init_backends_default();
        __android_log_print(ANDROID_LOG_INFO, kTag, "transcribe_init_backends_default = %s",
                            statusName(g_init_status).c_str());
    });
    return static_cast<jint>(g_init_status);
}

JNIEXPORT jlong JNICALL
Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeLoadModel(
        JNIEnv* env, jobject, jstring jPath, jint threads, jint nCtx, jboolean useMmap) {
    if (!jPath) return -1L;
    const char* path = env->GetStringUTFChars(jPath, nullptr);
    if (!path) return -2L;
    std::string pathCopy(path);
    env->ReleaseStringUTFChars(jPath, path);

    Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeInit(env, nullptr);

    transcribe_model_load_params lp;
    transcribe_model_load_params_init(&lp);
    lp.backend = TRANSCRIBE_BACKEND_CPU;
    lp.no_mmap = useMmap ? false : true;

    transcribe_session_params sp;
    transcribe_session_params_init(&sp);
    sp.n_threads = threads > 0 ? threads : 4;
    sp.n_ctx = nCtx > 0 ? nCtx : 0;  // 0 = model default (full context)

    transcribe_session* session = nullptr;
    transcribe_status st = transcribe_open(pathCopy.c_str(), &lp, &sp, &session);
    if (st != TRANSCRIBE_OK || !session) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "transcribe_open(%s) failed: %s",
                            pathCopy.c_str(), statusName(st).c_str());
        return -static_cast<jlong>(st > 0 ? st : 99);
    }
    auto* handle = new AsrHandle(session);
    jlong id;
    {
        std::lock_guard<std::mutex> lock(g_handles_mutex);
        id = g_next_handle_id++;
        g_handles[id] = handle;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "ASR model loaded: %s (threads=%d, n_ctx=%d, handle=%lld)",
                        pathCopy.c_str(), sp.n_threads, sp.n_ctx, static_cast<long long>(id));
    return id;
}

JNIEXPORT jstring JNICALL
Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeTranscribe(
        JNIEnv* env, jobject, jlong h, jshortArray jPcm, jint sampleRate) {
    if (h <= 0L || !jPcm) return makeString(env, errorJson("invalid handle or pcm"));
    if (sampleRate != 16000) {
        return makeString(env, errorJson("unsupported sample rate; 16 kHz mono required"));
    }
    auto* handle = toHandle(h);
    if (!handle || !handle->session) return makeString(env, errorJson("invalid handle"));

    const jsize n = env->GetArrayLength(jPcm);
    if (n <= 0) return makeString(env, errorJson("empty audio chunk"));

    std::vector<float> pcm(static_cast<size_t>(n));
    {
        jshort* raw = env->GetShortArrayElements(jPcm, nullptr);
        if (!raw) return makeString(env, errorJson("failed to read pcm"));
        for (jsize i = 0; i < n; ++i) {
            pcm[static_cast<size_t>(i)] = static_cast<float>(raw[i]) / 32768.0f;
        }
        env->ReleaseShortArrayElements(jPcm, raw, JNI_ABORT);
    }

    transcribe_run_params rp;
    transcribe_run_params_init(&rp);
    // language = nullptr -> auto-detect (Qwen3-ASR supports 30 languages)
    transcribe_status st = transcribe_run(handle->session, pcm.data(), static_cast<int>(pcm.size()), &rp);
    if (st != TRANSCRIBE_OK) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "transcribe_run: %s",
                            statusName(st).c_str());
        return makeString(env, errorJson("transcribe_run failed: " + statusName(st)));
    }

    const char* text = transcribe_full_text(handle->session);
    const char* lang = transcribe_detected_language(handle->session);
    std::string json = "{\"text\":\"" + jsonEscape(text ? text : "") + "\",\"language\":\"" +
                       jsonEscape(lang ? lang : "") + "\"}";
    return makeString(env, json);
}

JNIEXPORT void JNICALL
Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeRelease(JNIEnv*, jobject, jlong h) {
    if (h <= 0L) return;
    AsrHandle* handle = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_handles_mutex);
        auto it = g_handles.find(h);
        if (it == g_handles.end()) return;
        handle = it->second;
        g_handles.erase(it);
    }
    delete handle;
}

JNIEXPORT jstring JNICALL
Java_cn_helilab_remeet_shared_inference_TranscribeNative_nativeVersion(JNIEnv* env, jobject) {
    const char* v = transcribe_version();
    return makeString(env, v ? v : "transcribe.cpp");
}

}  // extern "C"
