package cn.helilab.remeet.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 二次确认弹窗（删除会议 / 删除模型等破坏性操作）。
 *
 * 使用 GlassDialog + GlassDialogButton（MIUIX 0.9.5 玻璃弹窗）。玻璃面板采样页面背景层；
 * [danger] 为 true 时确认按钮为 Destructive 语气。
 */
@Composable
fun ConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = "确认",
    dismissLabel: String = "取消",
    danger: Boolean = false,
    confirmEnabled: Boolean = true,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        show = show,
        backdrop = LocalGlassBackdrop.current,
        title = title,
        summary = message,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassDialogButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                role = GlassDialogButtonRole.Normal,
            ) {
                Text(dismissLabel, style = MiuixTheme.textStyles.button)
            }
            GlassDialogButton(
                onClick = onConfirm,
                modifier = Modifier.weight(1f),
                enabled = confirmEnabled,
                role = if (danger) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
            ) {
                Text(confirmLabel, style = MiuixTheme.textStyles.button)
            }
        }
    }
}

/**
 * 单输入框弹窗（侧载导入模型路径等）。
 *
 * 使用 GlassTextField（玻璃输入框）替换普通 TextField。
 */
@Composable
fun InputDialog(
    show: Boolean,
    title: String,
    label: String,
    state: TextFieldState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    summary: String? = null,
    confirmLabel: String = "确定",
    confirmEnabled: Boolean = true,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        show = show,
        backdrop = LocalGlassBackdrop.current,
        title = title,
        summary = summary,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassTextField(
                state = state,
                label = label,
                lineLimits = TextFieldLineLimits.SingleLine,
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassDialogButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("取消", style = MiuixTheme.textStyles.button)
                }
                GlassDialogButton(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    enabled = confirmEnabled && state.text.isNotBlank(),
                    role = GlassDialogButtonRole.Primary,
                ) {
                    Text(confirmLabel, style = MiuixTheme.textStyles.button)
                }
            }
        }
    }
}
