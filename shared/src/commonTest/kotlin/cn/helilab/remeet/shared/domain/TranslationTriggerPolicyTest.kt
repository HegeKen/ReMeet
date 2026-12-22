package cn.helilab.remeet.shared.domain

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranslationTriggerPolicyTest {

    private val policy = TranslationTriggerPolicy()

    // ---------------------------------------------------------------------
    // isSentenceEnd
    // ---------------------------------------------------------------------

    @Test
    fun chineseSentenceEndPunctuation() {
        assertTrue(policy.isSentenceEnd("你好。"))
        assertTrue(policy.isSentenceEnd("真的吗？"))
        assertTrue(policy.isSentenceEnd("太好了！"))
        assertTrue(policy.isSentenceEnd("  前导空格没有影响。  "))
        assertFalse(policy.isSentenceEnd("你好"))
        assertFalse(policy.isSentenceEnd("你好，"))
    }

    @Test
    fun englishSentenceEndPunctuation() {
        assertTrue(policy.isSentenceEnd("Hello world."))
        assertTrue(policy.isSentenceEnd("Really?"))
        assertTrue(policy.isSentenceEnd("Wow!"))
        assertFalse(policy.isSentenceEnd("Hello world"))
        assertFalse(policy.isSentenceEnd("Hello, world"))
        assertFalse(policy.isSentenceEnd(""))
        assertFalse(policy.isSentenceEnd("   "))
    }

    @Test
    fun trailingQuotesAndBracketsAreStrippedBeforeChecking() {
        assertTrue(policy.isSentenceEnd("他说：“你好。”"))
        assertTrue(policy.isSentenceEnd("He said \"hello.\""))
        assertTrue(policy.isSentenceEnd("（真的吗？）"))
        assertTrue(policy.isSentenceEnd("「完了。」"))
        assertTrue(policy.isSentenceEnd("「こんにちは。」"))
        assertTrue(policy.isSentenceEnd("Hello!\" "))
        assertFalse(policy.isSentenceEnd("他说：“你好”"))
        assertFalse(policy.isSentenceEnd("He said \"hello\""))
    }

    // ---------------------------------------------------------------------
    // shouldTranslateAfterChunk
    // ---------------------------------------------------------------------

    @Test
    fun sentenceEndTriggersTranslation() {
        assertTrue(policy.shouldTranslateAfterChunk("你好。"))
        assertTrue(policy.shouldTranslateAfterChunk("Hello world."))
        assertTrue(policy.shouldTranslateAfterChunk("  Hello world!  "))
        assertTrue(policy.shouldTranslateAfterChunk("他说：“你好。”"))
    }

    @Test
    fun blankTextNeverTriggers() {
        assertFalse(policy.shouldTranslateAfterChunk(""))
        assertFalse(policy.shouldTranslateAfterChunk("   "))
        assertFalse(policy.shouldTranslateAfterChunk("\n\t"))
        assertFalse(policy.shouldTranslateAfterChunk("", accumulatedChars = 500))
    }

    @Test
    fun accumulatedCharThresholdTriggersTranslation() {
        // 默认 100 字符阈值
        val text99 = "a".repeat(99)
        val text100 = "a".repeat(100)
        assertFalse(policy.shouldTranslateAfterChunk(text99, accumulatedChars = 0))
        assertTrue(policy.shouldTranslateAfterChunk(text100, accumulatedChars = 0))

        // 累计字符 + 当前块 trim 后长度 >= 阈值
        assertFalse(policy.shouldTranslateAfterChunk("abc", accumulatedChars = 96)) // 99
        assertTrue(policy.shouldTranslateAfterChunk("abc", accumulatedChars = 97)) // 100
        assertTrue(policy.shouldTranslateAfterChunk("  abc  ", accumulatedChars = 97)) // trim 后 3

        // 自定义阈值
        val small = TranslationTriggerPolicy(maxAccumulatedChars = 10)
        assertFalse(small.shouldTranslateAfterChunk("abc", accumulatedChars = 6))
        assertTrue(small.shouldTranslateAfterChunk("abc", accumulatedChars = 7))
        assertTrue(small.shouldTranslateAfterChunk("Hello.")) // 句末标点优先，与长度无关
    }
}
