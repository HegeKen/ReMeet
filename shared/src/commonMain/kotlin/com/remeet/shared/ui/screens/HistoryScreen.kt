package com.remeet.shared.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.remeet.shared.domain.AppActions
import com.remeet.shared.domain.AppUiState
import com.remeet.shared.domain.CorrectionState
import com.remeet.shared.domain.MeetingSession
import com.remeet.shared.domain.SessionStatus
import com.remeet.shared.domain.SupportedLanguages
import com.remeet.shared.domain.TranscriptSegment
import com.remeet.shared.domain.TranslationState
import com.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import com.remeet.shared.ui.adaptive.pageContentPadding
import com.remeet.shared.ui.components.ActionButton
import com.remeet.shared.ui.components.ActionButtonTone
import com.remeet.shared.ui.components.ConfirmDialog
import com.remeet.shared.ui.components.EmptyStateCard
import com.remeet.shared.ui.components.InfoRow
import com.remeet.shared.ui.components.SectionCard
import com.remeet.shared.ui.components.SectionHeader
import com.remeet.shared.ui.components.StatusPill
import com.remeet.shared.ui.components.TagPill
import com.remeet.shared.ui.components.contentColor
import com.remeet.shared.ui.components.formatDateTime
import com.remeet.shared.ui.components.formatDuration
import com.remeet.shared.ui.components.relativeOffsetMs
import com.remeet.shared.ui.theme.segmentCardColor
import com.remeet.shared.ui.theme.successColor
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Recent
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 历史页：会话列表 + 详情。
 *
 * - 手机（Compact）：点击列表项进入详情全屏视图，详情可返回列表；
 * - 宽屏：左列表 + 右详情的 List-Detail 双栏，选中态高亮。
 */
@Composable
fun HistoryScreen(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    val padding = pageContentPadding(contentPadding, horizontal = 16.dp, extraBottom = 12.dp)
    val sessions = state.sessions
    val selectedId = state.selectedSessionId
    val selected = sessions.firstOrNull { it.id == selectedId }
    val wide = LocalReMeetWindowSize.current.isWideScreen

    if (sessions.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            EmptyStateCard(
                icon = MiuixIcons.Recent,
                title = "暂无会议记录",
                message = "会议结束后会自动保存在本机，可随时回看原文与译文。",
                secondaryText = "所有记录仅存于设备，不会上传。",
                actionLabel = "去开始一场会议",
                onAction = { actions.navigate(com.remeet.shared.domain.AppScreen.MEETING) },
            )
        }
        return
    }

    if (wide) {
        Row(
            modifier = Modifier.fillMaxSize().padding(padding),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(modifier = Modifier.weight(0.38f)) {
                SessionList(
                    sessions = sessions,
                    selectedId = selectedId,
                    onSelect = { actions.openSession(it) },
                )
            }
            Box(modifier = Modifier.weight(0.62f)) {
                SessionDetailPane(
                    session = selected,
                    actions = actions,
                )
            }
        }
    } else {
        if (selected != null) {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                SessionDetailPane(session = selected, actions = actions, onBack = { actions.closeSessionDetail() })
            }
        } else {
            SessionList(
                modifier = Modifier.padding(padding),
                sessions = sessions,
                selectedId = null,
                onSelect = { actions.openSession(it) },
            )
        }
    }
}

@Composable
private fun SessionList(
    sessions: List<MeetingSession>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SectionHeader(title = "会议记录", subtitle = "共 ${sessions.size} 场 · 按时间倒序")
        }
        items(sessions, key = { it.id }) { session ->
            SessionListItem(
                session = session,
                selected = session.id == selectedId,
                onClick = { onSelect(session.id) },
            )
        }
    }
}

@Composable
private fun SessionListItem(
    session: MeetingSession,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val background = if (selected) scheme.primaryContainer else scheme.surfaceContainer
    val contentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = background,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = session.title,
                    style = MiuixTheme.textStyles.title4,
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    text = if (session.status == SessionStatus.COMPLETED) "已完成" else "进行中",
                    color = if (session.status == SessionStatus.COMPLETED) successColor() else scheme.primary,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TagPill(text = formatDateTime(session.startedAtMs))
                TagPill(text = formatDuration(session.durationMs))
                TagPill(text = "${session.segments.size} 段")
            }
            Text(
                text = "目标语言：${SupportedLanguages.label(session.targetLanguage)}",
                style = MiuixTheme.textStyles.footnote1,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceSecondary,
            )
        }
    }
}

@Composable
private fun SessionDetailPane(
    session: MeetingSession?,
    actions: AppActions,
    onBack: (() -> Unit)? = null,
) {
    val confirmDelete = remember { mutableStateOf(false) }

    if (session == null) {
        EmptyStateCard(
            icon = MiuixIcons.Recent,
            title = "选择一场会议",
            message = "从左侧列表中选择一条记录，查看逐句原文与译文。",
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(insideMargin = PaddingValues(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    Text(
                        text = "‹ 返回",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onBack).padding(end = 8.dp),
                    )
                }
                Text(
                    text = session.title,
                    style = MiuixTheme.textStyles.title3,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            InfoRow(label = "开始时间", value = formatDateTime(session.startedAtMs))
            InfoRow(label = "时长", value = formatDuration(session.durationMs))
            InfoRow(label = "目标语言", value = SupportedLanguages.label(session.targetLanguage))
            InfoRow(label = "句段数", value = "${session.segments.size}")
            InfoRow(label = "录音", value = if (session.audioFileName != null) "已保存" else "无")
            InfoRow(label = "订正", value = correctionLabel(session.correctionState))
            Spacer(Modifier.height(8.dp))

            // 导出：SRT / VTT / TXT + 录音
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton(
                    onClick = { actions.exportTranscript(session.id, "SRT", false) },
                    modifier = Modifier.weight(1f),
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text("SRT", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                }
                ActionButton(
                    onClick = { actions.exportTranscript(session.id, "VTT", false) },
                    modifier = Modifier.weight(1f),
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text("VTT", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                }
                ActionButton(
                    onClick = { actions.exportTranscript(session.id, "TXT", false) },
                    modifier = Modifier.weight(1f),
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text("TXT", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton(
                    onClick = { actions.exportRecording(session.id) },
                    modifier = Modifier.weight(1f),
                    tone = ActionButtonTone.Neutral,
                ) {
                    Text("导出录音", color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
                }
                ActionButton(
                    onClick = { actions.correctSession(session.id) },
                    modifier = Modifier.weight(1f),
                    tone = ActionButtonTone.Primary,
                ) {
                    Text("订正记录", color = ActionButtonTone.Primary.contentColor(), style = MiuixTheme.textStyles.button)
                }
            }
            Spacer(Modifier.height(8.dp))
            ActionButton(
                onClick = { confirmDelete.value = true },
                modifier = Modifier.fillMaxWidth(),
                tone = ActionButtonTone.Danger,
            ) {
                Text(
                    text = "删除这场会议",
                    color = ActionButtonTone.Danger.contentColor(),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }

        if (session.segments.isEmpty()) {
            EmptyStateCard(
                icon = MiuixIcons.Recent,
                title = "这场会议没有转写内容",
                message = "可能录音时间过短或未检测到语音。",
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    SectionHeader(title = "转写与译文", subtitle = "逐句对照")
                }
                items(session.segments, key = { it.id }) { segment ->
                    HistorySegmentCard(segment = segment, baseMs = session.startedAtMs)
                }
            }
        }
    }

    ConfirmDialog(
        show = confirmDelete.value,
        title = "删除会议记录",
        message = "将永久删除「${session.title}」及其全部转写与译文，无法恢复。",
        onConfirm = {
            confirmDelete.value = false
            actions.deleteSession(session.id)
        },
        onDismiss = { confirmDelete.value = false },
        confirmLabel = "删除",
        danger = true,
    )
}

@Composable
private fun HistorySegmentCard(segment: TranscriptSegment, baseMs: Long) {
    val scheme = MiuixTheme.colorScheme
    val offset = relativeOffsetMs(segment.startMs, baseMs)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = segmentCardColor(segment.translationState == TranslationState.DONE),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TagPill(text = formatDuration(offset))
                segment.language?.let { TagPill(text = it) }
                Spacer(Modifier.weight(1f))
                if (segment.translationState == TranslationState.DONE) {
                    StatusPill(text = "已翻译", color = successColor())
                }
            }
            Text(text = segment.text, style = MiuixTheme.textStyles.body1, color = scheme.onSurface)
            segment.correctedText?.takeIf { it.isNotBlank() && it != segment.text }?.let { corrected ->
                Text(
                    text = "订正：$corrected",
                    style = MiuixTheme.textStyles.body2,
                    color = successColor(),
                )
            }
            segment.translation?.let { translation ->
                Text(text = translation, style = MiuixTheme.textStyles.body1, color = scheme.primary)
            }
        }
    }
}

@Composable
private fun correctionLabel(state: CorrectionState): String = when (state) {
    CorrectionState.NONE -> "未订正"
    CorrectionState.RUNNING -> "订正中"
    CorrectionState.DONE -> "已订正"
    CorrectionState.FAILED -> "订正失败（可点“订正记录”重试）"
}
