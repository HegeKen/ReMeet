package cn.helilab.remeet.shared.domain

import cn.helilab.remeet.shared.model.ModelCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemoryPolicyTest {

    private val phone6Gb = DeviceProfile(
        totalRamMb = 6_144,
        availRamMb = 2_500,
        isTablet = false,
        cpuCount = 8,
        performanceCores = 4,
    )

    private val tablet12Gb = DeviceProfile(
        totalRamMb = 12_288,
        availRamMb = 12_000,
        isTablet = true,
        cpuCount = 8,
        performanceCores = 6,
    )

    // ---------------------------------------------------------------------
    // dualResidentRequiredAvailMb / canCoReside
    // ---------------------------------------------------------------------

    @Test
    fun dualResidentRequiredAvailMbFollowsWeightTimesOnePointSixPlusBaseline() {
        // 7B: 5145531232 / 1 MiB = 4907 → 4907 * 1.6 = 7851 + 500 = 8351
        assertEquals(8_351, MemoryPolicy.dualResidentRequiredAvailMb(ModelCatalog.MT_7B_Q4_K_M))
        // 1.8B: 1348432160 / 1 MiB = 1285 → 1285 * 1.6 = 2056 + 500 = 2556
        assertEquals(2_556, MemoryPolicy.dualResidentRequiredAvailMb(ModelCatalog.MT_1_8B_Q4_K_M))
    }

    @Test
    fun canCoResideRequiresBothTotalRamAndAvailableRam() {
        // 12GB 平板、可用 12000MB 足够承载 7B（需 8351MB）
        assertTrue(MemoryPolicy.canCoReside(tablet12Gb, ModelCatalog.MT_7B_Q4_K_M))
        // 6GB 手机：总内存不足 12288MB
        assertFalse(MemoryPolicy.canCoReside(phone6Gb, ModelCatalog.MT_7B_Q4_K_M))
        assertFalse(MemoryPolicy.canCoReside(phone6Gb, ModelCatalog.MT_1_8B_Q4_K_M))
        // 12GB 但可用内存不足
        val tightTablet = tablet12Gb.copy(availRamMb = 8_000)
        assertFalse(MemoryPolicy.canCoReside(tightTablet, ModelCatalog.MT_7B_Q4_K_M))
        assertTrue(MemoryPolicy.canCoReside(tightTablet, ModelCatalog.MT_1_8B_Q4_K_M))
    }

    @Test
    fun engineModeForReflectsCoResidency() {
        assertEquals(EngineMode.CO_RESIDENT, MemoryPolicy.engineModeFor(tablet12Gb, ModelCatalog.MT_7B_Q4_K_M))
        assertEquals(EngineMode.SWITCHING, MemoryPolicy.engineModeFor(phone6Gb, ModelCatalog.MT_1_8B_Q4_K_M))
    }

    // ---------------------------------------------------------------------
    // recommendedTranslationModel
    // ---------------------------------------------------------------------

    @Test
    fun recommendedTranslationModelByPreferenceAndRam() {
        val lowRam = DeviceProfile(totalRamMb = 4_096, availRamMb = 1_500)
        val midRam = DeviceProfile(totalRamMb = 7_168, availRamMb = 4_000)

        // AUTO：< 7GB 用 1.8B，>= 7GB 用 7B
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(phone6Gb, TranslationModelPreference.AUTO),
        )
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(lowRam, TranslationModelPreference.AUTO),
        )
        assertEquals(
            ModelCatalog.MT_7B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(midRam, TranslationModelPreference.AUTO),
        )
        assertEquals(
            ModelCatalog.MT_7B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(tablet12Gb, TranslationModelPreference.AUTO),
        )

        // 显式 MT_1_8B：任何设备都用 1.8B
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(tablet12Gb, TranslationModelPreference.MT_1_8B),
        )

        // 显式 MT_7B：内存不足时回退到 1.8B
        assertEquals(
            ModelCatalog.MT_7B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(midRam, TranslationModelPreference.MT_7B),
        )
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.recommendedTranslationModel(phone6Gb, TranslationModelPreference.MT_7B),
        )
    }

    // ---------------------------------------------------------------------
    // recommendedAsrModel
    // ---------------------------------------------------------------------

    @Test
    fun recommendedAsrModelHonorsPreferredQuantizationWithinRam() {
        // 6GB 设备：Q4_K_M 是推荐档
        assertEquals(
            ModelCatalog.ASR_Q4_K_M,
            MemoryPolicy.recommendedAsrModel(phone6Gb, "Q4_K_M"),
        )
        // 6GB 设备强制 Q8_0（minRam 10240 > 6144）→ 回退到推荐档 Q4_K_M
        assertEquals(
            ModelCatalog.ASR_Q4_K_M,
            MemoryPolicy.recommendedAsrModel(phone6Gb, "Q8_0"),
        )
        // 8GB 设备：Q4_K_M 显式选择仍可用；Q8_0 超出 8GB → 回退到推荐档 Q5_K_M
        val phone8Gb = DeviceProfile(totalRamMb = 8_192, availRamMb = 4_000)
        assertEquals(
            ModelCatalog.ASR_Q4_K_M,
            MemoryPolicy.recommendedAsrModel(phone8Gb, "Q4_K_M"),
        )
        assertEquals(
            ModelCatalog.ASR_Q5_K_M,
            MemoryPolicy.recommendedAsrModel(phone8Gb, "Q8_0"),
        )
        // 12GB 平板：Q8_0（minRam 10240）可用；Q6_K 也可用
        assertEquals(
            ModelCatalog.ASR_Q8_0,
            MemoryPolicy.recommendedAsrModel(tablet12Gb, "Q8_0"),
        )
        assertEquals(
            ModelCatalog.ASR_Q6_K,
            MemoryPolicy.recommendedAsrModel(tablet12Gb, "Q6_K"),
        )
    }

    // ---------------------------------------------------------------------
    // threadCount
    // ---------------------------------------------------------------------

    @Test
    fun threadCountMapsThreeModes() {
        val profile = DeviceProfile(totalRamMb = 8_192, availRamMb = 4_000, cpuCount = 8, performanceCores = 4)
        assertEquals(2, MemoryPolicy.threadCount(ThreadMode.POWER_SAVER, profile))
        assertEquals(4, MemoryPolicy.threadCount(ThreadMode.BALANCED, profile))
        assertEquals(4, MemoryPolicy.threadCount(ThreadMode.PERFORMANCE, profile))

        // P-core 更多：PERFORMANCE 上限 6
        val bigCore = profile.copy(performanceCores = 8)
        assertEquals(6, MemoryPolicy.threadCount(ThreadMode.PERFORMANCE, bigCore))
        assertEquals(4, MemoryPolicy.threadCount(ThreadMode.BALANCED, bigCore))

        // 小核较少：BALANCED 至少 2，PERFORMANCE 至少 4（但不超过 CPU 数）
        val twoCore = profile.copy(cpuCount = 8, performanceCores = 1)
        assertEquals(2, MemoryPolicy.threadCount(ThreadMode.BALANCED, twoCore))
        assertEquals(4, MemoryPolicy.threadCount(ThreadMode.PERFORMANCE, twoCore))

        // 双核设备：不超过 cpuCount
        val weak = DeviceProfile(totalRamMb = 4_096, availRamMb = 1_500, cpuCount = 2, performanceCores = 2)
        assertEquals(2, MemoryPolicy.threadCount(ThreadMode.POWER_SAVER, weak))
        assertEquals(2, MemoryPolicy.threadCount(ThreadMode.BALANCED, weak))
        assertEquals(2, MemoryPolicy.threadCount(ThreadMode.PERFORMANCE, weak))
    }
}
