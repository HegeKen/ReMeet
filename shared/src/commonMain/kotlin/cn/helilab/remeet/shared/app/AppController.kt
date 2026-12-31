package cn.helilab.remeet.shared.app

import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppScreen
import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.domain.AudioInputPreference
import cn.helilab.remeet.shared.domain.CorrectionState
import cn.helilab.remeet.shared.domain.DeviceProfile
import cn.helilab.remeet.shared.domain.EngineMode
import cn.helilab.remeet.shared.domain.MeetingNaming
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.MemoryPolicy
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import cn.helilab.remeet.shared.domain.ModelReadiness
import cn.helilab.remeet.shared.domain.SessionPhase
import cn.helilab.remeet.shared.domain.SessionStatus
import cn.helilab.remeet.shared.domain.ThemeMode
import cn.helilab.remeet.shared.domain.ThreadMode
import cn.helilab.remeet.shared.domain.TranslationModelPreference
import cn.helilab.remeet.shared.export.CorrectionAlign
import cn.helilab.remeet.shared.export.TranscriptExport
import cn.helilab.remeet.shared.inference.AsrEngine
import cn.helilab.remeet.shared.inference.CorrectionEngine
import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.inference.TranslationEngine
import cn.helilab.remeet.shared.model.ModelCatalog
import cn.helilab.remeet.shared.model.ModelDescriptor
import cn.helilab.remeet.shared.model.ModelFamily
import cn.helilab.remeet.shared.model.ModelInstallState
import cn.helilab.remeet.shared.model.ModelStore
import cn.helilab.remeet.shared.platform.PickedAudio
import cn.helilab.remeet.shared.platform.PickedModelFile
import cn.helilab.remeet.shared.platform.PlatformServices
import cn.helilab.remeet.shared.session.MeetingOrchestrator
import cn.helilab.remeet.shared.session.ModelLifecycleManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/**
 * 应用顶层控制器：把平台服务、模型仓库、会话编排器与设置/历史粘合为
 * [AppUiState] 单一状态源，实现 [AppActions] 供 UI 调用。
 *
 * 生命周期：由 Android 应用壳的 `AppGraph` 以进程级单例创建；
 * [initialize] 幂等，可重复调用。
 */
class AppController(
    private val scope: CoroutineScope,
    private val services: PlatformServices,
    private val asrEngine: AsrEngine,
    private val translationEngine: TranslationEngine,
    private val correctionEngine: CorrectionEngine,
) : AppActions {

    private val modelStore: ModelStore get() = services.modelStore

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    /** 结束收尾防重入：重复点击「结束并保存」只执行一次收尾流程。 */
    private val stopInProgress = MutableStateFlow(false)

    private var initialized = false
    private var settings: AppSettings = AppSettings()
    private var profile: DeviceProfile = DeviceProfile(totalRamMb = 0, availRamMb = 0)
    private var activeSessionId: String? = null

    /** 用户通过 URL 导入的自定义模型（与 [AppSettings.customModels] 同步）。 */
    private var customModels: List<ModelDescriptor> = emptyList()

    /** 已订阅安装状态流的内置 / 自定义模型 id（避免重复订阅）。 */
    private val observedModelIds = mutableSetOf<String>()

    /** 订正串行化：同一时刻只允许一场订正，避免并发加载 4B 模型。 */
    private val correctionMutex = Mutex()

    private val lifecycleManager: ModelLifecycleManager = ModelLifecycleManager(
        asrEngine = asrEngine,
        translationEngine = translationEngine,
        canCoReside = { _state.value.readiness.canCoReside },
    )

    private val orchestrator: MeetingOrchestrator = MeetingOrchestrator(
        asrEngine = asrEngine,
        translationEngine = translationEngine,
        lifecycle = lifecycleManager,
        scope = scope,
        clock = services.clock,
    )

    // ---------------------------------------------------------------------
    // 初始化
    // ---------------------------------------------------------------------

    fun initialize() {
        if (initialized) return
        initialized = true
        scope.launch {
            val loadedSettings = runCatching { services.settingsStore.load() }.getOrDefault(AppSettings())
            settings = loadedSettings
            customModels = loadedSettings.customModels
            val loadedProfile = runCatching { services.deviceProfileProvider.snapshot() }
                .getOrDefault(DeviceProfile(totalRamMb = 0, availRamMb = 0))
            profile = loadedProfile
            val nativeInfo = runCatching { services.nativeLibraryInfo() }
                .getOrElse {
                    cn.helilab.remeet.shared.platform.NativeLibraryInfo(
                        asrAvailable = false,
                        mtAvailable = false,
                        asrVersion = "",
                        mtVersion = "",
                    )
                }
            val rawSessions = runCatching { services.sessionStore.loadAll() }
                .getOrDefault(emptyList())
            val sessions = rawSessions
                .map { withDateTimeTitle(it) }
                // 进程重启后不可能还有订正在执行：把上次被中断的 RUNNING 恢复成可重试的 FAILED，
                // 避免历史页一直显示「订正中」的假状态。
                .map { session ->
                    if (session.correctionState == CorrectionState.RUNNING) {
                        session.copy(correctionState = CorrectionState.FAILED)
                    } else {
                        session
                    }
                }
                .sortedByDescending { it.startedAtMs }
            runCatching { modelStore.refresh(allModels()) }

            _state.update {
                it.copy(
                    settings = loadedSettings,
                    customModels = customModels,
                    deviceProfile = loadedProfile,
                    nativeInfo = nativeInfo,
                    sessions = sessions,
                    initializing = false,
                    meeting = it.meeting.copy(
                        translationTarget = loadedSettings.targetLanguage,
                        translationEnabled = loadedSettings.translationEnabled,
                    ),
                )
            }
            // 编排器自己持有一份 MeetingUiState（初始 translationEnabled=false / targetLanguage="en"），
            // 其 StateFlow 初始值会在下面订阅时整体覆盖 _state.meeting。这里先把已持久化的设置同步进去，
            // 否则重启后界面显示「自动翻译：关」、实际开始会议/导入仍按 settings 开启（已真机复现）。
            orchestrator.setTranslationEnabled(loadedSettings.translationEnabled)
            orchestrator.setTargetLanguage(loadedSettings.targetLanguage)
            val interruptedCorrections =
                rawSessions.count { it.correctionState == CorrectionState.RUNNING }
            if (interruptedCorrections > 0) {
                runCatching {
                    services.log(
                        "ReMeetApp",
                        "检测到 $interruptedCorrections 场被中断的订正，已标记为失败并可手动重试",
                    )
                }
            }
            // 标题规范化为开始日期-时间；同时把中断的订正状态写回磁盘。
            rawSessions.forEach { raw ->
                val normalized = sessions.firstOrNull { it.id == raw.id }
                if (normalized != null && normalized != raw) {
                    runCatching { services.sessionStore.save(normalized) }
                }
            }
            recomputeReadiness()

            // 订阅所有模型安装状态（内置目录 + 自定义 URL 导入模型）
            allModels().forEach { descriptor -> observeModelState(descriptor) }

            // 订阅会话编排器状态
            scope.launch {
                orchestrator.state.collect { meeting ->
                    _state.update { it.copy(meeting = meeting) }
                }
            }

            // 订阅历史回放状态（MediaPlayer 在 Android 平台实现）
            scope.launch {
                services.audioPlaybackService.state.collect { playback ->
                    _state.update { it.copy(playback = playback) }
                }
            }
        }
    }

    /** 返回前台时刷新设备档位与模型状态（静默）。 */
    fun onResume() {
        // 文件选择器（导入 / 导出）会短暂把应用切到后台，系统可能下发 onTrimMemory 背景级压力。
        // 回到前台后清除这一瞬态警告，避免「内存紧张 / 已暂停翻译」横幅一直滞留。
        if (_state.value.memoryPressure != MemoryPressureLevel.NONE) {
            onMemoryPressure(MemoryPressureLevel.NONE)
        }
        scope.launch {
            profile = runCatching { services.deviceProfileProvider.snapshot() }.getOrDefault(profile)
            runCatching { modelStore.refresh(allModels()) }
            _state.update { it.copy(deviceProfile = profile) }
            recomputeReadiness()
        }
    }

    /** Android `onTrimMemory` 映射后的内存压力转发。 */
    fun onMemoryPressure(level: MemoryPressureLevel) {
        _state.update { it.copy(memoryPressure = level) }
        scope.launch {
            runCatching { orchestrator.onMemoryPressure(level) }
        }
    }

    /** 释放一切资源（进程退出或测试清理时调用）。 */
    fun dispose() {
        runCatching { services.sessionKeepAlive.stop() }
        scope.launch {
            runCatching { orchestrator.releaseAll() }
            runCatching { services.audioCapture.stop() }
        }
    }

    private fun recomputeReadiness() {
        val s = _state.value
        val installed: (ModelDescriptor) -> Boolean = { model -> modelStore.installedPath(model) != null }

        // 显式「选用」的自定义 / 内置模型优先；未安装或内存不足时回退到自动选择。
        val asr = resolveSelectedModel(settings.selectedAsrModelId, ModelFamily.ASR, installed)
            ?: MemoryPolicy.resolveAsrModel(profile, settings.asrQuantization, installed)
        val asrInstalled = installed(asr)

        val preferredMt = MemoryPolicy.recommendedTranslationModel(profile, settings.translationPreference)
        // 以「实际安装可用」为准：11GB 平板 AUTO 推荐 7B，但仅装 1.8B 时应回退到 1.8B 并可用。
        // 只有一个已安装且内存可承载的翻译模型时才显示「未安装」。
        val effectiveMt = resolveSelectedModel(settings.selectedTranslationModelId, ModelFamily.MT, installed)
            ?: MemoryPolicy.resolveTranslationModel(profile, settings.translationPreference, installed)
        val mt = effectiveMt ?: preferredMt
        val mtInstalled = effectiveMt != null

        val correction = resolveSelectedModel(
            settings.selectedCorrectionModelId,
            ModelFamily.CORRECTION,
            installed,
        ) ?: ModelCatalog.CORRECTION_QWEN38_4B_Q4_K_M
        val correctionInstalled = installed(correction)

        val canCoReside = MemoryPolicy.canCoReside(profile, mt)
        val engineMode = when {
            !mtInstalled -> EngineMode.ASR_ONLY
            canCoReside -> EngineMode.CO_RESIDENT
            else -> EngineMode.SWITCHING
        }
        val readiness = ModelReadiness(
            asr = asr,
            translation = mt,
            asrInstalled = asrInstalled,
            translationInstalled = mtInstalled,
            canCoReside = canCoReside,
            engineMode = engineMode,
            readyForMeeting = asrInstalled && s.nativeInfo.asrAvailable,
            translationReady = mtInstalled && s.nativeInfo.mtAvailable,
            correction = correction,
            correctionInstalled = correctionInstalled,
            correctionReady = correctionInstalled && s.nativeInfo.mtAvailable &&
                MemoryPolicy.canRunCorrection(profile, correction),
        )
        _state.update { it.copy(readiness = readiness) }
    }

    /** 全部已知模型：内置目录 + 用户通过 URL 导入的自定义模型。 */
    private fun allModels(): List<ModelDescriptor> = ModelCatalog.all + customModels

    private fun descriptorById(id: String): ModelDescriptor? =
        customModels.firstOrNull { it.id == id } ?: ModelCatalog.byId(id)

    /** 解析显式选用的模型：必须属于对应槽位、已安装且设备内存档位可承载，否则返回 null 回退。 */
    private fun resolveSelectedModel(
        selectedId: String?,
        family: ModelFamily,
        installed: (ModelDescriptor) -> Boolean,
    ): ModelDescriptor? {
        if (selectedId == null) return null
        val model = allModels().firstOrNull { it.id == selectedId && it.family == family } ?: return null
        if (model.minRamMb > profile.totalRamMb) return null
        if (!installed(model)) return null
        return model
    }

    /** 订阅单个模型的安装状态流（幂等）。 */
    private fun observeModelState(descriptor: ModelDescriptor) {
        if (!observedModelIds.add(descriptor.id)) return
        scope.launch {
            modelStore.observeState(descriptor.id).collect { install ->
                _state.update { s -> s.copy(models = s.models + (descriptor.id to install)) }
                if (install is ModelInstallState.Installed ||
                    install is ModelInstallState.NotInstalled ||
                    install is ModelInstallState.Failed
                ) {
                    recomputeReadiness()
                }
            }
        }
    }

    /** 自定义模型下载完成后回填真实体积与内存档位，让概览与卡片估算准确。 */
    private fun backfillCustomModelSize(descriptor: ModelDescriptor) {
        if (!descriptor.custom) return
        val size = modelStore.installedSize(descriptor) ?: return
        if (size <= 0L) return
        val (minRam, estimated) = ModelCatalog.estimateRamMbFor(size)
        val updated = descriptor.copy(
            sizeBytes = size,
            minRamMb = minRam,
            estimatedRamMb = estimated,
        )
        customModels = customModels.map { if (it.id == descriptor.id) updated else it }
        _state.update { it.copy(customModels = customModels) }
        persistSettings(settings.copy(customModels = customModels))
    }

    private fun persistSettings(newSettings: AppSettings) {
        settings = newSettings
        runCatching { services.settingsStore.save(newSettings) }
        _state.update { it.copy(settings = newSettings) }
    }

    private fun showToast(message: String) {
        _state.update { it.copy(toast = message) }
    }

    private fun reloadSessions() {
        scope.launch {
            val sessions = runCatching { services.sessionStore.loadAll() }
                .getOrDefault(emptyList())
                .map { withDateTimeTitle(it) }
                .sortedByDescending { it.startedAtMs }
            _state.update { it.copy(sessions = sessions) }
        }
    }

    /** 会议标题：会议开始的本地日期-时间（yyyy-MM-dd HH:mm）。 */
    private fun localMeetingTitle(startedAtMs: Long): String =
        MeetingNaming.dateTime(
            startedAtMs,
            runCatching { services.utcOffsetMinutes(startedAtMs) }.getOrDefault(0),
        )

    /** 统一旧版本保存的标题（"会议 01" / 导入文件名）为会议开始日期-时间。 */
    private fun withDateTimeTitle(session: MeetingSession): MeetingSession {
        val expected = localMeetingTitle(session.startedAtMs)
        return if (session.title == expected) session else session.copy(title = expected)
    }

    private fun isSessionActive(phase: SessionPhase): Boolean = when (phase) {
        SessionPhase.LOADING_ASR,
        SessionPhase.LISTENING,
        SessionPhase.TRANSCRIBING,
        SessionPhase.TRANSLATION_WINDOW,
        SessionPhase.RECOVERING_ASR,
        SessionPhase.PAUSED,
        -> true
        else -> false
    }

    // ---------------------------------------------------------------------
    // 导航
    // ---------------------------------------------------------------------

    override fun navigate(screen: AppScreen) {
        _state.update { it.copy(screen = screen) }
    }

    override fun openSession(sessionId: String) {
        _state.update { it.copy(selectedSessionId = sessionId) }
    }

    override fun closeSessionDetail() {
        _state.update { it.copy(selectedSessionId = null) }
    }

    // ---------------------------------------------------------------------
    // 会议控制
    // ---------------------------------------------------------------------

    override fun startMeeting(title: String?) {
        // 模型未就绪时允许「仅录音」：先保存 WAV，下载模型后可在历史页补做转写。
        val launch = buildSessionLaunch(title, allowRecordingOnly = true) ?: return
        val session = launch.session
        // 开始录音前停掉历史回放，避免音频焦点冲突。
        runCatching { services.audioPlaybackService.stop() }
        // 仅录音模式必须落盘 WAV，否则结束后无法补转写；普通会议按设置决定。
        val shouldRecord = launch.recordingOnly || settings.keepAudioRecording
        val recordingStarted = if (shouldRecord) {
            runCatching { services.audioRecordingStore.start(session.id) }.getOrDefault(false)
        } else {
            false
        }
        if (launch.recordingOnly && !recordingStarted) {
            showToast("无法创建录音文件，无法开始录音")
            return
        }
        activeSessionId = session.id
        orchestrator.start(session, launch.asrSpec, launch.mtSpec, settings)
        // 熄屏保活：前台服务（麦克风类型）+ 部分唤醒锁，避免后台/熄屏时被系统暂停或回收。
        runCatching { services.sessionKeepAlive.start(session.title) }
        // 录音落盘：与转写共用同一帧回调，两份消费者互不阻塞。
        val started = runCatching {
            services.audioCapture.start(settings.audioInput) { frame ->
                // 暂停/错误状态不再写入 WAV，保证录音文件与会议计时、转写内容一致。
                if (recordingStarted && orchestrator.state.value.isRecording) {
                    services.audioRecordingStore.appendPcm(frame)
                }
                orchestrator.onAudioFrame(frame)
            }
        }.getOrDefault(false)
        if (!started) {
            // 采集失败：回滚会话，提示用户
            runCatching { services.sessionKeepAlive.stop() }
            if (recordingStarted) runCatching { services.audioRecordingStore.discard() }
            scope.launch {
                runCatching { orchestrator.stop() }
                services.sessionStore.delete(session.id)
            }
            activeSessionId = null
            showToast("无法开始录音：请检查麦克风权限或音频输入源")
        }
    }

    /**
     * 通过系统文档选择器导入一段会议录音：解码 → 16 kHz 单声道 PCM → 写入 `<sessionId>.wav`
     * → 用与实时会议完全相同的 VAD / ASR / 翻译链路转写 → 生成一条新的会议记录。
     */
    override fun importMeeting() {
        val s = _state.value
        if (s.importing || isSessionActive(s.meeting.phase) || s.stopping) {
            showToast("请先结束当前会议")
            return
        }
        // 回调：取消 / 无法解码 → null；成功 → 已重采样为 16 kHz 单声道 PCM。
        services.audioImportService.pickAudio { picked ->
            if (picked == null) {
                showToast("未导入文件（已取消或无法解码，或音轨超过 3 小时上限）")
            } else {
                beginImport(picked)
            }
        }
    }

    /**
     * 对一场「仅录音」保存的历史会议补做本地转写：
     * 从已落盘的 `<sessionId>.wav` 分块回放 PCM → 复用实时会议的 VAD/ASR/翻译链路 →
     * 转写完成后只更新该会议的 segments，不改标题、录音文件与原会议时长。
     */
    override fun transcribeSession(sessionId: String) {
        val s = _state.value
        if (s.importing || isSessionActive(s.meeting.phase) || s.stopping) {
            showToast("请先结束当前会议并等待当前任务完成")
            return
        }
        val session = s.sessions.firstOrNull { it.id == sessionId }
        if (session == null) {
            showToast("会议记录不存在")
            return
        }
        if (session.segments.isNotEmpty()) {
            showToast("该会议已有转写内容")
            return
        }
        if (services.audioRecordingStore.path(sessionId) == null) {
            showToast("未找到该会议的录音文件，无法转写")
            return
        }
        val readiness = s.readiness
        if (!readiness.readyForMeeting) {
            when {
                !s.nativeInfo.asrAvailable -> showToast("语音原生库不可用，无法转写")
                !readiness.asrInstalled -> showToast("请先在模型管理中下载或导入语音模型")
                else -> {
                    showToast("语音模型文件缺失，请重新校验模型")
                    recomputeReadiness()
                }
            }
            return
        }
        val asr = readiness.asr ?: return
        val asrPath = modelStore.installedPath(asr)
        if (asrPath == null) {
            showToast("语音模型文件缺失，请重新校验模型")
            recomputeReadiness()
            return
        }
        val mtDescriptor: ModelDescriptor? =
            if (readiness.translationReady) readiness.translation else null
        val mtPath = mtDescriptor?.let { modelStore.installedPath(it) }
        val threads = MemoryPolicy.threadCount(settings.threadMode, profile)
        val asrSpec = MemoryPolicy.asrSpec(asr, asrPath, threads)
        val mtSpec = if (mtDescriptor != null && mtPath != null) {
            MemoryPolicy.translationSpec(mtDescriptor, mtPath, threads)
        } else {
            null
        }

        runCatching { services.audioPlaybackService.stop() }
        activeSessionId = session.id
        _state.update {
            it.copy(
                importing = true,
                transcribingSessionId = session.id,
                importName = session.title,
                importDurationMs = session.durationMs,
            )
        }
        val working = session.copy(
            startedAtMs = services.clock(),
            endedAtMs = null,
            status = SessionStatus.ACTIVE,
            segments = emptyList(),
            correctedText = null,
            correctionState = CorrectionState.NONE,
        )
        orchestrator.start(working, asrSpec, mtSpec, settings)
        scope.launch {
            try {
                val batchSamples = 25_000 / 20 * FRAME_SAMPLES
                var failed = false
                val readOk = services.audioRecordingStore.forEachPcmChunk(session.id, batchSamples) { pcm ->
                    if (failed) return@forEachPcmChunk
                    var offset = 0
                    while (offset < pcm.size) {
                        val end = minOf(offset + FRAME_SAMPLES, pcm.size)
                        orchestrator.onAudioFrame(pcm.copyOfRange(offset, end))
                        offset = end
                    }
                    orchestrator.syncFrames()
                    if (_state.value.meeting.phase == SessionPhase.ERROR) failed = true
                }
                if (!readOk) failed = true
                if (failed) {
                    runCatching { orchestrator.releaseAll() }
                    showToast("录音转写失败：无法读取录音或加载语音模型")
                } else {
                    val finished = runCatching { orchestrator.stop() }.getOrNull()
                    if (finished == null) {
                        showToast("录音转写失败：无法保存转写结果")
                    } else {
                        val updated = session.copy(
                            status = SessionStatus.COMPLETED,
                            segments = finished.segments,
                            targetLanguage = finished.targetLanguage,
                            correctedText = null,
                            correctionState = CorrectionState.NONE,
                        )
                        runCatching { services.sessionStore.save(updated) }
                        reloadSessions()
                        showToast(
                            if (updated.segments.isEmpty()) "转写完成，但未识别到语音内容"
                            else "录音转写完成，已更新会议记录"
                        )
                        if (settings.correctionEnabled && updated.segments.isNotEmpty()) {
                            requestCorrection(updated.id, manual = false)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                runCatching { services.log("ReMeetTranscribe", "历史录音转写失败：${t.message}") }
                runCatching { orchestrator.releaseAll() }
                showToast("录音转写失败：${t.message ?: "未知错误"}")
            } finally {
                activeSessionId = null
                _state.update {
                    it.copy(
                        importing = false,
                        transcribingSessionId = null,
                        importName = null,
                        importDurationMs = 0L,
                    )
                }
            }
        }
    }

    private fun beginImport(picked: PickedAudio) {
        if (picked.pcm.isEmpty()) {
            showToast("音轨为空，无法导入")
            return
        }
        // 会议名统一为开始日期-时间（不再用导入音频的文件名）。
        val launch = buildSessionLaunch(null) ?: return
        val session = launch.session

        runCatching { services.audioPlaybackService.stop() }
        // 导入的录音同样落盘为 <sessionId>.wav：历史页可在 App 内回放 / 导出。
        runCatching { services.audioRecordingStore.saveImported(session.id, picked.pcm) }

        activeSessionId = session.id
        _state.update {
            it.copy(importing = true, importName = session.title, importDurationMs = picked.durationMs)
        }
        orchestrator.start(session, launch.asrSpec, launch.mtSpec, settings)

        scope.launch {
            try {
                var offset = 0
                // 每 25 秒音频一个背压窗口：窗口内帧投递完后用 syncFrames 等 ASR 追平，
                // 防止无界 Channel 在长录音下堆积过多帧导致内存膨胀。
                val batchSamples = 25_000 / 20 * FRAME_SAMPLES
                var failed = false
                while (offset < picked.pcm.size) {
                    val end = minOf(offset + batchSamples, picked.pcm.size)
                    var i = offset
                    while (i < end) {
                        val j = minOf(i + FRAME_SAMPLES, end)
                        orchestrator.onAudioFrame(picked.pcm.copyOfRange(i, j))
                        i = j
                    }
                    offset = end
                    orchestrator.syncFrames()
                    if (_state.value.meeting.phase == SessionPhase.ERROR) {
                        failed = true
                        break
                    }
                }
                if (failed) {
                    _state.update { it.copy(importing = false, importName = null, importDurationMs = 0L) }
                    activeSessionId = null
                    runCatching { orchestrator.releaseAll() }
                    showToast("导入转写失败：语音模型无法加载")
                } else {
                    stopMeeting()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                runCatching { services.log("ReMeetImport", "导入转写失败：${t.message}") }
                _state.update { it.copy(importing = false, importName = null, importDurationMs = 0L) }
                activeSessionId = null
                runCatching { orchestrator.releaseAll() }
                showToast("导入转写失败：${t.message ?: "未知错误"}")
            }
        }
    }

    private data class SessionLaunch(
        val session: MeetingSession,
        val asrSpec: ModelSpec?,
        val mtSpec: ModelSpec?,
        val recordingOnly: Boolean,
    )

    /** 校验就绪状态、构造会话与模型规格；不启动编排器 / 采集（由调用方决定）。 */
    private fun buildSessionLaunch(title: String?, allowRecordingOnly: Boolean = false): SessionLaunch? {
        val s = _state.value
        if (isSessionActive(s.meeting.phase) || s.stopping) return null
        val readiness = s.readiness
        val asr = readiness.asr
        val asrPath = if (readiness.readyForMeeting && asr != null) {
            modelStore.installedPath(asr)
        } else {
            null
        }
        var asrSpec: ModelSpec? = null
        var mtSpec: ModelSpec? = null
        var recordingOnly = false
        if (readiness.readyForMeeting && asr != null && asrPath != null) {
            // 翻译为可选步骤：只要翻译模型就绪就准备 MT 规格，
            // 使"翻译当前段落"可按需触发；自动翻译仍由 settings.translationEnabled 控制。
            val mtDescriptor: ModelDescriptor? =
                if (readiness.translationReady) readiness.translation else null
            val mtPath = mtDescriptor?.let { modelStore.installedPath(it) }
            val threads = MemoryPolicy.threadCount(settings.threadMode, profile)
            asrSpec = MemoryPolicy.asrSpec(asr, asrPath, threads)
            mtSpec = if (mtDescriptor != null && mtPath != null) {
                MemoryPolicy.translationSpec(mtDescriptor, mtPath, threads)
            } else {
                null
            }
        } else {
            if (!allowRecordingOnly) {
                if (!s.nativeInfo.asrAvailable) {
                    showToast("语音原生库不可用，无法开始转写")
                } else if (!readiness.asrInstalled) {
                    showToast("请先在模型管理中下载或导入语音模型")
                } else {
                    showToast("语音模型文件缺失，请重新校验模型")
                    recomputeReadiness()
                }
                return null
            }
            // 模型未就绪：仅录音模式（不加载 ASR/MT，只在本地保存 WAV）。
            recordingOnly = true
        }

        val now = services.clock()
        val session = MeetingSession(
            id = "mtg-$now-${Random.nextInt(1000, 9999)}",
            // 会议名一律取会议开始的本地日期-时间（不再用 "会议 01" 或导入文件名）。
            title = localMeetingTitle(now),
            startedAtMs = now,
            targetLanguage = settings.targetLanguage,
            status = SessionStatus.ACTIVE,
        )
        return SessionLaunch(
            session = session,
            asrSpec = asrSpec,
            mtSpec = mtSpec,
            recordingOnly = recordingOnly,
        )
    }

    override fun pauseMeeting() {
        orchestrator.pause()
    }

    override fun resumeMeeting() {
        orchestrator.resume()
    }

    override fun stopMeeting() {
        // 防重复触发：收尾期间再次点击直接忽略。
        if (!stopInProgress.compareAndSet(expect = false, update = true)) return
        val sessionId = activeSessionId
        val wasImporting = _state.value.importing
        val importDurationMs = _state.value.importDurationMs
        _state.update { it.copy(stopping = true) }
        // 停止采集（join 采集线程）、WAV 收尾（fsync）与最终转写/翻译都是耗时阻塞操作，
        // 必须放到后台协程，否则在主线程点「结束并保存」会卡死 / ANR。
        scope.launch {
            try {
                services.audioCapture.stop()
                runCatching { services.sessionKeepAlive.stop() }
                val completedRecording = runCatching { services.audioRecordingStore.finish() }.getOrNull()
                // 导入模式没有实时采集：录音已通过 saveImported 写好，按其路径补齐 audioFileName。
                val audioPath = completedRecording
                    ?: if (wasImporting && sessionId != null) {
                        runCatching { services.audioRecordingStore.path(sessionId) }.getOrNull()
                    } else {
                        null
                    }
                val finished = runCatching { orchestrator.stop() }.getOrNull()
                if (finished != null) {
                    // 导入录音的「会议时长」以音频时长为准，而不是转写耗时。
                    val timed = if (wasImporting && importDurationMs > 0L) {
                        finished.copy(endedAtMs = finished.startedAtMs + importDurationMs)
                    } else {
                        finished
                    }
                    // 录音文件名由平台层按 sessionId 命名，这里只保存相对文件名，
                    // 实际路径由 AudioRecordingStore.path(sessionId) 解析，避免绑定绝对目录。
                    val withAudio = if (audioPath != null && sessionId != null) {
                        timed.copy(audioFileName = "$sessionId.wav")
                    } else {
                        timed
                    }
                    runCatching { services.sessionStore.save(withAudio) }
                    activeSessionId = null
                    if (wasImporting) {
                        _state.update { it.copy(importing = false, importName = null, importDurationMs = 0L) }
                    }
                    reloadSessions()
                    showToast(if (wasImporting) "导入完成，已生成会议记录" else "会议已保存")

                    // 会议结束且转写全部落盘后，按需触发订正（后台串行执行）。
                    if (settings.correctionEnabled && withAudio.segments.isNotEmpty()) {
                        requestCorrection(withAudio.id, manual = false)
                    }
                } else if (wasImporting) {
                    _state.update { it.copy(importing = false, importName = null, importDurationMs = 0L) }
                }
            } finally {
                _state.update { it.copy(stopping = false) }
                stopInProgress.value = false
            }
        }
    }

    override fun toggleTranslation(enabled: Boolean) {
        val updated = settings.copy(translationEnabled = enabled)
        persistSettings(updated)
        _state.update { it.copy(meeting = it.meeting.copy(translationEnabled = enabled)) }
        if (isSessionActive(_state.value.meeting.phase)) {
            orchestrator.setTranslationEnabled(enabled && _state.value.readiness.translationReady)
        }
        if (enabled && !_state.value.readiness.translationReady) {
            showToast("尚未安装翻译模型，仅可进行转写")
        }
    }

    override fun setTargetLanguage(code: String) {
        val updated = settings.copy(targetLanguage = code)
        persistSettings(updated)
        _state.update { it.copy(meeting = it.meeting.copy(translationTarget = code)) }
        if (isSessionActive(_state.value.meeting.phase)) {
            orchestrator.setTargetLanguage(code)
        }
    }

    override fun requestTranslateNow() {
        if (!isSessionActive(_state.value.meeting.phase)) {
            showToast("请先开始会议")
            return
        }
        orchestrator.requestTranslateNow()
    }

    // ---------------------------------------------------------------------
    // 订正与导出
    // ---------------------------------------------------------------------

    /**
     * 对一场已保存的会议执行订正：加载订正模型 → 推理 → 按行对齐回写 → 持久化。
     *
     * - 用 [correctionMutex] 串行化，避免并发加载 4B 模型造成 OOM；
     * - 订正模型在整场会议结束、ASR/MT 均已释放后才加载；
     * - 失败时保留原文，状态置为 FAILED，用户可在历史页手动重试。
     */
    private fun requestCorrection(sessionId: String, manual: Boolean) {
        scope.launch {
            correctionMutex.withLock {
                val readiness = _state.value.readiness
                val correction = readiness.correction
                if (correction == null || !readiness.correctionReady) {
                    _state.update { it.copy(toast = "订正模型未就绪：请在模型管理中安装订正模型") }
                    return@withLock
                }
                val path = modelStore.installedPath(correction)
                if (path == null) {
                    _state.update { it.copy(toast = "订正模型文件缺失，请重新校验") }
                    return@withLock
                }
                val session = services.sessionStore.loadAll().firstOrNull { it.id == sessionId }
                if (session == null || session.segments.isEmpty()) {
                    if (manual) _state.update { it.copy(toast = "会议没有可订正的转写内容") }
                    return@withLock
                }

                // 更新为 RUNNING（内存 + 磁盘）
                markCorrection(session, CorrectionState.RUNNING, null, null)
                _state.update { it.copy(correctionStatus = "正在订正会议记录（本地模型）…") }

                val threads = MemoryPolicy.threadCount(settings.threadMode, profile)
                val spec = MemoryPolicy.correctionSpec(correction, path, threads)
                val succeed: Boolean = try {
                    correctionEngine.load(spec)
                    val input = buildCorrectionInput(session)
                    val raw = correctionEngine.correctTranscript(input)
                    // 不仅看「至少有一行」：模型必须保留原文每一个编号，且每个 [时间] 都不变。
                    val validation = CorrectionAlign.validate(raw, input)
                    if (!validation.complete) {
                        throw IllegalStateException("订正结果未通过编号行与时间轴校验，未写入会议记录")
                    }
                    val aligned = validation.lines
                    // 输入按 sequence 排序编号，回写也必须用同一顺序，避免旧数据乱序时错配。
                    val correctedSegments = session.segments.sortedBy { it.sequence }.mapIndexed { index, seg ->
                        val line = aligned.getOrNull(index)
                        if (line.isNullOrEmpty()) seg else seg.copy(correctedText = line)
                    }
                    val finalText = correctedSegments.joinToString("\n") { s ->
                        s.correctedText?.takeIf { it.isNotBlank() } ?: s.text
                    }
                    val updated = session.copy(
                        segments = correctedSegments,
                        correctedText = finalText,
                        correctionState = CorrectionState.DONE,
                    )
                    runCatching { services.sessionStore.save(updated) }
                    reloadSessions()
                    _state.update { it.copy(toast = "会议记录已订正") }
                    true
                } catch (t: Throwable) {
                    val detail = t.message?.trim().orEmpty()
                    val message = when {
                        detail.isEmpty() -> "订正失败：未知错误"
                        detail.startsWith("订正") -> detail
                        else -> "订正失败：$detail"
                    }
                    runCatching { services.log("ReMeetApp", message) }
                    _state.update { it.copy(toast = message) }
                    false
                } finally {
                    runCatching { correctionEngine.release() }
                }
                if (!succeed) {
                    markCorrection(session, CorrectionState.FAILED, null, null)
                }
                _state.update { it.copy(correctionStatus = null) }
            }
        }
    }

    /** 构造订正输入：编号 + 相对时间轴 + 原文，逐行喂给模型。 */
    private fun buildCorrectionInput(session: MeetingSession): String =
        session.segments
            .sortedBy { it.sequence }
            .mapIndexed { index, seg ->
                val offset = cn.helilab.remeet.shared.ui.components.relativeOffsetMs(
                    seg.startMs,
                    session.startedAtMs,
                )
                "${index + 1} [${TranscriptExport.formatClock(offset)}] ${seg.text.trim()}"
            }
            .joinToString("\n")

    /** 更新会议订正状态到存储与 UI（不改变 segments）。 */
    private suspend fun markCorrection(
        session: MeetingSession,
        state: CorrectionState,
        text: String?,
        @Suppress("UNUSED_PARAMETER") error: String?,
    ) {
        val updated = session.copy(correctionState = state, correctedText = text ?: session.correctedText)
        runCatching { services.sessionStore.save(updated) }
        _state.update { s ->
            s.copy(sessions = s.sessions.map { if (it.id == session.id) updated else it })
        }
    }

    override fun correctSession(sessionId: String) {
        requestCorrection(sessionId, manual = true)
    }

    /**
     * 把逐句订正稿写回正式转写正文并持久化，解决「订正只在 correctedText 对照里、
     * 重启后主记录仍是原文」的问题。用户明确点「保存替换原文」后才执行，避免静默丢原文。
     */
    override fun applyCorrectionToTranscript(sessionId: String) {
        scope.launch {
            val session = services.sessionStore.loadAll().firstOrNull { it.id == sessionId }
            if (session == null) {
                showToast("会议不存在")
                return@launch
            }
            val ordered = session.segments.sortedBy { it.sequence }
            var changed = false
            val replacedSegments = ordered.map { segment ->
                val corrected = segment.correctedText?.takeIf {
                    it.isNotBlank() && it != segment.text
                }
                if (corrected != null) {
                    changed = true
                    segment.copy(text = corrected)
                } else {
                    segment
                }
            }
            if (!changed) {
                showToast("没有可替换原文的订正内容")
                return@launch
            }
            val updated = session.copy(
                segments = replacedSegments,
                correctedText = replacedSegments.joinToString("\n") { it.text },
                correctionState = CorrectionState.DONE,
            )
            runCatching { services.sessionStore.save(updated) }
                .onFailure {
                    showToast("保存替换失败：${it.message ?: "未知错误"}")
                    return@launch
                }
            _state.update { s ->
                s.copy(sessions = s.sessions.map { if (it.id == session.id) updated else it })
            }
            reloadSessions()
            showToast("已用订正稿替换原文")
        }
    }

    override fun exportTranscript(sessionId: String, format: String, includeTranslation: Boolean) {
        scope.launch {
            val session = services.sessionStore.loadAll().firstOrNull { it.id == sessionId }
            if (session == null) {
                showToast("会议不存在")
                return@launch
            }
            val exportFormat = runCatching { TranscriptExport.Format.valueOf(format.uppercase()) }
                .getOrDefault(TranscriptExport.Format.SRT)
            val options = TranscriptExport.Options(
                format = exportFormat,
                textSource = TranscriptExport.TextSource.CORRECTED,
                includeTranslation = includeTranslation,
            )
            val content = TranscriptExport.export(session, options)
            val fileName = TranscriptExport.fileName(session, exportFormat)
            val path = runCatching { services.fileExportService.writeText(fileName, content) }.getOrNull()
            if (path == null) {
                showToast("导出失败：无法写入文件")
                return@launch
            }
            showToast("已导出：${fileName}")
            runCatching { services.fileExportService.share(path, exportFormat.mimeType) }
        }
    }

    override fun exportRecording(sessionId: String) {
        scope.launch {
            val session = services.sessionStore.loadAll().firstOrNull { it.id == sessionId }
            if (session == null || session.audioFileName == null) {
                showToast("这场会议没有录音")
                return@launch
            }
            val source = services.audioRecordingStore.path(sessionId)
            if (source == null) {
                showToast("录音文件不存在或已被清理")
                return@launch
            }
            val targetName = TranscriptExport.fileName(session, TranscriptExport.Format.SRT)
                .removeSuffix(".srt") + ".wav"
            val path = runCatching { services.fileExportService.copyFile(source, targetName) }.getOrNull()
            if (path == null) {
                showToast("导出录音失败")
                return@launch
            }
            showToast("已导出录音：$targetName")
            runCatching { services.fileExportService.share(path, "audio/wav") }
        }
    }

    override fun exportTranscriptToDocument(
        sessionId: String,
        format: String,
        includeTranslation: Boolean,
        overwriteExisting: Boolean,
    ) {
        val session = _state.value.sessions.firstOrNull { it.id == sessionId }
        if (session == null) {
            showToast("会议不存在")
            return
        }
        val exportFormat = runCatching { TranscriptExport.Format.valueOf(format.uppercase()) }
            .getOrDefault(TranscriptExport.Format.SRT)
        val content = TranscriptExport.export(
            session,
            TranscriptExport.Options(
                format = exportFormat,
                textSource = TranscriptExport.TextSource.CORRECTED,
                includeTranslation = includeTranslation,
            ),
        )
        val fileName = TranscriptExport.fileName(session, exportFormat)
        services.documentExportService.saveText(
            fileName,
            exportFormat.mimeType,
            content,
            overwriteExisting,
        ) { ok ->
            showToast(
                when {
                    ok && overwriteExisting -> "已替换文档：$fileName"
                    ok -> "已保存文档：$fileName"
                    overwriteExisting -> "未替换文档（已取消或目标文件不可写）"
                    else -> "未保存文档（已取消或写入失败）"
                },
            )
        }
    }

    override fun exportRecordingToDocument(sessionId: String, overwriteExisting: Boolean) {
        val session = _state.value.sessions.firstOrNull { it.id == sessionId }
        if (session == null || session.audioFileName == null) {
            showToast("这场会议没有录音")
            return
        }
        val source = services.audioRecordingStore.path(sessionId)
        if (source == null) {
            showToast("录音文件不存在或已被清理")
            return
        }
        val targetName = TranscriptExport.fileName(session, TranscriptExport.Format.SRT)
            .removeSuffix(".srt") + ".wav"
        services.documentExportService.saveFile(
            targetName,
            "audio/wav",
            source,
            overwriteExisting,
        ) { ok ->
            showToast(
                when {
                    ok && overwriteExisting -> "已替换录音：$targetName"
                    ok -> "已保存录音：$targetName"
                    overwriteExisting -> "未替换录音（已取消或目标文件不可写）"
                    else -> "未保存录音（已取消或写入失败）"
                },
            )
        }
    }

    // ---------------------------------------------------------------------
    // 设置
    // ---------------------------------------------------------------------

    override fun updateThreadMode(mode: ThreadMode) {
        persistSettings(settings.copy(threadMode = mode))
        if (isSessionActive(_state.value.meeting.phase)) {
            showToast("线程模式将在下次会议生效")
        }
    }

    override fun updateThemeMode(mode: ThemeMode) {
        persistSettings(settings.copy(themeMode = mode))
    }

    override fun updateAsrQuantization(quantization: String) {
        // 显式切换量化档时清掉卡片上的「选用」覆盖，避免设置页选项被旧选用静默忽略
        persistSettings(settings.copy(asrQuantization = quantization, selectedAsrModelId = null))
        recomputeReadiness()
        val effective = _state.value.readiness.asr
        if (effective != null && effective.quantization != quantization) {
            showToast("当前设备内存不足，已回退到 ${effective.displayName}")
        }
    }

    override fun updateTranslationPreference(preference: TranslationModelPreference) {
        persistSettings(settings.copy(translationPreference = preference, selectedTranslationModelId = null))
        recomputeReadiness()
        val effective = _state.value.readiness.translation
        if (preference == TranslationModelPreference.MT_7B && effective != null &&
            effective.id != ModelCatalog.MT_7B_Q4_K_M.id
        ) {
            showToast("未使用 Hy-MT3-7B（未安装或内存不足），实际使用 ${effective.displayName}")
        }
    }

    override fun updateAudioInput(input: AudioInputPreference) {
        persistSettings(settings.copy(audioInput = input))
    }

    override fun updateAutoTranslateOnSilence(enabled: Boolean) {
        persistSettings(settings.copy(autoTranslateOnSilence = enabled))
    }

    override fun updateAutoTranslationWindow(enabled: Boolean) {
        persistSettings(settings.copy(autoTranslationWindow = enabled))
    }

    override fun updateCorrectionEnabled(enabled: Boolean) {
        persistSettings(settings.copy(correctionEnabled = enabled))
    }

    override fun updateKeepAudioRecording(enabled: Boolean) {
        persistSettings(settings.copy(keepAudioRecording = enabled))
    }

    // ---------------------------------------------------------------------
    // 模型管理
    // ---------------------------------------------------------------------

    override fun refreshModels() {
        scope.launch {
            runCatching { modelStore.refresh(allModels()) }
            recomputeReadiness()
            showToast("模型列表已刷新")
        }
    }

    override fun downloadModel(modelId: String) {
        val descriptor = descriptorById(modelId) ?: return
        scope.launch {
            showToast("开始下载 ${descriptor.displayName}")
            val result = runCatching { modelStore.download(descriptor) }.getOrElse { Result.failure(it) }
            if (result.isSuccess) {
                backfillCustomModelSize(descriptor)
            }
            recomputeReadiness()
            if (result.isSuccess) {
                showToast("${descriptor.displayName} 下载完成")
            } else {
                val msg = result.exceptionOrNull()?.message ?: "未知错误"
                if (msg.contains("取消")) {
                    showToast("已取消下载")
                } else {
                    showToast("下载失败：$msg")
                }
            }
        }
    }

    override fun cancelDownload(modelId: String) {
        val descriptor = descriptorById(modelId) ?: return
        scope.launch {
            runCatching { modelStore.cancelDownload(descriptor) }
            recomputeReadiness()
            showToast("已取消下载")
        }
    }

    override fun verifyModel(modelId: String) {
        val descriptor = descriptorById(modelId) ?: return
        scope.launch {
            showToast("正在校验 ${descriptor.displayName} …")
            val ok = runCatching { modelStore.verify(descriptor) }.getOrDefault(false)
            recomputeReadiness()
            showToast(if (ok) "${descriptor.displayName} 校验通过" else "${descriptor.displayName} 校验失败")
        }
    }

    override fun deleteModel(modelId: String) {
        val descriptor = descriptorById(modelId) ?: return
        scope.launch {
            runCatching { modelStore.delete(descriptor) }
            if (descriptor.custom) removeCustomModel(modelId)
            recomputeReadiness()
            showToast("已删除 ${descriptor.displayName}")
        }
    }

    override fun importModel(modelId: String, sourcePath: String) {
        val descriptor = descriptorById(modelId) ?: return
        val trimmed = sourcePath.trim()
        if (trimmed.isEmpty()) {
            showToast("请输入模型文件的绝对路径")
            return
        }
        scope.launch {
            showToast("正在导入 ${descriptor.displayName} …")
            val result = runCatching { modelStore.importFromPath(descriptor, trimmed) }.getOrElse { Result.failure(it) }
            if (result.isSuccess) {
                backfillCustomModelSize(descriptor)
            }
            recomputeReadiness()
            if (result.isSuccess) {
                showToast("${descriptor.displayName} 导入成功")
            } else {
                showToast("导入失败：${result.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    override fun importModelFromUrl(
        url: String,
        family: ModelFamily,
        displayName: String?,
        sha256: String?,
    ) {
        val trimmedUrl = url.trim()
        if (!trimmedUrl.startsWith("http://", ignoreCase = true) &&
            !trimmedUrl.startsWith("https://", ignoreCase = true)
        ) {
            showToast("请输入以 http:// 或 https:// 开头的下载地址")
            return
        }
        val fileName = ModelCatalog.deriveGgufFileName(trimmedUrl)
        if (fileName == null) {
            showToast("仅支持 .gguf 模型文件地址（文件名需以 .gguf 结尾）")
            return
        }
        val descriptor = registerCustomModel(
            family = family,
            displayName = displayName,
            fileName = fileName,
            sha256 = sha256,
            downloadUrl = trimmedUrl,
            sourceLabel = "通过 URL 导入",
        ) ?: return
        downloadModel(descriptor.id)
    }

    override fun pickAndImportLocalModel(
        family: ModelFamily,
        displayName: String?,
        sha256: String?,
    ) {
        val started = services.modelFilePicker.pickGguf { picked ->
            if (picked == null) {
                showToast("未选择模型文件")
                return@pickGguf
            }
            importPickedLocalModel(picked, family, displayName, sha256)
        }
        if (!started) showToast("无法打开系统文件选择器")
    }

    /** 本地文件选择完成 → 校验名称/哈希 → 注册到对应槽位 → 流式复制导入。 */
    private fun importPickedLocalModel(
        picked: PickedModelFile,
        family: ModelFamily,
        displayName: String?,
        sha256: String?,
    ) {
        val rawName = picked.displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val fileName = rawName.map { ch ->
            if (ch in "\\/:*?\"<>|" || ch.code < 0x20) '_' else ch
        }.joinToString("")
        if (!fileName.endsWith(".gguf", ignoreCase = true)) {
            showToast("仅支持 .gguf 模型文件")
            return
        }
        val descriptor = registerCustomModel(
            family = family,
            displayName = displayName,
            fileName = fileName,
            sha256 = sha256,
            downloadUrl = "",
            sourceLabel = "本地文件导入",
        ) ?: return
        scope.launch {
            showToast("正在导入 ${descriptor.displayName} …")
            val result = runCatching { modelStore.importFromPath(descriptor, picked.uri) }
                .getOrElse { Result.failure(it) }
            if (result.isSuccess) {
                backfillCustomModelSize(descriptor)
                recomputeReadiness()
                showToast("${descriptor.displayName} 导入成功")
            } else {
                // 本地导入失败：撤销刚注册的条目，避免留下无下载地址的失效卡片
                removeCustomModel(descriptor.id)
                recomputeReadiness()
                showToast("导入失败：${result.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    /**
     * 校验并注册一个自定义模型（URL 导入与本地导入共用）。
     * 校验失败时 toast 提示并返回 null。
     */
    private fun registerCustomModel(
        family: ModelFamily,
        displayName: String?,
        fileName: String,
        sha256: String?,
        downloadUrl: String,
        sourceLabel: String,
    ): ModelDescriptor? {
        val sha = sha256?.trim().orEmpty()
        if (sha.isNotEmpty() && (sha.length != 64 || sha.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' })) {
            showToast("SHA-256 应为 64 位十六进制字符串")
            return null
        }
        val conflict = allModels().firstOrNull { it.fileName.equals(fileName, ignoreCase = true) }
        if (conflict != null) {
            showToast("同名模型文件已存在：${conflict.displayName}")
            return null
        }
        val familyLabel = when (family) {
            ModelFamily.ASR -> "语音转写"
            ModelFamily.MT -> "本地翻译"
            ModelFamily.CORRECTION -> "会议订正"
        }
        val baseName = if (fileName.endsWith(".gguf", ignoreCase = true)) fileName.dropLast(5) else fileName
        val (minRam, estimated) = ModelCatalog.defaultRamMbFor(family)
        val descriptor = ModelDescriptor(
            id = "custom-${family.name.lowercase()}-${services.clock()}",
            family = family,
            displayName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: baseName,
            fileName = fileName,
            quantization = ModelCatalog.deriveQuantization(fileName),
            sizeBytes = 0L,
            sha256 = sha,
            downloadUrl = downloadUrl,
            mirrorUrl = null,
            minRamMb = minRam,
            estimatedRamMb = estimated,
            notes = "$sourceLabel · ${familyLabel}槽位" +
                if (sha.isNotEmpty()) " · 已填写 SHA-256" else " · 未校验哈希",
            custom = true,
        )
        customModels = customModels + descriptor
        persistSettings(settings.copy(customModels = customModels))
        _state.update { it.copy(customModels = customModels) }
        observeModelState(descriptor)
        recomputeReadiness()
        return descriptor
    }

    /** 移除自定义模型注册（并清理指向它的选用记录）。 */
    private fun removeCustomModel(modelId: String) {
        customModels = customModels.filterNot { it.id == modelId }
        val next = settings.copy(
            customModels = customModels,
            selectedAsrModelId = settings.selectedAsrModelId?.takeIf { it != modelId },
            selectedTranslationModelId = settings.selectedTranslationModelId?.takeIf { it != modelId },
            selectedCorrectionModelId = settings.selectedCorrectionModelId?.takeIf { it != modelId },
        )
        persistSettings(next)
        _state.update { it.copy(customModels = customModels) }
    }

    override fun selectModel(modelId: String) {
        val model = allModels().firstOrNull { it.id == modelId } ?: return
        if (modelStore.installedPath(model) == null) {
            showToast("请先下载或导入该模型")
            return
        }
        if (model.minRamMb > profile.totalRamMb) {
            showToast("设备内存不足，无法选用（建议 ≥ ${model.minRamMb / 1024} GB 内存）")
            return
        }
        val next = when (model.family) {
            ModelFamily.ASR -> settings.copy(selectedAsrModelId = model.id)
            ModelFamily.MT -> settings.copy(selectedTranslationModelId = model.id)
            ModelFamily.CORRECTION -> settings.copy(selectedCorrectionModelId = model.id)
        }
        persistSettings(next)
        recomputeReadiness()
        showToast("已选用 ${model.displayName}")
    }

    // ---------------------------------------------------------------------
    // 历史
    // ---------------------------------------------------------------------

    override fun togglePlayback(sessionId: String) {
        val playback = _state.value.playback
        if (playback.sessionId == sessionId) {
            if (playback.isPlaying) {
                services.audioPlaybackService.pause()
                return
            }
            // 已加载同一场录音：从当前位置继续；播放到末尾则重新开始。
            val atEnd = playback.durationMs > 0L && playback.positionMs >= playback.durationMs - 250L
            if (!atEnd) {
                services.audioPlaybackService.resume()
                return
            }
        }
        val session = _state.value.sessions.firstOrNull { it.id == sessionId }
        if (session == null) {
            showToast("会议不存在")
            return
        }
        if (session.audioFileName == null) {
            showToast("这场会议没有录音")
            return
        }
        val path = services.audioRecordingStore.path(sessionId)
        if (path == null) {
            showToast("录音文件不存在或已被清理")
            return
        }
        services.audioPlaybackService.play(sessionId, path, session.durationMs)
    }

    override fun seekPlayback(positionMs: Long) {
        if (_state.value.playback.sessionId == null) return
        services.audioPlaybackService.seekTo(positionMs)
    }

    override fun stopPlayback() {
        services.audioPlaybackService.stop()
    }

    override fun deleteSession(sessionId: String) {
        if (_state.value.playback.sessionId == sessionId) {
            services.audioPlaybackService.stop()
        }
        scope.launch {
            runCatching { services.sessionStore.delete(sessionId) }
            runCatching { services.audioRecordingStore.delete(sessionId) }
            _state.update { s ->
                s.copy(
                    sessions = s.sessions.filterNot { it.id == sessionId },
                    selectedSessionId = if (s.selectedSessionId == sessionId) null else s.selectedSessionId,
                )
            }
            showToast("已删除会议记录")
        }
    }

    // ---------------------------------------------------------------------
    // 消息
    // ---------------------------------------------------------------------

    override fun dismissMessage() {
        _state.update { it.copy(toast = null) }
    }

    private companion object {
        /** 一帧 20 ms 的 16 kHz PCM16 采样数。 */
        const val FRAME_SAMPLES = 320
    }
}
