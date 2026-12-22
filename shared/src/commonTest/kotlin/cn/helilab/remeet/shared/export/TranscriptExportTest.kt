package cn.helilab.remeet.shared.export

import cn.helilab.remeet.shared.domain.CorrectionState
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.SessionStatus
import cn.helilab.remeet.shared.domain.TranscriptSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证 SRT / VTT / TXT 导出与订正对齐（纯 Kotlin，无平台依赖）。 */
class TranscriptExportTest {

    private fun session() = MeetingSession(
        id = "mtg-1",
        title = "测试会议",
        startedAtMs = 1_700_000_000_000L,
        endedAtMs = 1_700_000_030_000L,
        status = SessionStatus.COMPLETED,
        correctionState = CorrectionState.DONE,
        correctedText = "大家好，我们开始开会。\n今天讨论项目进度。",
        segments = listOf(
            seg(1, 1_000L, 4_500L, "大家好我们开始开会", "订正：大家好，我们开始开会。"),
            seg(2, 6_200L, 9_000L, "今天讨论项目进度", "订正：今天讨论项目进度。"),
        ),
    )

    private fun seg(seq: Int, start: Long, end: Long, text: String, corrected: String? = null) =
        TranscriptSegment(
            id = "seg-$seq",
            sessionId = "mtg-1",
            sequence = seq,
            startMs = start,
            endMs = end,
            text = text,
            correctedText = corrected,
        )

    @Test
    fun srtUsesCorrectedTextAndRelativeTimestamps() {
        val srt = TranscriptExport.toSrt(session())
        assertTrue(srt.contains("1\n00:00:01,000 --> 00:00:04,500\n"))
        assertTrue(srt.contains("订正：大家好，我们开始开会。"))
        assertTrue(srt.contains("2\n00:00:06,200 --> 00:00:09,000\n"))
        assertTrue(srt.contains("订正：今天讨论项目进度。"))
    }

    @Test
    fun srtOriginalSourceKeepsRawText() {
        val srt = TranscriptExport.toSrt(
            session(),
            TranscriptExport.Options(
                format = TranscriptExport.Format.SRT,
                textSource = TranscriptExport.TextSource.ORIGINAL,
            ),
        )
        assertTrue(srt.contains("大家好我们开始开会"))
        assertTrue(!srt.contains("订正："))
    }

    @Test
    fun vttHasHeaderAndDotMillis() {
        val vtt = TranscriptExport.toVtt(session())
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:04.500"))
    }

    @Test
    fun timestampFormattingPadsCorrectly() {
        assertEquals("00:00:00,000", TranscriptExport.formatTimestamp(0L, comma = true))
        assertEquals("01:02:03,004", TranscriptExport.formatTimestamp(3_723_004L, comma = true))
        assertEquals("01:02:03.004", TranscriptExport.formatTimestamp(3_723_004L, comma = false))
    }

    @Test
    fun normalizedEndGuardsInvalidRange() {
        val s = session().copy(
            segments = listOf(seg(1, 5_000L, 5_000L, "短句")),
        )
        val srt = TranscriptExport.toSrt(s)
        assertTrue(srt.contains("00:00:05,000 --> 00:00:06,000"))
    }

    @Test
    fun fileNameSanitizesTitle() {
        val name = TranscriptExport.fileName(
            session().copy(title = "a/b:c 会议"),
            TranscriptExport.Format.SRT,
        )
        assertTrue(name.startsWith("a_b_c 会议-"))
        assertTrue(name.endsWith(".srt"))
    }
}
