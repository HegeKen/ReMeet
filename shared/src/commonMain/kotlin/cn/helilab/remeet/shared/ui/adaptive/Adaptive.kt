package cn.helilab.remeet.shared.ui.adaptive

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 由窗口宽度推导出的三档布局模式：
 *  - [COMPACT]：手机竖屏（宽度 < 600dp）
 *  - [MEDIUM]：平板竖屏 / 手机横屏（宽度 ≥ 600dp）
 *  - [EXPANDED]：平板横屏 / 大屏（宽度 ≥ 840dp）
 */
enum class LayoutMode { COMPACT, MEDIUM, EXPANDED }

/**
 * 页面适配所需的窗口信息（全部由 Material 3 Adaptive 的 `WindowSizeClass` 派生，
 * 仅作为断点数据源，不使用任何 Material 组件）。
 */
@Immutable
data class ReMeetWindowSize(
    val layoutMode: LayoutMode,
    /** 文档 §7 的 `shouldShowSplitPane` 语义：会议页双栏、历史页 List-Detail。 */
    val isWideScreen: Boolean,
    /**
     * 是否用左侧 GlassNavigationRail 替代底部导航栏。
     * Glass 侧栏展开时占 ~262dp，只有 Expanded（≥ 840dp）才足够放得下内容；
     * Medium（600–840dp）继续用底部 GlassNavigationBar，避免内容被压成窄条。
     */
    val useNavigationRail: Boolean,
    val minWidthDp: Int,
    val minHeightDp: Int,
) {
    val isCompact: Boolean get() = layoutMode == LayoutMode.COMPACT
}

/** 默认值为手机竖屏，供未显式提供窗口信息的预览 / 测试使用。 */
val LocalReMeetWindowSize = staticCompositionLocalOf {
    ReMeetWindowSize(
        layoutMode = LayoutMode.COMPACT,
        isWideScreen = false,
        useNavigationRail = false,
        minWidthDp = 411,
        minHeightDp = 891,
    )
}

/**
 * 读取当前窗口尺寸并映射为 [ReMeetWindowSize]。
 *
 * 断点遵循文档 §7 的 `shouldShowSplitPane` 语义：
 * `isWideScreen = width >= 840 || (width >= 600 && width > height)`。
 */
@Composable
fun rememberReMeetWindowSize(): ReMeetWindowSize {
    val sizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val width = sizeClass.minWidthDp
    val height = sizeClass.minHeightDp
    return remember(width, height) {
        val mode = when {
            width >= 840 -> LayoutMode.EXPANDED
            width >= 600 -> LayoutMode.MEDIUM
            else -> LayoutMode.COMPACT
        }
        ReMeetWindowSize(
            layoutMode = mode,
            isWideScreen = width >= 840 || (width >= 600 && width > height),
            useNavigationRail = width >= 840,
            minWidthDp = width,
            minHeightDp = height,
        )
    }
}

/**
 * 在根 Scaffold 给出的 [innerPadding] 基础上叠加页面水平留白与额外上下留白，
 * 避免每页重复拼接系统栏 / 顶栏 / 底部导航的 padding。
 */
@Composable
fun pageContentPadding(
    innerPadding: PaddingValues,
    horizontal: Dp,
    extraBottom: Dp = 0.dp,
    extraTop: Dp = 0.dp,
): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = innerPadding.calculateStartPadding(direction) + horizontal,
        end = innerPadding.calculateEndPadding(direction) + horizontal,
        top = innerPadding.calculateTopPadding() + extraTop,
        bottom = innerPadding.calculateBottomPadding() + extraBottom,
    )
}
