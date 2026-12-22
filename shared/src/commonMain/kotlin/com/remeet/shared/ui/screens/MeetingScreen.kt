package com.remeet.shared.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.remeet.shared.domain.AppActions
import com.remeet.shared.domain.AppScreen
import com.remeet.shared.domain.AppUiState
import com.remeet.shared.domain.MeetingUiState
import com.remeet.shared.domain.SessionPhase
import com.remeet.shared.domain.SupportedLanguages
import com.remeet.shared.domain.TranscriptSegment
import com.remeet.shared.domain.TranslationState
import com.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import com.remeet.shared.ui.adaptive.pageContentPadding
import com.remeet.shared.ui.components.ActionButton
import com.remeet.shared.ui.components.ActionButtonTone
import com.remeet.shared.ui.components.EmptyStateCard
import com.remeet.shared.ui.components.InfoRow
import com.remeet.shared.ui.components.SectionCard
import com.remeet.shared.ui.components.SectionHeader
import com.remeet.shared.ui.components.StatusPill
import com.remeet.shared.ui.components.TagPill
import com.remeet.shared.ui.components.contentColor
import com.remeet.shared.ui.components.engineModeDisplayName
import com.remeet.shared.ui.components.formatDuration
import com.remeet.shared.ui.components.languageDisplayName
import com.remeet.shared.ui.components.relativeOffsetMs
import com.remeet.shared.ui.theme.recordingColor
import com.remeet.shared.ui.theme.segmentCardColor
import com.remeet.shared.ui.theme.successColor
import com.remeet.shared.ui.theme.warningColor
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Mic
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 会议页。
 *
 * - 模型未就绪：显示引导卡片，引导到「模型」页下载 / 侧载 ASR 模型（文档 §7.4）。
 * - 就绪空闲：显示实时状态、部署形态、目标语言与目标语言切换、开始按钮。
 * - 进行中：显示状态胶囊（录音 / 转写 / 翻译窗口 / 暂停）、音频电平、控制栏、分段列表。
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
    val readiness = state.readiness

    when {
        !readiness.asrInstalled || !state.nativeInfo.asrAvailable -> {
            ModelNotReadyCard(
                modifier = Modifier.padding(padding),
                nativeAvailable = state.nativeInfo.asrAvailable,
                onGoModels = { actions.navigate(AppScreen.MODELS) },
            )
            return
        }

        meeting.phase == SessionPhase.MODEL_NOT_READY -> {
            ModelNotReadyCard(
                modifier = Modifier.padding(padding),
                nativeAvailable = state.nativeInfo.asrAvailable,
                onGoModels = { actions.navigate(AppScreen.MODELS) },
            )
            return
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusHeader(meeting = meeting, state = state)

        ControlBar(meeting = meeting, state = state, actions = actions)

        LanguageBar(meeting = meeting, actions = actions)

        if (meeting.memoryWarning != null || state.memoryPressure.name != "NONE") {
            MemoryWarning(state = state)
        }

        val segments = meeting.segments
        if (segments.isEmpty()) {
            EmptyStateCard(
                icon = MiuixIcons.Mic,
                title = "还没有转写内容",
                message = if (meeting.isRecording) {
                    "正在聆听，开口说话后这里会实时出现转写文本。"
                } else {
                    "开始一场会议，ReMeet 会在本地把语音转成文字并翻译。"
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
private fun ModelNotReadyCard(
    modifier: Modifier,
    nativeAvailable: Boolean,
    onGoModels: () -> Unit,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        EmptyStateCard(
            icon = MiuixIcons.Download,
            title = if (nativeAvailable) "需要语音模型" else "语音引擎不可用",
            message = if (nativeAvailable) {
                "ReMeet 完全离线运行，首次使用需要先下载或侧载语音模型（Qwen3-ASR-1.7B GGUF，约 1.3 GB）。"
            } else {
                "未检测到语音推理原生库（libremeet_asr.so），请确认安装包包含 arm64-v8a 原生组件。"
            },
            secondaryText = if (nativeAvailable) "模型仅保存在本机，不会上传任何音频。" else null,
            actionLabel = if (nativeAvailable) "前往模型管理" else null,
            onAction = onGoModels,
        )
        SectionCard(title = "就绪检查", subtitle = "会议启动前的基础条件") {
            InfoRow(label = "语音原生库", value = if (nativeAvailable) "可用" else "缺失")
            InfoRow(label = "语音模型", value = "未安装")
        }
    }
}

@Composable
private fun StatusHeader(meeting: MeetingUiState, state: AppUiState) {
    val scheme = MiuixTheme.colorScheme
    val phase = meeting.phase
    val pill = phasePill(phase)
    val elapsed = meeting.segments.lastOrNull()?.endMs?.let { end ->
        meeting.startedAtMs?.let { base -> formatDuration(end - base) }
    } ?: "00:00"

    Card(insideMargin = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusPill(
                text = pill.text,
                color = pill.color,
                dot = pill.dot,
            )
            TagPill(text = engineModeDisplayName(meeting.engineMode))
            Spacer(Modifier.weight(1f))
            Text(
                text = elapsed,
                style = MiuixTheme.textStyles.title4,
                color = scheme.onSurface,
            )
        }

        if (meeting.statusMessage.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = meeting.statusMessage,
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceSecondary,
            )
        }

        if (meeting.isRecording) {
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

@Composable
private fun ControlBar(meeting: MeetingUiState, state: AppUiState, actions: AppActions) {
    val phase = meeting.phase
    val active = isSessionActive(phase)
    // 手动翻译为可选步骤：只要翻译模型就绪即可触发，不要求自动翻译开关开启。
    val manualTranslationAvailable = state.readiness.translationReady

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
                    ) {
                        Text("继续", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                    ActionButton(
                        onClick = { actions.stopMeeting() },
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text("结束并保存", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }

                active -> {
                    ActionButton(
                        onClick = { actions.pauseMeeting() },
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text("暂停", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                    ActionButton(
                        onClick = { actions.stopMeeting() },
                        modifier = Modifier.weight(1f),
                        tone = ActionButtonTone.Neutral,
                    ) {
                        Text("结束并保存", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }

                else -> {
                    ActionButton(
                        onClick = { actions.startMeeting() },
                        modifier = Modifier.weight(1f),
                        enabled = !state.initializing,
                    ) {
                        Text("开始会议", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton(
                onClick = { actions.requestTranslateNow() },
                modifier = Modifier.weight(1f),
                enabled = active && manualTranslationAvailable,
                tone = ActionButtonTone.Neutral,
            ) {
                Text("翻译当前段落", color = ActionButtonTone.Neutral.contentColor(active && manualTranslationAvailable), style = MiuixTheme.textStyles.button)
            }
            ActionButton(
                onClick = { actions.toggleTranslation(!meeting.translationEnabled) },
                modifier = Modifier.weight(1f),
                tone = ActionButtonTone.Neutral,
            ) {
                Text(
                    text = if (meeting.translationEnabled) "自动翻译：开" else "自动翻译：关",
                    color = ActionButtonTone.Neutral.contentColor(),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }
    }
}

@Composable
private fun LanguageBar(meeting: MeetingUiState, actions: AppActions) {
    val scheme = MiuixTheme.colorScheme
    val scroll = rememberScrollState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(
            title = "翻译目标语言（可选）",
            subtitle = "会议默认实时输出转写文字；按需开启自动翻译或手动翻译当前段落",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SupportedLanguages.targets.forEach { option ->
                val selected = option.code == meeting.translationTarget
                val color = if (selected) scheme.primary else scheme.surfaceContainerHigh
                val content = if (selected) scheme.onPrimary else scheme.onSurfaceSecondary
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(color)
                        .clickable { actions.setTargetLanguage(option.code) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(text = option.label, style = MiuixTheme.textStyles.footnote2, color = content)
                }
            }
        }
    }
}

@Composable
private fun MemoryWarning(state: AppUiState) {
    val scheme = MiuixTheme.colorScheme
    val text = state.meeting.memoryWarning
        ?: "系统内存紧张：已暂停自动翻译，转写仍在继续。"
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = scheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun SingleTranscript(segments: List<TranscriptSegment>, baseMs: Long?) {
    val listState = rememberLazyListState()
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
    val leftState = rememberLazyListState()
    val rightState = rememberLazyListState()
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

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = segmentCardColor(highlighted),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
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

private data class Pill(val text: String, val color: androidx.compose.ui.graphics.Color, val dot: Boolean)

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
