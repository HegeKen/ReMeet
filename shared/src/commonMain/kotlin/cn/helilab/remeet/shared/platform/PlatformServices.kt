package cn.helilab.remeet.shared.platform

import cn.helilab.remeet.shared.audio.AudioCapture
import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.DeviceProfile
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.model.ModelStore

/** 会议历史持久化。 */
interface SessionStore {
    suspend fun loadAll(): List<MeetingSession>
    suspend fun save(session: MeetingSession)
    suspend fun delete(sessionId: String)
}

/** 设置持久化（JSON）。 */
interface SettingsStore {
    fun load(): AppSettings
    fun save(settings: AppSettings)
}

/** 设备档位快照。 */
interface DeviceProfileProvider {
    suspend fun snapshot(): DeviceProfile
}

/**
 * 会议录音落盘：会议期间接收 16 kHz / mono / PCM16 帧，结束时生成标准 WAV 文件。
 *
 * 实现应把文件写到应用私有目录（录音属于隐私数据，不直接进公共相册），
 * 导出时再由 [FileExportService] 拷贝到可分享目录。
 */
interface AudioRecordingStore {
    /** 开始一场录音，返回是否成功创建文件。 */
    fun start(sessionId: String): Boolean

    /** 追加一帧 PCM16 采样（采集线程调用，实现需线程安全且低开销）。 */
    fun appendPcm(pcm: ShortArray)

    /** 结束并回填 WAV 头，返回文件绝对路径；无数据返回 null。 */
    fun finish(): String?

    /** 丢弃当前录音（采集失败 / 会话回滚）。 */
    fun discard()

    /** 已结束会议的历史录音路径（按会话 id 查找）。 */
    fun path(sessionId: String): String?

    /**
     * 把导入的整段录音（16 kHz / 单声道 / PCM16）直接写成 `<sessionId>.wav`，
     * 使其与会议期间落盘的录音一样可被历史页回放 / 导出。
     */
    fun saveImported(sessionId: String, pcm: ShortArray): String?

    /** 删除某场会议的录音文件（删除会议记录时一并清理）。 */
    fun delete(sessionId: String)

    /**
     * 分块读取已保存会议录音的 16 kHz / 单声道 / PCM16 采样，供「仅录音后补转写」使用。
     * 每次回调一块 PCM（最多 [chunkSamples] 个采样），避免整段录音常驻内存。
     * 文件不存在、为空或读取失败返回 false。
     */
    suspend fun forEachPcmChunk(
        sessionId: String,
        chunkSamples: Int,
        onChunk: suspend (ShortArray) -> Unit,
    ): Boolean
}

/** 导出文件到应用外部私有目录，并可发起系统分享。 */
interface FileExportService {
    /** 以 UTF-8 写入文本文件，返回绝对路径；失败返回 null。 */
    fun writeText(name: String, content: String): String?

    /** 把已有文件复制到导出目录，返回绝对路径；失败返回 null。 */
    fun copyFile(sourcePath: String, targetName: String): String?

    /** 发起系统分享（ACTION_SEND），返回是否已成功发出 Intent。 */
    fun share(path: String, mimeType: String): Boolean

    /** 导出目录绝对路径（供 UI 提示用户）。 */
    fun exportsDir(): String
}

/**
 * 通过系统文档 UI（Android Storage Access Framework）导出文件。
 *
 * 与 [FileExportService.share] 并存：分享路径保留，同时提供「另存为文档」路径。
 * Android 端默认用 `ACTION_CREATE_DOCUMENT` 新建文档；[overwriteExisting] 为 true 时改用
 * `ACTION_OPEN_DOCUMENT` 选择已有文档并覆盖写入（系统的新建文档界面遇到同名文件会
 * 自动生成 “(1)” 副本，不能替换原文件）。
 */
interface DocumentExportService {
    /**
     * 弹出系统“另存为”文档选择器并写入 UTF-8 文本。
     * @param overwriteExisting true：打开“选择已有文档”并覆盖；false：新建文档。
     * @return 是否成功发起选择器（最终写入结果通过 [onResult] 回调：true 成功）。
     */
    fun saveText(
        suggestedName: String,
        mimeType: String,
        content: String,
        overwriteExisting: Boolean = false,
        onResult: (Boolean) -> Unit = {},
    ): Boolean

    /**
     * 弹出系统“另存为”文档选择器并复制已有文件（会议录音 WAV）。
     * @param overwriteExisting true：打开“选择已有文档”并覆盖；false：新建文档。
     * @return 是否成功发起选择器。
     */
    fun saveFile(
        suggestedName: String,
        mimeType: String,
        sourcePath: String,
        overwriteExisting: Boolean = false,
        onResult: (Boolean) -> Unit = {},
    ): Boolean
}

/** 用户从系统文档选择器选中的一段录音（已解码为 16 kHz / 单声道 / PCM16）。 */
class PickedAudio(
    val displayName: String,
    val pcm: ShortArray,
    val durationMs: Long,
)

/**
 * 会议录音 / 视频导入：通过系统文档选择器（`ACTION_OPEN_DOCUMENT`）挑选音频或视频文件，
 * 取音轨解码 / 重采样为 16 kHz 单声道 PCM16 后交给会议编排器做本地语音转文字
 * （视频画面被忽略，只提取音轨）。
 */
interface AudioImportService {
    /**
     * 弹出系统音频选择器；选择并解码完成后回调（取消 / 失败回调 null）。
     * @return 是否成功发起选择器。
     */
    fun pickAudio(onPicked: (PickedAudio?) -> Unit): Boolean
}

/** 用户从系统文件选择器选中的本地 GGUF 模型文件。 */
class PickedModelFile(
    /** 文件原始名称（如 `Qwen3-ASR-1.7B-Q4_K_M.gguf`）。 */
    val displayName: String,
    /** 可供模型仓库读取的地址（Android 端为 `content://` URI）。 */
    val uri: String,
)

/**
 * 本地 GGUF 模型文件选择（系统文档选择器）。
 * 选中后交给模型仓库复制到应用模型目录并校验，无需用户手动输入绝对路径。
 */
interface ModelFilePicker {
    /**
     * 弹出系统文件选择器；选中后回调文件信息（取消 / 失败回调 null）。
     * @return 是否成功发起选择器。
     */
    fun pickGguf(onPicked: (PickedModelFile?) -> Unit): Boolean
}

/** 应用内回放的状态（供历史页的播放控制条消费）。 */
data class AudioPlaybackState(
    val sessionId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String? = null,
)

/** 应用内会议录音回放（历史页）。 */
interface AudioPlaybackService {
    val state: kotlinx.coroutines.flow.StateFlow<AudioPlaybackState>

    /** 从 0 开始播放指定会话的录音。 */
    fun play(sessionId: String, path: String, durationHintMs: Long)
    fun pause()
    fun resume()
    fun seekTo(positionMs: Long)
    fun stop()
    fun release()
}

/**
 * 会议进行中的后台保活：Android 实现为麦克风类型前台服务 + 部分唤醒锁，
 * 保证熄屏后音频采集与转写仍能继续、进程不被系统回收。
 */
interface SessionKeepAlive {
    /** 开始保活；[title] 用于前台服务通知文案。 */
    fun start(title: String)

    /** 停止保活（会议结束 / 启动失败回滚）。 */
    fun stop()
}

/** 原生推理库可用性信息（供 UI 与自检展示）。 */
data class NativeLibraryInfo(
    val asrAvailable: Boolean,
    val mtAvailable: Boolean,
    val asrVersion: String,
    val mtVersion: String,
)

/** Android 平台向 shared 注入的全部依赖。 */
interface PlatformServices {
    val modelStore: ModelStore
    val audioCapture: AudioCapture
    val sessionStore: SessionStore
    val settingsStore: SettingsStore
    val deviceProfileProvider: DeviceProfileProvider
    val audioRecordingStore: AudioRecordingStore
    val fileExportService: FileExportService
    /** SAF「另存为文档」出口（保留原分享路径 [fileExportService]）。 */
    val documentExportService: DocumentExportService
    /** 会议录音导入（系统文件选择器 → 解码 → 转写）。 */
    val audioImportService: AudioImportService
    /** 本地 GGUF 模型文件选择（通用导入 → 本地文件）。 */
    val modelFilePicker: ModelFilePicker
    /** 历史会议录音的应用内回放。 */
    val audioPlaybackService: AudioPlaybackService
    /** 会议录音期间的后台保活（熄屏继续录音）。 */
    val sessionKeepAlive: SessionKeepAlive
    val clock: () -> Long

    /** 设备本地时区在 [epochMillis] 时刻相对 UTC 的偏移（分钟；东八区为 +480）。 */
    fun utcOffsetMinutes(epochMillis: Long): Int
    fun nativeLibraryInfo(): NativeLibraryInfo
    fun log(tag: String, message: String)
}
