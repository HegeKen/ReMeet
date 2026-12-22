package com.remeet.shared.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.remeet.shared.domain.AppActions
import com.remeet.shared.domain.AppScreen
import com.remeet.shared.domain.AppUiState
import com.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import com.remeet.shared.ui.adaptive.rememberReMeetWindowSize
import com.remeet.shared.ui.screens.HistoryScreen
import com.remeet.shared.ui.screens.MeetingScreen
import com.remeet.shared.ui.screens.ModelsScreen
import com.remeet.shared.ui.screens.SettingsScreen
import com.remeet.shared.ui.theme.ReMeetTheme
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Mic
import top.yukonga.miuix.kmp.icon.extended.Recent
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Store
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * ReMeet 根 Composable。
 *
 * UI 只依赖 [AppUiState] 与 [AppActions]：所有状态由控制器单向流入，所有交互通过动作回流。
 * 布局自适应：
 *  - 手机（Compact）：底部 [NavigationBar] + 单栏内容；
 *  - 平板 / 宽屏（Medium / Expanded）：左侧 [NavigationRail] + 内容区，会议页由页面自身渲染双栏。
 */
@Composable
fun ReMeetApp(
    state: AppUiState,
    actions: AppActions,
    modifier: Modifier = Modifier,
) {
    ReMeetTheme(themeMode = state.settings.themeMode) {
        val window = rememberReMeetWindowSize()
        CompositionLocalProvider(LocalReMeetWindowSize provides window) {
            val screen = state.screen
            Scaffold(
                modifier = modifier.fillMaxSize(),
                topBar = {
                    SmallTopAppBar(
                        title = screen.title(),
                        subtitle = screen.subtitle(),
                    )
                },
                bottomBar = {
                    if (!window.useNavigationRail) {
                        BottomNavigation(state = state, actions = actions)
                    }
                },
            ) { innerPadding ->
                Row(modifier = Modifier.fillMaxSize()) {
                    if (window.useNavigationRail) {
                        RailNavigation(
                            state = state,
                            actions = actions,
                            contentPadding = innerPadding,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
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

@Composable
private fun BottomNavigation(state: AppUiState, actions: AppActions) {
    NavigationBar {
        NavigationBarItem(
            selected = state.screen == AppScreen.MEETING,
            onClick = { actions.navigate(AppScreen.MEETING) },
            icon = MiuixIcons.Mic,
            label = "会议",
        )
        NavigationBarItem(
            selected = state.screen == AppScreen.HISTORY,
            onClick = { actions.navigate(AppScreen.HISTORY) },
            icon = MiuixIcons.Recent,
            label = "历史",
        )
        NavigationBarItem(
            selected = state.screen == AppScreen.MODELS,
            onClick = { actions.navigate(AppScreen.MODELS) },
            icon = MiuixIcons.Store,
            label = "模型",
        )
        NavigationBarItem(
            selected = state.screen == AppScreen.SETTINGS,
            onClick = { actions.navigate(AppScreen.SETTINGS) },
            icon = MiuixIcons.Settings,
            label = "设置",
        )
    }
}

@Composable
private fun RailNavigation(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    // Scaffold 的 body 与 topBar 均从 (0,0) 开始，topBar 覆盖在 body 之上；
    // contentPadding.top 已包含「系统栏 + TopAppBar 高度」。NavigationRail 必须显式避让，
    // 否则其首个「会议」项会被 TopAppBar 覆盖（真机实测）。
    NavigationRail(
        modifier = Modifier.padding(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding(),
        ),
        defaultWindowInsetsPadding = false,
    ) {
        NavigationRailItem(
            selected = state.screen == AppScreen.MEETING,
            onClick = { actions.navigate(AppScreen.MEETING) },
            icon = MiuixIcons.Mic,
            label = "会议",
        )
        NavigationRailItem(
            selected = state.screen == AppScreen.HISTORY,
            onClick = { actions.navigate(AppScreen.HISTORY) },
            icon = MiuixIcons.Recent,
            label = "历史",
        )
        NavigationRailItem(
            selected = state.screen == AppScreen.MODELS,
            onClick = { actions.navigate(AppScreen.MODELS) },
            icon = MiuixIcons.Store,
            label = "模型",
        )
        NavigationRailItem(
            selected = state.screen == AppScreen.SETTINGS,
            onClick = { actions.navigate(AppScreen.SETTINGS) },
            icon = MiuixIcons.Settings,
            label = "设置",
        )
    }
}

/** 底部居中的轻量 toast 卡片。 */
@Composable
private fun ToastCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 96.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MiuixTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            )
        }
    }
}

/** 顶部居中的状态横幅（订正进度等持续状态提示）。 */
@Composable
private fun StatusBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MiuixTheme.colorScheme.primaryContainer,
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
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
            .padding(top = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MiuixTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = "正在准备模型与设备信息…",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}
