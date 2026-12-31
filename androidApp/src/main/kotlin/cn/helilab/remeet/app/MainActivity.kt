package cn.helilab.remeet.app

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import cn.helilab.remeet.shared.app.AppViewModel
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import cn.helilab.remeet.shared.domain.ThemeMode
import cn.helilab.remeet.shared.ui.ReMeetApp

/**
 * 唯一 Activity：承载 Compose 根 [ReMeetApp]。
 *
 * - 进程级 [AppGraph.controller] 通过 [AppViewModel] 适配给 Compose（状态单一来源）；
 * - 旋转 / 分屏 / 字体等配置变更由 Manifest 的 `configChanges` 自行处理，不重建 Activity；
 * - `onTrimMemory` 映射为 [MemoryPressureLevel] 转发给控制器（文档 §7.4）；
 * - 启动时仅申请 RECORD_AUDIO（必需）。
 */
class MainActivity : ComponentActivity() {

    private val controllerViewModel: AppViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                AppGraph.init(applicationContext) // 幂等兜底（正常已在 Application.onCreate 完成）
                return AppViewModel(AppGraph.controller) as T
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val micGranted = result[Manifest.permission.RECORD_AUDIO]
            ?: hasPermission(Manifest.permission.RECORD_AUDIO)
        Log.i(TAG, "权限请求结果：RECORD_AUDIO=$micGranted, all=$result")
    }

    /**
     * SAF 文档导出：ACTION_CREATE_DOCUMENT（新建）或 ACTION_OPEN_DOCUMENT（保存替换已有文档）。
     * 两个 action 都由同一个 StartActivityForResult 启动器接收，返回的 content:// URI
     * 交给 AndroidDocumentExportService 写入。
     */
    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.data else null
        AppGraph.documentExportService.onActivityResult(uri)
    }

    /**
     * SAF 音频选择（ACTION_OPEN_DOCUMENT）：会议页「导入」会议录音时使用。
     * 返回的 content:// URI 交给 AndroidAudioImportService 解码为 16 kHz PCM。
     */
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.data else null
        AppGraph.audioImportService.onActivityResult(uri)
    }

    /**
     * SAF 本地模型文件选择（ACTION_OPEN_DOCUMENT）：模型页「通用导入 → 本地文件」使用。
     * 返回的 content:// URI 交给 AndroidModelStore 流式复制到模型目录。
     */
    private val pickModelFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.data else null
        AppGraph.modelFilePicker.onActivityResult(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // 在 setContent 之前先创建 ViewModel，确保控制器初始化在 onCreate 内同步触发
        val viewModel = controllerViewModel

        // 把 ActivityResultLauncher 注入共享层服务（SAF 另存为 / 音频选择）。
        AppGraph.documentExportService.attachLauncher { intent -> createDocumentLauncher.launch(intent) }
        AppGraph.audioImportService.attachLauncher { intent -> openDocumentLauncher.launch(intent) }
        AppGraph.modelFilePicker.attachLauncher { intent -> pickModelFileLauncher.launch(intent) }

        requestRequiredPermissionsIfNeeded()

        setContent {
            val state by viewModel.state.collectAsState()
            // 应用内主题（跟随系统 / 浅色 / 深色）可能与系统当前模式不同；
            // Activity 声明了 configChanges=uiMode 不会重建，因此需随主题变化主动刷新状态栏图标明暗。
            val darkTheme = when (state.settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            ReMeetApp(
                state = state,
                actions = viewModel,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { controllerViewModel.onResume() }
            .onFailure { Log.w(TAG, "onResume 刷新失败", it) }
    }

    override fun onDestroy() {
        runCatching { AppGraph.documentExportService.detachLauncher() }
        runCatching { AppGraph.audioImportService.detachLauncher() }
        runCatching { AppGraph.modelFilePicker.detachLauncher() }
        super.onDestroy()
    }

    // API 34 起部分 TRIM_MEMORY_* 常量标记废弃（高等级不再回调），但仍需兼容低版本设备的内存压力回调。
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val pressure = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> MemoryPressureLevel.MODERATE
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            -> MemoryPressureLevel.CRITICAL
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            -> MemoryPressureLevel.BACKGROUND
            else -> MemoryPressureLevel.NONE
        }
        if (pressure != MemoryPressureLevel.NONE) {
            Log.i(TAG, "onTrimMemory level=$level -> $pressure")
            runCatching { controllerViewModel.onMemoryPressure(pressure) }
                .onFailure { Log.w(TAG, "转发内存压力失败", it) }
        }
    }

    private fun requestRequiredPermissionsIfNeeded() {
        val missing = buildList {
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            // Android 13+ 通知权限：用于展示「会议录音中」的常驻保活通知（拒绝也不影响前台服务运行）。
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (missing.isNotEmpty()) {
            runCatching { permissionLauncher.launch(missing.toTypedArray()) }
                .onFailure { Log.w(TAG, "请求权限失败", it) }
        }
    }

    private fun hasPermission(permission: String): Boolean = try {
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    private companion object {
        const val TAG = "ReMeetMain"
    }
}
