package cn.helilab.remeet.shared.inference

import android.util.Log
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
 *  - 提示词要求「只输出订正后的文本」，并强制保留时间轴编号行；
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

                val raw: String = try {
                    LlamaNative.generate(h, prompt, maxTokens)
                } catch (t: Throwable) {
                    throw InferenceException("订正推理异常：${t.message}", t)
                }
                val cleaned = cleanCorrectionOutput(raw)
                if (cleaned.isEmpty()) {
                    val detail = runCatching { LlamaNative.lastError() }.getOrDefault("").trim()
                    throw InferenceException(
                        if (detail.isNotEmpty()) "订正失败：$detail" else "订正失败：模型未返回文本",
                    )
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
         * 禁止翻译、禁止补充事实，尽量降低通用 LLM 的幻觉风险。
         */
        fun buildCorrectionPrompt(transcript: String): String =
            "You are a meticulous meeting-transcript proofreader. " +
                "The text below is a Chinese automatic-speech-recognition transcript of a meeting, " +
                "with each speech segment on a line prefixed by its index and timestamp " +
                "(e.g. \"1 [00:00:03] text\").\n" +
                "Correct ONLY obvious ASR errors: wrong homophones, missing/incorrect punctuation, " +
                "obvious word-boundary mistakes, and repeated filler words. " +
                "STRICT RULES: keep the original meaning and wording as close as possible; " +
                "do NOT translate, summarize, reorder, add facts, or drop content; " +
                "keep the SAME number of lines and the SAME index+timestamp prefix on every line; " +
                "never output explanations, notes, or markdown.\n" +
                "Output ONLY the corrected transcript lines.\n\n" +
                transcript.trim()

        /**
         * 清洗模型输出：
         *  - 去掉 Qwen3 思维链 `<think>...</think>`（含未闭合时丢弃尾部）；
         *  - 去掉常见 chat 结束标记与代码围栏；
         *  - 去掉首尾空白。
         */
        fun cleanCorrectionOutput(raw: String): String {
            var s = raw.trim()
            // 闭合思维链
            s = s.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            // 未闭合思维链：从 <think> 起全部丢弃
            val openIdx = s.indexOf("<think>", ignoreCase = true)
            if (openIdx >= 0) s = s.substring(0, openIdx)
            // 结束标记 / 角色标记
            s = s.replace(Regex("<\\|im_end\\|>|<\\|im_start\\|>|<\\|endoftext\\|>|<\\|eot_id\\|>"), "")
            // 代码围栏
            if (s.startsWith("```")) {
                s = s.lines()
                    .drop(1)
                    .dropLastWhile { it.trim() == "```" }
                    .joinToString("\n")
            }
            return s.trim()
        }

        /**
         * 把整篇订正文稿按行对齐回各片段。
         *
         * 模型可能没有严格保持行数：这里按「索引前缀」匹配，匹配不到则按行序回退，
         * 仍失败则该片段保留原文（返回 null）。
         */
        fun alignCorrectedLines(raw: String, size: Int): List<String?> {
            val cleaned = cleanCorrectionOutput(raw)
            val lines = cleaned.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            val result = arrayOfNulls<String>(size)
            val byIndex = HashMap<Int, String>()
            val plain = ArrayList<String>()
            val prefixRegex = Regex("^(\\d+)\\s*[\\[(]?\\s*\\d{1,2}:\\d{2}(?::\\d{2})?[\\])]?\\s*(.*)$")
            for (line in lines) {
                val match = prefixRegex.matchEntire(line)
                if (match != null) {
                    val idx = match.groupValues[1].toIntOrNull()
                    val body = match.groupValues[2].trim()
                    if (idx != null && idx in 1..size && body.isNotEmpty()) {
                        byIndex[idx] = body
                        continue
                    }
                }
                plain.add(line)
            }
            var plainCursor = 0
            for (i in 1..size) {
                val body = byIndex[i]
                if (body != null) {
                    result[i - 1] = body
                } else if (plainCursor < plain.size) {
                    result[i - 1] = plain[plainCursor++]
                }
            }
            return result.toList()
        }
    }
}
