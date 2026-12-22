package cn.helilab.remeet.shared.export

/**
 * 订正结果与原始分段的对齐（纯 Kotlin，commonMain）。
 *
 * 订正提示词要求模型逐行输出 `序号 [时间] 文本`。这里按三种策略回写：
 *  1. 解析行首编号 + 时间轴，按编号精确对齐，并校验 `[时间]` 未被改动；
 *  2. 仅在没有任何编号行时，才用无编号的纯文本行按出现顺序兜底；
 *  3. 解析不到的分段返回 null，由调用方保留原文。
 *
 * 模型可能漏行、合并行或改动时间轴。发现这些问题时 [validate] 会返回不完整，
 * 调用方应重试或按失败处理，绝不能把错位结果写回分段。
 */
object CorrectionAlign {

    /** 行首：编号 + 可选括号包裹的 MM:SS / H:MM:SS + 正文。三个捕获组依次为编号、时间、正文。 */
    private val prefixRegex =
        Regex("^(\\d+)\\s*[\\[(]?\\s*(\\d{1,2}:\\d{2}(?::\\d{2})?)[\\])]?\\s*(.*)$")

    private val thinkBlockRegex = Regex("<think\\b[^>]*>[\\s\\S]*?</think\\s*>", RegexOption.IGNORE_CASE)
    private val questionBlockRegex = Regex("<问题>[\\s\\S]*?</问题>", RegexOption.IGNORE_CASE)
    private val finalBlockRegex = Regex("<订正>([\\s\\S]*?)</订正>", RegexOption.IGNORE_CASE)
    private val reviewTagRegex = Regex("</?(?:订正|问题)>", RegexOption.IGNORE_CASE)

    /** 校验结果：既给出可回写的文本，也给出不能回写的原因，供日志与重试使用。 */
    data class Validation(
        val lines: List<String?>,
        val missingIndexes: List<Int> = emptyList(),
        val mismatchedTimestamps: List<Int> = emptyList(),
        val duplicateIndexes: List<Int> = emptyList(),
    ) {
        val complete: Boolean
            get() = missingIndexes.isEmpty() &&
                mismatchedTimestamps.isEmpty() &&
                duplicateIndexes.isEmpty()
    }

    private data class Parsed(
        val bodies: Map<Int, String>,
        val timestamps: Map<Int, Int?>,
        val plain: List<String>,
        val duplicateIndexes: List<Int>,
    )

    /**
     * 清洗模型输出：去思维链 / chat 标记 / 代码围栏，并从「先问题清单、后订正稿」的
     * 两步输出中只保留 `<订正>…</订正>` 的最终编号行。
     */
    fun clean(raw: String): String {
        var s = raw.trim()
        s = s.replace(thinkBlockRegex, "")
        val openIdx = s.indexOf("<think", ignoreCase = true)
        if (openIdx >= 0) s = s.substring(0, openIdx)
        s = s.replace(Regex("<\\|im_end\\|>|<\\|im_start\\|>|<\\|endoftext\\|>|<\\|eot_id\\|>"), "")
        val finalBlock = finalBlockRegex.find(s)
        if (finalBlock != null) {
            // 只保留最终订正稿；问题清单中的行号/说明绝不能进入对齐回写。
            s = finalBlock.groupValues[1]
        } else {
            // 输出被截断或模型漏了标签时，至少不要拿问题清单充当正文。
            s = s.replace(questionBlockRegex, "")
            val openFinal = s.indexOf("<订正>", ignoreCase = true)
            if (openFinal >= 0) s = s.substring(openFinal + "<订正>".length)
        }
        s = s.replace(reviewTagRegex, "")
        if (s.startsWith("```")) {
            s = s.lines()
                .drop(1)
                .dropLastWhile { it.trim() == "```" }
                .joinToString("\n")
        }
        return s.trim()
    }

    /** 抽取第一阶段的 `<问题>…</问题>` 初审意见，用于格式校验失败后的导向重试。 */
    fun extractReview(raw: String): String? {
        val block = Regex("<问题>([\\s\\S]*?)</问题>", RegexOption.IGNORE_CASE)
            .find(raw)
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?: return null
        return block.ifEmpty { null }
    }

    /** 返回长度等于 [size] 的列表；元素为对应分段订正文本，null 表示保留原文。 */
    fun align(raw: String, size: Int): List<String?> {
        val parsed = parse(clean(raw))
        val result = arrayOfNulls<String>(size)
        var plainCursor = 0
        for (i in 1..size) {
            val body = parsed.bodies[i]
            if (body != null) {
                result[i - 1] = body
            } else if (plainCursor < parsed.plain.size) {
                result[i - 1] = parsed.plain[plainCursor++]
            }
        }
        return result.toList()
    }

    /**
     * 对 [raw] 做「编号 + 时间轴」完整性校验。
     *
     * @param original 送入模型的逐行输入（`序号 [时间] 文本`）。
     * 只有输出包含原输入的每一个编号、编号顺序对应且每个 `[时间]` 的秒数一致时才 complete；
     * 只要有一项不满足，调用方就不能回写（否则会把漏行/错位的结果拼进会议记录）。
     */
    fun validate(raw: String, original: String): Validation {
        val expected = LinkedHashMap<Int, Int?>()
        original.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                val match = prefixRegex.matchEntire(line) ?: return@forEach
                val index = match.groupValues[1].toIntOrNull() ?: return@forEach
                expected[index] = parseSeconds(match.groupValues[2])
            }
        val ordered = expected.keys.sorted()
        if (ordered.isEmpty()) return Validation(emptyList())

        val parsed = parse(clean(raw))
        val lines = arrayOfNulls<String>(ordered.size)
        val missing = ArrayList<Int>()
        val mismatched = ArrayList<Int>()
        for ((position, index) in ordered.withIndex()) {
            val body = parsed.bodies[index]
            if (body.isNullOrBlank()) {
                missing.add(index)
                continue
            }
            lines[position] = body
            val actual = parsed.timestamps[index]
            val expectedSeconds = expected[index]
            if (actual != null && expectedSeconds != null && actual != expectedSeconds) {
                mismatched.add(index)
            }
        }
        return Validation(
            lines = lines.toList(),
            missingIndexes = missing,
            mismatchedTimestamps = mismatched,
            duplicateIndexes = parsed.duplicateIndexes.filter { it in expected },
        )
    }

    private fun parse(cleaned: String): Parsed {
        val lines = cleaned.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val bodies = HashMap<Int, String>()
        val timestamps = HashMap<Int, Int?>()
        val plain = ArrayList<String>()
        val duplicates = ArrayList<Int>()
        for (line in lines) {
            val match = prefixRegex.matchEntire(line)
            if (match != null) {
                val index = match.groupValues[1].toIntOrNull()
                val body = match.groupValues[3].trim()
                if (index != null && body.isNotEmpty()) {
                    if (bodies.containsKey(index)) duplicates.add(index)
                    bodies[index] = body
                    timestamps[index] = parseSeconds(match.groupValues[2])
                    continue
                }
            }
            plain.add(line)
        }
        return Parsed(bodies, timestamps, plain, duplicates)
    }

    private fun parseSeconds(text: String): Int? {
        val parts = text.split(':')
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        return if (numbers.size == 2) {
            numbers[0] * 60 + numbers[1]
        } else {
            numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
        }
    }
}
