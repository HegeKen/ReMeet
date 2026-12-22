package com.remeet.app

import android.content.Context
import android.util.Log
import com.remeet.shared.app.AppController
import com.remeet.shared.audio.AndroidAudioCapture
import com.remeet.shared.audio.AndroidWavRecordingStore
import com.remeet.shared.audio.AudioCapture
import com.remeet.shared.device.AndroidDeviceProfileProvider
import com.remeet.shared.inference.AndroidAsrEngine
import com.remeet.shared.inference.AndroidCorrectionEngine
import com.remeet.shared.inference.AndroidTranslationEngine
import com.remeet.shared.inference.LlamaNative
import com.remeet.shared.inference.TranscribeNative
import com.remeet.shared.model.AndroidModelStore
import com.remeet.shared.model.ModelStore
import com.remeet.shared.platform.AudioRecordingStore
import com.remeet.shared.platform.DeviceProfileProvider
import com.remeet.shared.platform.FileExportService
import com.remeet.shared.platform.NativeLibraryInfo
import com.remeet.shared.platform.PlatformServices
import com.remeet.shared.platform.SessionStore
import com.remeet.shared.platform.SettingsStore
import com.remeet.shared.storage.AndroidFileExportService
import com.remeet.shared.storage.AndroidSessionStore
import com.remeet.shared.storage.AndroidSettingsStore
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

        val servicesLocal = object : PlatformServices {
            override val modelStore: ModelStore = modelStoreLocal
            override val audioCapture: AudioCapture = audioCaptureLocal
            override val sessionStore: SessionStore = sessionStoreLocal
            override val settingsStore: SettingsStore = settingsStoreLocal
            override val deviceProfileProvider: DeviceProfileProvider = deviceProfileLocal
            override val audioRecordingStore: AudioRecordingStore = audioRecordingLocal
            override val fileExportService: FileExportService = fileExportLocal
            override val clock: () -> Long = { System.currentTimeMillis() }

            override fun nativeLibraryInfo(): NativeLibraryInfo = readNativeLibraryInfo()

            override fun log(tag: String, message: String) {
                Log.d(tag, message)
            }
        }

        appScope = scope
        modelStore = modelStoreLocal
        audioCapture = audioCaptureLocal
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
