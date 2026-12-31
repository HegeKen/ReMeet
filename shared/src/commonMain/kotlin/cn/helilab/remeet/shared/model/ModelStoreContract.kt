package cn.helilab.remeet.shared.model

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class ModelFamily { ASR, MT, CORRECTION }

/**
 * 目录中的一个可下载模型（内置目录或用户通过 URL 导入的自定义模型）。
 *
 * 自定义模型（[custom] = true）在导入时确定 [family]（语音 / 翻译 / 订正槽位），
 * 持久化到设置中；[sizeBytes] = 0 表示导入时未知大小（下载完成后回填），
 * [sha256] 为空表示不强制校验哈希。
 */
@Serializable
data class ModelDescriptor(
    val id: String,
    val family: ModelFamily,
    val displayName: String,
    val fileName: String,
    val quantization: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val downloadUrl: String = "",
    val mirrorUrl: String? = null,
    val minRamMb: Int = 4096,
    val estimatedRamMb: Int = 2048,
    val notes: String = "",
    val custom: Boolean = false,
)

sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState
    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long = 0,
    ) : ModelInstallState
    data class Verifying(val progress: Float = 0f) : ModelInstallState
    data object Installed : ModelInstallState
    data class Failed(val message: String) : ModelInstallState
}

/** 模型目录：与文档 §2 的量化表一致。 */
object ModelCatalog {
    val ASR_Q4_K_M = ModelDescriptor(
        id = "asr-qwen3-1.7b-q4_k_m",
        family = ModelFamily.ASR,
        displayName = "Qwen3-ASR-1.7B · Q4_K_M",
        fileName = "Qwen3-ASR-1.7B-Q4_K_M.gguf",
        quantization = "Q4_K_M",
        sizeBytes = 1_319_830_496L,
        sha256 = "b7afe3674f653fa84f712ed2440353c6e7cf7f93697fef76b05a26538b24844e",
        downloadUrl = "https://huggingface.co/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q4_K_M.gguf",
        mirrorUrl = "https://hf-mirror.com/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q4_K_M.gguf",
        minRamMb = 4096,
        estimatedRamMb = 1500,
        notes = "手机默认；WER 1.81%，内存占用可控",
    )

    val ASR_Q5_K_M = ModelDescriptor(
        id = "asr-qwen3-1.7b-q5_k_m",
        family = ModelFamily.ASR,
        displayName = "Qwen3-ASR-1.7B · Q5_K_M",
        fileName = "Qwen3-ASR-1.7B-Q5_K_M.gguf",
        quantization = "Q5_K_M",
        sizeBytes = 1_517_290_464L,
        sha256 = "034c557fe92ff8fcd9a9c041cbdaad347be0a86a58d3a348f63cf3f0180879d0",
        downloadUrl = "https://huggingface.co/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q5_K_M.gguf",
        mirrorUrl = "https://hf-mirror.com/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q5_K_M.gguf",
        minRamMb = 6144,
        estimatedRamMb = 1900,
        notes = "WER 1.65%，高内存设备可选",
    )

    val ASR_Q6_K = ModelDescriptor(
        id = "asr-qwen3-1.7b-q6_k",
        family = ModelFamily.ASR,
        displayName = "Qwen3-ASR-1.7B · Q6_K",
        fileName = "Qwen3-ASR-1.7B-Q6_K.gguf",
        quantization = "Q6_K",
        sizeBytes = 1_692_554_208L,
        sha256 = "c75a961b7134a6c952d89797865cb0d0376876185aee04ef6d12c31c2952e4e1",
        downloadUrl = "https://huggingface.co/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q6_K.gguf",
        mirrorUrl = "https://hf-mirror.com/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q6_K.gguf",
        minRamMb = 8192,
        estimatedRamMb = 2200,
        notes = "WER 1.65%，平板 / 高内存设备可选",
    )

    val ASR_Q8_0 = ModelDescriptor(
        id = "asr-qwen3-1.7b-q8_0",
        family = ModelFamily.ASR,
        displayName = "Qwen3-ASR-1.7B · Q8_0",
        fileName = "Qwen3-ASR-1.7B-Q8_0.gguf",
        quantization = "Q8_0",
        sizeBytes = 2_185_030_624L,
        sha256 = "9a0d81792dfea2d5f278b8a63deb3ea6e02139ce42c2301f32ea19c4f77526b7",
        downloadUrl = "https://huggingface.co/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q8_0.gguf",
        mirrorUrl = "https://hf-mirror.com/handy-computer/Qwen3-ASR-1.7B-gguf/resolve/main/Qwen3-ASR-1.7B-Q8_0.gguf",
        minRamMb = 10240,
        estimatedRamMb = 2900,
        notes = "WER 1.61%，最高精度",
    )

    val MT_7B_Q4_K_M = ModelDescriptor(
        id = "mt-hy-mt3-7b-q4_k_m",
        family = ModelFamily.MT,
        displayName = "Hy-MT3-7B · Q4_K_M",
        fileName = "Hy-MT3-7B-Q4_K_M.gguf",
        quantization = "Q4_K_M",
        sizeBytes = 5_145_531_232L,
        sha256 = "e08a5098918c6615e1a84fbe714637237bfdc832e17761bdde4bb65878eb17c9",
        downloadUrl = "https://huggingface.co/tencent/Hy-MT3-7B-GGUF/resolve/main/Hy-MT3-7B-Q4_K_M.gguf",
        mirrorUrl = "https://hf-mirror.com/tencent/Hy-MT3-7B-GGUF/resolve/main/Hy-MT3-7B-Q4_K_M.gguf",
        minRamMb = 8192,
        estimatedRamMb = 5600,
        notes = "chrF++ 43.83；手机端需先释放 ASR 再加载",
    )

    val MT_1_8B_Q4_K_M = ModelDescriptor(
        id = "mt-hy-mt3-1.8b-q4_k_m",
        family = ModelFamily.MT,
        displayName = "Hy-MT3-1.8B · Q4_K_M",
        fileName = "Hy-MT3-1.8B-Q4_K_M.gguf",
        quantization = "Q4_K_M",
        sizeBytes = 1_348_432_160L,
        sha256 = "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942",
        downloadUrl = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q4_K_M.gguf",
        mirrorUrl = "https://hf-mirror.com/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q4_K_M.gguf",
        minRamMb = 4096,
        estimatedRamMb = 2000,
        notes = "手机端降级备选；低内存设备默认",
    )

    val MT_1_8B_Q8_0 = ModelDescriptor(
        id = "mt-hy-mt3-1.8b-q8_0",
        family = ModelFamily.MT,
        displayName = "Hy-MT3-1.8B · Q8_0",
        fileName = "Hy-MT3-1.8B-Q8_0.gguf",
        quantization = "Q8_0",
        sizeBytes = 1_908_528_448L,
        sha256 = "03e246991a57d31fe01ac203331e032eabd327ffd0098e570411b811f6119af8",
        downloadUrl = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q8_0.gguf",
        mirrorUrl = "https://hf-mirror.com/tencent/Hy-MT3-1.8B-GGUF/resolve/main/Hy-MT3-1.8B-Q8_0.gguf",
        minRamMb = 6144,
        estimatedRamMb = 2500,
        notes = "1.8B 高精度量化",
    )

    /**
     * 会议记录订正模型：Qwen3.8-4B-Distill（qwen35 架构，llama.cpp 需支持 delta_net）。
     *
     * 仅在会议结束、转写完成后按需加载，用于订正 ASR 文本中的同音字 / 标点 / 口语冗余。
     * 与翻译模型共用 [libremeet_mt.so] 的 LlamaNative JNI，但作为独立模型管理（不参与会议内切换）。
     */
    val CORRECTION_QWEN38_4B_Q4_K_M = ModelDescriptor(
        id = "correction-qwen38-4b-q4_k_m",
        family = ModelFamily.CORRECTION,
        displayName = "Qwen3.8-4B-Distill · Q4_K_M（订正）",
        fileName = "Qwen3.8-4B-Q4_K_M.gguf",
        quantization = "Q4_K_M",
        sizeBytes = 2_783_446_304L,
        sha256 = "dec96e8cf2e11b613bb46513dec485377f9ca5a351e71712ee0e244f287c6790",
        downloadUrl = "https://huggingface.co/empero-ai/Qwen3.8-4B-Distill-GGUF/resolve/main/Qwen3.8-4B-Q4_K_M.gguf",
        mirrorUrl = "https://hf-mirror.com/empero-ai/Qwen3.8-4B-Distill-GGUF/resolve/main/Qwen3.8-4B-Q4_K_M.gguf",
        minRamMb = 8192,
        estimatedRamMb = 3200,
        notes = "会议结束后订正记录（qwen35）；仅订正原文，不改写语义，按需加载",
    )

    val asrModels: List<ModelDescriptor> =
        listOf(ASR_Q4_K_M, ASR_Q5_K_M, ASR_Q6_K, ASR_Q8_0)

    val mtModels: List<ModelDescriptor> =
        listOf(MT_7B_Q4_K_M, MT_1_8B_Q4_K_M, MT_1_8B_Q8_0)

    val correctionModels: List<ModelDescriptor> =
        listOf(CORRECTION_QWEN38_4B_Q4_K_M)

    val all: List<ModelDescriptor> = asrModels + mtModels + correctionModels

    fun byId(id: String): ModelDescriptor? = all.firstOrNull { it.id == id }

    fun asrByQuantization(quantization: String): ModelDescriptor =
        asrModels.firstOrNull { it.quantization == quantization } ?: ASR_Q4_K_M

    /**
     * 从下载地址推导 GGUF 文件名：取 URL 路径最后一段（去掉 query / fragment），
     * 仅接受 `.gguf` 结尾；不合法返回 null。
     */
    fun deriveGgufFileName(url: String): String? {
        val path = url.trim().substringBefore('#').substringBefore('?')
        val raw = path.substringAfterLast('/').trim()
        if (raw.isEmpty()) return null
        val sanitized = raw.map { ch ->
            if (ch in "\\/:*?\"<>|" || ch.code < 0x20) '_' else ch
        }.joinToString("")
        if (!sanitized.endsWith(".gguf", ignoreCase = true)) return null
        return sanitized
    }

    /** 从文件名推断量化档（如 Q4_K_M / Q8_0 / IQ4_XS），无法识别时返回「自定义」。 */
    fun deriveQuantization(fileName: String): String {
        val match = Regex(
            "(?i)(IQ\\d+_[A-Z0-9_]+|Q\\d+_[A-Z0-9_]+|BF16|F16|F32)",
        ).find(fileName) ?: return "自定义"
        return match.value.uppercase()
    }

    /** 自定义模型的默认内存档位（下载完成前未知体积：按家族经验值；完成后按体积回填）。 */
    fun defaultRamMbFor(family: ModelFamily): Pair<Int, Int> = when (family) {
        ModelFamily.ASR -> 4096 to 2000
        ModelFamily.MT -> 4096 to 2000
        ModelFamily.CORRECTION -> 8192 to 3200
    }

    /** 按实际 GGUF 体积估算内存档位：预计占用 ≈ 权重 × 1.2，建议内存 = 预计占用 + 应用基线。 */
    fun estimateRamMbFor(sizeBytes: Long): Pair<Int, Int> {
        if (sizeBytes <= 0L) return 4096 to 2000
        val sizeMb = sizeBytes / (1024L * 1024L)
        val estimated = (sizeMb * 12L / 10L).toInt().coerceAtLeast(512)
        val minRam = (estimated + 768).coerceAtLeast(2048)
        return minRam to estimated
    }
}

/** 模型文件管理抽象：下载（断点续传）、SHA-256 校验、侧载导入、删除。 */
interface ModelStore {
    val modelsDir: String

    fun observeState(modelId: String): StateFlow<ModelInstallState>

    /** 重新扫描磁盘并更新所有模型状态（App 启动 / 返回前台时调用）。 */
    suspend fun refresh(models: List<ModelDescriptor> = ModelCatalog.all)

    /** 仅当文件已安装且通过校验时返回其绝对路径。 */
    fun installedPath(model: ModelDescriptor): String?

    /** 已安装文件的真实体积（字节）；未安装返回 null。 */
    fun installedSize(model: ModelDescriptor): Long?

    fun installedDescriptors(): List<ModelDescriptor>

    /** 下载并校验；仅在完整校验通过后才把 .part 重命名为正式文件。可断点续传。 */
    suspend fun download(model: ModelDescriptor): Result<Unit>

    suspend fun cancelDownload(model: ModelDescriptor)

    /** 重新对已安装文件做 SHA-256 校验。 */
    suspend fun verify(model: ModelDescriptor): Boolean

    /** 侧载导入：把 sourcePath 指向的 GGUF 复制到 modelsDir 并校验。 */
    suspend fun importFromPath(model: ModelDescriptor, sourcePath: String): Result<Unit>

    suspend fun delete(model: ModelDescriptor)
}
