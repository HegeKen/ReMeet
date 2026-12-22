package com.remeet.shared.domain

import com.remeet.shared.model.ModelDescriptor
import com.remeet.shared.model.ModelInstallState
import com.remeet.shared.platform.NativeLibraryInfo

/** 会话运行态（由会议编排器维护并暴露给 UI）。 */
data class MeetingUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val statusMessage: String = "",
    val sessionId: String? = null,
    val sessionTitle: String = "",
    val startedAtMs: Long? = null,
    val segments: List<TranscriptSegment> = emptyList(),
    val translationTarget: String = "en",
    val translationEnabled: Boolean = true,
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
    val correction: com.remeet.shared.model.ModelDescriptor? = null,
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
    /** 导出转写内容（SRT / VTT / TXT）；导出后展示路径并尝试系统分享。 */
    fun exportTranscript(sessionId: String, format: String, includeTranslation: Boolean = false)
    /** 导出会议录音 WAV。 */
    fun exportRecording(sessionId: String)

    // ---- 模型管理 ----
    fun refreshModels()
    fun downloadModel(modelId: String)
    fun cancelDownload(modelId: String)
    fun verifyModel(modelId: String)
    fun deleteModel(modelId: String)
    fun importModel(modelId: String, sourcePath: String)

    // ---- 历史 ----
    fun deleteSession(sessionId: String)

    // ---- 消息 ----
    fun dismissMessage()
}
