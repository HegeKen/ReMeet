package com.remeet.shared.ui.components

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
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** [ActionButton] 的配色系列。 */
enum class ActionButtonTone { Primary, Neutral, Danger }

/**
 * 填充式操作按钮（MIUIX `Surface` + 主题色显式指定）。
 *
 * 与 AutoRunner 的 AppButton 同一思路：填充色与前景色都从主题角色取值，
 * 保证浅色 / 深色方案下对比度一致，禁用态仍清晰可辨。
 */
@Composable
fun ActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: ActionButtonTone = ActionButtonTone.Primary,
    cornerRadius: Dp = 14.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val fill = when {
        !enabled -> when (tone) {
            ActionButtonTone.Primary -> scheme.disabledPrimaryButton
            ActionButtonTone.Neutral -> scheme.secondaryContainer
            ActionButtonTone.Danger -> scheme.errorContainer
        }

        tone == ActionButtonTone.Primary -> scheme.primary
        tone == ActionButtonTone.Neutral -> scheme.secondaryContainer
        else -> scheme.errorContainer
    }
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
        shape = shape,
        color = fill,
        shadowElevation = if (enabled) 1.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier
                .wrapContentWidth(Alignment.CenterHorizontally)
                .padding(contentPadding),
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
 * 容器与选中指示器都是圆角；每个选项均分整行宽度并居中显示文字。
 */
@Composable
fun SegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MiuixTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainerHigh,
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
