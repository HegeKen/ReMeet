package cn.helilab.remeet.shared.export

/**
 * 订正结果与原始分段的对齐（纯 Kotlin，commonMain）。
 *
 * 订正提示词要求模型逐行输出 `序号 [时间] 文本`。这里按三种策略回写：
 *  1. 解析行首编号 + 时间轴，按编号精确对齐；
 *  2. 无编号的纯文本行，按出现顺序对齐；
 *  3. 解析不到的分段返回 null，由调用方保留原文。
 */
object CorrectionAlign {

    private val prefixRegex =
        Regex("^(\\d+)\\s*[\\[(]?\\s*\\d{1,2}:\\d{2}(?::\\d{2})?[\\])]?\\s*(.*)$")

    /** 清洗模型输出：去思维链 / chat 标记 / 代码围栏。 */
    fun clean(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
        val openIdx = s.indexOf("<think>", ignoreCase = true)
        if (openIdx >= 0) s = s.substring(0, openIdx)
        s = s.replace(Regex("<\\|im_end\\|>|<\\|im_start\\|>|<\\|endoftext\\|>|<\\|eot_id\\|>"), "")
        if (s.startsWith("```")) {
            s = s.lines()
                .drop(1)
                .dropLastWhile { it.trim() == "```" }
                .joinToString("\n")
        }
        return s.trim()
    }

    /** 返回长度等于 [size] 的列表；元素为对应分段订正文本，null 表示保留原文。 */
    fun align(raw: String, size: Int): List<String?> {
        val lines = clean(raw).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val result = arrayOfNulls<String>(size)
        val byIndex = HashMap<Int, String>()
        val plain = ArrayList<String>()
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
