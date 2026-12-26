package cn.helilab.remeet.shared.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import cn.helilab.remeet.shared.platform.AudioImportService
import cn.helilab.remeet.shared.platform.PickedAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android 会议录音导入（Storage Access Framework）：
 *
 *  - `ACTION_OPEN_DOCUMENT` 打开系统文档选择器，用户可挑选音频（WAV / MP3 / M4A / OGG / FLAC …）
 *    或视频（MP4 / MOV / MKV / 3GP …）；视频文件只取其音轨，视频画面被忽略；
 *  - `MediaExtractor` 选第一条音轨，`MediaCodec` 解码为 PCM；
 *  - 多声道下混为单声道，并线性重采样为 16 kHz（SpeechChunker / ASR 需要）；
 *  - 结果交给 `AppController` 走与实时会议相同的 VAD → ASR → 翻译 → 历史落盘链路。
 *
 * 解码在 IO 线程执行；同一时刻只允许一个待处理请求。
 */
class AndroidAudioImportService(
    context: Context,
    private val scope: CoroutineScope,
) : AudioImportService {

    private val appContext = context.applicationContext

    private var pendingCallback: ((PickedAudio?) -> Unit)? = null

    @Volatile
    private var launcher: ((Intent) -> Unit)? = null

    fun attachLauncher(launch: (Intent) -> Unit) {
        launcher = launch
    }

    fun detachLauncher() {
        launcher = null
    }

    override fun pickAudio(onPicked: (PickedAudio?) -> Unit): Boolean {
        val launchActivity = launcher
        if (launchActivity == null) {
            Log.w(TAG, "录音导入不可用：launcher 尚未注入")
            onPicked(null)
            return false
        }
        if (pendingCallback != null) {
            Log.w(TAG, "已有导入请求进行中")
            onPicked(null)
            return false
        }
        pendingCallback = onPicked
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // 同时放行音频与视频：视频文件只取音轨（decode 内 MediaExtractor 选 audio/* 轨）。
            // 用 `*/*` + EXTRA_MIME_TYPES 才能让系统选择器同时列出音视频文件。
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            launchActivity(intent)
            true
        } catch (t: Throwable) {
            pendingCallback = null
            Log.w(TAG, "无法打开系统音频选择器", t)
            onPicked(null)
            false
        }
    }

    /** 由 MainActivity 的 ActivityResult 回调调用；uri 为 null 表示用户取消。 */
    fun onActivityResult(uri: Uri?) {
        val callback = pendingCallback ?: return
        pendingCallback = null
        if (uri == null) {
            callback(null)
            return
        }
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching { decode(appContext, uri) }
                    .onFailure { Log.w(TAG, "录音解码失败", it) }
                    .getOrNull()
            }
            callback(decoded)
        }
    }

    private fun decode(context: Context, uri: Uri): PickedAudio? {
        val displayName = queryDisplayName(context, uri) ?: "导入的会议"
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    inputFormat = format
                    break
                }
            }
            if (trackIndex < 0 || inputFormat == null) {
                Log.w(TAG, "文件中没有音频轨：$displayName")
                return null
            }
            extractor.selectTrack(trackIndex)

            // 视频文件可能很长：解码后 PCM 全量驻留内存（16 kHz mono PCM16 ≈ 1.9 MB/分钟，
            // 3 小时 ≈ 345 MB），中端手机有 OOM 风险。以音轨时长为门槛提前拒绝，
            // 避免解码到一半才崩溃丢失全部进度。
            val durationUs = runCatching { inputFormat.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            val trackDurationMs = durationUs / 1000L
            if (trackDurationMs > MAX_IMPORT_DURATION_MS) {
                val minutes = trackDurationMs / 60_000L
                val limitMin = MAX_IMPORT_DURATION_MS / 60_000L
                Log.w(TAG, "音轨过长（${minutes} 分钟 > 上限 ${limitMin} 分钟），拒绝导入：$displayName")
                return null
            }

            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var sampleRate = runCatching { inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(16_000)
            var channels = runCatching { inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(1)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var resampleCarry = 0.0
            val builder = ShortArrayBuilder()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer == null) {
                            inputDone = true
                        } else {
                            inBuffer.clear()
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = codec.outputFormat
                        sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                            .getOrDefault(sampleRate)
                        channels = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                            .getOrDefault(channels)
                        pcmEncoding = runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                            .getOrDefault(pcmEncoding)
                    }

                    outIndex >= 0 -> {
                        val outBuffer = codec.getOutputBuffer(outIndex)
                        if (outBuffer != null && bufferInfo.size > 0) {
                            outBuffer.position(bufferInfo.offset)
                            outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val mono = decodeBufferToMono(outBuffer, channels, pcmEncoding)
                            if (mono.isNotEmpty() && channels > 0) {
                                resampleCarry = appendResampled(
                                    builder = builder,
                                    mono = mono,
                                    ratio = sampleRate.toDouble() / TARGET_SAMPLE_RATE,
                                    carry = resampleCarry,
                                )
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }

                    else -> {
                        // INFO_TRY_AGAIN_LATER：继续轮询
                    }
                }
            }

            val pcm = builder.toArray()
            if (pcm.isEmpty()) {
                Log.w(TAG, "解码结果为空：$displayName")
                return null
            }
            val durationMs = pcm.size * 1000L / TARGET_SAMPLE_RATE
            Log.i(TAG, "录音解码完成：$displayName，$sampleRate Hz / $channels ch → 16 kHz mono，${pcm.size} samples（${durationMs}ms）")
            return PickedAudio(displayName = displayName, pcm = pcm, durationMs = durationMs)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * 把 MediaCodec 的一块输出 Buffer 转成 PCM16 单声道（下混）。
     * 支持 16-bit、float 与 8-bit 输出。
     */
    private fun decodeBufferToMono(buffer: ByteBuffer, channels: Int, encoding: Int): ShortArray {
        if (channels <= 0) return ShortArray(0)
        val out: ShortArray
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val fb = buffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val frames = fb.remaining() / channels
                out = ShortArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += fb.get(f * channels + c)
                    val v = (sum / channels).coerceIn(-1f, 1f)
                    out[f] = (v * 32767f).roundToInt().toShort()
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val frames = bytes.size / channels
                out = ShortArray(frames)
                for (f in 0 until frames) {
                    var sum = 0
                    for (c in 0 until channels) sum += (bytes[f * channels + c].toInt() and 0xFF) - 128
                    out[f] = ((sum / channels) shl 8).toShort()
                }
            }

            else -> {
                val sb = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val frames = sb.remaining() / channels
                out = ShortArray(frames)
                for (f in 0 until frames) {
                    var sum = 0
                    for (c in 0 until channels) sum += sb.get(f * channels + c).toInt()
                    out[f] = (sum / channels).toShort()
                }
            }
        }
        return out
    }

    /**
     * 线性重采样到 16 kHz，并在块之间保留分数相位 [carry]（避免按块重置相位）。
     * 返回下一块要用的 carry。
     */
    private fun appendResampled(
        builder: ShortArrayBuilder,
        mono: ShortArray,
        ratio: Double,
        carry: Double,
    ): Double {
        val frames = mono.size
        if (frames == 0) return carry
        if (ratio == 1.0) {
            builder.add(mono, frames)
            return 0.0
        }
        var pos = carry
        while (pos < frames) {
            val clamped = if (pos < 0.0) 0.0 else if (pos > frames - 1) (frames - 1).toDouble() else pos
            val i0 = clamped.toInt()
            val i1 = min(i0 + 1, frames - 1)
            val frac = (clamped - i0).toFloat()
            val value = mono[i0] * (1f - frac) + mono[i1] * frac
            builder.add(value.roundToInt().toShort())
            pos += ratio
        }
        return pos - frames
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        var name: String? = null
        runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) name = cursor.getString(index)
                    }
                }
        }
        return name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    /** 可增长的 ShortArray 容器（避免装箱）。 */
    private class ShortArrayBuilder(initialCapacity: Int = 16_000 * 30) {
        private var data = ShortArray(initialCapacity)
        private var size = 0

        fun add(value: Short) {
            ensure(size + 1)
            data[size++] = value
        }

        fun add(values: ShortArray, count: Int) {
            ensure(size + count)
            System.arraycopy(values, 0, data, size, count)
            size += count
        }

        private fun ensure(need: Int) {
            if (need <= data.size) return
            var newSize = data.size
            while (newSize < need) newSize = newSize shl 1
            data = data.copyOf(newSize)
        }

        fun toArray(): ShortArray = data.copyOf(size)
    }

    private companion object {
        const val TAG = "ReMeetImport"
        const val TARGET_SAMPLE_RATE = 16_000
        const val TIMEOUT_US = 10_000L
        /** 导入音轨时长上限：超过则拒绝解码，避免全量 PCM 驻留内存导致 OOM。3 小时。 */
        const val MAX_IMPORT_DURATION_MS = 3L * 60 * 60 * 1000
    }
}
