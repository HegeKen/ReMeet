package com.remeet.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 空态 / 引导卡片：圆形图标底 + 标题 + 说明 + 可选主操作按钮与不确定进度条。
 */
@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    secondaryText: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionEnabled: Boolean = true,
    showProgress: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(shape = CircleShape, color = scheme.tertiaryContainer) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = scheme.onTertiaryContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Text(
                text = title,
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceSecondary,
                textAlign = TextAlign.Center,
            )
            if (!secondaryText.isNullOrBlank()) {
                Text(
                    text = secondaryText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
            }
            if (showProgress) {
                LinearProgressIndicator(
                    progress = null,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    height = 4.dp,
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(2.dp))
                ActionButton(
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionEnabled,
                ) {
                    Text(
                        text = actionLabel,
                        color = ActionButtonTone.Primary.contentColor(actionEnabled),
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }
        }
    }
}
