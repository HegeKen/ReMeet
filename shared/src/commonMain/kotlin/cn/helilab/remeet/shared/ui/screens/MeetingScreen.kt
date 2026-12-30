package cn.helilab.remeet.shared.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppScreen
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.domain.EngineMode
import cn.helilab.remeet.shared.domain.MeetingUiState
import cn.helilab.remeet.shared.domain.SessionPhase
import cn.helilab.remeet.shared.domain.SupportedLanguages
import cn.helilab.remeet.shared.domain.TranscriptSegment
import cn.helilab.remeet.shared.domain.TranslationState
import cn.helilab.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import cn.helilab.remeet.shared.ui.adaptive.pageContentPadding
import cn.helilab.remeet.shared.ui.components.ActionButton
import cn.helilab.remeet.shared.ui.components.ActionButtonTone
import cn.helilab.remeet.shared.ui.components.EmptyStateCard
import cn.helilab.remeet.shared.ui.components.SectionHeader
import cn.helilab.remeet.shared.ui.components.StatusPill
import cn.helilab.remeet.shared.ui.components.TagPill
import cn.helilab.remeet.shared.ui.components.contentColor
import cn.helilab.remeet.shared.ui.components.engineModeDisplayName
import cn.helilab.remeet.shared.ui.components.formatDuration
import cn.helilab.remeet.shared.ui.components.languageDisplayName
import cn.helilab.remeet.shared.ui.components.relativeOffsetMs
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import cn.helilab.remeet.shared.ui.theme.glassSurface
import cn.helilab.remeet.shared.ui.theme.recordingColor
import cn.helilab.remeet.shared.ui.theme.successColor
import cn.helilab.remeet.shared.ui.theme.warningColor
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassScrollableTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Import
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 会议页（Glass 版）。
 *
 * - 模型未就绪：仍可「仅录音」，顶部提示下载语音模型后可在历史页补做转写。
 * - 就绪空闲：状态卡、开始 / **导入** 按钮、目标语言、最近的转写。
 * - 进行中：状态胶囊（录音 / 转写 / 翻译窗口 / 暂停）、音频电平、控制栏、分段列表。
 * - 导入/补转写录音：`state.importing` 时展示转写进度；完成后自动保存会议记录。
 * - 宽屏（[LocalReMeetWindowSize.isWideScreen]）：左原文 / 右译文双栏，共享滚动位置同步滚动。
 */
@Composable
fun MeetingScreen(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    val padding = pageContentPadding(contentPadding, horizontal = 16.dp, extraBottom = 12.dp)
    val meeting = state.meeting
    val canTranscribe = state.readiness.readyForMeeting
    val recordingOnly = meeting.engineMode == EngineMode.RECORDING_ONLY ||
        (!canTranscribe && !state.importing)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusHeader(meeting = meeting, state = state)

        if (!canTranscribe && !state.importing && !isSessionActive(meeting.phase) && !state.stopping) {
            RecordingOnlyNotice(
                nativeAvailable = state.nativeInfo.asrAvailable,
                onGoModels = { actions.navigate(AppScreen.MODELS) },
            )
        }

        if (state.importing) {
            ImportingIndicator(state = state)
        } else {
            ControlBar(meeting = meeting, state = state, actions = actions)
        }

        if (canTranscribe) {
            LanguageBar(meeting = meeting, actions = actions)
        }

        if (meeting.memoryWarning != null || state.memoryPressure.name != "NONE") {
            MemoryWarning(state = state)
        }

        val segments = meeting.segments
        if (segments.isEmpty()) {
            val transcribingSaved = state.transcribingSessionId != null
            EmptyStateCard(
                icon = if (state.importing) MiuixIcons.Symbol.Import else MiuixIcons.Symbol.Mic,
                title = when {
                    state.importing && transcribingSaved -> "正在转写历史录音"
                    state.importing -> "正在转写导入的文件"
                    meeting.isRecording && recordingOnly -> "正在仅录音"
                    else -> "还没有转写内容"
                },
                message = when {
                    state.importing && transcribingSaved -> "正在本地识别已有录音，完成后会自动更新到「历史」。"
                    state.importing -> "正在本地语音转文字，完成后会自动生成会议记录并保存到「历史」。"
                    meeting.isRecording && recordingOnly -> "正在保存录音，未启用转写。结束并保存后可在「历史」里回放，下载语音模型后即可再转写。"
                    meeting.isRecording -> "正在聆听，开口说话后这里会实时出现转写文本。"
                    !canTranscribe -> "未安装语音模型时可以先仅录音；录音会保存在本机，下载模型后可在「历史」里转写。"
                    else -> "开始一场会议，或导入音频/视频文件；ReMeet 会在本地把语音转成文字并翻译。"
                },
                secondaryText = meeting.errorMessage,
            )
        } else if (LocalReMeetWindowSize.current.isWideScreen) {
            SplitTranscript(segments = segments, baseMs = meeting.startedAtMs)
        } else {
            SingleTranscript(segments = segments, baseMs = meeting.startedAtMs)
        }
    }
}

@Composable
private fun RecordingOnlyNotice(
    nativeAvailable: Boolean,
    onGoModels: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(22.dp), shadow = null)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = if (nativeAvailable) "未安装语音模型 · 可先仅录音" else "语音引擎不可用 · 可先仅录音",
            style = MiuixTheme.textStyles.title4,
            color = scheme.onSurface,
        )
        Text(
            text = if (nativeAvailable) {
                "现在开始会把音频保存在本机；之后在「模型」页下载或导入语音模型，就能在「历史」里对这段录音做本地转写。"
            } else {
                "当前缺少语音推理原生库，只能保存录音；补全原生组件并安装模型后即可在「历史」里转写。"
            },
            style = MiuixTheme.textStyles.body2,
            color = scheme.onSurfaceSecondary,
        )
        ActionButton(
            onClick = onGoModels,
            modifier = Modifier.fillMaxWidth(),
            tone = ActionButtonTone.Neutral,
        ) {
            Text(
                "前往模型管理",
                color = ActionButtonTone.Neutral.contentColor(),
                style = MiuixTheme.textStyles.button,
            )
        }
    }
}

@Composable
private fun StatusHeader(meeting: MeetingUiState, state: AppUiState) {
    val scheme = MiuixTheme.colorScheme
    val phase = meeting.phase
    val saving = state.stopping && !state.importing
    val pill = if (saving) Pill("正在保存…", scheme.primary, true) else phasePill(phase)
    // 录音计时按实际录音时间（编排器随采集帧更新 elapsedMs，暂停时自然冻结）；
    // 导入转写没有实时采集，用已转写到的音频位置展示进度。
    val elapsed = when {
        state.importing -> formatDuration(meeting.segments.lastOrNull()?.endMs ?: 0L)
        meeting.startedAtMs != null -> formatDuration(meeting.elapsedMs)
        else -> "00:00"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(24.dp), shadow = null)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.importing) {
                StatusPill(
                    text = if (state.transcribingSessionId != null) "转写录音中" else "导入转写中",
                    color = scheme.primary,
                    dot = true,
                )
            } else {
                StatusPill(
                    text = pill.text,
                    color = pill.color,
                    dot = pill.dot,
                )
            }
            // 模型未就绪时（无论空闲还是仅录音中）统一显示「仅录音」；
            // 其余情况沿用编排器 engineMode，空闲时回退到就绪检查算出的部署形态。
            val engineMode = when {
                !state.readiness.readyForMeeting && !state.importing -> EngineMode.RECORDING_ONLY
                meeting.engineMode == EngineMode.UNKNOWN -> state.readiness.engineMode
                else -> meeting.engineMode
            }
            TagPill(text = engineModeDisplayName(engineMode))
            Spacer(Modifier.weight(1f))
            Text(
                text = elapsed,
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
            )
        }

        if (state.importing) {
            Spacer(Modifier.height(8.dp))
            val actionLabel = if (state.transcribingSessionId != null) "转写录音" else "导入"
            Text(
                text = "$actionLabel · ${state.importName ?: "会议录音"}",
                style = MiuixTheme.textStyles.body2,
                color = scheme.primary,
            )
        }

        val statusText = if (saving) "正在结束并保存会议记录…" else meeting.statusMessage
        if (statusText.isNotBlank() && !state.importing) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = statusText,
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceSecondary,
            )
        }

        if (meeting.isRecording && !state.importing) {
            Spacer(Modifier.height(12.dp))
            AudioLevelBar(level = meeting.audioLevel)
        }

        meeting.partialText?.takeIf { it.isNotBlank() }?.let { partial ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = "…$partial",
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceVariantSummary,
            )
        }

        meeting.errorMessage?.let { error ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.error,
            )
        }
    }
}

@Composable
private fun AudioLevelBar(level: Float) {
    val scheme = MiuixTheme.colorScheme
    val normalized = level.coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = "输入电平",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(scheme.surfaceContainerHigh),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(normalized)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(recordingColor()),
            )
        }
    }
}

/** 导入录音转写进度：按已转写段的结束时间相对音频总时长估算。 */
@Composable
private fun ImportingIndicator(state: AppUiState) {
    val scheme = MiuixTheme.colorScheme
    val processedMs = state.meeting.segments.lastOrNull()?.endMs ?: 0L
    val totalMs = state.importDurationMs.coerceAtLeast(1L)
    val fraction = (processedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(22.dp), shadow = null)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (state.transcribingSessionId != null) "正在转写历史录音" else "正在导入并转写",
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${formatDuration(processedMs)} / ${formatDuration(totalMs)}",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
        }
        LinearProgressIndicator(
            progress = fraction,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
            height = 6.dp,
        )
        Text(
            text = if (state.transcribingSessionId != null) {
                "正在本地识别已有录音，完成后会自动更新该会议的转写内容。"
            } else {
                "音频仅在本机处理。转写完成后会自动生成会议记录并保存到「历史」，可在历史页回放录音。"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceSecondary,
        )
    }
}

@Composable
private fun ControlBar(meeting: MeetingUiState, state: AppUiState, actions: AppActions) {
    val phase = meeting.phase
    val active = isSessionActive(phase)
    val stopping = state.stopping
    val canTranscribe = state.readiness.readyForMeeting
    // 手动翻译为可选步骤：只要语音/翻译模型就绪即可触发，不要求自动翻译开关开启。
    val manualTranslationAvailable = canTranscribe && state.readiness.translationReady

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                phase == SessionPhase.PAUSED -> {
                    ActionButton(
                        onClick = { actions.resumeMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = !stopping,
                    ) {
                        Text(
                            "继续",
                            color = ActionButtonTone.Primary.contentColor(!stopping),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                    ActionButton(
                        onClick = { actions.stopMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = !stopping,
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text(
                            if (stopping) "正在保存…" else "结束并保存",
                            color = ActionButtonTone.Neutral.contentColor(!stopping),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                }

                active -> {
                    ActionButton(
                        onClick = { actions.pauseMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = !stopping,
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text(
                            "暂停",
                            color = ActionButtonTone.Neutral.contentColor(!stopping),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                    ActionButton(
                        onClick = { actions.stopMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = !stopping,
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text(
                            if (stopping) "正在保存…" else "结束并保存",
                            color = ActionButtonTone.Neutral.contentColor(!stopping),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                }

                else -> {
                    val startEnabled = !state.initializing && !stopping
                    ActionButton(
                        onClick = { actions.startMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = startEnabled,
                    ) {
                        Text(
                            if (canTranscribe) "开始会议" else "开始仅录音",
                            color = ActionButtonTone.Primary.contentColor(startEnabled),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                    // 「开始会议」后的第二个按钮：通过系统文档选择器导入会议录音转写（需要语音模型）。
                    val importEnabled = startEnabled && canTranscribe
                    ActionButton(
                        onClick = { actions.importMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = importEnabled,
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Symbol(
                            symbol = MiuixIcons.Symbol.Import,
                            contentDescription = null,
                            weight = SymbolWeights.Medium,
                            tint = ActionButtonTone.Neutral.contentColor(importEnabled),
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "导入",
                            color = ActionButtonTone.Neutral.contentColor(importEnabled),
                            style = MiuixTheme.textStyles.button,
                        )
                    }
                }
            }
        }

        if (canTranscribe) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ActionButton(
                    onClick = { actions.requestTranslateNow() },
                    modifier = Modifier.weight(1f),
                    enabled = active && manualTranslationAvailable && !stopping,
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text(
                        "翻译当前段落",
                        color = ActionButtonTone.Neutral.contentColor(active && manualTranslationAvailable && !stopping),
                        style = MiuixTheme.textStyles.button,
                    )
                }
                ActionButton(
                    onClick = { actions.toggleTranslation(!meeting.translationEnabled) },
                    modifier = Modifier.weight(1f),
                    enabled = !stopping,
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text(
                        text = if (meeting.translationEnabled) "自动翻译：开" else "自动翻译：关",
                        color = ActionButtonTone.Neutral.contentColor(!stopping),
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageBar(meeting: MeetingUiState, actions: AppActions) {
    val scheme = MiuixTheme.colorScheme
    val labels = SupportedLanguages.targets.map { it.label }
    val selectedIndex = SupportedLanguages.targets.indexOfFirst { it.code == meeting.translationTarget }
        .coerceAtLeast(0)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = "翻译目标语言（可选）",
            subtitle = "会议默认实时输出转写文字；按需开启自动翻译或手动翻译当前段落",
        )
        // MIUIX Glass 可滚动分段 Tab（带 backdrop，支持选中指示器动画）。
        GlassScrollableTabRow(
            tabs = labels,
            selectedIndex = selectedIndex,
            onSelect = { actions.setTargetLanguage(SupportedLanguages.targets[it].code) },
            backdrop = LocalGlassBackdrop.current,
            modifier = Modifier.fillMaxWidth(),
            height = 42.dp,
        )
        if (meeting.translationTarget.isNotBlank()) {
            Text(
                text = "当前目标：${SupportedLanguages.label(meeting.translationTarget)}",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun MemoryWarning(state: AppUiState) {
    val scheme = MiuixTheme.colorScheme
    val text = state.meeting.memoryWarning
        ?: "系统内存紧张：已暂停自动翻译，转写仍在继续。"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(18.dp), shadow = null)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.error,
        )
    }
}

/**
 * 自动跟随最新识别内容的列表状态：新片段到达时，若列表原本位于底部附近则滚动到最后一条；
 * 用户上滑查看历史时不会被强制拉回。
 */
@Composable
private fun rememberFollowLatestListState(segments: List<TranscriptSegment>): LazyListState {
    val listState = rememberLazyListState()
    LaunchedEffect(segments.size) {
        if (segments.isEmpty()) return@LaunchedEffect
        val layout = listState.layoutInfo
        val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
        val followLatest = layout.totalItemsCount == 0 || lastVisible >= segments.size - 2
        if (followLatest) {
            listState.animateScrollToItem(segments.lastIndex)
        }
    }
    return listState
}

@Composable
private fun SingleTranscript(segments: List<TranscriptSegment>, baseMs: Long?) {
    val listState = rememberFollowLatestListState(segments)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = "实时转写", subtitle = "原文与译文按句段对齐")
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(segments, key = { it.id }) { segment ->
                SegmentCard(segment = segment, baseMs = baseMs, column = TranscriptColumn.BOTH)
            }
        }
    }
}

@Composable
private fun SplitTranscript(segments: List<TranscriptSegment>, baseMs: Long?) {
    val leftState = rememberFollowLatestListState(segments)
    val rightState = rememberFollowLatestListState(segments)
    val window = LocalReMeetWindowSize.current
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(modifier = Modifier.weight(0.4f)) {
            SectionHeader(title = "原文")
            LazyColumn(
                state = leftState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(segments, key = { it.id }) { segment ->
                    SegmentCard(segment = segment, baseMs = baseMs, column = TranscriptColumn.SOURCE)
                }
            }
        }
        Column(modifier = Modifier.weight(0.6f)) {
            SectionHeader(title = "译文 · ${if (window.layoutMode.name == "EXPANDED") "同步滚动" else "对照"}")
            LazyColumn(
                state = rightState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(segments, key = { it.id }) { segment ->
                    SegmentCard(segment = segment, baseMs = baseMs, column = TranscriptColumn.TRANSLATION)
                }
            }
        }
    }
}

/** 片段卡片在单栏 / 双栏下展示哪一列内容。 */
private enum class TranscriptColumn { BOTH, SOURCE, TRANSLATION }

@Composable
private fun SegmentCard(
    segment: TranscriptSegment,
    baseMs: Long?,
    column: TranscriptColumn,
) {
    val scheme = MiuixTheme.colorScheme
    val highlighted = segment.translationState == TranslationState.TRANSLATING ||
        segment.translationState == TranslationState.PENDING
    val offset = relativeOffsetMs(segment.startMs, baseMs)
    val time = formatDuration(offset)
    val showSource = column == TranscriptColumn.BOTH || column == TranscriptColumn.SOURCE
    val showTranslation = column == TranscriptColumn.BOTH || column == TranscriptColumn.TRANSLATION

    val shape = GlassShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = shape, shadow = null)
            .background(if (highlighted) scheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TagPill(text = time)
            Spacer(Modifier.width(6.dp))
            segment.language?.let { TagPill(text = languageDisplayName(it)) }
            Spacer(Modifier.weight(1f))
            TranslationBadge(state = segment.translationState)
        }

        if (showSource) {
            Text(
                text = segment.text,
                style = MiuixTheme.textStyles.body1,
                color = scheme.onSurface,
            )
        }

        if (showTranslation) {
            segment.translation?.let { translation ->
                Text(
                    text = translation,
                    style = MiuixTheme.textStyles.body1,
                    color = scheme.primary,
                )
            } ?: run {
                // 译文列在尚无译文时给出明确状态，避免空白卡片。
                Text(
                    text = when (segment.translationState) {
                        TranslationState.TRANSLATING -> "正在翻译…"
                        TranslationState.PENDING -> "等待翻译"
                        TranslationState.FAILED -> "翻译失败"
                        else -> "—"
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Start,
                )
            }
        }
    }
}

@Composable
private fun TranslationBadge(state: TranslationState) {
    val scheme = MiuixTheme.colorScheme
    val (text, color) = when (state) {
        TranslationState.NONE -> "未翻译" to scheme.onSurfaceVariantSummary
        TranslationState.PENDING -> "待翻译" to warningColor()
        TranslationState.TRANSLATING -> "翻译中" to scheme.primary
        TranslationState.DONE -> "已翻译" to successColor()
        TranslationState.FAILED -> "失败" to scheme.error
    }
    StatusPill(text = text, color = color)
}

private data class Pill(val text: String, val color: Color, val dot: Boolean)

@Composable
private fun phasePill(phase: SessionPhase): Pill {
    val scheme = MiuixTheme.colorScheme
    return when (phase) {
        SessionPhase.IDLE -> Pill("就绪", scheme.secondaryContainer, false)
        SessionPhase.MODEL_NOT_READY -> Pill("模型未就绪", warningColor(), false)
        SessionPhase.LOADING_ASR -> Pill("加载语音模型", warningColor(), true)
        SessionPhase.LISTENING -> Pill("录音中", recordingColor(), true)
        SessionPhase.TRANSCRIBING -> Pill("转写中", scheme.primary, true)
        SessionPhase.TRANSLATION_WINDOW -> Pill("翻译窗口", scheme.primary, true)
        SessionPhase.RECOVERING_ASR -> Pill("恢复语音模型", warningColor(), true)
        SessionPhase.PAUSED -> Pill("已暂停", warningColor(), false)
        SessionPhase.ERROR -> Pill("出错", scheme.error, false)
    }
}

private fun isSessionActive(phase: SessionPhase): Boolean = when (phase) {
    SessionPhase.LOADING_ASR,
    SessionPhase.LISTENING,
    SessionPhase.TRANSCRIBING,
    SessionPhase.TRANSLATION_WINDOW,
    SessionPhase.RECOVERING_ASR,
    SessionPhase.PAUSED,
    -> true

    else -> false
}
