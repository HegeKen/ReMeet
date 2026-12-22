package cn.helilab.remeet.shared.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppScreen
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import cn.helilab.remeet.shared.ui.adaptive.rememberReMeetWindowSize
import cn.helilab.remeet.shared.ui.screens.HistoryScreen
import cn.helilab.remeet.shared.ui.screens.MeetingScreen
import cn.helilab.remeet.shared.ui.screens.ModelsScreen
import cn.helilab.remeet.shared.ui.screens.SettingsScreen
import cn.helilab.remeet.shared.ui.theme.GlassPageBackground
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import cn.helilab.remeet.shared.ui.theme.ReMeetTheme
import cn.helilab.remeet.shared.ui.theme.glassSurface
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationRail
import top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.rememberGlassNavigationRailState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Store
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 底部导航 / 侧栏共用的目的地顺序。 */
private val NAV_SCREENS = listOf(
    AppScreen.MEETING,
    AppScreen.HISTORY,
    AppScreen.MODELS,
    AppScreen.SETTINGS,
)

/**
 * 「历史」导航图标：描边时钟（Material History path, Apache-2.0）。
 *
 * 不用 `MiuixIcons.Symbol.Recent` —— 它的字形是**实心黑圆**，在未选中态很突兀，
 * 与其他描边导航图标不一致。这里用 24dp 描边 path 自建 ImageVector，由导航组件统一着色。
 */
private val HistoryNavIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "History",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = PathParser().parsePathString(
            "M13,3c-4.97,0 -9,4.03 -9,9L1,12l3.89,3.89 0.07,0.14L9,12L6,12" +
                "c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06" +
                "l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9z" +
                "M12,8v5l4.28,2.54 0.72,-1.21 -3.5,-2.08V8H12z",
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

/**
 * ReMeet 根 Composable。
 *
 * UI 只依赖 [AppUiState] 与 [AppActions]：所有状态由控制器单向流入，所有交互通过动作回流。
 *
 * 视觉：全部 MIUIX 表面组件使用 0.9.5 的 Glass 系列 —— 顶栏 [GlassTopAppBar]、手机底部
 * [GlassNavigationBar]、平板侧栏 [GlassNavigationRail]，页面卡片 / 弹窗由 `glassSurface`
 * 采样根背景层生成真实的模糊与高光。玻璃采样源是独立的背景层，页面内容（卡片、文字）不在其内，
 * 因此不会出现自采样循环。
 *
 * 布局自适应：
 *  - 手机（Compact）：底部 Glass 导航栏 + 单栏内容；
 *  - 平板 / 宽屏（Medium / Expanded）：可折叠的 GlassNavigationRail + 内容区，
 *    会议页由页面自身渲染 40% / 60% 双栏。
 */
@Composable
fun ReMeetApp(
    state: AppUiState,
    actions: AppActions,
    modifier: Modifier = Modifier,
) {
    ReMeetTheme(themeMode = state.settings.themeMode) {
        val window = rememberReMeetWindowSize()
        val screen = state.screen
        val backdrop = rememberLayerBackdrop()
        val railState = rememberGlassNavigationRailState(initialExpanded = true)
        val navItems = rememberNavItems()
        val selectedIndex = NAV_SCREENS.indexOf(screen).coerceAtLeast(0)

        CompositionLocalProvider(
            LocalReMeetWindowSize provides window,
            LocalGlassBackdrop provides backdrop,
        ) {
            Box(modifier = modifier.fillMaxSize()) {
                // ① 背景层：只记录渐变 / 光晕。所有 Glass 组件都从这里采样。
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .layerBackdrop(backdrop),
                ) {
                    GlassPageBackground()
                }

                // ② 页面脚手架（透明底，让光晕透出）。顶栏 / 底栏由 Glass 组件绘制。
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color.Transparent,
                    topBar = {
                        GlassTopAppBar(
                            title = screen.title(),
                            subtitle = screen.subtitle(),
                            backdrop = backdrop,
                            expandable = false,
                        )
                    },
                    bottomBar = {
                        if (!window.useNavigationRail) {
                            GlassNavigationBar(
                                items = navItems,
                                selectedIndex = selectedIndex,
                                onSelect = { actions.navigate(NAV_SCREENS[it]) },
                                backdrop = backdrop,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                selectedColor = MiuixTheme.colorScheme.primary,
                                unselectedColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                            )
                        }
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        // 平板：侧栏展开时给内容让出宽度（跟随折叠动画的 progress）。
                        val railInset = if (window.useNavigationRail) {
                            (GlassNavigationRailDefaults.Margin + GlassNavigationRailDefaults.ExpandedWidth) *
                                railState.progress
                        } else {
                            0.dp
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = railInset),
                        ) {
                            when (screen) {
                                AppScreen.MEETING -> MeetingScreen(
                                    state = state,
                                    actions = actions,
                                    contentPadding = innerPadding,
                                )

                                AppScreen.HISTORY -> HistoryScreen(
                                    state = state,
                                    actions = actions,
                                    contentPadding = innerPadding,
                                )

                                AppScreen.SETTINGS -> SettingsScreen(
                                    state = state,
                                    actions = actions,
                                    contentPadding = innerPadding,
                                )

                                AppScreen.MODELS -> ModelsScreen(
                                    state = state,
                                    actions = actions,
                                    contentPadding = innerPadding,
                                )
                            }
                        }

                        if (window.useNavigationRail) {
                            GlassNavigationRail(
                                items = navItems,
                                selectedIndex = selectedIndex,
                                onSelect = { actions.navigate(NAV_SCREENS[it]) },
                                backdrop = backdrop,
                                state = railState,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(top = innerPadding.calculateTopPadding()),
                                defaultWindowInsetsPadding = false,
                                labelStyle = MiuixTheme.textStyles.body1,
                                selectedColor = MiuixTheme.colorScheme.primary,
                                unselectedColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                            )
                        }
                    }
                }

                // 全局轻量提示：toast 出现后 2.6s 自动消失。
                state.toast?.let { message ->
                    LaunchedEffect(message) {
                        delay(2_600L)
                        actions.dismissMessage()
                    }
                    ToastCard(text = message)
                }

                // 订正进度：会议结束后本地模型订正中，持续显示直到完成。
                state.correctionStatus?.let { message ->
                    StatusBanner(text = message)
                }

                // 初始化遮罩：首次加载设置 / 设备信息 / 模型状态时短暂显示。
                if (state.initializing) {
                    InitializingOverlay()
                }
            }
        }
    }
}

private fun AppScreen.title(): String = when (this) {
    AppScreen.MEETING -> "会议"
    AppScreen.HISTORY -> "历史"
    AppScreen.SETTINGS -> "设置"
    AppScreen.MODELS -> "模型"
}

private fun AppScreen.subtitle(): String = when (this) {
    AppScreen.MEETING -> "离线转写与翻译"
    AppScreen.HISTORY -> "会议记录"
    AppScreen.SETTINGS -> "偏好与设备"
    AppScreen.MODELS -> "下载 · 校验 · 侧载"
}

/** GlassNavigationBar / Rail 要求 ImageVector 目的地图标，由 Symbol 可变图标转换而来。 */
@Composable
private fun rememberNavItems(): List<GlassNavigationItem> = remember {
    listOf(
        GlassNavigationItem(MiuixIcons.Symbol.Mic.toImageVector(SymbolWeights.Medium), label = "会议"),
        GlassNavigationItem(HistoryNavIcon, label = "历史"),
        GlassNavigationItem(MiuixIcons.Symbol.Store.toImageVector(SymbolWeights.Medium), label = "模型"),
        GlassNavigationItem(MiuixIcons.Symbol.Settings.toImageVector(SymbolWeights.Medium), label = "设置"),
    )
}

/** 底部居中的轻量 toast 玻璃卡片。 */
@Composable
private fun ToastCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 104.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .glassSurface(shape = GlassShape(18.dp), shadow = GlassShadows.Regular)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 底部居中的状态横幅（订正进度等持续状态提示，避免遮挡页面标题区）。 */
@Composable
private fun StatusBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 148.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .glassSurface(shape = GlassShape(16.dp), shadow = GlassShadows.Low)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 初始化遮罩（非阻塞，仅覆盖内容区顶部提示）。 */
@Composable
private fun InitializingOverlay() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 98.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .glassSurface(shape = GlassShape(16.dp), shadow = GlassShadows.Low)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = "正在准备模型与设备信息…",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurface,
            )
        }
    }
}
