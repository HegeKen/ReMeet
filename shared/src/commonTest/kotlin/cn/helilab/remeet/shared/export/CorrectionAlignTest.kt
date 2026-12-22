package cn.helilab.remeet.shared.export

import kotlin.test.Test
import kotlin.test.assertEquals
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
}
