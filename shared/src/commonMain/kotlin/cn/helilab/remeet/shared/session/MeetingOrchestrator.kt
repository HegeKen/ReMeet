package cn.helilab.remeet.shared.session

import cn.helilab.remeet.shared.audio.AudioChunk
import cn.helilab.remeet.shared.audio.AudioMath
import cn.helilab.remeet.shared.audio.ChunkReason
import cn.helilab.remeet.shared.audio.SpeechChunker
import cn.helilab.remeet.shared.audio.VadConfig
import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.EngineMode
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.MeetingUiState
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import cn.helilab.remeet.shared.domain.SessionPhase
import cn.helilab.remeet.shared.domain.SessionStatus
import cn.helilab.remeet.shared.domain.SupportedLanguages
import cn.helilab.remeet.shared.domain.TranscriptSegment
import cn.helilab.remeet.shared.domain.TranslationState
import cn.helilab.remeet.shared.domain.TranslationTriggerPolicy
import cn.helilab.remeet.shared.inference.AsrEngine
import cn.helilab.remeet.shared.inference.AsrResult
import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.inference.TranslationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile

/**
 * 会议会话编排器（文档 §5 / §6）。
 *
 * 线程模型：
 *  - [onAudioFrame] 可能在采集线程调用，只做“拷贝 + 投递到无界 Channel”，不阻塞、不挂起；
 *  - 单个消费协程（`scope.launch`）串行处理队列：VAD 分块 → 逐块 ASR → 触发翻译 → 更新 [state]；
 *  - 切换模式下翻译窗口在消费协程内联执行：窗口期间新到的帧自然缓冲在 Channel 中，
 *    窗口结束（ASR 恢复）后继续喂入 chunker → 补转写，不丢句；
 *  - 双常驻模式下翻译由独立协程执行（内部 `translationMutex` 串行），不改变 LISTENING 主循环；
 *  - 所有状态更新走 [updateState]（Mutex + StateFlow.update），非挂起入口使用原子 [update]。
 */
class MeetingOrchestrator(
    private val asrEngine: AsrEngine,
    private val translationEngine: TranslationEngine,
    private val lifecycle: ModelLifecycleManager,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) : MeetingOrchestratorApi {

    private sealed interface Event {
        class Frame(val pcm: ShortArray, val db: Float) : Event
        data object Pause : Event
        data object Resume : Event
        data object TranslateNow : Event
        class Sync(val done: CompletableDeferred<Unit>) : Event
        class Stop(val done: CompletableDeferred<Unit>) : Event
    }

    private val _state = MutableStateFlow(MeetingUiState())
    override val state: StateFlow<MeetingUiState> = _state.asStateFlow()

    private val stateMutex = Mutex()
    private val stopMutex = Mutex()
    private val translationMutex = Mutex()

    @Volatile
    private var activeChannel: Channel<Event>? = null

    @Volatile
    private var consumerJob: Job? = null

    @Volatile
    private var dualJob: Job? = null

    @Volatile
    private var dualJobActive: Boolean = false

    @Volatile
    private var translationFollowUp: Boolean = false

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var acceptingFrames: Boolean = false

    @Volatile
    private var paused: Boolean = false

    @Volatile
    private var autoTranslateSuppressed: Boolean = false

    /** 仅录音模式：未安装语音模型时只录音保存，不加载 ASR、不做分块/转写。 */
    @Volatile
    private var recordingOnly: Boolean = false

    @Volatile
    private var pendingStop: CompletableDeferred<Unit>? = null

    @Volatile
    private var currentSession: MeetingSession? = null

    private val vadConfig = VadConfig()

    // ---------------------------------------------------------------------
    // 状态更新
    // ---------------------------------------------------------------------

    /** 统一的挂起状态更新入口：Mutex 保护 + 基于最新值 CAS 更新，避免并发改写丢失。 */
    private suspend fun updateState(transform: (MeetingUiState) -> MeetingUiState) {
        stateMutex.withLock { _state.update(transform) }
    }

    // ---------------------------------------------------------------------
    // MeetingOrchestratorApi
    // ---------------------------------------------------------------------

    override fun start(
        session: MeetingSession,
        asrSpec: ModelSpec?,
        mtSpec: ModelSpec?,
        settings: AppSettings,
    ) {
        // 清理可能残留的上一会话
        val oldChannel = activeChannel
        val oldJob = consumerJob
        acceptingFrames = false
        active = false
        if (oldChannel != null) {
            oldJob?.cancel()
            oldChannel.close()
        }
        dualJob?.cancel()
        dualJob = null
        dualJobActive = false
        translationFollowUp = false
        pendingStop = null
        recordingOnly = asrSpec == null

        currentSession = session

        val channel = Channel<Event>(Channel.UNLIMITED)
        activeChannel = channel
        active = true
        acceptingFrames = true
        paused = false
        autoTranslateSuppressed = false

        _state.update {
            it.copy(
                phase = if (recordingOnly) SessionPhase.LISTENING else SessionPhase.LOADING_ASR,
                statusMessage = if (recordingOnly) RECORDING_ONLY_STATUS else "正在加载语音模型…",
                sessionId = session.id,
                sessionTitle = session.title,
                startedAtMs = session.startedAtMs,
                elapsedMs = 0L,
                segments = session.segments,
                translationTarget = session.targetLanguage,
                // 仅录音模式不加载翻译模型，也不触发自动翻译。
                translationEnabled = if (recordingOnly) false else settings.translationEnabled,
                isRecording = true,
                audioLevel = 0f,
                partialText = null,
                errorMessage = null,
                memoryWarning = null,
                engineMode = when {
                    recordingOnly -> EngineMode.RECORDING_ONLY
                    lifecycle.coResident -> EngineMode.CO_RESIDENT
                    else -> EngineMode.SWITCHING
                },
            )
        }

        val job = scope.launch {
            try {
                consume(channel, session, asrSpec, mtSpec, settings)
            } finally {
                if (activeChannel === channel) {
                    activeChannel = null
                    active = false
                    acceptingFrames = false
                    pendingStop?.let { if (!it.isCompleted) it.complete(Unit) }
                }
                channel.close()
            }
        }
        consumerJob = job
    }

    override fun onAudioFrame(frame: ShortArray) {
        if (frame.isEmpty()) return
        if (!acceptingFrames) return
        val channel = activeChannel ?: return
        if (!active) return
        // 无界队列 + trySend：不阻塞采集线程；拷贝避免采集层复用缓冲区
        val pcm = frame.copyOf()
        val db = AudioMath.rmsDb(pcm)
        // 音频电平与已录时长在采集线程直接原子更新：ASR 推理会阻塞消费协程，
        // 若只在消费循环里更新，会在「录音中 ↔ 转写中」切换时出现电平卡顿、计时停滞。
        val startedAtMs = currentSession?.startedAtMs
        val now = clock()
        val level = AudioMath.levelFromDb(db)
        _state.update { s ->
            val elapsed = if (startedAtMs != null) (now - startedAtMs).coerceAtLeast(0L) else s.elapsedMs
            s.copy(audioLevel = level, elapsedMs = elapsed)
        }
        // 仅录音模式不需要 VAD/ASR：帧只用于电平与计时，不入队避免积压内存。
        if (recordingOnly) return
        channel.trySend(Event.Frame(pcm, db))
    }

    override suspend fun syncFrames() {
        if (recordingOnly) return
        // 轮询式等待：即使 Stop 先把 channel 关闭，也会在 50ms 内返回而不会永久挂起。
        while (true) {
            if (!active || !acceptingFrames) return
            val channel = activeChannel ?: return
            val done = CompletableDeferred<Unit>()
            if (channel.trySend(Event.Sync(done)).isFailure) return
            if (kotlinx.coroutines.withTimeoutOrNull(50L) { done.await() } != null) return
        }
    }

    override fun pause() {
        val channel = activeChannel ?: return
        if (!active) return
        val phase = _state.value.phase
        if (phase == SessionPhase.IDLE || phase == SessionPhase.ERROR) return
        paused = true
        acceptingFrames = false
        channel.trySend(Event.Pause)
    }

    override fun resume() {
        val channel = activeChannel ?: return
        if (!active) return
        val phase = _state.value.phase
        if (phase == SessionPhase.IDLE || phase == SessionPhase.ERROR) return
        paused = false
        acceptingFrames = true
        channel.trySend(Event.Resume)
    }

    override fun requestTranslateNow() {
        val channel = activeChannel ?: return
        if (!active) return
        val phase = _state.value.phase
        if (phase == SessionPhase.IDLE || phase == SessionPhase.ERROR) return
        // 翻译是可选步骤：即使自动翻译未开启，也允许把尚未翻译的段加入待翻译队列。
        if (_state.value.segments.none {
                it.translationState == TranslationState.PENDING ||
                    (it.translationState == TranslationState.NONE && it.translation == null)
            }
        ) return
        channel.trySend(Event.TranslateNow)
    }

    override fun setTranslationEnabled(enabled: Boolean) {
        _state.update { current ->
            val segments = if (enabled) {
                current.segments.map { seg ->
                    if (seg.translationState == TranslationState.NONE) {
                        seg.copy(translationState = TranslationState.PENDING, targetLanguage = null)
                    } else {
                        seg
                    }
                }
            } else {
                current.segments
            }
            current.copy(translationEnabled = enabled, segments = segments)
        }
    }

    override fun setTargetLanguage(languageCode: String) {
        _state.update { it.copy(translationTarget = languageCode) }
    }

    override suspend fun stop(): MeetingSession? = stopMutex.withLock {
        val session = currentSession ?: return@withLock null
        if (!active) return@withLock null
        val channel = activeChannel ?: return@withLock null
        acceptingFrames = false
        val done = CompletableDeferred<Unit>()
        pendingStop = done
        val sent = channel.trySend(Event.Stop(done))
        if (sent.isFailure) {
            pendingStop = null
            return@withLock finishStop(session)
        }
        done.await()
        pendingStop = null
        val leftoverDual = dualJob
        if (leftoverDual != null) {
            // 双常驻模式：Event.Stop 只把 flush 出的最后一段排入后台翻译协程，join 时该段
            // 可能正处于 TRANSLATING。必须等后台翻译完成再收尾；立刻 cancel 会让末段永久
            // 停在 PENDING（真机 14.7GB 内存的「双模型常驻」机型已复现）。
            leftoverDual.join()
        }
        dualJob = null
        dualJobActive = false
        translationFollowUp = false
        finishStop(session)
    }

    override suspend fun onMemoryPressure(level: MemoryPressureLevel) {
        try {
            when (level) {
                MemoryPressureLevel.NONE -> {
                    autoTranslateSuppressed = false
                    updateState { it.copy(memoryWarning = null) }
                }
                MemoryPressureLevel.MODERATE -> {
                    autoTranslateSuppressed = true
                    translationFollowUp = false
                    updateState { it.copy(memoryWarning = MEMORY_WARNING_MODERATE) }
                    lifecycle.releaseMt()
                }
                MemoryPressureLevel.BACKGROUND -> {
                    autoTranslateSuppressed = true
                    translationFollowUp = false
                    updateState { it.copy(memoryWarning = MEMORY_WARNING_BACKGROUND) }
                    lifecycle.releaseMt()
                }
                MemoryPressureLevel.CRITICAL -> {
                    autoTranslateSuppressed = true
                    translationFollowUp = false
                    updateState { it.copy(memoryWarning = MEMORY_WARNING_CRITICAL) }
                    lifecycle.releaseMt()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            updateState { it.copy(errorMessage = "内存清理失败：${e.message ?: "未知错误"}") }
        }
    }

    override suspend fun releaseAll() {
        acceptingFrames = false
        active = false
        paused = false
        val channel = activeChannel
        activeChannel = null
        val job = consumerJob
        consumerJob = null
        channel?.close()
        job?.cancel()
        val djob = dualJob
        dualJob = null
        dualJobActive = false
        translationFollowUp = false
        djob?.cancel()
        pendingStop?.let { if (!it.isCompleted) it.complete(Unit) }
        try {
            job?.join()
        } catch (e: CancellationException) {
            throw e
        }
        try {
            djob?.join()
        } catch (e: CancellationException) {
            throw e
        }
        try {
            lifecycle.releaseAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            updateState { it.copy(errorMessage = "释放模型失败：${e.message ?: "未知错误"}") }
        }
        currentSession = null
        recordingOnly = false
        updateState {
            it.copy(
                phase = SessionPhase.IDLE,
                statusMessage = "",
                elapsedMs = 0L,
                isRecording = false,
                audioLevel = 0f,
                partialText = null,
                engineMode = EngineMode.UNKNOWN,
            )
        }
    }

    // ---------------------------------------------------------------------
    // 会话消费协程
    // ---------------------------------------------------------------------

    private suspend fun consume(
        channel: Channel<Event>,
        session: MeetingSession,
        asrSpec: ModelSpec?,
        mtSpec: ModelSpec?,
        settings: AppSettings,
    ) {
        if (asrSpec == null) {
            consumeRecordingOnly(channel)
            return
        }
        val asr = asrSpec
        val chunker = SpeechChunker()
        val triggerPolicy = TranslationTriggerPolicy()
        var sequence = (session.segments.maxOfOrNull { it.sequence } ?: 0) + 1
        var accumulatedChars = session.segments
            .filter { it.translationState == TranslationState.PENDING }
            .sumOf { it.text.trim().length }
        var silenceRunMs = 0L
        var longSilenceTriggered = false
        var loadFailed = false

        fun translationEnabledNow(): Boolean = _state.value.translationEnabled
        fun hasPending(): Boolean = _state.value.segments.any { it.translationState == TranslationState.PENDING }
        fun pendingCharCount(): Int = _state.value.segments
            .filter { it.translationState == TranslationState.PENDING }
            .sumOf { it.text.trim().length }

        suspend fun triggerTranslation(mt: ModelSpec, asr: ModelSpec) {
            if (!hasPending()) return
            if (lifecycle.coResident) {
                scheduleDualTranslation(mt, asr)
            } else {
                runSwitchWindow(mt, asr)
            }
        }

        suspend fun handleChunk(chunk: AudioChunk, allowAutoTrigger: Boolean) {
            if (_state.value.phase == SessionPhase.ERROR) return
            updateState {
                it.copy(
                    phase = SessionPhase.TRANSCRIBING,
                    statusMessage = "正在转写…",
                    isRecording = true,
                )
            }
            val result: AsrResult? = try {
                asrEngine.transcribeChunk(chunk.pcm, SAMPLE_RATE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                updateState { it.copy(errorMessage = "$TRANSCRIBE_ERROR_PREFIX：${e.message ?: "未知错误"}") }
                null
            }
            if (result != null) {
                // 本段转写成功：清除此前残留的转写错误提示（只清理转写错误，不覆盖翻译/内存错误）。
                if (_state.value.errorMessage?.startsWith(TRANSCRIBE_ERROR_PREFIX) == true) {
                    updateState { it.copy(errorMessage = null) }
                }
                val text = result.text.trim()
                if (text.isNotEmpty()) {
                    val initialTranslationState =
                        if (translationEnabledNow()) TranslationState.PENDING else TranslationState.NONE
                    val segment = TranscriptSegment(
                        id = "${session.id}-$sequence",
                        sessionId = session.id,
                        sequence = sequence,
                        startMs = chunk.startMs,
                        endMs = chunk.endMs,
                        text = text,
                        language = result.detectedLanguage,
                        translation = null,
                        translationState = initialTranslationState,
                        targetLanguage = null,
                    )
                    sequence += 1
                    updateState { it.copy(segments = it.segments + segment) }
                    val priorAccumulated = accumulatedChars
                    accumulatedChars += text.length
                    if (allowAutoTrigger && mtSpec != null && translationEnabledNow() &&
                        !autoTranslateSuppressed && hasPending()
                    ) {
                        if (triggerPolicy.shouldTranslateAfterChunk(text, priorAccumulated)) {
                            triggerTranslation(mtSpec, asr)
                            accumulatedChars = pendingCharCount()
                        }
                    }
                }
            }
            if (acceptingFrames && _state.value.phase == SessionPhase.TRANSCRIBING) {
                val isPaused = paused
                updateState {
                    it.copy(
                        phase = if (isPaused) SessionPhase.PAUSED else SessionPhase.LISTENING,
                        statusMessage = if (isPaused) "已暂停" else "录音中",
                        isRecording = !isPaused,
                    )
                }
            }
        }

        // ① 加载 ASR
        try {
            lifecycle.ensureAsrLoaded(asr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loadFailed = true
            acceptingFrames = false
            updateState {
                it.copy(
                    phase = SessionPhase.ERROR,
                    statusMessage = "语音模型加载失败",
                    isRecording = false,
                    audioLevel = 0f,
                    errorMessage = asrLoadErrorMessage(e),
                )
            }
        }
        if (!loadFailed) {
            updateState {
                it.copy(
                    phase = SessionPhase.LISTENING,
                    statusMessage = "录音中",
                    isRecording = true,
                    errorMessage = null,
                )
            }
        }

        // ③④⑤ 事件循环
        eventLoop@ for (event in channel) {
            when (event) {
                is Event.Frame -> {
                    if (loadFailed) continue@eventLoop
                    val phaseNow = _state.value.phase
                    if (phaseNow == SessionPhase.ERROR || phaseNow == SessionPhase.IDLE) continue@eventLoop
                    val pcm = event.pcm
                    val db = event.db
                    val isSpeech = db >= vadConfig.energyThresholdDb
                    val frameMs = (pcm.size.toLong() * 1000L) / vadConfig.sampleRate
                    if (isSpeech) {
                        silenceRunMs = 0L
                        longSilenceTriggered = false
                    } else {
                        silenceRunMs += frameMs
                    }

                    val chunks = chunker.accept(pcm)
                    for (chunk in chunks) {
                        handleChunk(chunk, allowAutoTrigger = true)
                    }

                    // 长静音触发翻译窗口（每段长静音只触发一次）
                    if (!isSpeech && silenceRunMs >= vadConfig.longSilenceMs && !longSilenceTriggered) {
                        longSilenceTriggered = true
                        if (settings.autoTranslationWindow && mtSpec != null && translationEnabledNow() &&
                            !autoTranslateSuppressed && hasPending()
                        ) {
                            triggerTranslation(mtSpec, asr)
                            accumulatedChars = pendingCharCount()
                        }
                    }
                }

                Event.Pause -> {
                    if (!loadFailed) {
                        updateState {
                            it.copy(
                                phase = SessionPhase.PAUSED,
                                statusMessage = "已暂停",
                                isRecording = false,
                                audioLevel = 0f,
                            )
                        }
                    }
                }

                Event.Resume -> {
                    if (!loadFailed) {
                        var ok = true
                        try {
                            lifecycle.ensureAsrLoaded(asr)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            ok = false
                            loadFailed = true
                            acceptingFrames = false
                            updateState {
                                it.copy(
                                    phase = SessionPhase.ERROR,
                                    statusMessage = "语音模型加载失败",
                                    isRecording = false,
                                    errorMessage = asrLoadErrorMessage(e),
                                )
                            }
                        }
                        if (ok) {
                            updateState {
                                it.copy(
                                    phase = SessionPhase.LISTENING,
                                    statusMessage = "录音中",
                                    isRecording = true,
                                )
                            }
                        }
                    }
                }

                Event.TranslateNow -> {
                    if (!loadFailed) {
                        val mt = mtSpec
                        if (mt != null && hasPending()) {
                            triggerTranslation(mt, asr)
                            accumulatedChars = pendingCharCount()
                        } else if (mt != null) {
                            // 手动按需翻译：把当前未翻译的段标记为 PENDING 后执行翻译窗口。
                            updateState { current ->
                                current.copy(
                                    segments = current.segments.map { seg ->
                                        if (seg.translationState == TranslationState.NONE && seg.translation == null) {
                                            seg.copy(translationState = TranslationState.PENDING)
                                        } else seg
                                    },
                                )
                            }
                            if (hasPending()) {
                                triggerTranslation(mt, asr)
                                accumulatedChars = pendingCharCount()
                            }
                        }
                    }
                }

                is Event.Sync -> {
                    event.done.complete(Unit)
                }

                is Event.Stop -> {
                    if (!loadFailed) {
                        val flushed = chunker.flush(ChunkReason.SESSION_END)
                        if (flushed != null) {
                            handleChunk(flushed, allowAutoTrigger = false)
                        }
                        val mt = mtSpec
                        if (mt != null && translationEnabledNow() && !autoTranslateSuppressed && hasPending()) {
                            translateBeforeStop(mt, asr)
                        }
                    }
                    break@eventLoop
                }
            }
        }
    }

    /** 仅录音模式的事件循环：不加载 ASR、不做 VAD/转写，只响应暂停/恢复/同步/停止。 */
    private suspend fun consumeRecordingOnly(channel: Channel<Event>) {
        loop@ for (event in channel) {
            when (event) {
                Event.Pause -> {
                    updateState {
                        it.copy(
                            phase = SessionPhase.PAUSED,
                            statusMessage = "已暂停",
                            isRecording = false,
                            audioLevel = 0f,
                        )
                    }
                }
                Event.Resume -> {
                    updateState {
                        it.copy(
                            phase = SessionPhase.LISTENING,
                            statusMessage = RECORDING_ONLY_STATUS,
                            isRecording = true,
                        )
                    }
                }
                is Event.Sync -> event.done.complete(Unit)
                is Event.Stop -> break@loop
                else -> Unit
            }
        }
    }

    /**
     * 结束会议前的收尾翻译：双常驻模式复用后台翻译协程；
     * 切换模式只执行一次翻译窗口且不再恢复 ASR（随后就会释放全部模型），
     * 避免「结束并保存」时多进行一次完整的 ASR 卸载/重载而造成长时间卡顿。
     */
    private suspend fun translateBeforeStop(mtSpec: ModelSpec, asrSpec: ModelSpec) {
        if (lifecycle.coResident) {
            scheduleDualTranslation(mtSpec, asrSpec)
            return
        }
        if (!hasPendingSegments()) return
        try {
            lifecycle.withTranslationWindow(mtSpec, asrSpec, restoreAsr = false) {
                translatePendingSegments()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            updateState { it.copy(errorMessage = "翻译失败：${e.message ?: "未知错误"}") }
        }
    }

    // ---------------------------------------------------------------------
    // 切换模式：翻译窗口（内联在消费协程中）
    // ---------------------------------------------------------------------

    private suspend fun runSwitchWindow(mtSpec: ModelSpec, asrSpec: ModelSpec) {
        if (_state.value.phase == SessionPhase.ERROR || !hasPendingSegments()) return
        updateState {
            it.copy(
                phase = SessionPhase.TRANSLATION_WINDOW,
                statusMessage = "翻译中（已暂停语音识别）…",
                isRecording = true,
            )
        }
        try {
            lifecycle.withTranslationWindow(mtSpec, asrSpec) {
                translatePendingSegments()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            updateState { it.copy(errorMessage = "翻译失败：${e.message ?: "未知错误"}") }
        }
        // 切换模式必须体现 RECOVERING_ASR → LISTENING 的过渡
        updateState {
            it.copy(
                phase = SessionPhase.RECOVERING_ASR,
                statusMessage = "正在恢复语音识别…",
            )
        }
        yield()
        try {
            lifecycle.ensureAsrLoaded(asrSpec)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            acceptingFrames = false
            updateState {
                it.copy(
                    phase = SessionPhase.ERROR,
                    statusMessage = "语音模型恢复失败",
                    isRecording = false,
                    errorMessage = "语音模型恢复失败：${e.message ?: "未知错误"}",
                )
            }
            return
        }
        val isPaused = paused
        updateState {
            it.copy(
                phase = if (isPaused) SessionPhase.PAUSED else SessionPhase.LISTENING,
                statusMessage = if (isPaused) "已暂停" else "录音中",
                isRecording = !isPaused,
            )
        }
    }

    // ---------------------------------------------------------------------
    // 双常驻模式：独立翻译协程
    // ---------------------------------------------------------------------

    private fun scheduleDualTranslation(mtSpec: ModelSpec, asrSpec: ModelSpec) {
        translationFollowUp = true
        if (dualJobActive) return
        dualJobActive = true
        val job = scope.launch {
            try {
                while (translationFollowUp) {
                    translationFollowUp = false
                    if (!hasPendingSegments()) break
                    translationMutex.withLock {
                        if (hasPendingSegments()) {
                            try {
                                lifecycle.withTranslationWindow(mtSpec, asrSpec) {
                                    translatePendingSegments()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                updateState { it.copy(errorMessage = "翻译失败：${e.message ?: "未知错误"}") }
                            }
                        }
                    }
                }
            } finally {
                dualJobActive = false
                if (translationFollowUp && isActive && hasPendingSegments()) {
                    translationFollowUp = false
                    scheduleDualTranslation(mtSpec, asrSpec)
                }
            }
        }
        dualJob = job
    }

    // ---------------------------------------------------------------------
    // 逐段翻译
    // ---------------------------------------------------------------------

    private fun hasPendingSegments(): Boolean =
        _state.value.segments.any { it.translationState == TranslationState.PENDING }

    private suspend fun translatePendingSegments() {
        while (true) {
            val target = _state.value.segments.firstOrNull { it.translationState == TranslationState.PENDING } ?: break
            translateOneSegment(target)
        }
    }

    private suspend fun translateOneSegment(segment: TranscriptSegment) {
        val targetCode = _state.value.translationTarget
        updateState { current ->
            current.copy(
                segments = current.segments.map { seg ->
                    if (seg.id == segment.id) {
                        seg.copy(translationState = TranslationState.TRANSLATING, targetLanguage = targetCode)
                    } else {
                        seg
                    }
                }
            )
        }
        val translated: String = try {
            translationEngine.translate(segment.text, SupportedLanguages.promptName(targetCode))
        } catch (e: CancellationException) {
            updateState { current ->
                current.copy(
                    segments = current.segments.map { seg ->
                        if (seg.id == segment.id && seg.translationState == TranslationState.TRANSLATING) {
                            seg.copy(translationState = TranslationState.PENDING, targetLanguage = null)
                        } else {
                            seg
                        }
                    }
                )
            }
            throw e
        } catch (e: Throwable) {
            updateState { current ->
                current.copy(
                    segments = current.segments.map { seg ->
                        if (seg.id == segment.id) {
                            seg.copy(translationState = TranslationState.FAILED, targetLanguage = targetCode)
                        } else {
                            seg
                        }
                    },
                    errorMessage = "翻译失败：${e.message ?: "未知错误"}",
                )
            }
            return
        }
        val clean = translated.trim()
        updateState { current ->
            current.copy(
                segments = current.segments.map { seg ->
                    if (seg.id == segment.id) {
                        seg.copy(
                            translation = clean,
                            translationState = TranslationState.DONE,
                            targetLanguage = targetCode,
                        )
                    } else {
                        seg
                    }
                }
            )
        }
    }

    // ---------------------------------------------------------------------
    // 收尾
    // ---------------------------------------------------------------------

    private suspend fun finishStop(session: MeetingSession): MeetingSession {
        try {
            lifecycle.releaseAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            updateState { it.copy(errorMessage = "释放模型失败：${e.message ?: "未知错误"}") }
        }
        val latest = _state.value
        val finished = session.copy(
            endedAtMs = clock(),
            status = SessionStatus.COMPLETED,
            segments = latest.segments,
            targetLanguage = latest.translationTarget,
        )
        active = false
        acceptingFrames = false
        paused = false
        recordingOnly = false
        val channel = activeChannel
        activeChannel = null
        channel?.close()
        consumerJob = null
        currentSession = null
        updateState {
            it.copy(
                phase = SessionPhase.IDLE,
                statusMessage = "",
                elapsedMs = 0L,
                isRecording = false,
                audioLevel = 0f,
                partialText = null,
                engineMode = EngineMode.UNKNOWN,
            )
        }
        return finished
    }

    /** 引擎层已给出明确中文原因时直接使用，避免「语音模型加载失败：语音模型加载失败…」重复前缀。 */
    private fun asrLoadErrorMessage(e: Throwable): String {
        val detail = e.message?.trim().orEmpty()
        return when {
            detail.isEmpty() -> "语音模型加载失败：未知错误"
            detail.startsWith("语音模型加载失败") -> detail
            else -> "语音模型加载失败：$detail"
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val RECORDING_ONLY_STATUS = "仅录音模式：未下载语音模型，录音保存后可稍后转写"
        const val TRANSCRIBE_ERROR_PREFIX = "本段转写失败"
        const val MEMORY_WARNING_MODERATE = "内存压力：已暂停翻译并释放翻译模型"
        const val MEMORY_WARNING_BACKGROUND = "内存压力升高：已暂停翻译并释放翻译模型"
        const val MEMORY_WARNING_CRITICAL = "内存严重不足：已暂停翻译并释放翻译模型，请结束会议以释放资源"
    }
}
