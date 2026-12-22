package com.remeet.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 二次确认弹窗（删除会议 / 删除模型等破坏性操作）。
 *
 * [danger] 为 true 时确认按钮使用危险语气（错误容器底色）。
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
    val tone = if (danger) ActionButtonTone.Danger else ActionButtonTone.Primary
    OverlayDialog(
        show = show,
        title = title,
        summary = message,
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth(),
                enabled = confirmEnabled,
                tone = tone,
            ) {
                Text(
                    text = confirmLabel,
                    color = tone.contentColor(confirmEnabled),
                    style = MiuixTheme.textStyles.button,
                )
            }
            TextButton(
                text = dismissLabel,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 单输入框弹窗（侧载导入模型路径等）。
 */
@Composable
fun InputDialog(
    show: Boolean,
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    summary: String? = null,
    confirmLabel: String = "确定",
    confirmEnabled: Boolean = true,
) {
    OverlayDialog(
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(
                value = value,
                onValueChange = onValueChange,
                label = label,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ActionButton(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth(),
                enabled = confirmEnabled && value.isNotBlank(),
            ) {
                Text(
                    text = confirmLabel,
                    color = ActionButtonTone.Primary.contentColor(confirmEnabled && value.isNotBlank()),
                    style = MiuixTheme.textStyles.button,
                )
            }
            TextButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
