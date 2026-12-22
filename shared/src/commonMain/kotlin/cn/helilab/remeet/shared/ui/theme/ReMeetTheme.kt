package cn.helilab.remeet.shared.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import cn.helilab.remeet.shared.domain.ThemeMode
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * ReMeet 的语义色板。
 *
 * 品牌主色取 MIUIX 亮色方案默认的 `#3482FF`，明暗两套方案共用同一主色以保证产品辨识度；
 * 录音红、成功绿、警告橙在深色背景上需要略亮的变体（由 [recordingColor] 等按当前方案切换）。
 */
object ReMeetColors {

    /** 品牌主色（翻译中、主操作、强调）。 */
    val Primary = Color(0xFF3482FF)

    /** 按压 / 变体主色。 */
    val PrimaryVariant = Color(0xFF1F6BFF)

    /** 主色浅底，用于图标圆底等容器。 */
    val PrimaryTint = Color(0xFFEAF2FF)

    /** 录音红（浅色方案）。 */
    val Recording = Color(0xFFE53935)

    /** 录音红（深色方案，略亮以保证可读）。 */
    val RecordingOnDark = Color(0xFFFF6B6B)

    /** 成功绿（浅色方案）。 */
    val Success = Color(0xFF16A34A)

    /** 成功绿（深色方案）。 */
    val SuccessOnDark = Color(0xFF4ADE80)

    /** 警告橙（浅色方案）。 */
    val Warning = Color(0xFFF59E0B)

    /** 警告橙（深色方案）。 */
    val WarningOnDark = Color(0xFFFBBF24)

    /** 中性状态胶囊（浅色方案）。 */
    val Neutral = Color(0xFF6B7280)

    /** 中性状态胶囊（深色方案）。 */
    val NeutralOnDark = Color(0xFF9CA3AF)
}

/** 浅色方案：品牌主色固定为 `#3482FF`，其余角色沿用 MIUIX 默认值。 */
private val ReMeetLightColors: Colors = lightColorScheme(
    primary = ReMeetColors.Primary,
    onPrimary = Color.White,
    primaryVariant = ReMeetColors.PrimaryVariant,
    onPrimaryVariant = Color(0xFFD6E4FF),
    primaryContainer = Color(0xFF5A9BFF),
    onPrimaryContainer = Color.White,
    disabledPrimary = Color(0xFFB9D2FF),
    disabledOnPrimary = Color(0xFFF2F7FF),
    disabledPrimaryButton = Color(0xFFB9D2FF),
    disabledOnPrimaryButton = Color.White,
    disabledPrimarySlider = Color(0xFFA9C6F2),
    tertiaryContainer = ReMeetColors.PrimaryTint,
    onTertiaryContainer = ReMeetColors.Primary,
    sliderKeyPointForeground = Color(0xFF6E9FFF),
)

/** 深色方案：与浅色共用 `#3482FF` 品牌主色，容器色沿用 MIUIX 深色默认值。 */
private val ReMeetDarkColors: Colors = darkColorScheme(
    primary = ReMeetColors.Primary,
    onPrimary = Color.White,
    primaryVariant = ReMeetColors.PrimaryVariant,
    onPrimaryVariant = Color(0xFFD6E4FF),
    primaryContainer = Color(0xFF1B2E7A),
    onPrimaryContainer = Color(0xFFD6E4FF),
    disabledPrimary = Color(0xFF2A3A66),
    disabledOnPrimary = Color(0xFF9AA7CC),
    disabledPrimaryButton = Color(0xFF2A3A66),
    disabledOnPrimaryButton = Color(0xFF9AA7CC),
    disabledPrimarySlider = Color(0xFF33427A),
    tertiaryContainer = Color(0xFF16244F),
    onTertiaryContainer = Color(0xFFB9C6FF),
    sliderKeyPointForeground = Color(0xFF6E8CFF),
)

/** 将持久化的 [ThemeMode] 映射为 MIUIX 的 [ColorSchemeMode]。 */
fun ThemeMode.toColorSchemeMode(): ColorSchemeMode = when (this) {
    ThemeMode.SYSTEM -> ColorSchemeMode.System
    ThemeMode.LIGHT -> ColorSchemeMode.Light
    ThemeMode.DARK -> ColorSchemeMode.Dark
}

/**
 * ReMeet 的 MIUIX 主题。
 *
 * ## 文字层级约定（新增页面请遵循）
 *  - 页面 / 分区标题：`onBackground`（坐在页面背景上）、卡片内标题：`onSurface`。
 *  - 正文 / 次级说明：`onSurfaceSecondary`。
 *  - 脚注、时间戳、单位、状态说明：`onSurfaceVariantSummary`。
 *  - 禁用态：使用组件自身的 `disabled*` 颜色。
 */
@Composable
fun ReMeetTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit,
) {
    val controller = remember(themeMode) {
        ThemeController(
            colorSchemeMode = themeMode.toColorSchemeMode(),
            lightColors = ReMeetLightColors,
            darkColors = ReMeetDarkColors,
        )
    }
    MiuixTheme(controller = controller, content = content)
}

/** 当前主题是否为深色（按页面背景亮度判断，明暗两套方案均适用）。 */
@Composable
@ReadOnlyComposable
fun isDarkColorScheme(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f

/** 录音 / 进行中状态使用的红色强调色（随明暗方案自适应）。 */
@Composable
@ReadOnlyComposable
fun recordingColor(): Color = if (isDarkColorScheme()) ReMeetColors.RecordingOnDark else ReMeetColors.Recording

/** 成功 / 已就绪状态使用的绿色强调色。 */
@Composable
@ReadOnlyComposable
fun successColor(): Color = if (isDarkColorScheme()) ReMeetColors.SuccessOnDark else ReMeetColors.Success

/** 警告 / 暂停 / 内存不足状态使用的橙色强调色。 */
@Composable
@ReadOnlyComposable
fun warningColor(): Color = if (isDarkColorScheme()) ReMeetColors.WarningOnDark else ReMeetColors.Warning

/** 中性状态胶囊使用的灰色。 */
@Composable
@ReadOnlyComposable
fun neutralPillColor(): Color = if (isDarkColorScheme()) ReMeetColors.NeutralOnDark else ReMeetColors.Neutral

/**
 * 卡片底色：普通卡片用 `surfaceContainer`；[highlighted] 为 true 时向主色混入少量主色，
 * 用于高亮「当前正在翻译」的片段（左右双栏的同一片段同时高亮）。
 */
@Composable
@ReadOnlyComposable
fun segmentCardColor(highlighted: Boolean): Color {
    val scheme = MiuixTheme.colorScheme
    return if (highlighted) {
        lerp(scheme.surfaceContainer, scheme.primary, 0.14f)
    } else {
        scheme.surfaceContainer
    }
}
