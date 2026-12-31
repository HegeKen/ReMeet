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
    // resolveTranslationModel（按已安装模型回退）
    // ---------------------------------------------------------------------

    @Test
    fun resolveTranslationModelFallsBackToInstalled18BWhenAutoPrefers7B() {
        val tablet11Gb = tablet12Gb.copy(totalRamMb = 11_008, availRamMb = 6_000)
        val installed = setOf(ModelCatalog.MT_1_8B_Q4_K_M.id)

        // 11GB 平板 AUTO 推荐 7B，但只装了 1.8B：应识别并可用 1.8B。
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.resolveTranslationModel(tablet11Gb, TranslationModelPreference.AUTO) {
                it.id in installed
            },
        )
    }

    @Test
    fun resolveTranslationModelHonorsPreferredInstalledModel() {
        val installedBoth = setOf(
            ModelCatalog.MT_7B_Q4_K_M.id,
            ModelCatalog.MT_1_8B_Q4_K_M.id,
        )
        val tablet11Gb = tablet12Gb.copy(totalRamMb = 11_008, availRamMb = 6_000)

        // 都装了：AUTO 在 11GB 上仍优先 7B。
        assertEquals(
            ModelCatalog.MT_7B_Q4_K_M,
            MemoryPolicy.resolveTranslationModel(tablet11Gb, TranslationModelPreference.AUTO) {
                it.id in installedBoth
            },
        )
        // 用户显式选 1.8B：优先 1.8B。
        assertEquals(
            ModelCatalog.MT_1_8B_Q4_K_M,
            MemoryPolicy.resolveTranslationModel(tablet11Gb, TranslationModelPreference.MT_1_8B) {
                it.id in installedBoth
            },
        )
    }

    @Test
    fun resolveTranslationModelReturnsNullWhenNoneInstalledOrUnsupported() {
        val tablet11Gb = tablet12Gb.copy(totalRamMb = 11_008, availRamMb = 6_000)

        // 一个都没装 → null（UI 才能显示“未安装”）
        assertEquals(
            null,
            MemoryPolicy.resolveTranslationModel(tablet11Gb, TranslationModelPreference.AUTO) { false },
        )
        // 6GB 设备只装 7B（minRam 8192 不满足）→ 不可用
        assertEquals(
            null,
            MemoryPolicy.resolveTranslationModel(phone6Gb, TranslationModelPreference.AUTO) {
                it.id == ModelCatalog.MT_7B_Q4_K_M.id
            },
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

    // ---------------------------------------------------------------------
    // resolveAsrModel（按已安装模型回退）
    // ---------------------------------------------------------------------

    @Test
    fun resolveAsrModelFallsBackToAnyInstalledQuantizationWithinRam() {
        // 16GB 设备默认偏好 Q4_K_M，但只装了 Q5_K_M：应识别并可用 Q5_K_M。
        val device16Gb = DeviceProfile(totalRamMb = 15_082, availRamMb = 1_800)
        val installed = setOf(ModelCatalog.ASR_Q5_K_M.id)
        assertEquals(
            ModelCatalog.ASR_Q5_K_M,
            MemoryPolicy.resolveAsrModel(device16Gb, "Q4_K_M") { it.id in installed },
        )
        // 一个都没装：返回推荐档，供 UI 提示「未安装」。
        assertEquals(
            ModelCatalog.ASR_Q4_K_M,
            MemoryPolicy.resolveAsrModel(device16Gb, "Q4_K_M") { false },
        )
        // 6GB 设备只装 Q8_0（超出内存档）：不可用，回退推荐档。
        val installedQ8 = setOf(ModelCatalog.ASR_Q8_0.id)
        assertEquals(
            ModelCatalog.ASR_Q4_K_M,
            MemoryPolicy.resolveAsrModel(phone6Gb, "Q4_K_M") { it.id in installedQ8 },
        )
    }

    // ---------------------------------------------------------------------
    // canRunCorrection（订正就绪识别）
    // ---------------------------------------------------------------------

    @Test
    fun canRunCorrectionUsesTotalRamInsteadOfTransientAvailableRam() {
        // 16GB 设备瞬时可用仅 1.8GB（后台缓存 / MIUI 统计口径），已安装的订正模型仍应就绪。
        val device16GbLowAvail = DeviceProfile(totalRamMb = 15_082, availRamMb = 1_800)
        assertTrue(
            MemoryPolicy.canRunCorrection(
                device16GbLowAvail,
                ModelCatalog.CORRECTION_QWEN38_4B_Q4_K_M,
            ),
        )
        // 总内存档位不足（6GB）时仍未就绪。
        assertFalse(
            MemoryPolicy.canRunCorrection(
                phone6Gb.copy(availRamMb = 5_000),
                ModelCatalog.CORRECTION_QWEN38_4B_Q4_K_M,
            ),
        )
    }

    // ---------------------------------------------------------------------
    // 自定义 URL 模型辅助解析
    // ---------------------------------------------------------------------

    @Test
    fun deriveGgufFileNameAcceptsOnlyGgufUrls() {
        assertEquals(
            "Qwen3-ASR-1.7B-Q4_K_M.gguf",
            ModelCatalog.deriveGgufFileName(
                "https://huggingface.co/demo/model/resolve/main/Qwen3-ASR-1.7B-Q4_K_M.gguf?download=true",
            ),
        )
        assertEquals(null, ModelCatalog.deriveGgufFileName("https://example.com/model.bin"))
        assertEquals(null, ModelCatalog.deriveGgufFileName("https://example.com/"))
    }

    @Test
    fun deriveQuantizationParsesCommonGgufSuffixes() {
        assertEquals("Q4_K_M", ModelCatalog.deriveQuantization("Qwen3-ASR-1.7B-Q4_K_M.gguf"))
        assertEquals("Q8_0", ModelCatalog.deriveQuantization("Hy-MT3-1.8B-Q8_0.gguf"))
        assertEquals("IQ4_XS", ModelCatalog.deriveQuantization("demo-IQ4_XS.gguf"))
        assertEquals("自定义", ModelCatalog.deriveQuantization("custom-model.gguf"))
    }
}
