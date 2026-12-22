package cn.helilab.remeet.shared.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 音频能量 / 电平计算工具（纯 Kotlin，无平台依赖）。
 *
 * 约定：16-bit 单声道 PCM，满量程 32768。
 */
object AudioMath {
    /** 数字静音 / 空帧的 dBFS 下限。 */
    const val SILENCE_FLOOR_DB: Float = -120f

    /** 电平展示范围下限（对应 0f）。 */
    const val LEVEL_FLOOR_DB: Float = -60f

    /** 电平展示范围上限（对应 1f）。 */
    const val LEVEL_CEIL_DB: Float = 0f

    /**
     * 计算一帧 16-bit PCM 的 RMS 能量，返回 dBFS：
     * `20 * log10(rms / 32768)`；全零帧或空帧返回 [SILENCE_FLOOR_DB]。
     */
    fun rmsDb(frame: ShortArray): Float {
        if (frame.isEmpty()) return SILENCE_FLOOR_DB
        var sum = 0.0
        for (sample in frame) {
            val v = sample.toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / frame.size)
        if (rms <= 0.0) return SILENCE_FLOOR_DB
        val db = 20.0 * log10(rms / 32768.0)
        if (db.isNaN() || db < SILENCE_FLOOR_DB.toDouble()) return SILENCE_FLOOR_DB
        return db.toFloat()
    }

    /**
     * 把 dBFS 线性映射到 0f..1f：-60 dB → 0f，0 dB → 1f，越界裁剪。
     */
    fun levelFromDb(db: Float): Float {
        if (db.isNaN()) return 0f
        val normalized = (db - LEVEL_FLOOR_DB) / (LEVEL_CEIL_DB - LEVEL_FLOOR_DB)
        return normalized.coerceIn(0f, 1f)
    }
}

/**
 * 纯 Kotlin 能量 VAD + 分块器（文档 §5.2）。
 *
 * 线程模型：非线程安全，调用方需串行调用（编排器在单个消费协程中串行驱动）。
 *
 * 规则概述：
 *  - 每帧按 RMS 能量判定语音/静音（`db >= energyThresholdDb` 视为语音）；
 *  - 连续静音达到 `silenceCutMs` 在自然停顿处切分（[ChunkReason.SILENCE]）；
 *  - 连续语音达到 `maxChunkMs` 仍未静音强制切分（[ChunkReason.MAX_LENGTH]）；
 *  - 语音起点前保留最多 200 ms 预卷（pre-roll），块尾静音最多保留 200 ms；
 *  - 相邻块之间保留 `overlapMs` 重叠：上一块末尾的 PCM 附加到下一块开头，
 *    下一块 `startMs` 相应提前；
 *  - 语音时长不足 `minSpeechMs` 的块视为噪声丢弃（[ChunkReason.SESSION_END] 除外）。
 *
 * 时间推导：内部按样本计数推导 `startMs` / `endMs`，保证单调递增。
 */
class SpeechChunker(private val config: VadConfig = VadConfig()) {

    private val sampleRate: Int = if (config.sampleRate > 0) config.sampleRate else 16_000
    private val frameSamples: Int = ((config.frameMs.coerceAtLeast(1).toLong() * sampleRate) / 1000L)
        .toInt()
        .coerceAtLeast(1)
    private val preRollSamples: Int = ((PRE_ROLL_MS * sampleRate) / 1000L).toInt()
    private val trailingKeepSamples: Int = ((TRAILING_SILENCE_KEEP_MS * sampleRate) / 1000L).toInt()
    private val silenceCutSamples: Long = (config.silenceCutMs.coerceAtLeast(0L) * sampleRate) / 1000L
    private val maxChunkSamples: Long = (config.maxChunkMs.coerceAtLeast(1L) * sampleRate) / 1000L
    private val overlapSamples: Int = ((config.overlapMs.coerceAtLeast(0L) * sampleRate) / 1000L).toInt()

    /** 已处理的总样本数（时间轴）。 */
    private var totalSamples: Long = 0L

    /** 当前位置之前连续静音的样本数（跨块持续累计，用于 precedingSilenceMs）。 */
    private var silenceRunSamples: Long = 0L

    /** 是否处于一个尚未切出的语音段中。 */
    private var inSpeech: Boolean = false

    /** 当前语音段第一帧语音的起始样本。 */
    private var speechStartSample: Long = 0L

    /** 当前语音段最后一帧语音的结束样本。 */
    private var lastSpeechEndSample: Long = 0L

    /** 当前语音段末尾（最后一帧语音之后）连续静音的样本数。 */
    private var trailingSilenceSamples: Long = 0L

    /** 当前语音段 PCM 缓冲起始样本（含预卷与上一块重叠）。 */
    private var segmentStartSample: Long = 0L

    /** 当前语音段之前的连续静音时长（ms），作为块的 precedingSilenceMs。 */
    private var segmentPrecedingSilenceMs: Long = 0L

    private val segmentBuffer = ShortBuffer(16_000)
    private val preRollBuffer = ShortBuffer(1024)

    /** 上一块末尾 overlapMs 的 PCM（用于附加到下一块开头）。 */
    private var previousTail: ShortArray = ShortArray(0)

    /**
     * 送入一帧 16 kHz 单声道 PCM（通常 20 ms = 320 samples，容忍任意长度；
     * 超长帧会按 frameMs 切片逐段处理）。
     *
     * @return 本次调用期间完成（切出）的音频块，可能为空。
     */
    fun accept(frame: ShortArray): List<AudioChunk> {
        if (frame.isEmpty()) return emptyList()
        val out = ArrayList<AudioChunk>(1)
        if (frame.size <= frameSamples) {
            processPiece(frame, out)
            return out
        }
        var offset = 0
        while (offset < frame.size) {
            val len = minOf(frameSamples, frame.size - offset)
            val piece = if (offset == 0 && len == frame.size) frame else frame.copyOfRange(offset, offset + len)
            processPiece(piece, out)
            offset += len
        }
        return out
    }

    /**
     * 刷出当前未完成的语音段。
     *
     * @param reason 写入块的切分原因（如 [ChunkReason.SESSION_END] / [ChunkReason.MANUAL]）。
     * @return 块；当前没有活动语音段时返回 null。
     *         [ChunkReason.SESSION_END] 不做 `minSpeechMs` 最短时长丢弃，其余原因遵守。
     */
    fun flush(reason: ChunkReason): AudioChunk? {
        if (!inSpeech) return null
        val carry = capturePreRollCarry()
        val out = ArrayList<AudioChunk>(1)
        finalizeActiveSegment(reason, out)
        preRollBuffer.clear()
        preRollBuffer.append(carry)
        return out.firstOrNull()
    }

    /** 清空全部内部状态（新会话 / 测试用）。 */
    fun reset() {
        totalSamples = 0L
        silenceRunSamples = 0L
        inSpeech = false
        speechStartSample = 0L
        lastSpeechEndSample = 0L
        trailingSilenceSamples = 0L
        segmentStartSample = 0L
        segmentPrecedingSilenceMs = 0L
        segmentBuffer.clear()
        preRollBuffer.clear()
        previousTail = ShortArray(0)
    }

    // ---------------------------------------------------------------------
    // 内部实现
    // ---------------------------------------------------------------------

    private fun processPiece(piece: ShortArray, out: MutableList<AudioChunk>) {
        if (piece.isEmpty()) return
        val frameStart = totalSamples
        val frameEnd = frameStart + piece.size
        totalSamples = frameEnd
        val isSpeech = AudioMath.rmsDb(piece) >= config.energyThresholdDb

        if (!inSpeech) {
            if (!isSpeech) {
                silenceRunSamples += piece.size
                preRollBuffer.appendLast(piece, preRollSamples)
                return
            }
            startSegment(frameStart, piece)
            return
        }

        // 处于语音段内
        segmentBuffer.append(piece)
        if (isSpeech) {
            lastSpeechEndSample = frameEnd
            trailingSilenceSamples = 0L
            silenceRunSamples = 0L
        } else {
            trailingSilenceSamples += piece.size
            silenceRunSamples += piece.size
        }

        // 自然停顿切分
        if (!isSpeech && trailingSilenceSamples >= silenceCutSamples) {
            val carry = capturePreRollCarry()
            finalizeActiveSegment(ChunkReason.SILENCE, out)
            preRollBuffer.clear()
            preRollBuffer.append(carry)
            return
        }

        // 连续语音过长强制切分
        if (frameEnd - speechStartSample >= maxChunkSamples) {
            val carry = capturePreRollCarry()
            finalizeActiveSegment(ChunkReason.MAX_LENGTH, out)
            preRollBuffer.clear()
            preRollBuffer.append(carry)
        }
    }

    private fun startSegment(frameStart: Long, piece: ShortArray) {
        val preRollCount = minOf(
            preRollBuffer.size.toLong(),
            silenceRunSamples,
            preRollSamples.toLong(),
        ).toInt().coerceAtLeast(0)
        val preRoll = preRollBuffer.tail(preRollCount)
        val overlap = previousTail
        val leadSamples = preRoll.size + overlap.size
        segmentStartSample = (frameStart - leadSamples.toLong()).coerceAtLeast(0L)
        segmentPrecedingSilenceMs = (silenceRunSamples * 1000L) / sampleRate
        speechStartSample = frameStart
        lastSpeechEndSample = frameStart + piece.size
        trailingSilenceSamples = 0L
        silenceRunSamples = 0L
        segmentBuffer.clear()
        segmentBuffer.append(overlap)
        segmentBuffer.append(preRoll)
        segmentBuffer.append(piece)
        inSpeech = true
        preRollBuffer.clear()
    }

    /**
     * 切出当前语音段。块尾静音最多保留 200 ms；不足 minSpeechMs 的块丢弃
     * （SESSION_END 除外）。成功输出的块会保存末尾 overlapMs 作为下一块的开头重叠。
     */
    private fun finalizeActiveSegment(reason: ChunkReason, out: MutableList<AudioChunk>) {
        if (!inSpeech) return
        val keepTrailing = minOf(trailingSilenceSamples, trailingKeepSamples.toLong())
        val endSample = (lastSpeechEndSample + keepTrailing)
            .coerceAtMost(totalSamples)
            .coerceAtLeast(speechStartSample)
        val relativeEnd = (endSample - segmentStartSample).toInt().coerceIn(0, segmentBuffer.size)
        val speechMs = ((lastSpeechEndSample - speechStartSample).coerceAtLeast(0L) * 1000L) / sampleRate
        val startMs = (segmentStartSample * 1000L) / sampleRate
        val endMs = (endSample * 1000L) / sampleRate
        val keep = reason == ChunkReason.SESSION_END || speechMs >= config.minSpeechMs
        val pcm = segmentBuffer.toShortArray(0, relativeEnd)

        inSpeech = false
        segmentBuffer.clear()
        trailingSilenceSamples = 0L

        if (keep && pcm.isNotEmpty()) {
            out.add(
                AudioChunk(
                    pcm = pcm,
                    startMs = startMs,
                    endMs = endMs,
                    reason = reason,
                    precedingSilenceMs = segmentPrecedingSilenceMs,
                )
            )
            previousTail = when {
                overlapSamples <= 0 -> ShortArray(0)
                pcm.size > overlapSamples -> pcm.copyOfRange(pcm.size - overlapSamples, pcm.size)
                else -> pcm.copyOf()
            }
        } else {
            // 噪声块不输出，同时避免下一块携带过期的重叠音频
            previousTail = ShortArray(0)
        }
    }

    /**
     * 取当前段尾部最多 200 ms 的静音采样，作为下一段开始前的 pre-roll 缓存
     * （仅在当前段以静音收尾时有意义；必须在 finalize 清空缓冲前调用）。
     */
    private fun capturePreRollCarry(): ShortArray {
        if (trailingSilenceSamples <= 0L || preRollSamples <= 0) return ShortArray(0)
        val count = minOf(trailingSilenceSamples, preRollSamples.toLong()).toInt()
        return segmentBuffer.tail(count)
    }

    companion object {
        /** 语音起点之前保留的预卷时长（ms）。 */
        const val PRE_ROLL_MS: Long = 200L

        /** 块尾保留的静音上限（ms）。 */
        const val TRAILING_SILENCE_KEEP_MS: Long = 200L
    }
}

/** 轻量可增长 ShortArray 缓冲，避免装箱开销。 */
private class ShortBuffer(initialCapacity: Int = 1024) {
    private var data = ShortArray(initialCapacity.coerceAtLeast(16))
    var size: Int = 0
        private set

    private fun ensureCapacity(needed: Int) {
        if (needed <= data.size) return
        var newSize = data.size.coerceAtLeast(16)
        while (newSize < needed) newSize = newSize shl 1
        data = data.copyOf(newSize)
    }

    fun append(src: ShortArray) {
        if (src.isEmpty()) return
        ensureCapacity(size + src.size)
        src.copyInto(data, destinationOffset = size)
        size += src.size
    }

    fun append(src: ShortBuffer) {
        if (src.size == 0) return
        ensureCapacity(size + src.size)
        src.data.copyInto(data, destinationOffset = size, startIndex = 0, endIndex = src.size)
        size += src.size
    }

    fun clear() {
        size = 0
    }

    fun toShortArray(from: Int = 0, to: Int = size): ShortArray {
        val start = from.coerceIn(0, size)
        val end = to.coerceIn(start, size)
        return data.copyOfRange(start, end)
    }

    /** 仅保留末尾至多 [maxSamples] 个采样。 */
    fun keepLast(maxSamples: Int) {
        if (maxSamples <= 0) {
            size = 0
            return
        }
        if (size <= maxSamples) return
        val drop = size - maxSamples
        val tmp = data.copyOfRange(drop, size)
        tmp.copyInto(data, destinationOffset = 0)
        size = maxSamples
    }

    /** 追加一段音频，但整体窗口仅保留末尾至多 [maxSamples] 个采样。 */
    fun appendLast(src: ShortArray, maxSamples: Int) {
        if (src.isEmpty() || maxSamples <= 0) return
        if (src.size >= maxSamples) {
            val start = src.size - maxSamples
            clear()
            append(src.copyOfRange(start, src.size))
            return
        }
        append(src)
        keepLast(maxSamples)
    }

    /** 取末尾至多 [maxSamples] 个采样的拷贝。 */
    fun tail(maxSamples: Int): ShortArray {
        if (maxSamples <= 0 || size == 0) return ShortArray(0)
        val from = maxOf(0, size - maxSamples)
        return data.copyOfRange(from, size)
    }
}
