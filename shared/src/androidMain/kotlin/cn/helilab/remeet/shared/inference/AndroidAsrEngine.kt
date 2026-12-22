package cn.helilab.remeet.shared.inference

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Android ASR 引擎：JNI 调用 transcribe.cpp（`libremeet_asr.so`，经 [TranscribeNative]）。
 *
 * - 原生调用全部在 [ioDispatcher] 上执行，并用 [Mutex] 串行化 load / transcribe / release；
 * - 原生层返回 JSON：`{"text":"...","language":"..."}` 或 `{"error":"..."}`；
 * - 任一 `.so` 缺失时 `TranscribeNative.isAvailable == false`，[load] 抛 [InferenceException]。
 */
class AndroidAsrEngine(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AsrEngine {

    private val mutex = Mutex()

    @Volatile
    private var handle: Long = 0L

    override val isLoaded: Boolean
        get() = handle > 0L

    override suspend fun load(model: ModelSpec) {
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!TranscribeNative.isAvailable) {
                    throw InferenceException("语音原生库 libremeet_asr.so 不可用")
                }
                // 重复 load：先释放旧句柄
                releaseHandleLocked()

                val initCode = try {
                    TranscribeNative.init()
                } catch (t: Throwable) {
                    throw InferenceException("语音原生库初始化失败：${t.message}", t)
                }
                if (initCode != 0) {
                    throw InferenceException("语音原生库初始化失败（code=$initCode）")
                }

                val newHandle = try {
                    TranscribeNative.loadModel(
                        path = model.path,
                        threads = model.threads,
                        nCtx = model.contextLength,
                        useMmap = model.useMmap,
                    )
                } catch (t: Throwable) {
                    throw InferenceException("语音模型加载异常：${t.message}", t)
                }
                if (newHandle <= 0L) {
                    throw InferenceException("语音模型加载失败（code=$newHandle）")
                }
                handle = newHandle
                Log.i(
                    TAG,
                    "ASR 模型已加载：modelId=${model.modelId}, threads=${model.threads}, " +
                        "nCtx=${model.contextLength}, useMmap=${model.useMmap}, handle=$newHandle",
                )
            }
        }
    }

    override suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult =
        withContext(ioDispatcher) {
            mutex.withLock {
                val h = handle
                if (h <= 0L) throw InferenceException("ASR 引擎未加载")
                if (pcm.isEmpty()) return@withLock AsrResult("", null, true)

                val raw: String = try {
                    TranscribeNative.transcribe(h, pcm, sampleRate)
                } catch (t: Throwable) {
                    throw InferenceException("语音转写失败：${t.message}", t)
                }
                parseTranscribeResult(raw)
            }
        }

    override suspend fun release() {
        withContext(ioDispatcher) {
            mutex.withLock {
                releaseHandleLocked()
            }
        }
    }

    private fun releaseHandleLocked() {
        val h = handle
        if (h <= 0L) return
        handle = 0L
        try {
            TranscribeNative.release(h)
            Log.i(TAG, "ASR 句柄已释放（handle=$h）")
        } catch (t: Throwable) {
            Log.w(TAG, "释放 ASR 句柄失败（handle=$h）", t)
        }
    }

    private fun parseTranscribeResult(raw: String): AsrResult {
        if (raw.isBlank()) {
            throw InferenceException("语音转写失败：原生层返回空结果")
        }
        val obj: JsonObject = try {
            Json.parseToJsonElement(raw) as? JsonObject
                ?: throw InferenceException("转写结果解析失败")
        } catch (e: InferenceException) {
            throw e
        } catch (t: Throwable) {
            throw InferenceException("转写结果解析失败", t)
        }

        val error = obj.stringOrNull("error")
        if (!error.isNullOrBlank()) {
            throw InferenceException("语音转写失败：${error.trim()}")
        }

        val text = obj.stringOrNull("text")?.trim().orEmpty()
        val language = obj.stringOrNull("language")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
        return AsrResult(text = text, detectedLanguage = language, isFinal = true)
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        return (element as? JsonPrimitive)?.contentOrNull
    }

    private companion object {
        const val TAG = "ReMeetASR"
    }
}
