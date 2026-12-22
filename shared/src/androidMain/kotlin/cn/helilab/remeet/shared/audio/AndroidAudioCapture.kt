package cn.helilab.remeet.shared.audio

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import cn.helilab.remeet.shared.domain.AudioInputPreference

/**
 * Android 音频采集实现：AudioRecord，16 kHz / 单声道 / PCM 16-bit，固定 20 ms（320 samples）帧。
 *
 * - MIC / VOICE_RECOGNITION：直接使用 AudioRecord 的对应音源；
 * - SYSTEM_PLAYBACK：需要 MediaProjection（投屏授权）才能构造 AudioPlaybackCaptureConfiguration。
 *   应用自身不申请投屏授权，因此默认不可用（安全降级，返回 false）；如未来接入授权流程，
 *   可通过 [setMediaProjection] 注入后使用。
 *
 * 采集在独立线程 "ReMeet-AudioCapture" 上阻塞读取，回调中抛出的异常不会终止采集线程。
 */
class AndroidAudioCapture(private val context: Context) : AudioCapture {

    @Volatile
    override var isCapturing: Boolean = false
        private set

    /** 串行化 start / stop；采集线程本身不持有该锁。 */
    private val lock = Any()

    @Volatile
    private var record: AudioRecord? = null

    @Volatile
    private var worker: Thread? = null

    /**
     * 每次 start / stop 都会自增；采集线程启动时记录自己的代号，
     * 一旦代号不匹配立即退出，避免快速 stop→start 时旧线程继续向新回调送帧。
     */
    @Volatile
    private var generation: Int = 0

    @Volatile
    private var mediaProjection: MediaProjection? = null

    /** 可选：注入已授权的 MediaProjection 后，SYSTEM_PLAYBACK 才可用。 */
    fun setMediaProjection(projection: MediaProjection?) {
        mediaProjection = projection
    }

    override fun start(input: AudioInputPreference, onPcmFrame: (ShortArray) -> Unit): Boolean {
        synchronized(lock) {
            if (!hasRecordPermission()) {
                Log.w(TAG, "start($input) 失败：未授予 RECORD_AUDIO 权限")
                return false
            }
            // 已在采集（或残留线程/句柄）时先彻底停止旧会话
            if (isCapturing || worker != null || record != null) {
                stopLocked()
            }

            val minBuffer = try {
                AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            } catch (t: Throwable) {
                Log.e(TAG, "getMinBufferSize 异常", t)
                AudioRecord.ERROR
            }
            if (minBuffer <= 0) {
                Log.e(TAG, "start($input) 失败：设备不支持 16 kHz 单声道 PCM16 采集（minBuffer=$minBuffer）")
                return false
            }
            val bufferSize = maxOf(minBuffer, FRAME_SAMPLES * 2 * 8)

            val rec: AudioRecord = try {
                when (input) {
                    AudioInputPreference.MIC ->
                        createRecord(MediaRecorder.AudioSource.MIC, bufferSize)

                    AudioInputPreference.VOICE_RECOGNITION ->
                        createRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)

                    AudioInputPreference.SYSTEM_PLAYBACK -> {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                            Log.w(TAG, "系统内录不可用：需要 Android 10（API 29）及以上，当前 API ${Build.VERSION.SDK_INT}")
                            return false
                        }
                        val projection = mediaProjection
                        if (projection == null) {
                            Log.w(TAG, "系统内录需要投屏授权，当前不可用（未提供 MediaProjection）")
                            return false
                        }
                        createPlaybackRecord(projection, bufferSize)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "创建 AudioRecord 失败（input=$input）", t)
                return false
            }

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord 未初始化（input=$input, state=${rec.state}）")
                runCatching { rec.release() }
                return false
            }

            val started = try {
                rec.startRecording()
                rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
            } catch (t: Throwable) {
                Log.e(TAG, "startRecording 失败（input=$input）", t)
                false
            }
            if (!started) {
                Log.e(TAG, "startRecording 未进入录制状态（input=$input）")
                runCatching { rec.release() }
                return false
            }

            val gen = generation + 1
            generation = gen
            record = rec
            isCapturing = true
            val thread = Thread({ captureLoop(rec, gen, onPcmFrame) }, THREAD_NAME)
            worker = thread
            thread.start()
            Log.i(
                TAG,
                "开始采集：input=$input, sampleRate=$SAMPLE_RATE, frameSamples=$FRAME_SAMPLES, bufferSize=$bufferSize, gen=$gen",
            )
            return true
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (!isCapturing && worker == null && record == null) {
                generation += 1
                return
            }
            stopLocked()
            Log.i(TAG, "已停止采集")
        }
    }

    /** 调用方必须持有 [lock]。 */
    private fun stopLocked() {
        isCapturing = false
        generation += 1
        val rec = record
        record = null
        val thread = worker
        worker = null

        // 先 stop，让阻塞中的 AudioRecord.read 尽快返回，再 join 采集线程
        if (rec != null) {
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
            }.onFailure { Log.w(TAG, "AudioRecord.stop 异常", it) }
        }
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
            if (thread.isAlive) {
                thread.interrupt()
            }
        }
        if (rec != null) {
            runCatching { rec.release() }.onFailure { Log.w(TAG, "AudioRecord.release 异常", it) }
        }
    }

    private fun captureLoop(rec: AudioRecord, myGeneration: Int, onPcmFrame: (ShortArray) -> Unit) {
        val frame = ShortArray(FRAME_SAMPLES)
        try {
            while (isCapturing && generation == myGeneration && !Thread.currentThread().isInterrupted) {
                val read = rec.read(frame, 0, frame.size)
                if (read > 0) {
                    if (!isCapturing || generation != myGeneration) break
                    // 回调方拿到独立数组（内部 frame 会被下一帧复用）
                    val out = if (read == frame.size) frame.copyOf() else frame.copyOf(read)
                    try {
                        onPcmFrame(out)
                    } catch (t: Throwable) {
                        Log.w(TAG, "onPcmFrame 回调异常（已忽略，继续采集）", t)
                    }
                } else if (read < 0) {
                    Log.w(TAG, "AudioRecord.read 返回错误码 $read，采集线程退出")
                    break
                }
                // read == 0：空读，继续循环
            }
        } catch (t: Throwable) {
            if (isCapturing) {
                Log.e(TAG, "采集线程异常退出", t)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createRecord(source: Int, bufferSize: Int): AudioRecord =
        AudioRecord(
            source,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )

    @TargetApi(Build.VERSION_CODES.Q)
    private fun createPlaybackRecord(projection: MediaProjection, bufferSize: Int): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(config)
            .build()
    }

    private fun hasRecordPermission(): Boolean = try {
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        Log.w(TAG, "检查 RECORD_AUDIO 权限异常", t)
        false
    }

    companion object {
        private const val TAG = "ReMeetAudio"
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 320
        private const val THREAD_NAME = "ReMeet-AudioCapture"
        private const val STOP_JOIN_TIMEOUT_MS = 1500L
    }
}
