package cn.helilab.remeet.shared.domain

import kotlin.test.Test
import kotlin.test.assertEquals

/** 会议标题 = 会议开始的本地日期-时间（yyyy-MM-dd HH:mm）。 */
class MeetingNamingTest {

    @Test
    fun utcFormatsWithoutOffset() {
        // 2023-11-14 22:13:20 UTC
        assertEquals("2023-11-14 22:13", MeetingNaming.dateTime(1_700_000_000_000L, 0))
    }

    @Test
    fun eastEightCrossesMidnightIntoNextDay() {
        // +480 分钟（东八区）→ 2023-11-15 06:13
        assertEquals("2023-11-15 06:13", MeetingNaming.dateTime(1_700_000_000_000L, 480))
    }

    @Test
    fun westEightCrossesBackToAfternoon() {
        assertEquals("2023-11-14 14:13", MeetingNaming.dateTime(1_700_000_000_000L, -480))
    }

    @Test
    fun padsMonthDayHourAndMinute() {
        // 2024-01-02 03:04 UTC
        assertEquals("2024-01-02 03:04", MeetingNaming.dateTime(1_704_164_640_000L, 0))
    }
}
