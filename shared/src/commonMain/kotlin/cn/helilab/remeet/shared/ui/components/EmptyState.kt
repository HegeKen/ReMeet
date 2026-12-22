package cn.helilab.remeet.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.ui.theme.glassSurface
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 空态 / 引导卡片：圆形图标底 + 标题 + 说明 + 可选主操作按钮与不确定进度条。
 */
@Composable
fun EmptyStateCard(
    icon: VariableSymbol,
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
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(24.dp), shadow = GlassShadows.Regular)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.tertiaryContainer),
            ) {
                Symbol(
                    symbol = icon,
                    contentDescription = null,
                    weight = SymbolWeights.Medium,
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
