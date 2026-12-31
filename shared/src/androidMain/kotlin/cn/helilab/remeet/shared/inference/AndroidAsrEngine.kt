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
                    throw InferenceException(describeLoadFailure(model, newHandle))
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

    /**
     * 将原生 `transcribe_status` 错误码（JNI 返回 -status）翻译成用户可理解的原因与处理建议，
     * 并带上模型文件名，便于定位（例如把翻译/对话用 GGUF 误导入语音槽位时会得到 -5）。
     */
    private fun describeLoadFailure(model: ModelSpec, code: Long): String {
        val status = -code
        val fileName = model.path.substringAfterLast('/').ifBlank { model.modelId }
        val (reason, hint) = when (status) {
            1L -> "模型路径参数无效" to "请重新下载或导入模型"
            2L -> "无法读取模型路径" to "请重新下载或导入模型"
            3L -> "模型文件不存在或不可读" to "文件可能已被移动或删除，请重新下载"
            4L -> "模型文件不是有效的 GGUF" to "文件可能已损坏或结构不完整（如转换缺失张量），请重新下载、校验或重新转换"
            5L -> "不支持的模型架构" to
                "当前语音引擎支持 Qwen3-ASR 与 Wav2Vec2（MMS 等）GGUF，请确认导入的是语音转写模型且未把翻译/对话模型误选到语音槽位"
            6L -> "不支持的模型变体" to "该 GGUF 的结构或量化与语音引擎不兼容，请更换官方提供的模型文件"
            7L -> "内存不足" to "设备可用内存不足以加载该模型，请关闭后台应用或改用更小的量化档"
            8L -> "推理后端初始化失败" to "请确认设备为 arm64-v8a 且系统运行正常后重试"
            9L -> "不支持的音频采样率" to "内部错误，请重试"
            10L -> "不支持的语言设置" to "请改用自动识别或切换支持的语言"
            11L -> "不支持的任务类型" to "内部错误，请重试"
            12L -> "不支持的时间戳粒度" to "内部错误，请重试"
            13L -> "加载过程被中止" to "请重试"
            14L -> "原生接口版本不匹配" to "请更新应用安装包"
            99L -> "原生引擎返回未知失败" to "请查看日志或重试"
            else -> "未知错误" to "请查看日志或重试"
        }
        return "语音模型加载失败：$reason（模型：$fileName，错误码 $code）。$hint"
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
