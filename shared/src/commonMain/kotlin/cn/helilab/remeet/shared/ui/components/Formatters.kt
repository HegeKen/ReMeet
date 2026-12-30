package cn.helilab.remeet.shared.ui.components

import cn.helilab.remeet.shared.domain.EngineMode

/**
 * UI 层的纯 Kotlin 格式化工具（commonMain，不依赖 java.time / String.format）。
 *
 * 说明：日期时间按 UTC 民用历法换算（commonMain 无时区数据库）；
 * [formatDuration] 用于会议时长与片段相对时间（mm:ss，超过 1 小时为 h:mm:ss）。
 */

/** 两位补零。 */
private fun pad2(value: Int): String = if (value < 10) "0$value" else "$value"

/** 向负无穷取整的整数除法（避免依赖平台实现差异）。 */
private fun floorDiv(a: Long, b: Long): Long {
    var q = a / b
    if ((a % b != 0L) && ((a < 0) != (b < 0))) q -= 1
    return q
}

/** 非负取模。 */
private fun floorMod(a: Long, b: Long): Long = a - floorDiv(a, b) * b

/** 将 1970-01-01 起的天数转换为公历 (年, 月, 日)（Howard Hinnant 算法）。 */
private fun civilFromDays(daysSinceEpoch: Long): Triple<Int, Int, Int> {
    val z = daysSinceEpoch + 719468L
    val era = (if (z >= 0) z else z - 146096L) / 146097L
    val doe = z - era * 146097L
    val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
    val y = yoe + era * 400L
    val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
    val mp = (5L * doy + 2L) / 153L
    val d = doy - (153L * mp + 2L) / 5L + 1L
    val m = if (mp < 10L) mp + 3L else mp - 9L
    val year = if (m <= 2L) y + 1L else y
    return Triple(year.toInt(), m.toInt(), d.toInt())
}

/** 把 epoch 毫秒格式化为 `"yyyy-MM-dd HH:mm"`。 */
fun formatDateTime(epochMillis: Long): String {
    val totalMinutes = floorDiv(epochMillis, 60_000L)
    val minuteOfHour = floorMod(totalMinutes, 60L)
    val totalHours = floorDiv(totalMinutes, 60L)
    val hourOfDay = floorMod(totalHours, 24L)
    val days = floorDiv(totalHours, 24L)
    val (year, month, day) = civilFromDays(days)
    return "$year-${pad2(month)}-${pad2(day)} ${pad2(hourOfDay.toInt())}:${pad2(minuteOfHour.toInt())}"
}

/** 把毫秒时长格式化为 `mm:ss`（达到 1 小时则为 `h:mm:ss`）。 */
fun formatDuration(millis: Long): String {
    val totalSeconds = millis.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "$hours:${pad2(minutes.toInt())}:${pad2(seconds.toInt())}"
    } else {
        "${pad2(minutes.toInt())}:${pad2(seconds.toInt())}"
    }
}

/**
 * 把片段的 [timeMs] 换算为相对会议开始的时间偏移。
 *
 * 编排器可能写入 epoch 绝对时间，也可能写入自会话开始起的相对毫秒：
 * 若 `timeMs >= baseMs`（且 baseMs 为正）按绝对时间求差，否则直接作为相对偏移使用。
 */
fun relativeOffsetMs(timeMs: Long, baseMs: Long?): Long =
    if (baseMs != null && baseMs > 0L && timeMs >= baseMs) timeMs - baseMs else timeMs

/** 把 MB 数值格式化为 `"x.x GB"`（一位小数）。 */
fun formatMbAsGb(mb: Int): String {
    if (mb <= 0) return "—"
    val tenths = (mb.toLong() * 10L + 512L) / 1024L
    return "${tenths / 10L}.${tenths % 10L} GB"
}

/** 把字节数格式化为 `"x.xx GB"`（两位小数）。 */
fun formatBytesGb(bytes: Long): String {
    if (bytes <= 0L) return "0.00 GB"
    val gb = 1024L * 1024L * 1024L
    val hundredths = (bytes * 100L + gb / 2L) / gb
    val fraction = (hundredths % 100L).toInt()
    val fractionText = if (fraction < 10) "0$fraction" else "$fraction"
    return "${hundredths / 100L}.$fractionText GB"
}

/** 把字节数格式化为整 MB 文本，例如 `"512 MB"`。 */
fun formatMb(bytes: Long): String = "${bytes.coerceAtLeast(0L) / (1024L * 1024L)} MB"

/** 把下载速度（字节/秒）格式化为 `"x.x MB/s"`。 */
fun formatSpeedMbPerSec(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "0.0 MB/s"
    val tenths = (bytesPerSecond * 10L + 512L * 1024L) / (1024L * 1024L)
    return "${tenths / 10L}.${tenths % 10L} MB/s"
}

/** 将 ASR 检测到的语言代码 / 英文名转为简短可读标签。 */
fun languageDisplayName(code: String): String {
    val normalized = code.trim().lowercase()
    return when {
        normalized.startsWith("zh") || normalized.contains("chinese") -> "中文"
        normalized.startsWith("en") || normalized.contains("english") -> "English"
        normalized.startsWith("ja") || normalized.contains("japanese") -> "日本語"
        normalized.startsWith("ko") || normalized.contains("korean") -> "한국어"
        normalized.startsWith("fr") || normalized.contains("french") -> "Français"
        normalized.startsWith("de") || normalized.contains("german") -> "Deutsch"
        normalized.startsWith("es") || normalized.contains("spanish") -> "Español"
        normalized.startsWith("ru") || normalized.contains("russian") -> "Русский"
        normalized.startsWith("yue") || normalized.contains("cantonese") -> "粤语"
        else -> code
    }
}

/** 引擎部署形态的中文展示名。 */
fun engineModeDisplayName(mode: EngineMode): String = when (mode) {
    EngineMode.CO_RESIDENT -> "双模型常驻"
    EngineMode.SWITCHING -> "切换模式"
    EngineMode.ASR_ONLY -> "仅转写"
    EngineMode.RECORDING_ONLY -> "仅录音"
    EngineMode.UNKNOWN -> "检测中"
}
