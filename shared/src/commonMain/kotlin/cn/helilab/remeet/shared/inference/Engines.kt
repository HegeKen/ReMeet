package cn.helilab.remeet.shared.inference

import kotlinx.serialization.Serializable

/**
 * 模型加载规格：路径、量化、线程数、上下文长度、mmap 开关。
 * 推理参数在 `load` 时生效。
 */
@Serializable
data class ModelSpec(
    val modelId: String,
    val path: String,
    val quantization: String = "Q4_K_M",
    val threads: Int = 4,
    val contextLength: Int = 2048,
    val useMmap: Boolean = true,
    val useFlashAttention: Boolean = false,
    val languageHint: String? = null,
)

data class AsrResult(
    val text: String,
    val detectedLanguage: String?,
    val isFinal: Boolean,
)

/** 语音转写引擎抽象（文档 §3.3）。 */
interface AsrEngine {
    val isLoaded: Boolean

    suspend fun load(model: ModelSpec)

    suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult

    suspend fun release()
}

/** 机器翻译引擎抽象（文档 §3.3）。 */
interface TranslationEngine {
    val isLoaded: Boolean

    suspend fun load(model: ModelSpec)

    suspend fun translate(text: String, targetLang: String): String

    suspend fun release()
}

/**
 * 会议记录订正引擎：会议结束、转写完成后按需加载本地通用 LLM（Qwen3.8-4B-Distill），
 * 对整篇转写稿做一次订正（改错别字 / 标点 / 断句，保留原意与口语信息）。
 *
 * 与 [TranslationEngine] 一样复用 llama.cpp JNI，但独立持有句柄与生命周期，
 * 避免与会议内 ASR/MT 切换协议冲突——订正发生在会议已经结束、全部模型释放之后。
 */
interface CorrectionEngine {
    val isLoaded: Boolean

    suspend fun load(model: ModelSpec)

    /** 订正整篇文稿。返回清洗后（已去除 <think> 标签）的订正文本。 */
    suspend fun correctTranscript(text: String): String

    suspend fun release()
}

class InferenceException(message: String, cause: Throwable? = null) : Exception(message, cause)
