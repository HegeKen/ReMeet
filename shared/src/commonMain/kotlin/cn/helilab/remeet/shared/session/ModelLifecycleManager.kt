package cn.helilab.remeet.shared.session

import cn.helilab.remeet.shared.inference.AsrEngine
import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.inference.TranslationEngine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 模型生命周期管理器（文档 §4.4）。
 *
 * 所有引擎操作通过内部 [Mutex] 严格串行，保证：
 *  - 双常驻模式（[canCoReside] 为 true）：ASR 始终驻留，MT 首次需要时加载并保持驻留；
 *  - 切换模式（[canCoReside] 为 false）：确定性“先释放后加载”协议
 *    `asr.release → mt.load → block → mt.release → asr.load`，
 *    无论 block 正常返回、抛出异常还是协程被取消，finally 中都会释放 MT 并恢复 ASR。
 *
 * 注意：`withTranslationWindow` 在 `block` 执行期间持有内部互斥锁（引擎正在被使用），
 * 因此 `block` 内不得再调用本管理器的方法（会死锁），应直接调用引擎接口。
 */
class ModelLifecycleManager(
    private val asrEngine: AsrEngine,
    private val translationEngine: TranslationEngine,
    private val canCoReside: () -> Boolean,
) {
    private val mutex = Mutex()

    /** 当前是否允许 ASR 与 MT 双模型同时常驻（编排器据此选择翻译路径）。 */
    val coResident: Boolean
        get() = canCoReside()

    /** 确保 ASR 模型已加载；已加载时不重复加载。 */
    suspend fun ensureAsrLoaded(asrSpec: ModelSpec) {
        mutex.withLock {
            if (!asrEngine.isLoaded) asrEngine.load(asrSpec)
        }
    }

    /** 确保 MT 模型已加载；已加载时不重复加载。 */
    suspend fun ensureMtLoaded(mtSpec: ModelSpec) {
        mutex.withLock {
            if (!translationEngine.isLoaded) translationEngine.load(mtSpec)
        }
    }

    /**
     * 在翻译窗口内执行 [block]。
     *
     * - 双常驻：确保 ASR / MT 已加载后直接执行 [block]（不释放 ASR）；
     * - 切换模式：先释放 ASR → 加载 MT → 执行 [block] → 释放 MT → 重新加载 ASR。
     *   [block] 抛异常时异常继续抛出；若恢复 ASR 也失败，抛出的异常信息中会同时标注两者。
     */
    suspend fun <T> withTranslationWindow(
        mtSpec: ModelSpec,
        asrSpec: ModelSpec,
        restoreAsr: Boolean = true,
        block: suspend () -> T,
    ): T = mutex.withLock {
        if (canCoReside()) {
            runCoResident(mtSpec, asrSpec, block)
        } else {
            runSwitchingWindow(mtSpec, asrSpec, restoreAsr, block)
        }
    }

    /** 释放翻译引擎（仅当已加载时调用 release）。 */
    suspend fun releaseMt() {
        mutex.withLock {
            if (translationEngine.isLoaded) translationEngine.release()
        }
    }

    /** 释放 ASR 引擎（仅当已加载时调用 release）。 */
    suspend fun releaseAsr() {
        mutex.withLock {
            if (asrEngine.isLoaded) asrEngine.release()
        }
    }

    /** 释放全部引擎（幂等：仅释放当前已加载的引擎）。 */
    suspend fun releaseAll() {
        mutex.withLock {
            if (translationEngine.isLoaded) translationEngine.release()
            if (asrEngine.isLoaded) asrEngine.release()
        }
    }

    // ---------------------------------------------------------------------
    // 内部实现
    // ---------------------------------------------------------------------

    private suspend fun <T> runCoResident(
        mtSpec: ModelSpec,
        asrSpec: ModelSpec,
        block: suspend () -> T,
    ): T {
        if (!translationEngine.isLoaded) {
            if (!asrEngine.isLoaded) asrEngine.load(asrSpec)
            translationEngine.load(mtSpec)
        }
        return block()
    }

    private suspend fun <T> runSwitchingWindow(
        mtSpec: ModelSpec,
        asrSpec: ModelSpec,
        restoreAsr: Boolean,
        block: suspend () -> T,
    ): T {
        // ① 先释放 ASR（手机端不可同时驻留两个模型）
        if (asrEngine.isLoaded) asrEngine.release()

        var failure: Throwable? = null
        var value: Any? = null
        try {
            // ② 加载 MT
            if (!translationEngine.isLoaded) translationEngine.load(mtSpec)
            // ③ 执行翻译批次
            value = block()
        } catch (t: Throwable) {
            failure = t
        } finally {
            // ④⑤ 释放 MT 并恢复 ASR：即使 block 抛异常或被取消也必须善后
            withContext(NonCancellable) {
                try {
                    if (translationEngine.isLoaded) translationEngine.release()
                } catch (t: Throwable) {
                    if (failure == null) failure = t
                }
                if (restoreAsr) {
                    try {
                        if (!asrEngine.isLoaded) asrEngine.load(asrSpec)
                    } catch (t: Throwable) {
                        val prior = failure
                        failure = if (prior == null) {
                            IllegalStateException(
                                "恢复 ASR 模型失败：${t.message ?: "未知错误"}",
                                t,
                            )
                        } else {
                            IllegalStateException(
                                "翻译窗口异常（${prior.message ?: "未知错误"}），且恢复 ASR 模型失败：${t.message ?: "未知错误"}",
                                prior,
                            )
                        }
                    }
                }
            }
        }

        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
}
