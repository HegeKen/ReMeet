package cn.helilab.remeet.shared.domain

import cn.helilab.remeet.shared.model.ModelDescriptor
import cn.helilab.remeet.shared.model.ModelFamily
import cn.helilab.remeet.shared.model.ModelInstallState
import cn.helilab.remeet.shared.platform.AudioPlaybackState
import cn.helilab.remeet.shared.platform.NativeLibraryInfo

/** 会话运行态（由会议编排器维护并暴露给 UI）。 */
data class MeetingUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val statusMessage: String = "",
    val sessionId: String? = null,
    val sessionTitle: String = "",
    val startedAtMs: Long? = null,
    /** 本次会话已录制时长（ms）；暂停/结束后冻结或归零，由编排器按实际录音时间更新。 */
    val elapsedMs: Long = 0L,
    val segments: List<TranscriptSegment> = emptyList(),
    val translationTarget: String = "en",
    val translationEnabled: Boolean = false,
    val isRecording: Boolean = false,
    val audioLevel: Float = 0f,
    val partialText: String? = null,
    val errorMessage: String? = null,
    val engineMode: EngineMode = EngineMode.UNKNOWN,
    val memoryWarning: String? = null,
)

/** 应用顶层页面。 */
enum class AppScreen { MEETING, HISTORY, SETTINGS, MODELS }

/** 模型就绪状态：未就绪时不允许进入会议（文档 §7.4）。 */
data class ModelReadiness(
    val asr: ModelDescriptor? = null,
    val translation: ModelDescriptor? = null,
    val asrInstalled: Boolean = false,
    val translationInstalled: Boolean = false,
    val canCoReside: Boolean = false,
    val engineMode: EngineMode = EngineMode.UNKNOWN,
    val readyForMeeting: Boolean = false,
    val translationReady: Boolean = false,
    /** 订正模型是否已安装、原生库可用且设备内存足够。 */
    val correction: cn.helilab.remeet.shared.model.ModelDescriptor? = null,
    val correctionInstalled: Boolean = false,
    val correctionReady: Boolean = false,
)

/** 顶层 UI 状态（单一事实来源，由 AppController 维护）。 */
data class AppUiState(
    val screen: AppScreen = AppScreen.MEETING,
    val meeting: MeetingUiState = MeetingUiState(),
    val sessions: List<MeetingSession> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val models: Map<String, ModelInstallState> = emptyMap(),
    /** 用户通过 URL 导入的自定义模型（与 [models] 一样按 id 跟踪安装状态）。 */
    val customModels: List<ModelDescriptor> = emptyList(),
    val deviceProfile: DeviceProfile = DeviceProfile(totalRamMb = 0, availRamMb = 0),
    val readiness: ModelReadiness = ModelReadiness(),
    val selectedSessionId: String? = null,
    val nativeInfo: NativeLibraryInfo = NativeLibraryInfo(
        asrAvailable = true,
        mtAvailable = true,
        asrVersion = "",
        mtVersion = "",
    ),
    val memoryPressure: MemoryPressureLevel = MemoryPressureLevel.NONE,
    /** 订正进度提示（会议结束后台订正时展示）。 */
    val correctionStatus: String? = null,
    val toast: String? = null,
    val initializing: Boolean = true,
    /** 正在结束会议 / 导入并落盘保存（停止采集、收尾转写与 WAV、写入历史）。 */
    val stopping: Boolean = false,
    /** 正在从录音做语音转文字（导入音频生成新记录，或为历史录音补做转写）。 */
    val importing: Boolean = false,
    /** 非空表示正在为这场已有历史会议补做转写（而不是导入新文件）。 */
    val transcribingSessionId: String? = null,
    val importName: String? = null,
    val importDurationMs: Long = 0L,
    /** 历史页的应用内录音回放状态。 */
    val playback: AudioPlaybackState = AudioPlaybackState(),
)

/**
 * UI 可触发的全部动作。UI 层只依赖 [AppUiState] 与 [AppActions]，
 * 不直接触碰引擎、文件或 Android API。
 */
interface AppActions {
    // ---- 导航 ----
    fun navigate(screen: AppScreen)
    fun openSession(sessionId: String)
    fun closeSessionDetail()

    // ---- 会议 ----
    fun startMeeting(title: String? = null)
    /** 通过系统文档选择器导入一段会议录音，解码并本地转写生成一条会议记录。 */
    fun importMeeting()
    /** 对一场仅保存了录音的历史会议补做本地转写（模型就绪后可用）。 */
    fun transcribeSession(sessionId: String)
    fun pauseMeeting()
    fun resumeMeeting()
    fun stopMeeting()
    fun toggleTranslation(enabled: Boolean)
    fun setTargetLanguage(code: String)
    fun requestTranslateNow()

    // ---- 设置 ----
    fun updateThreadMode(mode: ThreadMode)
    fun updateThemeMode(mode: ThemeMode)
    fun updateAsrQuantization(quantization: String)
    fun updateTranslationPreference(preference: TranslationModelPreference)
    fun updateAudioInput(input: AudioInputPreference)
    fun updateAutoTranslateOnSilence(enabled: Boolean)
    fun updateAutoTranslationWindow(enabled: Boolean)
    fun updateCorrectionEnabled(enabled: Boolean)
    fun updateKeepAudioRecording(enabled: Boolean)

    // ---- 订正与导出 ----
    /** 手动对一场已结束的会议重新执行订正（自动订正失败时也可重试）。 */
    fun correctSession(sessionId: String)
    /**
     * 用已生成的订正稿替换应用内逐句正文并持久化（保存替换原文）。
     * 替换后 `text` 变为订正内容，重启仍保持；原 ASR 文本不再保留。
     */
    fun applyCorrectionToTranscript(sessionId: String)
    /** 导出转写内容（SRT / VTT / TXT）到应用外部私有目录，并走系统分享路径。 */
    fun exportTranscript(sessionId: String, format: String, includeTranslation: Boolean = false)
    /**
     * 通过系统文档选择器（SAF）导出转写内容。
     * [overwriteExisting] = true 时选择已有文档并覆盖写入（而不是生成 “(1)” 副本）。
     */
    fun exportTranscriptToDocument(
        sessionId: String,
        format: String,
        includeTranslation: Boolean = false,
        overwriteExisting: Boolean = false,
    )
    /** 导出会议录音 WAV 到应用外部私有目录，并走系统分享路径。 */
    fun exportRecording(sessionId: String)
    /** 通过系统文档选择器（SAF）导出会议录音；[overwriteExisting] 选择已有文件并覆盖。 */
    fun exportRecordingToDocument(sessionId: String, overwriteExisting: Boolean = false)

    // ---- 历史回放 ----
    /** 播放 / 暂停 / 从进度继续播放某场会议的录音。 */
    fun togglePlayback(sessionId: String)
    fun seekPlayback(positionMs: Long)
    fun stopPlayback()

    // ---- 模型管理 ----
    fun refreshModels()
    fun downloadModel(modelId: String)
    fun cancelDownload(modelId: String)
    fun verifyModel(modelId: String)
    fun deleteModel(modelId: String)
    fun importModel(modelId: String, sourcePath: String)
    /**
     * 通过 URL 导入其它 GGUF 大模型：下载到应用模型目录，并按 [family] 加入对应槽位
     * （语音转写 / 本地翻译 / 会议订正）供「选用」。
     * @param displayName 页面展示名（为空则取文件名）
     * @param sha256 可选的 SHA-256（为空则不做哈希校验）
     */
    fun importModelFromUrl(
        url: String,
        family: ModelFamily,
        displayName: String? = null,
        sha256: String? = null,
    )

    /**
     * 通用导入（本地文件）：弹出系统文件选择器挑选 `.gguf` 文件，复制到应用模型目录并按
     * [family] 加入对应槽位供「选用」。
     * @param displayName 页面展示名（为空则取文件名）
     * @param sha256 可选的 SHA-256（为空则不做哈希校验）
     */
    fun pickAndImportLocalModel(
        family: ModelFamily,
        displayName: String? = null,
        sha256: String? = null,
    )

    /** 选用某个已安装的模型（内置或自定义）作为其所属槽位当前使用的模型。 */
    fun selectModel(modelId: String)

    // ---- 历史 ----
    fun deleteSession(sessionId: String)

    // ---- 消息 ----
    fun dismissMessage()
}
