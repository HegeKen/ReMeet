package cn.helilab.remeet.shared.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import cn.helilab.remeet.shared.platform.AudioPlaybackService
import cn.helilab.remeet.shared.platform.AudioPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 历史会议录音的应用内回放（Android MediaPlayer）。
 *
 * 录音是应用私有目录下的 16 kHz / mono / PCM16 WAV；MediaPlayer 直接按文件路径播放。
 * 状态通过 [state] 暴露给 UI：会话 id、是否播放中、当前位置、总时长、错误信息。
 *
 * 播放位置由 150ms 轮询协程刷新；暂停 / 继续 / 拖动进度 / 停止都由状态机安全封装。
 */
class AndroidAudioPlaybackService(
    context: Context,
    private val scope: CoroutineScope,
) : AudioPlaybackService {

    @Suppress("unused")
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(AudioPlaybackState())
    override val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    private val lock = Any()
    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private var generation = 0

    override fun play(sessionId: String, path: String, durationHintMs: Long) {
        val file = File(path)
        if (!file.isFile) {
            Log.w(TAG, "录音不存在：$path")
            _state.value = AudioPlaybackState(sessionId = sessionId, error = "录音文件不存在")
            return
        }
        val mp = MediaPlayer()
        val myGeneration: Int = synchronized(lock) {
            releaseLocked()
            player = mp
            generation
        }
        _state.value = AudioPlaybackState(
            sessionId = sessionId,
            isPlaying = false,
            positionMs = 0L,
            durationMs = durationHintMs.coerceAtLeast(0L),
        )
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            mp.setDataSource(path)
            mp.setOnPreparedListener { prepared ->
                val current = synchronized(lock) { player === prepared && generation == myGeneration }
                if (!current) return@setOnPreparedListener
                runCatching { prepared.start() }.onSuccess {
                    val realDuration = runCatching { prepared.duration.toLong() }.getOrDefault(durationHintMs)
                    _state.update {
                        it.copy(
                            isPlaying = true,
                            durationMs = if (realDuration > 0L) realDuration else it.durationMs,
                        )
                    }
                    startTicker(myGeneration, sessionId)
                }.onFailure { t ->
                    _state.update { it.copy(error = "无法播放录音：${t.message ?: "未知错误"}") }
                }
            }
            mp.setOnCompletionListener { completed ->
                val current = synchronized(lock) { player === completed }
                if (current) {
                    _state.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                val current = synchronized(lock) { player === mp }
                if (current) {
                    synchronized(lock) {
                        player = null
                        runCatching { mp.release() }
                    }
                    _state.update { it.copy(isPlaying = false, error = "播放失败（$what/$extra）") }
                }
                true
            }
            mp.prepareAsync()
        } catch (t: Throwable) {
            Log.w(TAG, "开始播放失败", t)
            synchronized(lock) {
                if (player === mp) {
                    player = null
                    runCatching { mp.release() }
                }
            }
            _state.update { it.copy(isPlaying = false, error = "无法播放录音：${t.message ?: "未知错误"}") }
        }
    }

    override fun pause() {
        val p = synchronized(lock) { player } ?: return
        if (!_state.value.isPlaying) return
        runCatching { p.pause() }
        val position = runCatching { p.currentPosition.toLong() }.getOrDefault(_state.value.positionMs)
        _state.update { it.copy(isPlaying = false, positionMs = position) }
    }

    override fun resume() {
        val p = synchronized(lock) { player } ?: return
        if (_state.value.isPlaying) return
        val atEnd = _state.value.durationMs > 0L && _state.value.positionMs >= _state.value.durationMs - 150L
        if (atEnd) runCatching { p.seekTo(0) }
        runCatching { p.start() }.onSuccess {
            _state.update { it.copy(isPlaying = true, positionMs = if (atEnd) 0L else it.positionMs) }
        }.onFailure { t ->
            _state.update { it.copy(error = "无法继续播放：${t.message ?: "未知错误"}") }
        }
    }

    override fun seekTo(positionMs: Long) {
        val p = synchronized(lock) { player } ?: return
        val target = positionMs.coerceAtLeast(0L).toInt()
        runCatching { p.seekTo(target) }
        _state.update { it.copy(positionMs = target.toLong()) }
    }

    override fun stop() {
        synchronized(lock) { releaseLocked() }
        _state.value = AudioPlaybackState()
    }

    override fun release() = stop()

    /** 调用方必须持有 [lock]。 */
    private fun releaseLocked() {
        ticker?.cancel()
        ticker = null
        val p = player
        player = null
        if (p != null) {
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        generation += 1
    }

    private fun startTicker(gen: Int, sessionId: String) {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val p = synchronized(lock) { if (generation == gen) player else null } ?: break
                val position = runCatching { p.currentPosition.toLong() }.getOrNull() ?: break
                _state.update { s ->
                    if (s.sessionId == sessionId) s.copy(positionMs = position) else s
                }
                delay(150L)
            }
        }
    }

    private companion object {
        const val TAG = "ReMeetPlayback"
    }
}
