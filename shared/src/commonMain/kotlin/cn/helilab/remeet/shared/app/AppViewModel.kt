package cn.helilab.remeet.shared.app

import androidx.lifecycle.ViewModel
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.domain.MemoryPressureLevel
import kotlinx.coroutines.flow.StateFlow

/**
 * 顶层 ViewModel：把进程级 [AppController] 适配给 Compose 生命周期。
 *
 * 控制器由 `AppGraph` 以进程级单例持有，因此 [onCleared] 不释放引擎/会话，
 * 仅解除自身引用——Activity 重建后新的 ViewModel 仍复用同一控制器与状态。
 */
class AppViewModel(private val controller: AppController) : ViewModel(), AppActions by controller {

    val state: StateFlow<AppUiState> get() = controller.state

    init {
        controller.initialize()
    }

    fun onResume() {
        controller.onResume()
    }

    fun onMemoryPressure(level: MemoryPressureLevel) {
        controller.onMemoryPressure(level)
    }
}
