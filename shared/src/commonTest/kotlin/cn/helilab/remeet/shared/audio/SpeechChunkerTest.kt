package cn.helilab.remeet.shared.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeechChunkerTest {

    private val sampleRate = 16_000
    private val frameSamples = 320 // 20 ms @ 16 kHz

    private fun voiceFrame(amplitude: Double = 8000.0, samples: Int = frameSamples): ShortArray =
        ShortArray(samples) { i ->
            (amplitude * sin(2.0 * PI * 440.0 * i / sampleRate)).toInt().toShort()
        }

    private fun silenceFrame(samples: Int = frameSamples): ShortArray = ShortArray(samples)

    private fun SpeechChunker.feed(frames: List<ShortArray>): List<AudioChunk> {
        val out = mutableListOf<AudioChunk>()
        frames.forEach { out += accept(it) }
        return out
    }

    // ---------------------------------------------------------------------
    // AudioMath
    // ---------------------------------------------------------------------

    @Test
    fun audioMathComputesRmsDbAndLevel() {
        assertEquals(-120f, AudioMath.rmsDb(ShortArray(0)))
        assertEquals(-120f, AudioMath.rmsDb(ShortArray(320)))

        // 8000 振幅正弦波 RMS = 8000 / sqrt(2) ≈ -15.26 dBFS
        assertEquals(-15.26f, AudioMath.rmsDb(voiceFrame()), 0.1f)

        // 满量程
        assertEquals(0f, AudioMath.rmsDb(ShortArray(100) { Short.MAX_VALUE }), 0.01f)

        // 电平映射：-60..0 dB → 0..1，越界裁剪
        assertEquals(0f, AudioMath.levelFromDb(-60f))
        assertEquals(1f, AudioMath.levelFromDb(0f))
        assertEquals(0.5f, AudioMath.levelFromDb(-30f), 0.0001f)
        assertEquals(0f, AudioMath.levelFromDb(-120f))
        assertEquals(1f, AudioMath.levelFromDb(6f))
    }

    // ---------------------------------------------------------------------
    // 静音切分
    // ---------------------------------------------------------------------

    @Test
    fun silenceCutHappensExactlyAtConfiguredSilenceMs() {
        val chunker = SpeechChunker()
        val emitted = mutableListOf<AudioChunk>()
        repeat(20) { emitted += chunker.accept(voiceFrame()) } // 400 ms 语音
        repeat(34) { emitted += chunker.accept(silenceFrame()) } // 680 ms 静音：未达 700 ms
        assertTrue(emitted.isEmpty(), "680ms 静音不应触发切分")

        val cut = chunker.accept(silenceFrame()) // 第 35 帧静音 → 700 ms
        assertEquals(1, cut.size)
        val chunk = cut.single()
        assertEquals(ChunkReason.SILENCE, chunk.reason)
        assertEquals(0L, chunk.startMs)
        assertEquals(600L, chunk.endMs) // 语音 400 ms + 块尾静音保留 200 ms
        assertEquals(0L, chunk.precedingSilenceMs)
        assertEquals(9_600, chunk.pcm.size)
    }

    @Test
    fun leadingSilenceWithinPreRollIsIncludedInChunk() {
        val chunker = SpeechChunker()
        val chunks = chunker.feed(
            List(10) { silenceFrame() } + // 200 ms 前置静音
                List(20) { voiceFrame() } + // 400 ms 语音
                List(40) { silenceFrame() } // 800 ms 静音
        )
        assertEquals(1, chunks.size)
        val chunk = chunks.single()
        assertEquals(ChunkReason.SILENCE, chunk.reason)
        assertEquals(200L, chunk.precedingSilenceMs)
        assertEquals(0L, chunk.startMs) // 语音起点 200 ms - pre-roll 200 ms
        assertEquals(800L, chunk.endMs) // 200 + 400 + 200
        assertEquals(12_800, chunk.pcm.size)
    }

    @Test
    fun leadingSilenceLongerThanPreRollKeepsOnlyLast200Ms() {
        val chunker = SpeechChunker()
        val chunks = chunker.feed(
            List(100) { silenceFrame() } + // 2000 ms 前置静音
                List(20) { voiceFrame() } + // 400 ms 语音（≥ minSpeechMs 300ms，不会被当噪声丢弃）
                List(40) { silenceFrame() }
        )
        assertEquals(1, chunks.size)
        val chunk = chunks.single()
        assertEquals(2_000L, chunk.precedingSilenceMs)
        assertEquals(1_800L, chunk.startMs) // 2000 - 200（预卷只保留最后 200ms）
        assertEquals(2_600L, chunk.endMs) // 语音结束 2400 + 块尾保留 200
        assertEquals(12_800, chunk.pcm.size) // (2600 - 1800)ms × 16 samples/ms
        assertTrue(chunk.pcm.take(3_200).all { it == 0.toShort() }, "前 200 ms 应为静音预卷")
        assertTrue(chunk.pcm.drop(3_200).any { it != 0.toShort() }, "预卷之后应包含语音采样")
    }

    // ---------------------------------------------------------------------
    // overlap
    // ---------------------------------------------------------------------

    @Test
    fun overlapTailIsPrependedToNextChunkAndStartMsIsEarlier() {
        val chunker = SpeechChunker(VadConfig(overlapMs = 250))
        val overlapSamples = 250 * sampleRate / 1000 // 4000

        val first = chunker.feed(List(20) { voiceFrame() } + List(50) { silenceFrame() })
        assertEquals(1, first.size)
        val c1 = first.single()
        assertEquals(0L, c1.startMs, "首块不附加 overlap")
        assertEquals(600L, c1.endMs)
        assertEquals(9_600, c1.pcm.size)

        // 第二段语音起点 = 1400 ms；无 overlap 时 start 应为 1200 ms，有 overlap 提前 250 ms → 950 ms
        val second = chunker.feed(List(20) { voiceFrame() } + List(40) { silenceFrame() })
        assertEquals(1, second.size)
        val c2 = second.single()
        assertEquals(ChunkReason.SILENCE, c2.reason)
        assertEquals(950L, c2.startMs)
        assertEquals(2_000L, c2.endMs)
        assertEquals(1_000L, c2.precedingSilenceMs)
        assertEquals(16_800, c2.pcm.size)
        assertTrue(
            c2.pcm.copyOfRange(0, overlapSamples)
                .contentEquals(c1.pcm.copyOfRange(c1.pcm.size - overlapSamples, c1.pcm.size)),
            "下一块开头应为上一块末尾 overlapMs 的 PCM",
        )
    }

    @Test
    fun flushedChunkAlsoCarriesOverlapToNextChunk() {
        val chunker = SpeechChunker(VadConfig(overlapMs = 250))
        val overlapSamples = 250 * sampleRate / 1000

        chunker.feed(List(20) { voiceFrame() }) // 400 ms
        val c1 = chunker.flush(ChunkReason.MANUAL)
        assertNotNull(c1)
        assertEquals(ChunkReason.MANUAL, c1.reason)
        assertEquals(0L, c1.startMs)
        assertEquals(400L, c1.endMs)
        assertEquals(6_400, c1.pcm.size)

        // flush 之后继续说话：新块应携带上一块的 overlap 尾巴
        val emitted = mutableListOf<AudioChunk>()
        repeat(20) { emitted += chunker.accept(voiceFrame()) } // 400..800 ms
        assertTrue(emitted.isEmpty())
        val c2 = chunker.flush(ChunkReason.SESSION_END)
        assertNotNull(c2)
        assertEquals(ChunkReason.SESSION_END, c2.reason)
        assertEquals(150L, c2.startMs) // 400 - 250
        assertEquals(800L, c2.endMs)
        assertEquals(10_400, c2.pcm.size)
        assertTrue(
            c2.pcm.copyOfRange(0, overlapSamples)
                .contentEquals(c1.pcm.copyOfRange(c1.pcm.size - overlapSamples, c1.pcm.size)),
        )
    }

    // ---------------------------------------------------------------------
    // maxChunkMs
    // ---------------------------------------------------------------------

    @Test
    fun continuousSpeechIsForceSplitAtMaxChunkMs() {
        val chunker = SpeechChunker(VadConfig(maxChunkMs = 1_000, overlapMs = 0))
        val chunks = mutableListOf<AudioChunk>()
        repeat(125) { chunks += chunker.accept(voiceFrame()) } // 2500 ms 连续语音

        assertEquals(2, chunks.size)
        chunks.forEach { chunk ->
            assertEquals(ChunkReason.MAX_LENGTH, chunk.reason)
            assertEquals(16_000, chunk.pcm.size)
        }
        assertEquals(0L, chunks[0].startMs)
        assertEquals(1_000L, chunks[0].endMs)
        assertEquals(1_000L, chunks[1].startMs)
        assertEquals(2_000L, chunks[1].endMs)

        val tail = chunker.flush(ChunkReason.SESSION_END)
        assertNotNull(tail)
        assertEquals(ChunkReason.SESSION_END, tail.reason)
        assertEquals(2_000L, tail.startMs)
        assertEquals(2_500L, tail.endMs)
        assertEquals(8_000, tail.pcm.size)
    }

    // ---------------------------------------------------------------------
    // 最短时长 / 噪声丢弃
    // ---------------------------------------------------------------------

    @Test
    fun noiseShorterThanMinSpeechMsIsDropped() {
        // 200 ms 语音 + 800 ms 静音 → 不足 300 ms 丢弃
        val chunker = SpeechChunker()
        val emitted = chunker.feed(List(10) { voiceFrame() } + List(40) { silenceFrame() })
        assertTrue(emitted.isEmpty())
        assertNull(chunker.flush(ChunkReason.SESSION_END))

        // 恰好 300 ms 保留
        val chunker2 = SpeechChunker()
        val kept = chunker2.feed(List(15) { voiceFrame() } + List(40) { silenceFrame() })
        assertEquals(1, kept.size)
        assertEquals(ChunkReason.SILENCE, kept.single().reason)
    }

    @Test
    fun sessionEndFlushKeepsShortSpeechButManualFlushDoesNot() {
        val chunker = SpeechChunker()
        chunker.feed(List(10) { voiceFrame() }) // 200 ms
        val flushed = chunker.flush(ChunkReason.SESSION_END)
        assertNotNull(flushed)
        assertEquals(ChunkReason.SESSION_END, flushed.reason)
        assertEquals(0L, flushed.startMs)
        assertEquals(200L, flushed.endMs)
        assertEquals(3_200, flushed.pcm.size)
        assertNull(chunker.flush(ChunkReason.SESSION_END))

        val manual = SpeechChunker()
        manual.feed(List(10) { voiceFrame() })
        assertNull(manual.flush(ChunkReason.MANUAL), "MANUAL 仍遵守 minSpeechMs")
    }

    // ---------------------------------------------------------------------
    // flush / reset / 任意帧长
    // ---------------------------------------------------------------------

    @Test
    fun flushWithoutSpeechReturnsNull() {
        val chunker = SpeechChunker()
        assertNull(chunker.flush(ChunkReason.SESSION_END))
        chunker.feed(List(40) { silenceFrame() })
        assertNull(chunker.flush(ChunkReason.MANUAL))
        assertNull(chunker.flush(ChunkReason.SESSION_END))
    }

    @Test
    fun flushTruncatesTrailingSilenceTo200Ms() {
        val chunker = SpeechChunker()
        chunker.feed(List(20) { voiceFrame() }) // 400 ms
        chunker.feed(List(20) { silenceFrame() }) // 400 ms < 700 ms 未切分
        val chunk = chunker.flush(ChunkReason.SESSION_END)
        assertNotNull(chunk)
        assertEquals(0L, chunk.startMs)
        assertEquals(600L, chunk.endMs) // 语音 400 + 末尾静音最多 200
        assertEquals(9_600, chunk.pcm.size)
    }

    @Test
    fun resetClearsAllStateAndRestartsTimeline() {
        val chunker = SpeechChunker()
        chunker.feed(List(40) { silenceFrame() })
        chunker.feed(List(20) { voiceFrame() })
        chunker.reset()
        assertNull(chunker.flush(ChunkReason.SESSION_END))

        val chunks = chunker.feed(List(20) { voiceFrame() } + List(35) { silenceFrame() })
        assertEquals(1, chunks.size)
        val chunk = chunks.single()
        assertEquals(0L, chunk.startMs)
        assertEquals(600L, chunk.endMs)
        assertEquals(0L, chunk.precedingSilenceMs)
        assertEquals(9_600, chunk.pcm.size)
    }

    @Test
    fun acceptToleratesFramesOfArbitraryLength() {
        // 超长帧（400 ms 语音 / 400 ms 静音各自作为一帧送入）
        val chunker = SpeechChunker()
        val longVoice = ShortArray(6_400) { i ->
            (8000.0 * sin(2.0 * PI * 440.0 * i / sampleRate)).toInt().toShort()
        }
        val longSilence = ShortArray(6_400)
        assertTrue(chunker.accept(longVoice).isEmpty())
        assertTrue(chunker.accept(longSilence).isEmpty()) // 400 ms 静音，未达 700 ms
        val cut = chunker.accept(longSilence) // 再 400 ms → 第 5 个 20 ms 子帧处达到 700 ms
        assertEquals(1, cut.size)
        val chunk = cut.single()
        assertEquals(ChunkReason.SILENCE, chunk.reason)
        assertEquals(0L, chunk.startMs)
        assertEquals(600L, chunk.endMs)
        assertEquals(9_600, chunk.pcm.size)

        // 非整倍数短帧（160 samples = 10 ms）
        val chunker2 = SpeechChunker()
        repeat(40) { assertEquals(0, chunker2.accept(voiceFrame(samples = 160)).size) }
        val collected = mutableListOf<AudioChunk>()
        repeat(70) { collected += chunker2.accept(silenceFrame(samples = 160)) }
        assertEquals(1, collected.size)
        assertEquals(0L, collected.single().startMs)
        assertEquals(600L, collected.single().endMs)
        assertEquals(9_600, collected.single().pcm.size)
    }
}
