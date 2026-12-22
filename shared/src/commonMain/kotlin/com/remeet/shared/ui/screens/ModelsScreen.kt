package com.remeet.shared.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.remeet.shared.domain.AppActions
import com.remeet.shared.domain.AppUiState
import com.remeet.shared.model.ModelCatalog
import com.remeet.shared.model.ModelDescriptor
import com.remeet.shared.model.ModelInstallState
import com.remeet.shared.ui.adaptive.pageContentPadding
import com.remeet.shared.ui.components.ActionButton
import com.remeet.shared.ui.components.ActionButtonTone
import com.remeet.shared.ui.components.ConfirmDialog
import com.remeet.shared.ui.components.InfoRow
import com.remeet.shared.ui.components.InputDialog
import com.remeet.shared.ui.components.SectionCard
import com.remeet.shared.ui.components.SectionHeader
import com.remeet.shared.ui.components.StatusPill
import com.remeet.shared.ui.components.contentColor
import com.remeet.shared.ui.components.formatBytesGb
import com.remeet.shared.ui.components.formatSpeedMbPerSec
import com.remeet.shared.ui.theme.successColor
import com.remeet.shared.ui.theme.warningColor
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 模型管理页：列出目录中的全部模型，展示安装状态，提供下载 / 取消 / 校验 / 侧载 / 删除。
 *
 * 下载进度的权威来源是 [AppUiState.models]（由控制器订阅 ModelStore 的状态流写入）。
 */
@Composable
fun ModelsScreen(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    val padding = pageContentPadding(contentPadding, horizontal = 16.dp, extraBottom = 16.dp)
    val confirmDelete = remember { mutableStateOf<ModelDescriptor?>(null) }
    val sideloadTarget = remember { mutableStateOf<ModelDescriptor?>(null) }
    val sideloadPath = remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionCard(title = "就绪状态", subtitle = "会议启动前需安装语音模型") {
                InfoRow(label = "语音模型", value = if (state.readiness.asrInstalled) "已安装" else "未安装")
                InfoRow(label = "翻译模型", value = if (state.readiness.translationInstalled) "已安装" else "未安装")
                InfoRow(label = "订正模型", value = if (state.readiness.correctionReady) "就绪" else "未就绪")
                InfoRow(label = "可双模型常驻", value = if (state.readiness.canCoReside) "是" else "否（手机切换模式）")
                InfoRow(label = "模型目录", value = "应用私有目录 · 仅本机可见")
            }
        }

        item {
            SectionHeader(title = "语音模型 · Qwen3-ASR-1.7B", subtitle = "transcribe.cpp 本地转写")
        }
        items(ModelCatalog.asrModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { confirmDelete.value = model },
                onSideload = { sideloadTarget.value = model },
            )
        }

        item {
            SectionHeader(title = "翻译模型 · Hy-MT3", subtitle = "llama.cpp 本地翻译")
        }
        items(ModelCatalog.mtModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { confirmDelete.value = model },
                onSideload = { sideloadTarget.value = model },
            )
        }

        item {
            SectionHeader(title = "订正模型 · Qwen3.8-4B-Distill", subtitle = "会议结束后订正记录（按需加载）")
        }
        items(ModelCatalog.correctionModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { confirmDelete.value = model },
                onSideload = { sideloadTarget.value = model },
            )
        }

        item {
            SectionCard(title = "说明", subtitle = "模型分发与隐私") {
                Text(
                    text = "GGUF 模型不随 APK 打包，首次使用需下载或侧载。下载使用断点续传，完成后进行 SHA-256 校验，校验失败不会落盘。侧载文件的 SHA-256 必须与目录一致。所有模型与音频均留在本机。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            ActionButton(
                onClick = { actions.refreshModels() },
                modifier = Modifier.fillMaxWidth(),
                tone = ActionButtonTone.Neutral,
            ) {
                Text(
                    text = "重新扫描模型目录",
                    color = ActionButtonTone.Neutral.contentColor(),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }
    }

    confirmDelete.value?.let { model ->
        ConfirmDialog(
            show = true,
            title = "删除模型",
            message = "将删除「${model.displayName}」（${formatBytesGb(model.sizeBytes)}）。删除后需重新下载或侧载才能使用。",
            onConfirm = {
                confirmDelete.value = null
                actions.deleteModel(model.id)
            },
            onDismiss = { confirmDelete.value = null },
            confirmLabel = "删除",
            danger = true,
        )
    }

    sideloadTarget.value?.let { model ->
        InputDialog(
            show = true,
            title = "侧载模型",
            label = "GGUF 文件绝对路径",
            value = sideloadPath.value,
            onValueChange = { sideloadPath.value = it },
            summary = "把 ${model.fileName} 复制到应用可读取的位置后填写完整路径。将校验 SHA-256，不一致会拒绝导入。",
            confirmLabel = "导入并校验",
            onConfirm = {
                val path = sideloadPath.value
                sideloadTarget.value = null
                sideloadPath.value = ""
                actions.importModel(model.id, path)
            },
            onDismiss = {
                sideloadTarget.value = null
                sideloadPath.value = ""
            },
        )
    }
}

@Composable
private fun ModelCard(
    model: ModelDescriptor,
    installState: ModelInstallState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onSideload: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Card(insideMargin = PaddingValues(16.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                text = model.displayName,
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            StatusPill(
                text = statusLabel(installState),
                color = statusColor(installState),
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = model.notes,
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceSecondary,
        )
        Spacer(Modifier.height(10.dp))
        InfoRow(label = "文件大小", value = formatBytesGb(model.sizeBytes))
        InfoRow(label = "最低内存", value = "${model.minRamMb} MB")
        InfoRow(label = "量化", value = model.quantization)

        when (installState) {
            is ModelInstallState.Downloading -> {
                val fraction = if (installState.totalBytes > 0L) {
                    (installState.bytesDownloaded.toFloat() / installState.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = fraction,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    height = 6.dp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${formatBytesGb(installState.bytesDownloaded)} / ${formatBytesGb(installState.totalBytes)} · ${formatSpeedMbPerSec(installState.bytesPerSecond)}",
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(10.dp))
                ActionButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    tone = ActionButtonTone.Danger,
                ) {
                    Text("取消下载", color = ActionButtonTone.Danger.contentColor(), style = MiuixTheme.textStyles.button)
                }
            }

            is ModelInstallState.Verifying -> {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = null,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    height = 6.dp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "正在校验 SHA-256…",
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                )
            }

            is ModelInstallState.Failed -> {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = installState.message,
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.error,
                )
                Spacer(Modifier.height(10.dp))
                ActionButton(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                    Text("重试下载", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                }
            }

            is ModelInstallState.Installed -> {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(
                        onClick = onVerify,
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text("重新校验", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                    ActionButton(
                        onClick = onDelete,
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Danger,
                    ) {
                        Text("删除", color = ActionButtonTone.Danger.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
            }

            ModelInstallState.NotInstalled -> {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(
                        onClick = onDownload,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("下载", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                    ActionButton(
                        onClick = onSideload,
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text("侧载导入", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
            }
        }
    }
}

@Composable
private fun statusLabel(state: ModelInstallState): String = when (state) {
    ModelInstallState.NotInstalled -> "未安装"
    is ModelInstallState.Downloading -> "下载中"
    is ModelInstallState.Verifying -> "校验中"
    ModelInstallState.Installed -> "已安装"
    is ModelInstallState.Failed -> "失败"
}

@Composable
private fun statusColor(state: ModelInstallState): androidx.compose.ui.graphics.Color {
    val scheme = MiuixTheme.colorScheme
    return when (state) {
        ModelInstallState.NotInstalled -> scheme.onSurfaceVariantSummary
        is ModelInstallState.Downloading -> scheme.primary
        is ModelInstallState.Verifying -> warningColor()
        ModelInstallState.Installed -> successColor()
        is ModelInstallState.Failed -> scheme.error
    }
}
