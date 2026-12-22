package cn.helilab.remeet.shared.domain

import cn.helilab.remeet.shared.inference.ModelSpec
import cn.helilab.remeet.shared.model.ModelCatalog
import cn.helilab.remeet.shared.model.ModelDescriptor

/** 设备内存 / CPU 快照（由 Android 平台层提供）。 */
data class DeviceProfile(
    val totalRamMb: Int,
    val availRamMb: Int,
    val isLowRamDevice: Boolean = false,
    val isTablet: Boolean = false,
    val cpuCount: Int = 8,
    val performanceCores: Int = 4,
    val androidSdk: Int = 0,
)

/** `onTrimMemory` 映射后的内存压力级别（文档 §7.4）。 */
enum class MemoryPressureLevel { NONE, MODERATE, BACKGROUND, CRITICAL }

/**
 * 设备档位与内存预算策略（文档 §4.2 / §4.4 / §9）。
 * 全部为纯函数，便于在 JVM 主机测试中覆盖各种设备参数。
 */
object MemoryPolicy {
    /** 应用基线内存（Compose UI + 音频缓冲等）经验值。 */
    const val APP_BASELINE_MB = 500

    /** 低于该总内存（MB）的设备必须使用 1.8B 翻译模型或仅转写。 */
    const val LOW_RAM_TOTAL_MB = 4096

    /** 8 GB 级设备：可稳定运行 7B 切换方案。 */
    const val SEVEN_B_TOTAL_RAM_MB = 7168

    /** 12 GB 级设备：可尝试双模型常驻。 */
    const val DUAL_RESIDENT_TOTAL_RAM_MB = 12288

    /** ASR 单块上下文（25 s 音频足够）。 */
    const val ASR_CONTEXT_LENGTH = 2048

    /** 翻译模型上下文（移动端保守设置，压缩 KV cache）。 */
    const val MT_CONTEXT_LENGTH = 2048

    /** 双模型常驻所需可用内存：MT 权重 × 1.6 + 应用基线（经验值）。 */
    fun dualResidentRequiredAvailMb(mt: ModelDescriptor): Int =
        ((mt.sizeBytes / (1024 * 1024)) * 1.6f).toInt() + APP_BASELINE_MB

    /** 平板 / 高内存设备是否允许双模型常驻。 */
    fun canCoReside(profile: DeviceProfile, mt: ModelDescriptor): Boolean =
        profile.totalRamMb >= DUAL_RESIDENT_TOTAL_RAM_MB &&
            profile.availRamMb >= dualResidentRequiredAvailMb(mt)

    /** 按内存与用户偏好选择翻译模型。 */
    fun recommendedTranslationModel(
        profile: DeviceProfile,
        preference: TranslationModelPreference,
    ): ModelDescriptor = when (preference) {
        TranslationModelPreference.MT_1_8B -> ModelCatalog.MT_1_8B_Q4_K_M
        TranslationModelPreference.MT_7B ->
            if (profile.totalRamMb >= SEVEN_B_TOTAL_RAM_MB) ModelCatalog.MT_7B_Q4_K_M
            else ModelCatalog.MT_1_8B_Q4_K_M
        TranslationModelPreference.AUTO ->
            if (profile.totalRamMb >= SEVEN_B_TOTAL_RAM_MB) ModelCatalog.MT_7B_Q4_K_M
            else ModelCatalog.MT_1_8B_Q4_K_M
    }

    /**
     * 实际使用的翻译模型：优先「偏好 + 内存推荐」的模型，其次回退到任何**已安装且内存可承载**
     * 的翻译模型（1.8B 优先，其次 7B）。
     *
     * 例：11 GB 平板 AUTO 推荐 Hy-MT3-7B，但用户只装了 1.8B —— 仍应识别并可用 1.8B，
     * 而不是把翻译判成「未安装」。
     *
     * @param isInstalled 判断某个模型文件是否已安装（由 ModelStore 提供）
     * @return 实际可用的模型；没有任何已安装的可用翻译模型时返回 null
     */
    fun resolveTranslationModel(
        profile: DeviceProfile,
        preference: TranslationModelPreference,
        isInstalled: (ModelDescriptor) -> Boolean,
    ): ModelDescriptor? {
        val preferred = recommendedTranslationModel(profile, preference)
        if (profile.totalRamMb >= preferred.minRamMb && isInstalled(preferred)) return preferred
        // 偏好模型未安装 / 无法承载：按内存占用从低到高回退（1.8B 对内存最友好，其次 7B）。
        return listOf(ModelCatalog.MT_1_8B_Q4_K_M, ModelCatalog.MT_7B_Q4_K_M)
            .filter { it.id != preferred.id }
            .firstOrNull { it.minRamMb <= profile.totalRamMb && isInstalled(it) }
    }

    /** 按设备内存与偏好选择 ASR 量化版本。 */
    fun recommendedAsrModel(profile: DeviceProfile, preferredQuantization: String): ModelDescriptor {
        val preferred = ModelCatalog.asrByQuantization(preferredQuantization)
        val recommended = when {
            profile.totalRamMb >= 10240 -> ModelCatalog.ASR_Q6_K
            profile.totalRamMb >= 7168 -> ModelCatalog.ASR_Q5_K_M
            else -> ModelCatalog.ASR_Q4_K_M
        }
        // 用户选择的量化若超出设备内存则回退到推荐档
        return if (preferred.minRamMb <= profile.totalRamMb) preferred else recommended
    }

    /** 线程三档映射（文档 §4.2）。 */
    fun threadCount(mode: ThreadMode, profile: DeviceProfile): Int {
        val cpu = profile.cpuCount.coerceAtLeast(1)
        val perf = profile.performanceCores.coerceIn(1, cpu)
        return when (mode) {
            ThreadMode.POWER_SAVER -> 2.coerceAtMost(cpu)
            ThreadMode.BALANCED -> minOf(4, maxOf(2, perf)).coerceAtMost(cpu)
            ThreadMode.PERFORMANCE -> minOf(6, maxOf(4, perf)).coerceAtMost(cpu)
        }
    }

    fun asrSpec(
        descriptor: ModelDescriptor,
        path: String,
        threads: Int,
    ): ModelSpec = ModelSpec(
        modelId = descriptor.id,
        path = path,
        quantization = descriptor.quantization,
        threads = threads,
        contextLength = ASR_CONTEXT_LENGTH,
        useMmap = true,
        useFlashAttention = false,
    )

    fun translationSpec(
        descriptor: ModelDescriptor,
        path: String,
        threads: Int,
    ): ModelSpec = ModelSpec(
        modelId = descriptor.id,
        path = path,
        quantization = descriptor.quantization,
        threads = threads,
        contextLength = MT_CONTEXT_LENGTH,
        useMmap = true,
        useFlashAttention = true,
    )

    /** 订正模型上下文：整篇文稿一次性喂入，取较大的上下文窗口。 */
    const val CORRECTION_CONTEXT_LENGTH = 8192

    /** 订正模型规格：会议结束后加载，可用内存足够时才允许。 */
    fun correctionSpec(
        descriptor: ModelDescriptor,
        path: String,
        threads: Int,
    ): ModelSpec = ModelSpec(
        modelId = descriptor.id,
        path = path,
        quantization = descriptor.quantization,
        threads = threads,
        contextLength = CORRECTION_CONTEXT_LENGTH,
        useMmap = true,
        useFlashAttention = true,
    )

    /** 设备是否有足够内存加载订正模型（4B Q4 权重 ≈ 2.8 GB + KV cache + 基线）。 */
    fun canRunCorrection(profile: DeviceProfile, correction: ModelDescriptor): Boolean {
        val requiredMb = correction.estimatedRamMb + APP_BASELINE_MB + 512
        return profile.totalRamMb >= correction.minRamMb && profile.availRamMb >= requiredMb
    }

    /** 会议模式说明：供 UI 展示当前部署形态。 */
    fun engineModeFor(profile: DeviceProfile, mt: ModelDescriptor): EngineMode =
        if (canCoReside(profile, mt)) EngineMode.CO_RESIDENT else EngineMode.SWITCHING
}
