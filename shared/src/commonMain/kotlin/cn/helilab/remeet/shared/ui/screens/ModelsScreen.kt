package cn.helilab.remeet.shared.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.model.ModelCatalog
import cn.helilab.remeet.shared.model.ModelDescriptor
import cn.helilab.remeet.shared.model.ModelFamily
import cn.helilab.remeet.shared.model.ModelInstallState
import cn.helilab.remeet.shared.ui.adaptive.LayoutMode
import cn.helilab.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import cn.helilab.remeet.shared.ui.adaptive.pageContentPadding
import cn.helilab.remeet.shared.ui.components.ActionButton
import cn.helilab.remeet.shared.ui.components.ActionButtonTone
import cn.helilab.remeet.shared.ui.components.ConfirmDialog
import cn.helilab.remeet.shared.ui.components.InputDialog
import cn.helilab.remeet.shared.ui.components.SectionHeader
import cn.helilab.remeet.shared.ui.components.SegmentedChoice
import cn.helilab.remeet.shared.ui.components.StatusPill
import cn.helilab.remeet.shared.ui.components.TagPill
import cn.helilab.remeet.shared.ui.components.contentColor
import cn.helilab.remeet.shared.ui.components.engineModeDisplayName
import cn.helilab.remeet.shared.ui.components.formatBytesGb
import cn.helilab.remeet.shared.ui.components.formatSpeedMbPerSec
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import cn.helilab.remeet.shared.ui.theme.glassSurface
import cn.helilab.remeet.shared.ui.theme.successColor
import cn.helilab.remeet.shared.ui.theme.warningColor
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 模型管理页（Glass + 平板优化版）。
 *
 * 布局：
 *  - Expanded（平板横屏 / 大屏）：左侧固定「模型总览」玻璃摘要面板（安装进度、就绪状态、
 *    部署形态、设备内存、重新扫描），右侧 2 列 `LazyVerticalGrid` 的模型卡片；总览不随
 *    模型列表滚走，浏览长列表时始终可见。
 *  - Medium（小尺寸平板 / 竖屏）：单列列表顶部的总览卡片 + 2 列模型网格；
 *  - Compact（手机）：单列列表 + 单列模型卡片。
 *
 * 卡片：玻璃表面、状态胶囊、量化 / 体积 / 最低内存标签、当前选用标记，下载进度与操作按钮一目了然。
 */
@Composable
fun ModelsScreen(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    val padding = pageContentPadding(contentPadding, horizontal = 16.dp, extraBottom = 16.dp)
    val window = LocalReMeetWindowSize.current
    val confirmDelete = remember { mutableStateOf<ModelDescriptor?>(null) }
    val sideloadTarget = remember { mutableStateOf<ModelDescriptor?>(null) }
    val sideloadPath = rememberTextFieldState("")
    val showImportDialog = remember { mutableStateOf(false) }
    val asrModels = remember(state.customModels) {
        ModelCatalog.asrModels + state.customModels.filter { it.family == ModelFamily.ASR }
    }
    val mtModels = remember(state.customModels) {
        ModelCatalog.mtModels + state.customModels.filter { it.family == ModelFamily.MT }
    }
    val correctionModels = remember(state.customModels) {
        ModelCatalog.correctionModels + state.customModels.filter { it.family == ModelFamily.CORRECTION }
    }

    val showSidebar = window.layoutMode == LayoutMode.EXPANDED
    val columns = if (window.layoutMode == LayoutMode.COMPACT) 1 else 2

    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
        if (showSidebar) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .width(286.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                ) {
                    ModelOverviewPanel(
                        state = state,
                        onRefresh = { actions.refreshModels() },
                    )
                    Spacer(Modifier.height(12.dp))
                    StorageNoteCard()
                    Spacer(Modifier.height(12.dp))
                    ActionButton(
                        onClick = { showImportDialog.value = true },
                        modifier = Modifier.fillMaxWidth(),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text(
                            text = "导入模型（本地 / URL）",
                            color = ActionButtonTone.Neutral.contentColor(),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    ModelGrid(
                        state = state,
                        actions = actions,
                        columns = columns,
                        includeOverview = false,
                        asrModels = asrModels,
                        mtModels = mtModels,
                        correctionModels = correctionModels,
                        onDelete = { confirmDelete.value = it },
                        onSideload = { sideloadTarget.value = it },
                        onImport = { showImportDialog.value = true },
                    )
                }
            }
        } else {
            ModelGrid(
                state = state,
                actions = actions,
                columns = columns,
                includeOverview = true,
                asrModels = asrModels,
                mtModels = mtModels,
                correctionModels = correctionModels,
                onDelete = { confirmDelete.value = it },
                onSideload = { sideloadTarget.value = it },
                onImport = { showImportDialog.value = true },
            )
        }
    }

    confirmDelete.value?.let { model ->
        ConfirmDialog(
            show = true,
            title = "删除模型",
            message = "将删除「${model.displayName}」（${if (model.sizeBytes > 0L) formatBytesGb(model.sizeBytes) else "大小未知"}）。删除后需重新下载、侧载或通过 URL 导入才能使用。",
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
            state = sideloadPath,
            summary = "把 ${model.fileName} 复制到应用可读取的位置后填写完整路径。" +
                if (model.sha256.isBlank()) {
                    "该模型未设置 SHA-256，将不做哈希校验直接导入。"
                } else {
                    "将校验 SHA-256，不一致会拒绝导入。"
                },
            confirmLabel = "导入并校验",
            onConfirm = {
                val path = sideloadPath.text.toString()
                sideloadTarget.value = null
                sideloadPath.clearText()
                actions.importModel(model.id, path)
            },
            onDismiss = {
                sideloadTarget.value = null
                sideloadPath.clearText()
            },
        )
    }

    if (showImportDialog.value) {
        ImportModelDialog(
            onDismiss = { showImportDialog.value = false },
            onImportUrl = { url, family, name, sha ->
                showImportDialog.value = false
                actions.importModelFromUrl(url, family, name, sha)
            },
            onImportLocal = { family, name, sha ->
                showImportDialog.value = false
                actions.pickAndImportLocalModel(family, name, sha)
            },
        )
    }
}

/**
 * 通用模型导入：支持「本地文件」（系统文件选择器选 `.gguf`）与「URL 下载」两种来源，
 * 均需选择槽位类型（语音 / 翻译 / 订正），可选填写展示名与 SHA-256。
 * 导入完成后模型归入所选槽位，可在卡片上点击「选用」。
 */
@Composable
private fun ImportModelDialog(
    onDismiss: () -> Unit,
    onImportUrl: (url: String, family: ModelFamily, displayName: String?, sha256: String?) -> Unit,
    onImportLocal: (family: ModelFamily, displayName: String?, sha256: String?) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val urlState = rememberTextFieldState("")
    val nameState = rememberTextFieldState("")
    val shaState = rememberTextFieldState("")
    val families = listOf(ModelFamily.ASR, ModelFamily.MT, ModelFamily.CORRECTION)
    val familyLabels = listOf("语音转写", "本地翻译", "会议订正")
    val modeLabels = listOf("本地文件", "URL 下载")
    var selectedFamily by remember { mutableStateOf(0) }
    var selectedMode by remember { mutableStateOf(0) }
    val isUrlMode = selectedMode == 1

    GlassDialog(
        onDismissRequest = onDismiss,
        show = true,
        backdrop = LocalGlassBackdrop.current,
        title = "导入模型",
        summary = "支持从本地选择 GGUF 文件或填写 URL 直接下载；导入后按所选类型加入对应槽位，可在卡片上「选用」。",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "导入来源",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceSecondary,
            )
            SegmentedChoice(
                options = modeLabels,
                selectedIndex = selectedMode,
                onSelected = { selectedMode = it },
                modifier = Modifier.fillMaxWidth(),
            )
            if (isUrlMode) {
                GlassTextField(
                    state = urlState,
                    label = "模型下载地址（https://…/model.gguf）",
                    lineLimits = TextFieldLineLimits.SingleLine,
                    useLabelAsPlaceholder = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = "点击下方按钮后在系统文件选择器中选择 .gguf 文件，文件将复制到应用模型目录。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceSecondary,
                )
            }
            Text(
                text = "导入类型（槽位）",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceSecondary,
            )
            SegmentedChoice(
                options = familyLabels,
                selectedIndex = selectedFamily,
                onSelected = { selectedFamily = it },
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = nameState,
                label = "展示名称（可选，默认取文件名）",
                lineLimits = TextFieldLineLimits.SingleLine,
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = shaState,
                label = "SHA-256（可选，留空不校验哈希）",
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
                    onClick = {
                        val name = nameState.text.toString().takeIf { it.isNotBlank() }
                        val sha = shaState.text.toString().takeIf { it.isNotBlank() }
                        if (isUrlMode) {
                            onImportUrl(urlState.text.toString(), families[selectedFamily], name, sha)
                        } else {
                            onImportLocal(families[selectedFamily], name, sha)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isUrlMode || urlState.text.isNotBlank(),
                    role = GlassDialogButtonRole.Primary,
                ) {
                    Text(if (isUrlMode) "导入并下载" else "选择文件并导入", style = MiuixTheme.textStyles.button)
                }
            }
        }
    }
}

/** 响应式模型网格：总览（可选）+ 三个模型家族的标题与卡片。 */
@Composable
private fun ModelGrid(
    state: AppUiState,
    actions: AppActions,
    columns: Int,
    includeOverview: Boolean,
    asrModels: List<ModelDescriptor>,
    mtModels: List<ModelDescriptor>,
    correctionModels: List<ModelDescriptor>,
    onDelete: (ModelDescriptor) -> Unit,
    onSideload: (ModelDescriptor) -> Unit,
    onImport: () -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (includeOverview) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ModelOverviewPanel(state = state, onRefresh = { actions.refreshModels() })
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            FamilyHeader(
                icon = MiuixIcons.Symbol.Mic,
                title = "语音模型 · Qwen3-ASR-1.7B",
                subtitle = "transcribe.cpp 本地转写 · 会议 / 导入录音都需要",
                models = asrModels,
                state = state,
            )
        }
        items(asrModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                state = state,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { onDelete(model) },
                onSideload = { onSideload(model) },
                onSelect = { actions.selectModel(model.id) },
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            FamilyHeader(
                icon = MiuixIcons.Symbol.Translate,
                title = "翻译模型 · Hy-MT3",
                subtitle = "llama.cpp 本地翻译 · 可选能力",
                models = mtModels,
                state = state,
            )
        }
        items(mtModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                state = state,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { onDelete(model) },
                onSideload = { onSideload(model) },
                onSelect = { actions.selectModel(model.id) },
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            FamilyHeader(
                icon = MiuixIcons.Symbol.Document,
                title = "订正模型 · Qwen3.8-4B-Distill",
                subtitle = "会议结束后按需加载，订正错别字 / 标点 / 断句",
                models = correctionModels,
                state = state,
            )
        }
        items(correctionModels, key = { it.id }) { model ->
            ModelCard(
                model = model,
                state = state,
                installState = state.models[model.id] ?: ModelInstallState.NotInstalled,
                onDownload = { actions.downloadModel(model.id) },
                onCancel = { actions.cancelDownload(model.id) },
                onVerify = { actions.verifyModel(model.id) },
                onDelete = { onDelete(model) },
                onSideload = { onSideload(model) },
                onSelect = { actions.selectModel(model.id) },
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassSurface(shape = GlassShape(22.dp), shadow = null)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "模型分发与隐私",
                    style = MiuixTheme.textStyles.title4,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "GGUF 模型不随 APK 打包，首次使用需下载或侧载。下载使用断点续传，完成后进行 SHA-256 校验，校验失败不会落盘。侧载文件的 SHA-256 必须与目录一致。也可以通过「导入模型」从本地文件或 URL 导入其它 GGUF 大模型，按类型加入对应槽位。所有模型与音频均留在本机。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
                ActionButton(
                    onClick = onImport,
                    modifier = Modifier.fillMaxWidth(),
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text(
                        text = "导入模型（本地 / URL）",
                        color = ActionButtonTone.Neutral.contentColor(),
                        style = MiuixTheme.textStyles.button,
                    )
                }
                if (columns == 1) {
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
        }
    }
}

/** 模型家族的分组标题（跨列显示）。 */
@Composable
private fun FamilyHeader(
    icon: VariableSymbol,
    title: String,
    subtitle: String,
    models: List<ModelDescriptor>,
    state: AppUiState,
) {
    val scheme = MiuixTheme.colorScheme
    val installed = models.count {
        (state.models[it.id] ?: ModelInstallState.NotInstalled) == ModelInstallState.Installed
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, start = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .glassSurface(shape = GlassShape(12.dp), shadow = null)
                .padding(9.dp),
        ) {
            Symbol(
                symbol = icon,
                contentDescription = null,
                weight = SymbolWeights.Medium,
                tint = scheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceSecondary,
            )
        }
        TagPill(text = "已安装 $installed / ${models.size}")
    }
}

/**
 * 模型总览面板：安装计数、就绪状态、部署形态、设备内存与「重新扫描」。
 * 在平板（Expanded）作为左侧固定侧栏，在手机 / Medium 是网格顶部的一张玻璃卡片。
 */
@Composable
private fun ModelOverviewPanel(
    state: AppUiState,
    onRefresh: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val allModels = ModelCatalog.all + state.customModels
    val total = allModels.size
    val installed = allModels.count {
        (state.models[it.id] ?: ModelInstallState.NotInstalled) == ModelInstallState.Installed
    }
    val fraction = if (total > 0) installed.toFloat() / total.toFloat() else 0f
    val readiness = state.readiness

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(26.dp), shadow = null)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "模型总览",
            style = MiuixTheme.textStyles.title3,
            color = scheme.onSurface,
        )
        Text(
            text = if (readiness.readyForMeeting) {
                "语音模型就绪 · 可以开始会议或导入录音"
            } else {
                "需要安装语音模型后才能开始会议 / 导入录音"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = if (readiness.readyForMeeting) successColor() else warningColor(),
        )

        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = installed.toString(),
                style = MiuixTheme.textStyles.title1,
                color = scheme.primary,
            )
            Text(
                text = " / $total 个模型已安装",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceSecondary,
                modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
            )
        }
        LinearProgressIndicator(
            progress = fraction,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
            height = 6.dp,
        )

        OverviewStatusRow(
            label = "语音转写",
            ok = readiness.asrInstalled,
            value = if (readiness.asrInstalled) "已安装" else "未安装",
        )
        OverviewStatusRow(
            label = "本地翻译",
            ok = readiness.translationInstalled,
            value = if (readiness.translationInstalled) "已安装" else "未安装（可选）",
        )
        OverviewStatusRow(
            label = "会议订正",
            ok = readiness.correctionReady,
            value = if (readiness.correctionReady) "就绪" else "未就绪（可选）",
        )

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TagPill(text = "部署 · ${engineModeDisplayName(readiness.engineMode)}")
            if (readiness.canCoReside) TagPill(text = "双模型常驻")
        }

        Text(
            text = "内存 ${formatBytesGb(state.deviceProfile.availRamMb * 1024L * 1024L)} 可用 / " +
                "${formatBytesGb(state.deviceProfile.totalRamMb * 1024L * 1024L)} 总计",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )
        Text(
            text = "模型目录：应用私有目录 · 仅本机可见",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )

        ActionButton(
            onClick = onRefresh,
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

@Composable
private fun OverviewStatusRow(label: String, ok: Boolean, value: String) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .glassSurface(shape = GlassShape(4.dp), shadow = null),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = scheme.onSurfaceSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1,
            color = if (ok) successColor() else scheme.onSurfaceVariantSummary,
        )
    }
}

/** 平板侧栏底部的说明卡片。 */
@Composable
private fun StorageNoteCard() {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(20.dp), shadow = null)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "按需加载",
            style = MiuixTheme.textStyles.title4,
            color = scheme.onSurface,
        )
        Text(
            text = "翻译与订正模型都可以后装：只装语音模型也能录制 / 导入并转写；翻译模型就绪后可在会议页按需翻译；订正模型就绪后会议结束自动订正。",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceSecondary,
        )
    }
}

@Composable
private fun ModelCard(
    model: ModelDescriptor,
    state: AppUiState,
    installState: ModelInstallState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onSideload: () -> Unit,
    onSelect: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val shape = GlassShape(22.dp)
    val isCurrent = installState == ModelInstallState.Installed && (
        state.readiness.asr?.id == model.id ||
            state.readiness.translation?.id == model.id ||
            state.readiness.correction?.id == model.id
        )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = shape, shadow = null)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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

        Text(
            text = model.notes,
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceSecondary,
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TagPill(text = model.quantization)
            TagPill(
                text = if (model.sizeBytes > 0L) formatBytesGb(model.sizeBytes) else "大小未知",
            )
            if (model.custom) TagPill(text = "自定义")
            if (isCurrent) {
                TagPill(
                    text = "当前选用",
                    color = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer,
                )
            }
        }
        Text(
            text = "建议内存 ≥ ${formatMb(model.minRamMb)} · 预计占用 ${formatMb(model.estimatedRamMb)}",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )

        ModelCardActions(
            installState = installState,
            isCurrent = isCurrent,
            canDownload = model.downloadUrl.isNotBlank(),
            allowSideload = !model.custom || model.downloadUrl.isBlank(),
            onDownload = onDownload,
            onCancel = onCancel,
            onVerify = onVerify,
            onDelete = onDelete,
            onSideload = onSideload,
            onSelect = onSelect,
        )
    }
}

@Composable
private fun ModelCardActions(
    installState: ModelInstallState,
    isCurrent: Boolean,
    canDownload: Boolean,
    allowSideload: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onSideload: () -> Unit,
    onSelect: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    when (installState) {
        is ModelInstallState.Downloading -> {
            val knownTotal = installState.totalBytes > 0L
            val fraction = if (knownTotal) {
                (installState.bytesDownloaded.toFloat() / installState.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            LinearProgressIndicator(
                progress = if (knownTotal) fraction else null,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                height = 6.dp,
            )
            Text(
                text = if (knownTotal) {
                    "${formatBytesGb(installState.bytesDownloaded)} / ${formatBytesGb(installState.totalBytes)} · ${formatSpeedMbPerSec(installState.bytesPerSecond)}"
                } else {
                    "已下载 ${formatBytesGb(installState.bytesDownloaded)} · ${formatSpeedMbPerSec(installState.bytesPerSecond)}"
                },
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
            ActionButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                tone = ActionButtonTone.Danger,
            ) {
                Text("取消下载", color = ActionButtonTone.Danger.contentColor(), style = MiuixTheme.textStyles.button)
            }
        }

        is ModelInstallState.Verifying -> {
            LinearProgressIndicator(
                progress = null,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                height = 6.dp,
            )
            Text(
                text = "正在校验 SHA-256…",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
        }

        is ModelInstallState.Failed -> {
            Text(
                text = installState.message,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.error,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canDownload) {
                    ActionButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                        Text("重试下载", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                } else {
                    ActionButton(onClick = onSideload, modifier = Modifier.weight(1f)) {
                        Text("本地导入", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
                if (allowSideload && canDownload) {
                    ActionButton(onClick = onSideload, modifier = Modifier.weight(1f), tone = ActionButtonTone.Neutral) {
                        Text("侧载导入", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
            }
        }

        is ModelInstallState.Installed -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isCurrent) {
                    ActionButton(
                        onClick = onSelect,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("选用", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canDownload) {
                    ActionButton(
                        onClick = onDownload,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("下载", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                } else {
                    ActionButton(
                        onClick = onSideload,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("本地导入", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
                if (allowSideload && canDownload) {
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

private fun formatMb(mb: Int): String = if (mb >= 1024) {
    formatBytesGb(mb.toLong() * 1024L * 1024L)
} else {
    "$mb MB"
}

private fun statusLabel(state: ModelInstallState): String = when (state) {
    ModelInstallState.NotInstalled -> "未安装"
    is ModelInstallState.Downloading -> "下载中"
    is ModelInstallState.Verifying -> "校验中"
    ModelInstallState.Installed -> "已安装"
    is ModelInstallState.Failed -> "失败"
}

@Composable
private fun statusColor(state: ModelInstallState): Color {
    val scheme = MiuixTheme.colorScheme
    return when (state) {
        ModelInstallState.NotInstalled -> scheme.onSurfaceVariantSummary
        is ModelInstallState.Downloading -> scheme.primary
        is ModelInstallState.Verifying -> warningColor()
        ModelInstallState.Installed -> successColor()
        is ModelInstallState.Failed -> scheme.error
    }
}
