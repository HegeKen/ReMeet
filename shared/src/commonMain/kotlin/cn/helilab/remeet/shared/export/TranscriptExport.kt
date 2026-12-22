package cn.helilab.remeet.shared.export

import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.TranscriptSegment

/**
 * 转写内容导出（纯 Kotlin，commonMain，可单测）。
 *
 * 支持三种带时轴 / 纯文本格式：
 *  - SRT：逐句 `HH:MM:SS,mmm --> HH:MM:SS,mmm`，空行分隔；
 *  - WebVTT：以 `WEBVTT` 头开始，时间轴用 `.` 作毫秒分隔符；
 *  - TXT：纯文稿，可选包含逐句时间轴与译文。
 *
 * 时间轴以 [MeetingSession.startedAtMs] 为基准换算为相对偏移。
 * 编排器写入的 `startMs/endMs` 是会议内相对毫秒（从 0 起），[relativeOffset] 会兼容绝对时间。
 */
object TranscriptExport {

    enum class Format(val extension: String, val mimeType: String) {
        SRT("srt", "application/x-subrip"),
        VTT("vtt", "text/vtt"),
        TXT("txt", "text/plain"),
    }

    /** 导出时每行采用的文本来源。 */
    enum class TextSource { ORIGINAL, CORRECTED }

    data class Options(
        val format: Format = Format.SRT,
        val textSource: TextSource = TextSource.CORRECTED,
        val includeTranslation: Boolean = false,
        val includeTimestamps: Boolean = true,
    )

    /**
     * 生成导出文件名（不含路径）：会议开始的日期-时间 + 格式后缀。
     *
     * 会议标题本身即 `yyyy-MM-dd HH:mm`（见 [cn.helilab.remeet.shared.domain.MeetingNaming]）；
     * 文件名非法字符（此处为 `:`）替换为 `_`。不再拼接 session id 后缀。
     */
    fun fileName(session: MeetingSession, format: Format): String {
        val safe = session.title.trim()
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .ifEmpty { "会议记录" }
            .take(40)
        return "${safe}.${format.extension}"
    }

    fun export(session: MeetingSession, options: Options): String =
        when (options.format) {
            Format.SRT -> toSrt(session, options)
            Format.VTT -> toVtt(session, options)
            Format.TXT -> toTxt(session, options)
        }

    // -----------------------------------------------------------------
    // SRT
    // -----------------------------------------------------------------

    fun toSrt(
        session: MeetingSession,
        options: Options = Options(format = Format.SRT),
    ): String {
        val sb = StringBuilder()
        var index = 1
        for (segment in sortedSegments(session.segments)) {
            val text = lineText(segment, options)
            if (text.isEmpty()) continue
            val start = relativeOffset(segment.startMs, session.startedAtMs)
            val end = normalizedEnd(segment.endMs, segment.startMs, session.startedAtMs)
            sb.append(index++).append('\n')
            sb.append(formatTimestamp(start, comma = true)).append(" --> ")
                .append(formatTimestamp(end, comma = true)).append('\n')
            sb.append(text).append('\n')
            if (options.includeTranslation && !segment.translation.isNullOrEmpty()) {
                sb.append(segment.translation).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    // -----------------------------------------------------------------
    // WebVTT
    // -----------------------------------------------------------------

    fun toVtt(
        session: MeetingSession,
        options: Options = Options(format = Format.VTT),
    ): String {
        val sb = StringBuilder()
        sb.append("WEBVTT\n\n")
        for (segment in sortedSegments(session.segments)) {
            val text = lineText(segment, options)
            if (text.isEmpty()) continue
            val start = relativeOffset(segment.startMs, session.startedAtMs)
            val end = normalizedEnd(segment.endMs, segment.startMs, session.startedAtMs)
            sb.append(formatTimestamp(start, comma = false)).append(" --> ")
                .append(formatTimestamp(end, comma = false)).append('\n')
            sb.append(text).append('\n')
            if (options.includeTranslation && !segment.translation.isNullOrEmpty()) {
                sb.append(segment.translation).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    // -----------------------------------------------------------------
    // TXT
    // -----------------------------------------------------------------

    fun toTxt(
        session: MeetingSession,
        options: Options = Options(format = Format.TXT),
    ): String {
        val sb = StringBuilder()
        sb.append(session.title).append('\n')
        sb.append("时长：").append(formatClock(session.durationMs)).append('\n')
        val corrected = session.correctedText
        if (corrected != null && options.textSource == TextSource.CORRECTED) {
            sb.append("订正文稿：\n")
            sb.append(corrected.trim()).append("\n\n")
        }
        sb.append("逐句记录：\n")
        for (segment in sortedSegments(session.segments)) {
            val text = lineText(segment, options)
            if (text.isEmpty()) continue
            if (options.includeTimestamps) {
                val start = relativeOffset(segment.startMs, session.startedAtMs)
                sb.append('[').append(formatClock(start)).append("] ")
            }
            sb.append(text).append('\n')
            if (options.includeTranslation && !segment.translation.isNullOrEmpty()) {
                sb.append("    ").append(segment.translation).append('\n')
            }
        }
        return sb.toString()
    }

    // -----------------------------------------------------------------
    // 工具
    // -----------------------------------------------------------------

    private fun sortedSegments(segments: List<TranscriptSegment>): List<TranscriptSegment> =
        segments.sortedWith(compareBy<TranscriptSegment> { it.startMs }.thenBy { it.sequence })

    private fun lineText(segment: TranscriptSegment, options: Options): String {
        val raw = if (options.textSource == TextSource.CORRECTED) {
            segment.correctedText?.takeIf { it.isNotBlank() } ?: segment.text
        } else {
            segment.text
        }
        return raw.trim().replace(Regex("[\\r\\n]+"), " ")
    }

    private fun relativeOffset(timeMs: Long, baseMs: Long): Long =
        if (baseMs > 0L && timeMs >= baseMs) timeMs - baseMs else timeMs.coerceAtLeast(0L)

    private fun normalizedEnd(endMs: Long, startMs: Long, baseMs: Long): Long {
        val start = relativeOffset(startMs, baseMs)
        val end = relativeOffset(endMs, baseMs)
        return if (end > start) end else start + 1_000L
    }

    /** SRT/VTT 时间轴：`HH:MM:SS,mmm` 或 `HH:MM:SS.mmm`。 */
    fun formatTimestamp(ms: Long, comma: Boolean): String {
        val total = ms.coerceAtLeast(0L)
        val hours = total / 3_600_000L
        val minutes = (total % 3_600_000L) / 60_000L
        val seconds = (total % 60_000L) / 1_000L
        val millis = total % 1_000L
        val sep = if (comma) ',' else '.'
        return "${pad(hours, 2)}:${pad(minutes, 2)}:${pad(seconds, 2)}$sep${pad(millis, 3)}"
    }

    /** 简短时钟 `MM:SS` / `H:MM:SS`。 */
    fun formatClock(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1_000L
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return if (hours > 0L) "$hours:${pad(minutes, 2)}:${pad(seconds, 2)}"
        else "${pad(minutes, 2)}:${pad(seconds, 2)}"
    }

    private fun pad(value: Long, width: Int): String {
        val text = value.toString()
        return if (text.length >= width) text else "0".repeat(width - text.length) + text
    }
}
