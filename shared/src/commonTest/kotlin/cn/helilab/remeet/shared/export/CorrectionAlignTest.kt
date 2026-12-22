package cn.helilab.remeet.shared.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 验证订正输出清洗与逐行对齐。 */
class CorrectionAlignTest {

    @Test
    fun stripsThinkBlock() {
        val raw = "<think>我需要订正这句话</think>\n1 [00:00:01] 大家好，我们开始开会。"
        val cleaned = CorrectionAlign.clean(raw)
        assertTrue(!cleaned.contains("think"))
        assertTrue(cleaned.startsWith("1 [00:00:01]"))
    }

    @Test
    fun stripsUnclosedThinkBlock() {
        val raw = "<think>还在思考\n1 [00:00:01] 正文"
        val cleaned = CorrectionAlign.clean(raw)
        assertEquals("", cleaned)
    }

    @Test
    fun alignsByIndexAndTimestamp() {
        val raw = """
            1 [00:00:01] 大家好，我们开始开会。
            2 [00:00:06] 今天讨论项目进度。
        """.trimIndent()
        val aligned = CorrectionAlign.align(raw, 2)
        assertEquals("大家好，我们开始开会。", aligned[0])
        assertEquals("今天讨论项目进度。", aligned[1])
    }

    @Test
    fun fallsBackToPlainLineOrder() {
        val raw = """
            第一行订正
            第二行订正
        """.trimIndent()
        val aligned = CorrectionAlign.align(raw, 2)
        assertEquals("第一行订正", aligned[0])
        assertEquals("第二行订正", aligned[1])
    }

    @Test
    fun keepsNullWhenNotEnoughLines() {
        val aligned = CorrectionAlign.align("只有一行", 3)
        assertEquals("只有一行", aligned[0])
        assertNull(aligned[1])
        assertNull(aligned[2])
    }

    @Test
    fun stripsCodeFence() {
        val raw = "```\n1 [00:00:01] 订正内容\n```"
        val cleaned = CorrectionAlign.clean(raw)
        assertEquals("1 [00:00:01] 订正内容", cleaned)
    }

    @Test
    fun usesOnlyFinalBlockAndDropsQuestionList() {
        val raw = """
            <问题>
            1: 句号把句子截断
            </问题>
            <订正>
            1 [00:00:01] 大家好，我们开始开会。
            2 [00:00:06] 今天讨论项目进度。
            </订正>
        """.trimIndent()
        val cleaned = CorrectionAlign.clean(raw)
        assertTrue(!cleaned.contains("问题"))
        assertTrue(!cleaned.contains("截断"))
        assertEquals("1 [00:00:01] 大家好，我们开始开会。\n2 [00:00:06] 今天讨论项目进度。", cleaned)
        val aligned = CorrectionAlign.align(raw, 2)
        assertEquals("大家好，我们开始开会。", aligned[0])
        assertEquals("今天讨论项目进度。", aligned[1])
    }

    @Test
    fun acceptsFinalBlockWithoutClosingTag() {
        val raw = "<问题>\n无\n</问题>\n<订正>\n1 [00:00:01] 订正内容"
        val cleaned = CorrectionAlign.clean(raw)
        assertEquals("1 [00:00:01] 订正内容", cleaned)
    }

    @Test
    fun rejectsMergedLineAndShiftedTimestamps() {
        val original = """
            1 [00:00] 你好。
            2 [00:11] 好，开始开会。
            3 [01:58] 第一段。
            4 [02:24] 第二段。
            5 [02:29] 第三段。
        """.trimIndent()
        val raw = """
            1 [00:00] 你好。
            2 [00:11] 好，开始开会。
            3 [01:58] 第一段。
            4 [02:24] 第二段，第三段。
        """.trimIndent()
        val validation = CorrectionAlign.validate(raw, original)
        assertFalse(validation.complete)
        assertEquals(listOf(5), validation.missingIndexes)
    }

    @Test
    fun rejectsChangedTimestamp() {
        val original = "1 [00:00] 你好。\n2 [00:11] 好，开始开会。"
        val raw = "1 [00:00] 你好。\n2 [00:09] 好，开始开会。"
        val validation = CorrectionAlign.validate(raw, original)
        assertFalse(validation.complete)
        assertEquals(listOf(2), validation.mismatchedTimestamps)
    }

    @Test
    fun acceptsCompleteSameTimestampsAndExtractsReview() {
        val original = "1 [00:00] 你好。\n2 [00:11] 好，开始开会。"
        val raw = """
            <问题>
            2: 缺句号。
            </问题>
            <订正>
            1 [00:00] 你好。
            2 [00:11] 好，开始开会。
            </订正>
        """.trimIndent()
        val validation = CorrectionAlign.validate(raw, original)
        assertTrue(validation.complete)
        assertEquals(listOf("你好。", "好，开始开会。"), validation.lines)
        assertTrue(CorrectionAlign.extractReview(raw)!!.contains("缺句号"))
    }
}
