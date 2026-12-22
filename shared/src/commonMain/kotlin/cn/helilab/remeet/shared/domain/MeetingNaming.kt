package cn.helilab.remeet.shared.domain

/**
 * 会议命名：会议记录名称统一取「会议开始时的本地日期-时间」，格式 `yyyy-MM-dd HH:mm`。
 *
 * Android 端通过 [cn.helilab.remeet.shared.platform.PlatformServices.utcOffsetMinutes] 提供
 * 设备本地时区偏移（东八区 +480）；这样会议标题与历史列表显示的时间不会因 UTC 换算差 8 小时。
 * 纯 Kotlin 实现，便于在 commonTest 覆盖跨时区 / 跨日情况。
 */
object MeetingNaming {

    private fun pad2(value: Int): String = if (value < 10) "0$value" else "$value"

    private fun floorDiv(a: Long, b: Long): Long {
        var q = a / b
        if ((a % b != 0L) && ((a < 0) != (b < 0))) q -= 1
        return q
    }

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

    /**
     * 把 epoch 毫秒按本地时区偏移格式化为 `yyyy-MM-dd HH:mm`。
     * @param utcOffsetMinutes 相对 UTC 的偏移分钟数（东八区为 +480）
     */
    fun dateTime(epochMillis: Long, utcOffsetMinutes: Int): String {
        val localMillis = epochMillis + utcOffsetMinutes * 60_000L
        val totalMinutes = floorDiv(localMillis, 60_000L)
        val minuteOfHour = floorMod(totalMinutes, 60L)
        val totalHours = floorDiv(totalMinutes, 60L)
        val hourOfDay = floorMod(totalHours, 24L)
        val days = floorDiv(totalHours, 24L)
        val (year, month, day) = civilFromDays(days)
        return "$year-${pad2(month)}-${pad2(day)} ${pad2(hourOfDay.toInt())}:${pad2(minuteOfHour.toInt())}"
    }
}
