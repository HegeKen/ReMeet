package cn.helilab.remeet.app

import android.content.Context
import android.util.Log
import cn.helilab.remeet.shared.app.AppController
import cn.helilab.remeet.shared.audio.AndroidAudioCapture
import cn.helilab.remeet.shared.audio.AndroidAudioImportService
import cn.helilab.remeet.shared.audio.AndroidAudioPlaybackService
import cn.helilab.remeet.shared.audio.AndroidWavRecordingStore
import cn.helilab.remeet.shared.audio.AudioCapture
import cn.helilab.remeet.shared.device.AndroidDeviceProfileProvider
import cn.helilab.remeet.shared.inference.AndroidAsrEngine
import cn.helilab.remeet.shared.inference.AndroidCorrectionEngine
import cn.helilab.remeet.shared.inference.AndroidTranslationEngine
import cn.helilab.remeet.shared.inference.LlamaNative
import cn.helilab.remeet.shared.inference.TranscribeNative
import cn.helilab.remeet.shared.model.AndroidModelFilePicker
import cn.helilab.remeet.shared.model.AndroidModelStore
import cn.helilab.remeet.shared.model.ModelStore
import cn.helilab.remeet.shared.platform.AudioImportService
import cn.helilab.remeet.shared.platform.AudioPlaybackService
import cn.helilab.remeet.shared.platform.AudioRecordingStore
import cn.helilab.remeet.shared.platform.DeviceProfileProvider
import cn.helilab.remeet.shared.platform.DocumentExportService
import cn.helilab.remeet.shared.platform.FileExportService
import cn.helilab.remeet.shared.platform.ModelFilePicker
import cn.helilab.remeet.shared.platform.NativeLibraryInfo
import cn.helilab.remeet.shared.platform.PlatformServices
import cn.helilab.remeet.shared.platform.SessionKeepAlive
import cn.helilab.remeet.shared.platform.SessionStore
import cn.helilab.remeet.shared.platform.SettingsStore
import cn.helilab.remeet.shared.storage.AndroidDocumentExportService
import cn.helilab.remeet.shared.storage.AndroidFileExportService
import cn.helilab.remeet.shared.storage.AndroidSessionStore
import cn.helilab.remeet.shared.storage.AndroidSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 进程级依赖图（手工 DI 容器）。
 *
 * 在 [ReMeetApplication.onCreate] 中调用一次 [init]，此后 [controller] 为进程单例：
 * Activity 因配置变更 / 重建时复用同一控制器（[AppController.initialize] 幂等），
 * 仅进程重建时才会重新创建。
 */
object AppGraph {

    private const val TAG = "ReMeetGraph"

    private var initialized = false

    /** 应用级 CoroutineScope（进程生命周期，SupervisorJob 保证子任务失败互不影响）。 */
    private lateinit var appScope: CoroutineScope

    /** 进程级 AppController。 */
    lateinit var controller: AppController
        private set

    lateinit var modelStore: AndroidModelStore
        private set

    lateinit var audioCapture: AndroidAudioCapture
        private set

    /** SAF 文档导出服务（MainActivity 需注入 ActivityResultLauncher）。 */
    lateinit var documentExportService: AndroidDocumentExportService
        private set

    /** 系统音频选择器导入服务（MainActivity 需注入 ActivityResultLauncher）。 */
    lateinit var audioImportService: AndroidAudioImportService
        private set

    /** 本地 GGUF 模型文件选择服务（MainActivity 需注入 ActivityResultLauncher）。 */
    lateinit var modelFilePicker: AndroidModelFilePicker
        private set

    /** 历史录音应用内回放服务。 */
    lateinit var audioPlaybackService: AndroidAudioPlaybackService
        private set

    lateinit var services: PlatformServices
        private set

    val isInitialized: Boolean
        @Synchronized get() = initialized

    /**
     * 幂等初始化：重复调用（例如 Activity 兜底调用）直接返回。
     * NativeBindings 的 version()/isAvailable 查询会触发 .so 加载；缺失时返回安全默认值，绝不抛异常。
     */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext ?: context

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val modelStoreLocal = AndroidModelStore(appContext)
        val audioCaptureLocal = AndroidAudioCapture(appContext)
        val sessionStoreLocal = AndroidSessionStore(appContext)
        val settingsStoreLocal = AndroidSettingsStore(appContext)
        val deviceProfileLocal = AndroidDeviceProfileProvider(appContext)
        val audioRecordingLocal = AndroidWavRecordingStore(appContext)
        val fileExportLocal = AndroidFileExportService(appContext)
        val documentExportLocal = AndroidDocumentExportService(appContext, scope)
        val audioImportLocal = AndroidAudioImportService(appContext, scope)
        val audioPlaybackLocal = AndroidAudioPlaybackService(appContext, scope)
        val modelFilePickerLocal = AndroidModelFilePicker(appContext, scope)
        val sessionKeepAliveLocal = AndroidSessionKeepAlive(appContext)

        val servicesLocal = object : PlatformServices {
            override val modelStore: ModelStore = modelStoreLocal
            override val audioCapture: AudioCapture = audioCaptureLocal
            override val sessionStore: SessionStore = sessionStoreLocal
            override val settingsStore: SettingsStore = settingsStoreLocal
            override val deviceProfileProvider: DeviceProfileProvider = deviceProfileLocal
            override val audioRecordingStore: AudioRecordingStore = audioRecordingLocal
            override val fileExportService: FileExportService = fileExportLocal
            override val documentExportService: DocumentExportService = documentExportLocal
            override val audioImportService: AudioImportService = audioImportLocal
            override val modelFilePicker: ModelFilePicker = modelFilePickerLocal
            override val audioPlaybackService: AudioPlaybackService = audioPlaybackLocal
            override val sessionKeepAlive: SessionKeepAlive = sessionKeepAliveLocal
            override val clock: () -> Long = { System.currentTimeMillis() }

            override fun utcOffsetMinutes(epochMillis: Long): Int =
                java.util.TimeZone.getDefault().getOffset(epochMillis) / 60_000

            override fun nativeLibraryInfo(): NativeLibraryInfo = readNativeLibraryInfo()

            override fun log(tag: String, message: String) {
                Log.d(tag, message)
            }
        }

        appScope = scope
        modelStore = modelStoreLocal
        audioCapture = audioCaptureLocal
        documentExportService = documentExportLocal
        audioImportService = audioImportLocal
        modelFilePicker = modelFilePickerLocal
        audioPlaybackService = audioPlaybackLocal
        services = servicesLocal
        controller = AppController(
            scope = scope,
            services = servicesLocal,
            asrEngine = AndroidAsrEngine(),
            translationEngine = AndroidTranslationEngine(),
            correctionEngine = AndroidCorrectionEngine(),
        )
        initialized = true

        val info = readNativeLibraryInfo()
        Log.i(
            TAG,
            "AppGraph 已初始化：asrNative=${info.asrAvailable} (${info.asrVersion}), " +
                "mtNative=${info.mtAvailable} (${info.mtVersion}), " +
                "modelsDir=${modelStoreLocal.modelsDir}, sideloadDir=${modelStoreLocal.sideloadModelsDir}",
        )
    }

    /** 原生推理库信息：任一 .so 缺失时安全降级（available=false, version=""）。 */
    private fun readNativeLibraryInfo(): NativeLibraryInfo {
        val asrAvailable = runCatching { TranscribeNative.isAvailable }.getOrDefault(false)
        val mtAvailable = runCatching { LlamaNative.isAvailable }.getOrDefault(false)
        val asrVersion = if (asrAvailable) {
            runCatching { TranscribeNative.version() }.getOrDefault("").orEmpty()
        } else {
            ""
        }
        val mtVersion = if (mtAvailable) {
            runCatching { LlamaNative.version() }.getOrDefault("").orEmpty()
        } else {
            ""
        }
        return NativeLibraryInfo(
            asrAvailable = asrAvailable,
            mtAvailable = mtAvailable,
            asrVersion = asrVersion,
            mtVersion = mtVersion,
        )
    }
}
