package cn.helilab.remeet.shared.session

import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.MeetingUiState
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import cn.helilab.remeet.shared.inference.ModelSpec
import kotlinx.coroutines.flow.StateFlow

/**
 * 会议会话编排器契约（实现位于 `cn.helilab.remeet.shared.session.MeetingOrchestrator`）。
 *
 * 职责：
 *  - 把采集线程送来的 PCM 帧送入 SpeechChunker（VAD + 分块）；
 *  - 逐块调用 ASR，产生 TranscriptSegment 并更新 [state]；
 *  - 依据 TranslationTriggerPolicy 与 SSE 模式（切换 / 双常驻）触发翻译窗口；
 *  - 手机端切换协议由 ModelLifecycleManager 完成：释放 ASR → 加载 MT → 翻译 → 释放 MT → 重载 ASR；
 *  - 窗口期间继续缓冲 PCM（保留音频不丢句），恢复后补转写；
 *  - 响应内存压力：释放翻译引擎 / KV cache，暂停翻译；
 *  - 翻译窗口不阻塞 UI 线程（所有 native 调用在后台调度器上串行执行）。
 */
interface MeetingOrchestratorApi {
    val state: StateFlow<MeetingUiState>

    /**
     * 开始一次会议会话。会话中应尽快加载 ASR（若引擎尚未加载）。
     * [asrSpec] 为 null 时进入仅录音模式：不加载模型、不转写，只维护录音状态与时长/电平。
     */
    fun start(
        session: MeetingSession,
        asrSpec: ModelSpec?,
        mtSpec: ModelSpec?,
        settings: AppSettings,
    )

    /** 采集线程回调：一帧 16 kHz 单声道 PCM（约 320 samples）。线程安全、非挂起、不得阻塞。 */
    fun onAudioFrame(frame: ShortArray)

    /**
     * 导入录音模式的背压屏障：挂起直到此前 [onAudioFrame] 投递的帧全部完成
     * VAD 分块与 ASR 转写。若会话已停止 / 出错则立即返回。
     */
    suspend fun syncFrames()

    fun pause()

    fun resume()

    /** 结束会话：刷出剩余音频、保存最终 segments 并返回完整 session。 */
    suspend fun stop(): MeetingSession?

    /** 手动触发翻译当前未翻译段落（进入翻译窗口）。 */
    fun requestTranslateNow()

    fun setTranslationEnabled(enabled: Boolean)

    fun setTargetLanguage(languageCode: String)

    /** `onTrimMemory` 转发。 */
    suspend fun onMemoryPressure(level: MemoryPressureLevel)

    /** 释放全部引擎（退出 / onDestroy）。 */
    suspend fun releaseAll()
}
