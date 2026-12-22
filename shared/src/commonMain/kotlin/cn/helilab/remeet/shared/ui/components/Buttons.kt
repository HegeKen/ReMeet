package cn.helilab.remeet.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import cn.helilab.remeet.shared.ui.theme.glassSurface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** [ActionButton] 的配色系列。 */
enum class ActionButtonTone { Primary, Neutral, Danger }

/**
 * 填充式操作按钮（Glass 版本）。
 *
 * 使用 `glassSurface`（MIUIX Glass 材质）作为基底：中性按钮直接是透明磨砂玻璃，主操作 / 危险
 * 操作则叠加对应色调的半透明填充，保证在明暗主题下都有足够对比度。禁用态退化为无模糊的
 * 主题容器色。
 */
@Composable
fun ActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: ActionButtonTone = ActionButtonTone.Primary,
    cornerRadius: Dp = 16.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val shape = GlassShape(cornerRadius)
    val fill = when {
        !enabled -> when (tone) {
            ActionButtonTone.Primary -> scheme.disabledPrimaryButton.copy(alpha = 0.85f)
            ActionButtonTone.Neutral -> scheme.secondaryContainer.copy(alpha = 0.9f)
            ActionButtonTone.Danger -> scheme.errorContainer.copy(alpha = 0.6f)
        }

        tone == ActionButtonTone.Primary -> scheme.primary.copy(alpha = 0.88f)
        tone == ActionButtonTone.Neutral -> Color.Transparent
        else -> scheme.errorContainer.copy(alpha = 0.62f)
    }
    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (enabled) {
                    Modifier.glassSurface(shape = shape, shadow = GlassShadows.Low)
                } else {
                    Modifier.background(fill, shape)
                },
            )
            .then(if (enabled) Modifier.clip(shape).background(fill) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

/** 与 [ActionButton] 填充色对比度足够的前景色（随启用状态与 tone 变化）。 */
@Composable
fun ActionButtonTone.contentColor(enabled: Boolean = true): Color {
    val scheme = MiuixTheme.colorScheme
    return when (this) {
        ActionButtonTone.Primary -> if (enabled) scheme.onPrimary else scheme.disabledOnPrimaryButton
        ActionButtonTone.Neutral -> if (enabled) scheme.onSurface else scheme.disabledOnSurface
        ActionButtonTone.Danger -> if (enabled) scheme.onErrorContainer else scheme.disabledOnSurface
    }
}

/**
 * 两段或多段的分段切换器（主题模式等少量互斥选项）。
 *
 * Wide 环境下使用 `GlassSegmentedTabRow`（MIUIX Glass 分段 Tab）；没有 Glass 采样层
 * （例如组件预览）时退化为主题容器色的旧实现，保证仍能正常渲染。
 */
@Composable
fun SegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val backdrop = LocalGlassBackdrop.current
    if (backdrop != null) {
        GlassSegmentedTabRow(
            tabs = options,
            selectedIndex = selectedIndex,
            onSelect = onSelected,
            backdrop = backdrop,
            modifier = modifier,
            height = 44.dp,
            indicatorColor = MiuixTheme.colorScheme.primary,
            selectedContentColor = MiuixTheme.colorScheme.onPrimary,
            contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
        )
        return
    }

    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val shape = RoundedCornerShape(11.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(shape)
                        .background(if (selected) scheme.primary else Color.Transparent)
                        .clickable(enabled = enabled) { onSelected(index) }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (selected) scheme.onPrimary else scheme.onSurfaceSecondary,
                        style = MiuixTheme.textStyles.body2,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
