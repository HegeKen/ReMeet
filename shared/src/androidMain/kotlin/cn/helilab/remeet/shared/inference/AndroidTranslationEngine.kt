package cn.helilab.remeet.shared.inference

import android.util.Log
import cn.helilab.remeet.shared.domain.SupportedLanguages
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android 翻译引擎：JNI 调用 llama.cpp（`libremeet_mt.so`，经 [LlamaNative]）。
 *
 * - 原生调用全部在 [ioDispatcher] 上执行，并用 [Mutex] 串行化 load / translate / release；
 * - 提示词使用 Hy-MT3 官方英文默认模板（只传 user 文本内容，特殊 token / chat template 由原生层处理）；
 * - targetLang 既接受语言代码（如 `zh-Hans`、`en`），也接受英文语言名（如 `Simplified Chinese`）。
 */
class AndroidTranslationEngine(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TranslationEngine {

    private val mutex = Mutex()

    @Volatile
    private var handle: Long = 0L

    override val isLoaded: Boolean
        get() = handle > 0L

    override suspend fun load(model: ModelSpec) {
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!LlamaNative.isAvailable) {
                    throw InferenceException("翻译原生库 libremeet_mt.so 不可用")
                }
                // 重复 load：先释放旧句柄
                releaseHandleLocked()

                val initCode = try {
                    LlamaNative.init()
                } catch (t: Throwable) {
                    throw InferenceException("翻译原生库初始化失败：${t.message}", t)
                }
                if (initCode != 0) {
                    throw InferenceException("翻译原生库初始化失败（code=$initCode）")
                }

                val newHandle = try {
                    LlamaNative.loadModel(
                        path = model.path,
                        threads = model.threads,
                        nCtx = model.contextLength,
                        useMmap = model.useMmap,
                        flashAttn = model.useFlashAttention,
                    )
                } catch (t: Throwable) {
                    throw InferenceException("翻译模型加载异常：${t.message}", t)
                }
                if (newHandle <= 0L) {
                    val detail = safeLastError()
                    val suffix = if (detail.isNotEmpty()) "：$detail" else ""
                    throw InferenceException("翻译模型加载失败（code=$newHandle）$suffix")
                }
                handle = newHandle
                Log.i(
                    TAG,
                    "翻译模型已加载：modelId=${model.modelId}, threads=${model.threads}, " +
                        "nCtx=${model.contextLength}, useMmap=${model.useMmap}, " +
                        "flashAttn=${model.useFlashAttention}, handle=$newHandle",
                )
            }
        }
    }

    override suspend fun translate(text: String, targetLang: String): String =
        withContext(ioDispatcher) {
            mutex.withLock {
                val h = handle
                if (h <= 0L) throw InferenceException("翻译引擎未加载")
                if (text.isBlank()) return@withLock ""

                val prompt = buildTranslationPrompt(text, targetLang)
                // max_tokens：按输入长度约 2 倍设置上限，并限定在 [64, 1024]
                val maxTokens = maxOf(64, minOf(1024, text.length * 2 + 32))

                val raw: String = try {
                    LlamaNative.generate(h, prompt, maxTokens)
                } catch (t: Throwable) {
                    throw InferenceException("翻译推理异常：${t.message}", t)
                }
                val result = raw.trim()
                val lastError = safeLastError()
                if (result.isEmpty()) {
                    val detail = if (lastError.isNotEmpty()) lastError else "引擎未返回译文"
                    throw InferenceException("翻译失败：$detail")
                }
                if (lastError.isNotEmpty()) {
                    // 某些实现可能保留上一次错误文本；已有非空译文时以译文为准，仅记录日志
                    Log.w(TAG, "translate 返回非空译文，但 lastError 非空：$lastError")
                }
                result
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
            LlamaNative.release(h)
            Log.i(TAG, "翻译句柄已释放（handle=$h）")
        } catch (t: Throwable) {
            Log.w(TAG, "释放翻译句柄失败（handle=$h）", t)
        }
    }

    private fun safeLastError(): String =
        runCatching { LlamaNative.lastError() }.getOrDefault("").trim()

    companion object {
        private const val TAG = "ReMeetMT"

        /**
         * 构造 Hy-MT3 user 提示词（官方英文默认模板）。
         * [targetLang] 可为语言代码或英文语言名；仅返回纯文本 user 内容，不加任何特殊 token。
         */
        fun buildTranslationPrompt(text: String, targetLang: String): String {
            val language = resolveTargetLanguageName(targetLang)
            return "Translate the following text into $language. " +
                "Note that you should only output the translated result without any additional explanation:" +
                "\n\n$text"
        }

        /** 语言代码（zh-Hans / en / ja…）或英文语言名 → 提示词使用的英文语言名。 */
        fun resolveTargetLanguageName(targetLang: String): String {
            val trimmed = targetLang.trim()
            if (trimmed.isEmpty()) return SupportedLanguages.promptName("en")
            SupportedLanguages.targets
                .firstOrNull { it.promptName.equals(trimmed, ignoreCase = true) }
                ?.let { return it.promptName }
            SupportedLanguages.targets
                .firstOrNull { it.code.equals(trimmed, ignoreCase = true) }
                ?.let { return it.promptName }
            // 其它自定义英文名：原样使用
            return trimmed
        }
    }
}
