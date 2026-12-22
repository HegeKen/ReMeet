package cn.helilab.remeet.shared.session

import cn.helilab.remeet.shared.inference.AsrEngine
import cn.helilab.remeet.shared.inference.AsrResult
import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.inference.TranslationEngine
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * 验证文档 §4.4 的模型生命周期协议：
 *  - 切换模式严格「先释放 ASR → 加载 MT → block → 释放 MT → 重载 ASR」；
 *  - 双常驻模式 ASR 不被释放；
 *  - block 抛异常时，finally 仍恢复 ASR；
 *  - 所有加载 / 释放幂等。
 */
class ModelLifecycleManagerTest {

    private val asrSpec = ModelSpec(modelId = "asr", path = "/data/asr.gguf")
    private val mtSpec = ModelSpec(modelId = "mt", path = "/data/mt.gguf")

    /** 记录调用顺序的假引擎；共享同一个 log 以验证全局顺序。 */
    private class FakeAsr(val log: MutableList<String> = mutableListOf()) : AsrEngine {
        private var loaded = false
        var failLoad = false

        override val isLoaded: Boolean get() = loaded

        override suspend fun load(model: ModelSpec) {
            log += "asr.load"
            if (failLoad) throw IllegalStateException("asr load failed")
            loaded = true
        }

        override suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult =
            AsrResult("text", "zh", true)

        override suspend fun release() {
            log += "asr.release"
            loaded = false
        }
    }

    private class FakeMt(val log: MutableList<String> = mutableListOf()) : TranslationEngine {
        private var loaded = false

        override val isLoaded: Boolean get() = loaded

        override suspend fun load(model: ModelSpec) {
            log += "mt.load"
            loaded = true
        }

        override suspend fun translate(text: String, targetLang: String): String = "translated:$text"

        override suspend fun release() {
            log += "mt.release"
            loaded = false
        }
    }

    @Test
    fun switchingWindowFollowsReleaseFirstProtocol() = runTest {
        val log = mutableListOf<String>()
        val asr = FakeAsr(log)
        val mt = FakeMt(log)
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { false })

        lifecycle.ensureAsrLoaded(asrSpec)

        val result = lifecycle.withTranslationWindow(mtSpec, asrSpec) {
            log += "block"
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(
            listOf(
                "asr.load",       // ensureAsrLoaded
                "asr.release",    // ① 先释放 ASR
                "mt.load",        // ② 加载 MT
                "block",          // ③ 执行翻译
                "mt.release",     // ④ 释放 MT
                "asr.load",       // ⑤ 重载 ASR
            ),
            log,
        )
        assertTrue(asr.isLoaded, "翻译窗口结束后 ASR 必须恢复")
        assertFalse(mt.isLoaded, "切换模式下 MT 必须释放")
    }

    @Test
    fun switchingWindowRestoresAsrWhenBlockThrows() = runTest {
        val asr = FakeAsr()
        val mt = FakeMt()
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { false })
        lifecycle.ensureAsrLoaded(asrSpec)

        val thrown = assertFailsWith<IllegalArgumentException> {
            lifecycle.withTranslationWindow(mtSpec, asrSpec) {
                throw IllegalArgumentException("boom")
            }
        }
        assertEquals("boom", thrown.message)
        assertTrue(asr.isLoaded, "即使 block 抛异常，ASR 也必须恢复")
        assertFalse(mt.isLoaded, "异常时 MT 仍需释放")
    }

    @Test
    fun coResidentWindowDoesNotReleaseAsr() = runTest {
        val log = mutableListOf<String>()
        val asr = FakeAsr(log)
        val mt = FakeMt(log)
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { true })

        lifecycle.withTranslationWindow(mtSpec, asrSpec) { "ok" }

        // 双常驻：ASR 加载一次且从不释放；MT 首次加载后驻留。
        assertEquals(listOf("asr.load", "mt.load"), log)
        assertTrue(asr.isLoaded)
        assertTrue(mt.isLoaded)
    }

    @Test
    fun ensureLoadIsIdempotent() = runTest {
        val asr = FakeAsr()
        val mt = FakeMt()
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { true })

        lifecycle.ensureAsrLoaded(asrSpec)
        lifecycle.ensureAsrLoaded(asrSpec)
        lifecycle.ensureMtLoaded(mtSpec)
        lifecycle.ensureMtLoaded(mtSpec)

        assertEquals(1, asr.log.count { it == "asr.load" })
        assertEquals(1, mt.log.count { it == "mt.load" })
    }

    @Test
    fun releaseAllIsIdempotentAndCoversBothEngines() = runTest {
        val asr = FakeAsr()
        val mt = FakeMt()
        val lifecycle = ModelLifecycleManager(asr, mt, canCoReside = { true })

        lifecycle.ensureAsrLoaded(asrSpec)
        lifecycle.ensureMtLoaded(mtSpec)
        lifecycle.releaseAll()
        lifecycle.releaseAll()

        assertEquals(1, asr.log.count { it == "asr.release" })
        assertEquals(1, mt.log.count { it == "mt.release" })
        assertFalse(asr.isLoaded)
        assertFalse(mt.isLoaded)
    }
}
