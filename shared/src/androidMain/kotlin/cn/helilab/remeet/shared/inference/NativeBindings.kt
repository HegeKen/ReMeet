package cn.helilab.remeet.shared.inference

/**
 * JNI bindings for the two bundled native inference libraries (arm64-v8a only):
 *
 *  - `libremeet_asr.so`  : transcribe.cpp (Qwen3-ASR / audio-LLM, offline block transcription)
 *  - `libremeet_mt.so`   : llama.cpp (Hy-MT3 / GGUF chat-model translation)
 *
 * Contracts (docs/CONTRACTS.md §2):
 *  - Both objects are always constructible. If the `.so` is missing the object degrades to a
 *    no-op implementation (`isAvailable == false`) and public methods never throw.
 *  - `loadModel` returns a positive handle on success, a negative value on failure.
 *  - `transcribe` returns JSON `{"text":"...","language":"..."}` or `{"error":"..."}`.
 *  - `generate` returns the generated text, or `""` on failure (`lastError()` explains why).
 *
 * Every native symbol here is a plain (non-overloaded, non-@JvmStatic) method of a Kotlin
 * `object`, so the JNI signature is `(JNIEnv*, jobject, ...)` and the exported C names are
 * `Java_cn_helilab_remeet_shared_inference_<Object>_<method>`. Keep in sync with
 * `native/mt/llama_jni.cpp` and `native/asr/transcribe_jni.cpp`.
 */
private const val UNAVAILABLE_JSON = "{\"error\":\"native library unavailable\"}"

object TranscribeNative {
    private val loaded: Boolean = try {
        System.loadLibrary("remeet_asr")
        true
    } catch (_: Throwable) {
        false
    }

    val isAvailable: Boolean
        get() = loaded

    private external fun nativeInit(): Int

    private external fun nativeLoadModel(
        path: String,
        threads: Int,
        nCtx: Int,
        useMmap: Boolean,
    ): Long

    private external fun nativeTranscribe(handle: Long, pcm: ShortArray, sampleRate: Int): String

    private external fun nativeRelease(handle: Long)

    private external fun nativeVersion(): String

    /** Global one-time initialisation of transcribe.cpp. Returns 0 on success. */
    fun init(): Int {
        if (!loaded) return -1
        return try {
            nativeInit()
        } catch (_: Throwable) {
            -1
        }
    }

    /** Loads the ASR GGUF model. Returns a positive handle, or a negative value on failure. */
    fun loadModel(path: String, threads: Int, nCtx: Int, useMmap: Boolean): Long {
        if (!loaded) return -1L
        return try {
            nativeLoadModel(path, threads, nCtx, useMmap)
        } catch (_: Throwable) {
            -1L
        }
    }

    /**
     * Transcribes one block of 16 kHz mono PCM16 audio.
     * Returns `{"text":"...","language":"..."}` or `{"error":"..."}`.
     */
    fun transcribe(handle: Long, pcm: ShortArray, sampleRate: Int): String {
        if (!loaded) return UNAVAILABLE_JSON
        if (handle <= 0L) return "{\"error\":\"invalid handle\"}"
        return try {
            nativeTranscribe(handle, pcm, sampleRate)
        } catch (t: Throwable) {
            "{\"error\":\"native transcribe failed: ${t.javaClass.simpleName}\"}"
        }
    }

    /** Releases the model/session behind [handle]. Safe to call with invalid handles. */
    fun release(handle: Long) {
        if (!loaded || handle <= 0L) return
        try {
            nativeRelease(handle)
        } catch (_: Throwable) {
            // ignore
        }
    }

    /** Human readable version string, or "" when the library is unavailable. */
    fun version(): String {
        if (!loaded) return ""
        return try {
            nativeVersion()
        } catch (_: Throwable) {
            ""
        }
    }
}

object LlamaNative {
    private val loaded: Boolean = try {
        System.loadLibrary("remeet_mt")
        true
    } catch (_: Throwable) {
        false
    }

    val isAvailable: Boolean
        get() = loaded

    private external fun nativeInit(): Int

    private external fun nativeLoadModel(
        path: String,
        threads: Int,
        nCtx: Int,
        useMmap: Boolean,
        flashAttn: Boolean,
    ): Long

    private external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        disableThinking: Boolean,
    ): String

    private external fun nativeRelease(handle: Long)

    private external fun nativeLastError(): String

    private external fun nativeVersion(): String

    /** Global one-time initialisation of llama.cpp. Returns 0 on success. */
    fun init(): Int {
        if (!loaded) return -1
        return try {
            nativeInit()
        } catch (_: Throwable) {
            -1
        }
    }

    /** Loads the GGUF model and creates a context. Returns a positive handle, or negative. */
    fun loadModel(
        path: String,
        threads: Int,
        nCtx: Int,
        useMmap: Boolean,
        flashAttn: Boolean,
    ): Long {
        if (!loaded) return -1L
        return try {
            nativeLoadModel(path, threads, nCtx, useMmap, flashAttn)
        } catch (_: Throwable) {
            -1L
        }
    }

    /**
     * Runs one greedy chat completion for a single user [prompt] (chat template applied by the
     * native side when the model ships one). Returns the generated text or "" on failure.
     */
    fun generate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        disableThinking: Boolean = false,
    ): String {
        if (!loaded) return ""
        if (handle <= 0L) return ""
        return try {
            nativeGenerate(handle, prompt, maxTokens, disableThinking)
        } catch (_: Throwable) {
            ""
        }
    }

    /** Releases the context and model behind [handle]. Safe to call with invalid handles. */
    fun release(handle: Long) {
        if (!loaded || handle <= 0L) return
        try {
            nativeRelease(handle)
        } catch (_: Throwable) {
            // ignore
        }
    }

    /** Message describing the last native failure, or "" if the last call succeeded. */
    fun lastError(): String {
        if (!loaded) return "native library unavailable"
        return try {
            nativeLastError()
        } catch (_: Throwable) {
            "native library unavailable"
        }
    }

    /** Human readable version string, or "" when the library is unavailable. */
    fun version(): String {
        if (!loaded) return ""
        return try {
            nativeVersion()
        } catch (_: Throwable) {
            ""
        }
    }
}
