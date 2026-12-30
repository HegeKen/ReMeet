package cn.helilab.remeet.shared.session

import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.EngineMode
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import cn.helilab.remeet.shared.domain.SessionPhase
import cn.helilab.remeet.shared.domain.SessionStatus
import cn.helilab.remeet.shared.domain.TranslationState
import cn.helilab.remeet.shared.inference.AsrEngine
import cn.helilab.remeet.shared.inference.AsrResult
import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.inference.TranslationEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证会议编排器（文档 §5 / §6）的关键链路：
 *  - 音频帧经 VAD 分块 → ASR 转写 → 产出 TranscriptSegment；
 *  - 段进入 PENDING → 翻译窗口切换模型 → DONE；
 *  - 暂停 / 恢复与内存压力抑制翻译；
 *  - stop 落盘为 COMPLETED 会话并携带全部段。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MeetingOrchestratorTest {

    private val asrSpec = ModelSpec(modelId = "asr", path = "/data/asr.gguf")
    private val mtSpec = ModelSpec(modelId = "mt", path = "/data/mt.gguf")

    private class FakeAsr(var text: String = "你好，这是测试语音") : AsrEngine {
        private var loaded = false
        /** 接下来连续失败的转写次数（用于验证错误提示在下次成功时清除）。 */
        var failNext: Int = 0
        override val isLoaded: Boolean get() = loaded
        override suspend fun load(model: ModelSpec) { loaded = true }
        override suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult {
            if (failNext > 0) {
                failNext -= 1
                throw IllegalStateException("模拟转写失败")
            }
            return AsrResult(text, "zh", true)
        }
        override suspend fun release() { loaded = false }
    }

    private class FakeMt(var delayMs: Long = 0) : TranslationEngine {
        private var loaded = false
        override val isLoaded: Boolean get() = loaded
        override suspend fun load(model: ModelSpec) { loaded = true }
        override suspend fun translate(text: String, targetLang: String): String {
            if (delayMs > 0) delay(delayMs)
            return "hello translation"
        }
        override suspend fun release() { loaded = false }
    }

    private fun session(id: String = "s1") = MeetingSession(
        id = id,
        title = "测试会议",
        startedAtMs = 1_000L,
        targetLanguage = "en",
    )

    private fun fixture(
        scope: TestScope,
        coResident: Boolean = false,
        asr: FakeAsr = FakeAsr(),
        mt: FakeMt = FakeMt(),
    ): MeetingOrchestrator {
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { coResident })
        return MeetingOrchestrator(
            asrEngine = asr,
            translationEngine = mt,
            lifecycle = lifecycle,
            scope = scope,
            clock = { 5_000L },
        )
    }

    /** 持续语音帧：振幅足够大越过能量 VAD 阈值（> -42dB）；每帧 320 samples = 20ms。 */
    private fun speechFrames(count: Int = 20): List<ShortArray> =
        (0 until count).map { ShortArray(320) { 8000 } }

    /** 静音帧：连续 35 帧 = 700ms，触发 SILENCE 切分。 */
    private fun silenceFrames(count: Int = 35): List<ShortArray> =
        (0 until count).map { ShortArray(320) }

    @Test
    fun startLoadsAsrAndEntersListening() = runTest {
        val asr = FakeAsr()
        val orchestrator = fixture(this, asr = asr)
        orchestrator.start(session(), asrSpec, null, AppSettings(translationEnabled = false))
        advanceUntilIdle()

        assertTrue(asr.isLoaded)
        assertEquals(SessionPhase.LISTENING, orchestrator.state.value.phase)
        assertTrue(orchestrator.state.value.isRecording)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun audioFramesProduceSegmentsAndTranslations() = runTest {
        val asr = FakeAsr()
        val orchestrator = fixture(this, coResident = true, asr = asr)
        orchestrator.start(session(), asrSpec, mtSpec, AppSettings(translationEnabled = true))
        advanceUntilIdle()

        // 语音 + 静音 → VAD 切出一个块；双常驻模式下句末标点自动触发翻译。
        (speechFrames() + silenceFrames()).forEach { orchestrator.onAudioFrame(it) }
        advanceUntilIdle()

        // 兜底：手动触发翻译当前段落
        orchestrator.requestTranslateNow()
        advanceUntilIdle()

        val segments = orchestrator.state.value.segments
        assertTrue(segments.isNotEmpty(), "应至少产生一个转写段")
        val first = segments.first()
        assertEquals("你好，这是测试语音", first.text)
        assertEquals("zh", first.language)
        assertEquals(TranslationState.DONE, first.translationState)
        assertEquals("hello translation", first.translation)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun pauseAndResumeChangePhase() = runTest {
        val orchestrator = fixture(this)
        orchestrator.start(session(), asrSpec, null, AppSettings(translationEnabled = false))
        advanceUntilIdle()

        orchestrator.pause()
        advanceUntilIdle()
        assertEquals(SessionPhase.PAUSED, orchestrator.state.value.phase)

        orchestrator.resume()
        advanceUntilIdle()
        assertEquals(SessionPhase.LISTENING, orchestrator.state.value.phase)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun stopReturnsCompletedSessionWithSegments() = runTest {
        val orchestrator = fixture(this, coResident = true)
        orchestrator.start(session(), asrSpec, mtSpec, AppSettings(translationEnabled = true))
        advanceUntilIdle()

        (speechFrames() + silenceFrames()).forEach { orchestrator.onAudioFrame(it) }
        advanceUntilIdle()

        val finished = orchestrator.stop()
        advanceUntilIdle()

        assertNotNull(finished)
        assertEquals(SessionStatus.COMPLETED, finished.status)
        assertEquals(5_000L, finished.endedAtMs)
        assertTrue(finished.segments.isNotEmpty())
        assertEquals(SessionPhase.IDLE, orchestrator.state.value.phase)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun stopTranslatesFinalFlushedSegmentInCoResidentMode() = runTest {
        val asr = FakeAsr("下面，请各位发表意见。")
        // 翻译需要真实耗时，模拟真机上 stop 与双常驻后台翻译协程的竞态窗口。
        val orchestrator = fixture(this, coResident = true, asr = asr, mt = FakeMt(delayMs = 1_000))
        orchestrator.start(session(), asrSpec, mtSpec, AppSettings(translationEnabled = true))
        advanceUntilIdle()

        // 只喂语音帧、不喂静音帧：最后一块要等 stop 的 chunker.flush 才会产生并进入翻译队列。
        speechFrames().forEach { orchestrator.onAudioFrame(it) }
        advanceUntilIdle()
        assertTrue(orchestrator.state.value.segments.isEmpty(), "未到切分点前不应产生段")

        val finished = orchestrator.stop()
        advanceUntilIdle()

        assertNotNull(finished)
        val last = finished.segments.last()
        assertEquals("下面，请各位发表意见。", last.text)
        assertEquals(TranslationState.DONE, last.translationState)
        assertEquals("hello translation", last.translation)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun memoryPressureSuppressesTranslationAndSetsWarning() = runTest {
        val orchestrator = fixture(this)
        orchestrator.start(session(), asrSpec, mtSpec, AppSettings(translationEnabled = true))
        advanceUntilIdle()

        orchestrator.onMemoryPressure(MemoryPressureLevel.CRITICAL)
        advanceUntilIdle()

        assertNotNull(orchestrator.state.value.memoryWarning)
        assertTrue(orchestrator.state.value.memoryWarning!!.contains("翻译"))

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun audioLevelAndElapsedUpdateFromAudioFrames() = runTest {
        val orchestrator = fixture(this)
        orchestrator.start(session(), asrSpec, null, AppSettings(translationEnabled = false))
        advanceUntilIdle()
        assertEquals(0L, orchestrator.state.value.elapsedMs)

        orchestrator.onAudioFrame(speechFrames(count = 1).first())
        assertEquals(4_000L, orchestrator.state.value.elapsedMs)
        assertTrue(orchestrator.state.value.audioLevel > 0f)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun transcriptionErrorClearsOnNextSuccessfulChunk() = runTest {
        val asr = FakeAsr("第一段")
        asr.failNext = 1
        val orchestrator = fixture(this, asr = asr)
        orchestrator.start(session(), asrSpec, null, AppSettings(translationEnabled = false))
        advanceUntilIdle()

        (speechFrames() + silenceFrames()).forEach { orchestrator.onAudioFrame(it) }
        advanceUntilIdle()
        val error = orchestrator.state.value.errorMessage
        assertNotNull(error)
        assertTrue(error.startsWith("本段转写失败"))

        asr.text = "第二段"
        (speechFrames() + silenceFrames()).forEach { orchestrator.onAudioFrame(it) }
        advanceUntilIdle()
        assertEquals(null, orchestrator.state.value.errorMessage)
        assertTrue(orchestrator.state.value.segments.isNotEmpty())

        orchestrator.releaseAll()
        advanceUntilIdle()
    }

    @Test
    fun recordingOnlyStartSkipsModelsAndSavesEmptyTranscript() = runTest {
        val asr = FakeAsr()
        val mt = FakeMt()
        val orchestrator = fixture(this, asr = asr, mt = mt)
        orchestrator.start(session(), null, mtSpec, AppSettings(translationEnabled = true))
        advanceUntilIdle()

        // 仅录音模式：不加载 ASR / MT，也不启用翻译。
        assertEquals(false, asr.isLoaded)
        assertEquals(false, mt.isLoaded)
        assertEquals(EngineMode.RECORDING_ONLY, orchestrator.state.value.engineMode)
        assertEquals(SessionPhase.LISTENING, orchestrator.state.value.phase)
        assertEquals(false, orchestrator.state.value.translationEnabled)
        assertTrue(orchestrator.state.value.isRecording)
        assertTrue(orchestrator.state.value.statusMessage.contains("仅录音"))

        orchestrator.onAudioFrame(speechFrames(count = 1).first())
        advanceUntilIdle()
        assertEquals(4_000L, orchestrator.state.value.elapsedMs)
        assertTrue(orchestrator.state.value.audioLevel > 0f)
        assertTrue(orchestrator.state.value.segments.isEmpty())

        orchestrator.pause()
        advanceUntilIdle()
        assertEquals(SessionPhase.PAUSED, orchestrator.state.value.phase)
        assertTrue(!orchestrator.state.value.isRecording)
        orchestrator.resume()
        advanceUntilIdle()
        assertEquals(SessionPhase.LISTENING, orchestrator.state.value.phase)
        assertTrue(orchestrator.state.value.isRecording)

        val finished = orchestrator.stop()
        advanceUntilIdle()
        assertNotNull(finished)
        assertEquals(SessionStatus.COMPLETED, finished.status)
        assertTrue(finished.segments.isEmpty())
        assertEquals(EngineMode.UNKNOWN, orchestrator.state.value.engineMode)
        assertEquals(SessionPhase.IDLE, orchestrator.state.value.phase)
        assertEquals(false, asr.isLoaded)
    }

    @Test
    fun syncFramesWaitsUntilQueuedAudioIsTranscribed() = runTest {
        val asr = FakeAsr("导入的会议记录")
        val orchestrator = fixture(this, asr = asr)
        orchestrator.start(session(), asrSpec, null, AppSettings(translationEnabled = false))
        advanceUntilIdle()

        // 模拟导入模式：先一次性投递语音 + 静音帧（切出一个块），再等背压屏障。
        (speechFrames() + silenceFrames()).forEach { orchestrator.onAudioFrame(it) }
        orchestrator.syncFrames()

        val segments = orchestrator.state.value.segments
        assertTrue(segments.isNotEmpty(), "syncFrames 返回前应已完成该块转写")
        assertEquals("导入的会议记录", segments.first().text)
        assertEquals(SessionPhase.LISTENING, orchestrator.state.value.phase)

        orchestrator.releaseAll()
        advanceUntilIdle()
    }
}
