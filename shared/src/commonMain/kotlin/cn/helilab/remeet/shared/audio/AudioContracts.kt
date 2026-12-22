package cn.helilab.remeet.shared.audio

import cn.helilab.remeet.shared.domain.AudioInputPreference

/**
 * 音频采集抽象：16 kHz 单声道 PCM 16-bit，回调在独立采集线程执行。
 */
interface AudioCapture {
    val isCapturing: Boolean

    /**
     * 开始采集。每一帧（约 20 ms = 320 samples）通过 [onPcmFrame] 回调。
     * @return true 表示成功启动；权限不足或源不可用返回 false。
     */
    fun start(input: AudioInputPreference, onPcmFrame: (ShortArray) -> Unit): Boolean

    fun stop()
}

/** VAD 与分块参数（文档 §5.2）。 */
data class VadConfig(
    val sampleRate: Int = 16_000,
    /** 能量 VAD 帧长（ms），每帧 320 samples。 */
    val frameMs: Int = 20,
    /** 判定为语音的 RMS 能量阈值（dBFS，例如 -40f）。 */
    val energyThresholdDb: Float = -42f,
    /** 连续静音达到该时长即在自然停顿处切分。 */
    val silenceCutMs: Long = 700,
    /** 语音块最短时长，低于该值视为噪声丢弃。 */
    val minSpeechMs: Long = 300,
    /** 连续语音超过该时长仍未静音则强制切分。 */
    val maxChunkMs: Long = 25_000,
    /** 块边界重叠（减少截断丢词）。 */
    val overlapMs: Long = 250,
    /** 长静音阈值：达到后进入翻译窗口（手机端切换策略）。 */
    val longSilenceMs: Long = 3_000,
)

enum class ChunkReason { SILENCE, MAX_LENGTH, MANUAL, SESSION_END }

/** 一块待转写音频。 */
data class AudioChunk(
    val pcm: ShortArray,
    val startMs: Long,
    val endMs: Long,
    val reason: ChunkReason,
    /** 该块之前连续静音的时长（用于判断是否进入翻译窗口）。 */
    val precedingSilenceMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioChunk) return false
        return startMs == other.startMs && endMs == other.endMs && reason == other.reason &&
            precedingSilenceMs == other.precedingSilenceMs && pcm.contentEquals(other.pcm)
    }

    override fun hashCode(): Int {
        var r = pcm.contentHashCode()
        r = 31 * r + startMs.hashCode()
        r = 31 * r + endMs.hashCode()
        r = 31 * r + reason.hashCode()
        r = 31 * r + precedingSilenceMs.hashCode()
        return r
    }
}
