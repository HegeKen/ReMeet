package cn.helilab.remeet.shared.domain

import cn.helilab.remeet.shared.model.ModelDescriptor
import kotlinx.serialization.Serializable

/** 单条转写结果的翻译状态。 */
@Serializable
enum class TranslationState { NONE, PENDING, TRANSLATING, DONE, FAILED }

/** 会议记录订正状态（会议结束后由本地 LLM 对整个转写稿做一次订正）。 */
@Serializable
enum class CorrectionState { NONE, RUNNING, DONE, FAILED }

/** 会议转写片段：一块音频对应的最终转写结果（分块批处理，块级 final）。 */
@Serializable
data class TranscriptSegment(
    val id: String,
    val sessionId: String,
    val sequence: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val language: String? = null,
    val translation: String? = null,
    val translationState: TranslationState = TranslationState.NONE,
    val targetLanguage: String? = null,
    /** 订正后的文本；为空表示尚未订正或该句无需订正。原文始终保留在 [text]。 */
    val correctedText: String? = null,
)

@Serializable
enum class SessionStatus { ACTIVE, COMPLETED }

/** 一次完整会议。 */
@Serializable
data class MeetingSession(
    val id: String,
    val title: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val targetLanguage: String = "en",
    val segments: List<TranscriptSegment> = emptyList(),
    val status: SessionStatus = SessionStatus.ACTIVE,
    /** 会议录音（16 kHz / mono / PCM16 WAV）在应用私有目录中的文件名。 */
    val audioFileName: String? = null,
    /** 订正状态：会议结束后对整篇转写稿做一次本地 LLM 订正。 */
    val correctionState: CorrectionState = CorrectionState.NONE,
    /** 订正后整篇文稿；为空表示尚未生成。 */
    val correctedText: String? = null,
) {
    val durationMs: Long get() = (endedAtMs ?: startedAtMs) - startedAtMs
}

/** 会议会话的运行阶段（同时驱动 UI 状态提示）。 */
enum class SessionPhase {
    /** 模型未就绪：显示模型下载/校验入口，不进入会议。 */
    MODEL_NOT_READY,

    /** 空闲，可开始会议。 */
    IDLE,

    /** 正在加载 ASR 模型。 */
    LOADING_ASR,

    /** 正常采集 + 转写中（ASR 常驻）。 */
    LISTENING,

    /** 正在推理当前音频块。 */
    TRANSCRIBING,

    /** 翻译窗口：手机端释放 ASR → 加载 MT → 批量翻译 → 恢复 ASR。 */
    TRANSLATION_WINDOW,

    /** 翻译窗口结束，正在重新加载 ASR。 */
    RECOVERING_ASR,

    /** 用户暂停。 */
    PAUSED,

    ERROR,
}

/** 引擎部署形态：手机端切换协议 or 平板端双模型常驻；RECORDING_ONLY 表示未安装语音模型时的仅录音模式。 */
enum class EngineMode { UNKNOWN, CO_RESIDENT, SWITCHING, ASR_ONLY, RECORDING_ONLY }

/** 线程档位（文档 §4.2）：生成线程数。 */
@Serializable
enum class ThreadMode(val label: String) {
    POWER_SAVER("省电"),
    BALANCED("平衡"),
    PERFORMANCE("性能"),
}

/** 翻译模型偏好：AUTO 按设备内存自动选择（<7GB 总量默认 1.8B）。 */
@Serializable
enum class TranslationModelPreference(val label: String) {
    AUTO("自动"),
    MT_7B("Hy-MT3-7B"),
    MT_1_8B("Hy-MT3-1.8B"),
}

@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

@Serializable
enum class AudioInputPreference(val label: String) {
    MIC("麦克风"),
    VOICE_RECOGNITION("语音识别优化"),
    SYSTEM_PLAYBACK("系统内录"),
}

/** 应用设置（持久化在 settings.json）。 */
@Serializable
data class AppSettings(
    val targetLanguage: String = "en",
    /** 翻译为可选步骤：会议默认只做实时转写，用户按需开启翻译。 */
    val translationEnabled: Boolean = false,
    val threadMode: ThreadMode = ThreadMode.BALANCED,
    val asrQuantization: String = "Q4_K_M",
    val translationPreference: TranslationModelPreference = TranslationModelPreference.AUTO,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val audioInput: AudioInputPreference = AudioInputPreference.VOICE_RECOGNITION,
    val autoTranslateOnSilence: Boolean = true,
    val autoTranslationWindow: Boolean = true,
    /** 会议结束后自动用订正模型完善记录（需先安装订正模型）。 */
    val correctionEnabled: Boolean = true,
    /** 会议期间同时把采集到的 PCM 落盘为 WAV，供结束后导出录音。 */
    val keepAudioRecording: Boolean = true,
    /** 用户通过 URL 导入的自定义模型（按 [ModelDescriptor.family] 归属到对应槽位）。 */
    val customModels: List<ModelDescriptor> = emptyList(),
    /** 显式选用的模型 id（为空表示按设备内存 / 偏好自动选择）。 */
    val selectedAsrModelId: String? = null,
    val selectedTranslationModelId: String? = null,
    val selectedCorrectionModelId: String? = null,
)

/** 翻译目标语言（Hy-MT3 提示词使用英文语言名）。 */
data class LanguageOption(
    val code: String,
    val label: String,
    val promptName: String,
)

object SupportedLanguages {
    val targets: List<LanguageOption> = listOf(
        LanguageOption("en", "English", "English"),
        LanguageOption("zh-Hans", "简体中文", "Simplified Chinese"),
        LanguageOption("zh-Hant", "繁體中文", "Traditional Chinese"),
        LanguageOption("ja", "日本語", "Japanese"),
        LanguageOption("ko", "한국어", "Korean"),
        LanguageOption("fr", "Français", "French"),
        LanguageOption("de", "Deutsch", "German"),
        LanguageOption("es", "Español", "Spanish"),
        LanguageOption("ru", "Русский", "Russian"),
        LanguageOption("pt", "Português", "Portuguese"),
        LanguageOption("it", "Italiano", "Italian"),
        LanguageOption("ar", "العربية", "Arabic"),
        LanguageOption("th", "ไทย", "Thai"),
        LanguageOption("vi", "Tiếng Việt", "Vietnamese"),
    )

    fun byCode(code: String): LanguageOption = targets.firstOrNull { it.code == code } ?: targets.first()

    fun label(code: String): String = byCode(code).label

    fun promptName(code: String): String = byCode(code).promptName
}
