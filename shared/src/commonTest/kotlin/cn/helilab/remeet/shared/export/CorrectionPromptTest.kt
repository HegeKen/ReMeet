package cn.helilab.remeet.shared.export

import kotlin.test.Test
import kotlin.test.assertTrue

/** 订正提示词必须把「断句是否合理」作为显式必查项，并锁死行数 / 时间轴协议。 */
class CorrectionPromptTest {

    private val transcript = "1 [00:00] 不过在此之前。\n2 [00:03] 我们还要看预算"

    @Test
    fun includesSentenceBoundaryCheck() {
        val prompt = CorrectionPrompt.build(transcript)
        assertTrue("断句" in prompt)
        assertTrue("逐行检查" in prompt)
        assertTrue("一行末尾的句号" in prompt)
        assertTrue("句号" in prompt)
        assertTrue("<问题>" in prompt && "<订正>" in prompt)
    }

    @Test
    fun keepsAlignmentProtocolAndNoRewriteRules() {
        val prompt = CorrectionPrompt.build(transcript)
        assertTrue("<订正> 必须正好有 2 个编号行" in prompt)
        assertTrue("顺序、序号和 [时间] 必须与输入完全一致" in prompt)
        assertTrue("不得增删、合并、拆分或重排编号行" in prompt)
        assertTrue("不要改动序号和 [时间]" in prompt)
        assertTrue("不翻译、不总结、不改写" in prompt)
        assertTrue(transcript in prompt)
    }

    @Test
    fun guidedRetryCarriesReviewAndRequiresEveryIndexedLine() {
        val prompt = CorrectionPrompt.buildGuided(transcript, "2: 上一行断句未完成")
        assertTrue("初审意见" in prompt)
        assertTrue("上一行断句未完成" in prompt)
        assertTrue("必须保留原输入的每一个编号行" in prompt)
        assertTrue("<订正> 必须正好有 2 个编号行" in prompt)
        assertTrue("不要再输出问题清单" in prompt)
    }
}
