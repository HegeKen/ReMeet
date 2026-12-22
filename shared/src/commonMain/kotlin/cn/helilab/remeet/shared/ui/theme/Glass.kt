package cn.helilab.remeet.shared.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadow
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 全页 Glass 材质采样的背景层。
 *
 * 该 Backdrop 只记录 [GlassPageBackground]（纯背景与光晕）—— 不记录任何卡片 / 文字，
 * 因而挂在页面里的 glassSurface 不会采样到自己（自采样会造成模糊循环与花屏）。
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * 页面卡片的「玻璃」表面。
 *
 * 与 `GlassCard` 的区别：[GlassCard] 是不采样的浅色填充，仅供 GlassDialog / GlassBottomSheet
 * 的内部使用；本函数基于 `Modifier.glassPanel`，会真实模糊并折射 [LocalGlassBackdrop]，
 * 适用于页面上的分区卡片。
 *
 * 在 API < 33 或预览中没有 Backdrop 时，自动退化为不透明的 `surfaceContainer` 填充。
 */
@Composable
fun Modifier.glassSurface(
    shape: GlassShape = GlassShape(24.dp),
    shadow: GlassShadow? = GlassShadows.Low,
    shading: Boolean = true,
    material: GlassMaterial? = null,
): Modifier {
    val backdrop = LocalGlassBackdrop.current
    val dark = isDarkColorScheme()
    val scheme = MiuixTheme.colorScheme
    return this.glassPanel(
        backdrop = backdrop,
        shape = shape,
        style = GlassDefaults.style(dark),
        material = material ?: GlassMaterials.puredThinGlass(dark),
        stroke = GlassEdgeStrokes.forTheme(dark),
        shadow = shadow,
        shading = shading,
        fallback = Modifier
            .clip(shape)
            .background(scheme.surfaceContainer.copy(alpha = 0.94f)),
    )
}

/**
 * ReMeet 的玻璃页面背景：一块不透明的主题底色，叠加两团柔和的品牌色光晕。
 *
 * 玻璃卡片 / 顶栏 / 导航栏会模糊这层背景，从而得到有层次的磨砂质感。
 * 光晕是静态绘制的，不参与重组。
 */
@Composable
fun GlassPageBackground(modifier: Modifier = Modifier) {
    val dark = isDarkColorScheme()
    val scheme = MiuixTheme.colorScheme
    val primary = ReMeetColors.Primary
    val teal = Color(0xFF19B8A3)
    val violet = Color(0xFF8B6BFF)
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = scheme.background)
        val minSide = size.minDimension

        // 右上：品牌蓝光晕
        val topRight = Offset(size.width * 0.92f, size.height * -0.06f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    primary.copy(alpha = if (dark) 0.34f else 0.22f),
                    primary.copy(alpha = 0f),
                ),
                center = topRight,
                radius = minSide * 0.95f,
            ),
            radius = minSide * 0.95f,
            center = topRight,
        )

        // 左下：青绿光晕
        val bottomLeft = Offset(size.width * 0.04f, size.height * 1.02f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    teal.copy(alpha = if (dark) 0.20f else 0.15f),
                    teal.copy(alpha = 0f),
                ),
                center = bottomLeft,
                radius = minSide * 0.82f,
            ),
            radius = minSide * 0.82f,
            center = bottomLeft,
        )

        // 中上：淡紫光晕（宽屏时让两侧的玻璃有更多折射细节）
        if (size.width > size.height) {
            val topLeft = Offset(size.width * 0.30f, size.height * 0.10f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        violet.copy(alpha = if (dark) 0.18f else 0.11f),
                        violet.copy(alpha = 0f),
                    ),
                    center = topLeft,
                    radius = minSide * 0.66f,
                ),
                radius = minSide * 0.66f,
                center = topLeft,
            )
        }
    }
}
