package cn.helilab.remeet.shared.domain

/**
 * 翻译触发策略（文档 §6.1）：句子级批处理。
 *
 * 触发条件（满足其一即翻译）：
 *  1. 文本以句末标点结束（忽略末尾空白与成对引号/括号后，最后一个字符属于 `。！？.!?`）；
 *  2. 待翻译文本累计字符数达到 [maxAccumulatedChars]。
 */
class TranslationTriggerPolicy(private val maxAccumulatedChars: Int = 100) {

    /**
     * 判断文本是否以句末标点结尾。
     *
     * 会先剥离末尾空白以及成对引号/括号的右半部分（如 `”`、`」`、`）`、`"` 等），
     * 再看最后一个有效字符。
     */
    fun isSentenceEnd(text: String): Boolean {
        var end = text.length
        while (end > 0) {
            val ch = text[end - 1]
            if (ch.isWhitespace() || ch in TRAILING_DECORATIONS) {
                end--
            } else {
                break
            }
        }
        if (end <= 0) return false
        return text[end - 1] in SENTENCE_END_CHARS
    }

    /**
     * 一块转写文本完成后是否应立即触发翻译。
     *
     * @param text 最新一块的转写文本。
     * @param accumulatedChars 在这块文本之前已累计的待翻译字符数（不含 [text] 自身）。
     */
    fun shouldTranslateAfterChunk(text: String, accumulatedChars: Int = 0): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (isSentenceEnd(trimmed)) return true
        val total = accumulatedChars + trimmed.length
        return total >= maxAccumulatedChars
    }

    companion object {
        private const val SENTENCE_END_CHARS = "。！？.!?"

        /** 成对引号 / 括号的右半部分以及英文引号（句末标点可能被包在其中）。 */
        private const val TRAILING_DECORATIONS = "”’\"'」』）)】]》〉｝}＂`"
    }
}
