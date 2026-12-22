package com.remeet.shared.platform

import com.remeet.shared.audio.AudioCapture
import com.remeet.shared.domain.AppSettings
import com.remeet.shared.domain.DeviceProfile
import com.remeet.shared.domain.MeetingSession
import com.remeet.shared.model.ModelStore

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
    val clock: () -> Long
    fun nativeLibraryInfo(): NativeLibraryInfo
    fun log(tag: String, message: String)
}
