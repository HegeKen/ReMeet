package cn.helilab.remeet.shared.inference

import android.util.Log
import cn.helilab.remeet.shared.export.CorrectionAlign
import cn.helilab.remeet.shared.export.CorrectionPrompt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android 会议记录订正引擎。
 *
 * 复用 [LlamaNative]（libremeet_mt.so）加载通用 LLM（Qwen3.8-4B-Distill，qwen35 架构），
 * 在会议结束、全部会话模型释放之后按需加载，对整篇转写稿做一次文本订正。
 *
 * 设计要点：
 *  - 独立 [Mutex] 与独立句柄，不和 [AndroidTranslationEngine] 共享状态；
 *  - 上下文与生成长度按输入规模动态设置，但上限受模型 nCtx 约束（由原生层裁剪）；
 *  - 提示词要求「只输出订正后的文本」，强制保留时间轴编号行，并把「断句是否合理」列为必查项；
 *  - Qwen3.8 默认开启 thinking，需用 `enable_thinking=false` 的空 think 前缀关闭，
 *    否则思考链会耗尽 maxTokens，清洗后得到空文本（真机表现为「模型未返回文本」）；
 *  - Qwen3 系列会输出 `<think>...</think>` 思维链，必须在 [cleanCorrectionOutput] 中去掉；
 *  - 订正失败时抛出 [InferenceException]，由上层决定回退到原文。
 */
class AndroidCorrectionEngine(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CorrectionEngine {

    private val mutex = Mutex()

    @Volatile
    private var handle: Long = 0L

    override val isLoaded: Boolean
        get() = handle > 0L

    override suspend fun load(model: ModelSpec) {
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!LlamaNative.isAvailable) {
                    throw InferenceException("订正原生库 libremeet_mt.so 不可用")
                }
                releaseHandleLocked()
                val initCode = try {
                    LlamaNative.init()
                } catch (t: Throwable) {
                    throw InferenceException("订正原生库初始化失败：${t.message}", t)
                }
                if (initCode != 0) {
                    throw InferenceException("订正原生库初始化失败（code=$initCode）")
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
                    throw InferenceException("订正模型加载异常：${t.message}", t)
                }
                if (newHandle <= 0L) {
                    val detail = runCatching { LlamaNative.lastError() }.getOrDefault("").trim()
                    val suffix = if (detail.isNotEmpty()) "：$detail" else ""
                    throw InferenceException("订正模型加载失败（code=$newHandle）$suffix")
                }
                handle = newHandle
                Log.i(
                    TAG,
                    "订正模型已加载：modelId=${model.modelId}, threads=${model.threads}, " +
                        "nCtx=${model.contextLength}, handle=$newHandle",
                )
            }
        }
    }

    override suspend fun correctTranscript(text: String): String =
        withContext(ioDispatcher) {
            mutex.withLock {
                val h = handle
                if (h <= 0L) throw InferenceException("订正引擎未加载")
                val trimmed = text.trim()
                if (trimmed.isEmpty()) return@withLock ""

                val prompt = buildCorrectionPrompt(trimmed)
                // Qwen3.8-Distill 是推理模型：<think> 思维链也占用生成 token，
                // 因此按输入长度的 ~3 倍预留，上限 4096（nCtx=8192，留足 prompt 空间）。
                val maxTokens = maxOf(512, minOf(4096, trimmed.length * 3 + 256))
                val startedAtMs = System.currentTimeMillis()

                val firstRaw: String = try {
                    // 订正必须关闭 thinking：Qwen3.8 默认会先生成很长的思考链，
                    // 实测 12 段（约 1400 token）会全部耗在 <think> 中，导致没有正文。
                    LlamaNative.generate(h, prompt, maxTokens, disableThinking = true)
                } catch (t: Throwable) {
                    throw InferenceException("订正推理异常：${t.message}", t)
                }
                var raw = firstRaw
                var cleaned = cleanCorrectionOutput(raw)
                Log.i(
                    TAG,
                    "订正推理完成：inputChars=${trimmed.length}, maxTokens=$maxTokens, " +
                        "rawChars=${raw.length}, cleanedChars=${cleaned.length}, " +
                        "hasThink=${raw.contains("<think>", ignoreCase = true)}, " +
                        "elapsedMs=${System.currentTimeMillis() - startedAtMs}",
                )
                if (cleaned.isEmpty()) {
                    val detail = runCatching { LlamaNative.lastError() }.getOrDefault("").trim()
                    val message = when {
                        detail.isNotEmpty() -> detail
                        raw.contains("<think>", ignoreCase = true) ->
                            "模型只输出了思考过程，未返回订正文本"
                        raw.isBlank() -> "模型未返回文本"
                        else -> "模型返回的内容清洗后为空"
                    }
                    Log.w(
                        TAG,
                        "订正无可用文本：rawBlank=${raw.isBlank()}, " +
                            "hasThink=${raw.contains("<think>", ignoreCase = true)}",
                    )
                    throw InferenceException(message)
                }
                var validation = CorrectionAlign.validate(cleaned, trimmed)
                if (!validation.complete) {
                    Log.w(
                        TAG,
                        "订正结构校验失败：missing=${validation.missingIndexes}, " +
                            "mismatchedTimestamps=${validation.mismatchedTimestamps}, " +
                            "duplicates=${validation.duplicateIndexes}",
                    )
                    // 模型可能把两行合并，导致漏行/时间轴错位。绝不能写回错位结果。
                    // 用第一阶段的初审意见做一次导向重试（不携带上一轮错误的编号结构）。
                    val review = CorrectionAlign.extractReview(raw).orEmpty()
                    val retryPrompt = CorrectionPrompt.buildGuided(trimmed, review)
                    raw = try {
                        LlamaNative.generate(h, retryPrompt, maxTokens, disableThinking = true)
                    } catch (t: Throwable) {
                        throw InferenceException("订正导向重试推理异常：${t.message}", t)
                    }
                    cleaned = cleanCorrectionOutput(raw)
                    validation = CorrectionAlign.validate(cleaned, trimmed)
                    Log.i(
                        TAG,
                        "订正导向重试完成：rawChars=${raw.length}, cleanedChars=${cleaned.length}, " +
                            "complete=${validation.complete}, missing=${validation.missingIndexes}, " +
                            "mismatchedTimestamps=${validation.mismatchedTimestamps}, " +
                            "duplicates=${validation.duplicateIndexes}, " +
                            "elapsedMs=${System.currentTimeMillis() - startedAtMs}",
                    )
                }
                if (!validation.complete) {
                    throw InferenceException(validationFailureMessage(validation))
                }
                cleaned
            }
        }

    override suspend fun release() {
        withContext(ioDispatcher) {
            mutex.withLock { releaseHandleLocked() }
        }
    }

    private fun releaseHandleLocked() {
        val h = handle
        if (h <= 0L) return
        handle = 0L
        try {
            LlamaNative.release(h)
            Log.i(TAG, "订正句柄已释放（handle=$h）")
        } catch (t: Throwable) {
            Log.w(TAG, "释放订正句柄失败（handle=$h）", t)
        }
    }

    companion object {
        private const val TAG = "ReMeetCorrection"

        /**
         * 构造订正提示词。
         *
         * 输入按「编号行」组织，要求模型逐行订正并保留编号，便于上层按行对齐回写
         * [cn.helilab.remeet.shared.domain.TranscriptSegment.correctedText]；同时明确禁止改写语义、
         * 禁止翻译、禁止补充事实，并把「标点与断句是否合理」列为必查项。
         */
        fun buildCorrectionPrompt(transcript: String): String =
            CorrectionPrompt.build(transcript)

        /**
         * 清洗模型输出：
         *  - 去掉 Qwen3 思维链 `<think>...</think>`（含未闭合时丢弃尾部）；
         *  - 去掉常见 chat 结束标记与代码围栏；
         *  - 去掉首尾空白。
         */
        fun cleanCorrectionOutput(raw: String): String = CorrectionAlign.clean(raw)

        /** 把校验失败细节带进 Toast（不漏出整篇文稿），便于用户知道为什么没有写回。 */
        fun validationFailureMessage(validation: CorrectionAlign.Validation): String {
            val problems = ArrayList<String>()
            if (validation.missingIndexes.isNotEmpty()) {
                problems.add("缺少第 ${validation.missingIndexes.take(8).joinToString("、")} 行")
            }
            if (validation.mismatchedTimestamps.isNotEmpty()) {
                problems.add("第 ${validation.mismatchedTimestamps.take(8).joinToString("、")} 行的 [时间] 与原文不一致")
            }
            if (validation.duplicateIndexes.isNotEmpty()) {
                problems.add("第 ${validation.duplicateIndexes.take(8).joinToString("、")} 行重复")
            }
            return "模型返回的订正稿不完整（${problems.joinToString("；")}），未写入会议记录"
        }

        /** 兼容旧调用：真正写回前必须用 [CorrectionAlign.validate] 校验编号和时间轴完整性。 */
        fun alignCorrectedLines(raw: String, size: Int): List<String?> =
            CorrectionAlign.align(raw, size)
    }
}
