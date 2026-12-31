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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.domain.CorrectionState
import cn.helilab.remeet.shared.domain.MeetingSession
import cn.helilab.remeet.shared.domain.SessionStatus
import cn.helilab.remeet.shared.domain.SupportedLanguages
import cn.helilab.remeet.shared.domain.TranscriptSegment
import cn.helilab.remeet.shared.domain.TranslationState
import cn.helilab.remeet.shared.platform.AudioPlaybackState
import cn.helilab.remeet.shared.ui.adaptive.LocalReMeetWindowSize
import cn.helilab.remeet.shared.ui.adaptive.pageContentPadding
import cn.helilab.remeet.shared.ui.components.ActionButton
import cn.helilab.remeet.shared.ui.components.ActionButtonTone
import cn.helilab.remeet.shared.ui.components.ConfirmDialog
import cn.helilab.remeet.shared.ui.components.EmptyStateCard
import cn.helilab.remeet.shared.ui.components.InfoRow
import cn.helilab.remeet.shared.ui.components.SectionHeader
import cn.helilab.remeet.shared.ui.components.StatusPill
import cn.helilab.remeet.shared.ui.components.TagPill
import cn.helilab.remeet.shared.ui.components.contentColor
import cn.helilab.remeet.shared.ui.components.formatDuration
import cn.helilab.remeet.shared.ui.components.relativeOffsetMs
import cn.helilab.remeet.shared.ui.theme.LocalGlassBackdrop
import cn.helilab.remeet.shared.ui.theme.glassSurface
import cn.helilab.remeet.shared.ui.theme.successColor
import cn.helilab.remeet.shared.ui.theme.warningColor
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Recent
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 导出方式弹窗的请求：文稿格式（SRT / VTT / TXT）或录音（WAV）。 */
private data class ExportRequest(val format: String, val isRecording: Boolean = false)

/**
 * 历史页：会话列表 + 详情 + 应用内录音回放。
 *
 * - 手机（Compact）：点击列表项进入详情全屏视图，详情可返回列表；
 * - 宽屏：左列表 + 右详情的 List-Detail 双栏，选中态高亮；
 * - 详情顶部提供「录音回放」玻璃控制条：播放 / 暂停、进度拖动、逐句定位（点击时间码跳转）；
 * - 导出：SRT / VTT / TXT / 录音都提供「另存为文档（SAF）」与「分享」两条路径。
 */
@OptIn(ExperimentalComposeUiApi::class)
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
    val playback = state.playback

    if (sessions.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            EmptyStateCard(
                icon = MiuixIcons.Symbol.Recent,
                title = "暂无会议记录",
                message = "会议结束后会自动保存在本机，可随时回看原文与译文。",
                secondaryText = "所有记录仅存于设备，不会上传。",
                actionLabel = "去开始一场会议",
                onAction = { actions.navigate(cn.helilab.remeet.shared.domain.AppScreen.MEETING) },
            )
        }
        return
    }

    if (wide) {
        Row(
            modifier = Modifier.fillMaxSize().padding(padding),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(modifier = Modifier.weight(0.36f)) {
                SessionList(
                    sessions = sessions,
                    selectedId = selectedId,
                    playback = playback,
                    onSelect = { actions.openSession(it) },
                )
            }
            Box(modifier = Modifier.weight(0.64f)) {
                SessionDetailPane(
                    session = selected,
                    state = state,
                    actions = actions,
                )
            }
        }
    } else {
        if (selected != null) {
            // 系统返回（手势 / 返回键）逐级返回会议列表，而不是直接退出应用。
            BackHandler(enabled = true) { actions.closeSessionDetail() }
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                SessionDetailPane(
                    session = selected,
                    state = state,
                    actions = actions,
                    onBack = { actions.closeSessionDetail() },
                )
            }
        } else {
            SessionList(
                modifier = Modifier.padding(padding),
                sessions = sessions,
                selectedId = null,
                playback = playback,
                onSelect = { actions.openSession(it) },
            )
        }
    }
}

@Composable
private fun SessionList(
    sessions: List<MeetingSession>,
    selectedId: String?,
    playback: AudioPlaybackState,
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
                playing = playback.sessionId == session.id && playback.isPlaying,
                onClick = { onSelect(session.id) },
            )
        }
    }
}

@Composable
private fun SessionListItem(
    session: MeetingSession,
    selected: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val contentColor = if (selected) scheme.primary else scheme.onSurface
    val shape = GlassShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = shape, shadow = null)
            .background(
                if (selected) scheme.primary.copy(alpha = 0.12f) else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = session.title,
                style = MiuixTheme.textStyles.title4,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            val untranscribed = session.segments.isEmpty() && session.audioFileName != null
            when {
                playing -> StatusPill(text = "播放中", color = scheme.primary)
                untranscribed -> StatusPill(text = "待转写", color = warningColor())
                session.status == SessionStatus.COMPLETED -> StatusPill(text = "已完成", color = successColor())
                else -> StatusPill(text = "进行中", color = scheme.primary)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TagPill(text = formatDuration(session.durationMs))
            TagPill(text = "${session.segments.size} 段")
        }
        Text(
            text = "目标语言：${SupportedLanguages.label(session.targetLanguage)}" +
                if (session.audioFileName != null) " · 含录音" else "",
            style = MiuixTheme.textStyles.footnote1,
            color = if (selected) scheme.primary else scheme.onSurfaceSecondary,
        )
    }
}

@Composable
private fun SessionDetailPane(
    session: MeetingSession?,
    state: AppUiState,
    actions: AppActions,
    onBack: (() -> Unit)? = null,
) {
    var confirmDelete by remember(session?.id) { mutableStateOf(false) }
    var exportRequest by remember(session?.id) { mutableStateOf<ExportRequest?>(null) }
    var confirmApplyCorrection by remember(session?.id) { mutableStateOf(false) }

    if (session == null) {
        EmptyStateCard(
            icon = MiuixIcons.Symbol.Recent,
            title = "选择一场会议",
            message = "从左侧列表中选择一条记录，查看逐句原文与译文，并可回放会议录音。",
        )
        return
    }

    val playback = state.playback
    val isCurrent = playback.sessionId == session.id
    val activeSegmentId = if (isCurrent && playback.isPlaying) {
        session.segments.firstOrNull { seg ->
            val start = relativeOffsetMs(seg.startMs, session.startedAtMs)
            val end = relativeOffsetMs(seg.endMs, session.startedAtMs)
            playback.positionMs in start..end
        }?.id
    } else {
        null
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SessionHeaderCard(
                session = session,
                onBack = onBack,
            )
        }

        if (session.audioFileName != null) {
            item {
                PlaybackCard(
                    session = session,
                    playback = playback,
                    actions = actions,
                )
            }
        }

        if (session.audioFileName != null && session.segments.isEmpty()) {
            item {
                TranscribeRecordingCard(
                    session = session,
                    state = state,
                    actions = actions,
                )
            }
        }

        item {
            ExportToolsCard(
                session = session,
                actions = actions,
                busy = state.importing || state.stopping,
                onExport = { exportRequest = it },
                onApplyCorrection = { confirmApplyCorrection = true },
                onDelete = { confirmDelete = true },
            )
        }

        if (session.segments.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = MiuixIcons.Symbol.Recent,
                    title = if (session.audioFileName != null) "这场会议仅有录音" else "这场会议没有转写内容",
                    message = if (session.audioFileName != null) {
                        "下载语音模型后，可使用上方的「识别转写」生成逐句文稿；录音可随时回放或导出。"
                    } else {
                        "可能录音时间过短或未检测到语音。"
                    },
                )
            }
        } else {
            item {
                SectionHeader(title = "转写与译文", subtitle = "逐句对照 · 点击时间码可跳转录音进度")
            }
            items(session.segments, key = { it.id }) { segment ->
                HistorySegmentCard(
                    segment = segment,
                    baseMs = session.startedAtMs,
                    highlighted = segment.id == activeSegmentId,
                    onSeek = if (session.audioFileName != null) {
                        { offset -> actions.seekPlayback(offset) }
                    } else {
                        null
                    },
                )
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }

    exportRequest?.let { request ->
        ExportChoiceDialog(
            request = request,
            session = session,
            actions = actions,
            onDismiss = { exportRequest = null },
        )
    }

    ConfirmDialog(
        show = confirmDelete,
        title = "删除会议记录",
        message = "将永久删除「${session.title}」及其全部转写与译文，无法恢复。" +
            if (session.audioFileName != null) "会议录音文件也会一并删除。" else "",
        onConfirm = {
            confirmDelete = false
            actions.deleteSession(session.id)
        },
        onDismiss = { confirmDelete = false },
        confirmLabel = "删除",
        danger = true,
    )

    ConfirmDialog(
        show = confirmApplyCorrection,
        title = "保存替换原文",
        message = "将用每段订正稿覆盖当前转写的正文，并写入应用内会议记录。" +
            "替换后重启应用仍会显示订正后的正文；原来的原文不再保留，且无法撤销。是否继续？",
        onConfirm = {
            confirmApplyCorrection = false
            actions.applyCorrectionToTranscript(session.id)
        },
        onDismiss = { confirmApplyCorrection = false },
        confirmLabel = "保存并替换",
    )
}

@Composable
private fun SessionHeaderCard(
    session: MeetingSession,
    onBack: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(24.dp), shadow = null)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                Text(
                    text = "‹ 返回",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onBack).padding(end = 12.dp),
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TagPill(text = formatDuration(session.durationMs))
            TagPill(text = "${session.segments.size} 段")
        }
        Spacer(Modifier.height(4.dp))
        InfoRow(
            label = "目标语言",
            value = SupportedLanguages.label(session.targetLanguage),
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
        )
        InfoRow(
            label = "录音",
            value = if (session.audioFileName != null) "已保存 · 可在 App 内回放" else "无",
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
        )
        InfoRow(
            label = "订正",
            value = correctionLabel(session.correctionState),
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PlaybackCard(
    session: MeetingSession,
    playback: AudioPlaybackState,
    actions: AppActions,
) {
    val scheme = MiuixTheme.colorScheme
    val isCurrent = playback.sessionId == session.id
    val isPlaying = isCurrent && playback.isPlaying
    val position = if (isCurrent) playback.positionMs.coerceAtLeast(0L) else 0L
    val duration = if (isCurrent && playback.durationMs > 0L) playback.durationMs else session.durationMs
    val maxValue = duration.coerceAtLeast(1000L).toFloat()
    var dragging by remember(session.id) { mutableStateOf<Float?>(null) }
    val shownPosition = dragging ?: position.toFloat()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(22.dp), shadow = null)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassIconButton(
                onClick = { actions.togglePlayback(session.id) },
                backdrop = LocalGlassBackdrop.current,
                size = 48.dp,
            ) {
                Symbol(
                    symbol = if (isPlaying) MiuixIcons.Symbol.Pause else MiuixIcons.Symbol.Play,
                    contentDescription = if (isPlaying) "暂停播放" else "播放录音",
                    weight = SymbolWeights.Medium,
                    tint = scheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "录音回放",
                    style = MiuixTheme.textStyles.title4,
                    color = scheme.onSurface,
                )
                Text(
                    text = when {
                        isPlaying -> "正在播放"
                        isCurrent && position > 0L -> "已暂停"
                        else -> "点击播放会议录音"
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceSecondary,
                )
            }
            Text(
                text = "${formatDuration(shownPosition.toLong())} / ${formatDuration(duration)}",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
        }

        Slider(
            value = shownPosition.coerceIn(0f, maxValue),
            onValueChange = { dragging = it },
            enabled = duration > 0L,
            valueRange = 0f..maxValue,
            onValueChangeFinished = {
                dragging?.let { actions.seekPlayback(it.toLong()) }
                dragging = null
            },
            modifier = Modifier.fillMaxWidth(),
        )

        (if (isCurrent) playback.error else null)?.let { error ->
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.error,
            )
        }
        Text(
            text = "录音只保存在本机；点击下方任一时间码可跳到该段录音位置。",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )
    }
}

/** 仅录音会议在详情页的「补做转写」入口：模型就绪后一键本地转写，未就绪时引导下载。 */
@Composable
private fun TranscribeRecordingCard(
    session: MeetingSession,
    state: AppUiState,
    actions: AppActions,
) {
    val scheme = MiuixTheme.colorScheme
    val transcribing = state.transcribingSessionId == session.id
    val ready = state.readiness.readyForMeeting
    val busy = state.importing || state.stopping
    val processedMs = if (transcribing) state.meeting.segments.lastOrNull()?.endMs ?: 0L else 0L
    val totalMs = state.importDurationMs.coerceAtLeast(1L)
    val fraction = if (transcribing) {
        (processedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(22.dp), shadow = null)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "这场会议仅保存了录音",
            style = MiuixTheme.textStyles.title4,
            color = scheme.onSurface,
        )
        Text(
            text = when {
                transcribing -> "正在本地转写这段录音…"
                ready -> "语音模型已就绪，可以在这台设备上把录音转成文字（不上传音频）。"
                else -> "尚未安装语音模型。下载或导入语音模型后，可在这里把这段录音转成文字。"
            },
            style = MiuixTheme.textStyles.body2,
            color = scheme.onSurfaceSecondary,
        )
        if (transcribing) {
            LinearProgressIndicator(
                progress = fraction,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                height = 6.dp,
            )
            Text(
                text = "${formatDuration(processedMs)} / ${formatDuration(totalMs)}",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
        }
        if (ready) {
            ActionButton(
                onClick = { actions.transcribeSession(session.id) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                tone = ActionButtonTone.Primary,
            ) {
                Text(
                    text = if (transcribing) "转写中…" else "识别转写",
                    color = ActionButtonTone.Primary.contentColor(!busy),
                    style = MiuixTheme.textStyles.button,
                )
            }
        } else {
            ActionButton(
                onClick = { actions.navigate(cn.helilab.remeet.shared.domain.AppScreen.MODELS) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                tone = ActionButtonTone.Neutral,
            ) {
                Text(
                    text = "前往下载语音模型",
                    color = ActionButtonTone.Neutral.contentColor(!busy),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }
    }
}

@Composable
private fun ExportToolsCard(
    session: MeetingSession,
    actions: AppActions,
    busy: Boolean,
    onExport: (ExportRequest) -> Unit,
    onApplyCorrection: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val hasPendingCorrection = session.segments.any { segment ->
        val corrected = segment.correctedText
        !corrected.isNullOrBlank() && corrected != segment.text
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(shape = GlassShape(22.dp), shadow = null)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "导出与工具",
            style = MiuixTheme.textStyles.title4,
            color = scheme.onSurface,
        )
        Text(
            text = "说明：可选择“另存为新文档”或“保存替换已有文档”；要覆盖旧文件请用“保存替换”，分享沿用系统分享路径。",
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExportFormatButton("SRT", Modifier.weight(1f)) { onExport(ExportRequest("SRT")) }
            ExportFormatButton("VTT", Modifier.weight(1f)) { onExport(ExportRequest("VTT")) }
            ExportFormatButton("TXT", Modifier.weight(1f)) { onExport(ExportRequest("TXT")) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                onClick = { onExport(ExportRequest("WAV", isRecording = true)) },
                modifier = Modifier.weight(1f),
                enabled = session.audioFileName != null,
                tone = ActionButtonTone.Neutral,
            ) {
                Text(
                    "导出录音",
                    color = ActionButtonTone.Neutral.contentColor(session.audioFileName != null),
                    style = MiuixTheme.textStyles.button,
                )
            }
            val correctionEnabled = !busy && session.segments.isNotEmpty()
            ActionButton(
                onClick = { actions.correctSession(session.id) },
                modifier = Modifier.weight(1f),
                enabled = correctionEnabled,
                tone = ActionButtonTone.Primary,
            ) {
                Text(
                    "订正记录",
                    color = ActionButtonTone.Primary.contentColor(correctionEnabled),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }
        if (hasPendingCorrection) {
            Text(
                text = "已生成订正稿。点下方按钮后，订正稿会写回应用内逐句正文并持久保存。",
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceSecondary,
            )
            ActionButton(
                onClick = onApplyCorrection,
                modifier = Modifier.fillMaxWidth(),
                tone = ActionButtonTone.Primary,
            ) {
                Text(
                    "保存替换原文",
                    color = ActionButtonTone.Primary.contentColor(),
                    style = MiuixTheme.textStyles.button,
                )
            }
        }
        ActionButton(
            onClick = onDelete,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            tone = ActionButtonTone.Danger,
        ) {
            Text(
                text = "删除这场会议",
                color = ActionButtonTone.Danger.contentColor(!busy),
                style = MiuixTheme.textStyles.button,
            )
        }
    }
}

@Composable
private fun ExportFormatButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    ActionButton(
        onClick = onClick,
        modifier = modifier,
        tone = ActionButtonTone.Neutral,
    ) {
        Text(label, color = ActionButtonTone.Neutral.contentColor(), style = MiuixTheme.textStyles.button)
    }
}

/**
 * 导出方式选择：SAF 文档选择器（主）或原有系统分享（保留）。
 */
@Composable
private fun ExportChoiceDialog(
    request: ExportRequest,
    session: MeetingSession,
    actions: AppActions,
    onDismiss: () -> Unit,
) {
    val title = if (request.isRecording) "导出会议录音" else "导出 ${request.format} 文稿"
    val newLabel = if (request.isRecording) "另存为新文件…" else "另存为新文档…"
    val replaceLabel = if (request.isRecording) "保存替换已有录音…" else "保存替换已有文档…"
    GlassDialog(
        onDismissRequest = onDismiss,
        show = true,
        backdrop = LocalGlassBackdrop.current,
        title = title,
        summary = "选择导出方式。“另存为新文档”会新建文件；要覆盖旧文件请选择“保存替换”，在系统文件界面选中已有文档；“分享”沿用系统分享路径。",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassDialogButton(
                onClick = {
                    if (request.isRecording) {
                        actions.exportRecordingToDocument(session.id)
                    } else {
                        actions.exportTranscriptToDocument(session.id, request.format, includeTranslation = false)
                    }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
                role = GlassDialogButtonRole.Primary,
            ) {
                Text(newLabel, style = MiuixTheme.textStyles.button)
            }
            GlassDialogButton(
                onClick = {
                    if (request.isRecording) {
                        actions.exportRecordingToDocument(session.id, overwriteExisting = true)
                    } else {
                        actions.exportTranscriptToDocument(
                            session.id,
                            request.format,
                            includeTranslation = false,
                            overwriteExisting = true,
                        )
                    }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(replaceLabel, style = MiuixTheme.textStyles.button)
            }
            GlassDialogButton(
                onClick = {
                    if (request.isRecording) {
                        actions.exportRecording(session.id)
                    } else {
                        actions.exportTranscript(session.id, request.format, includeTranslation = false)
                    }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("分享", style = MiuixTheme.textStyles.button)
            }
            GlassDialogButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("取消", style = MiuixTheme.textStyles.button)
            }
        }
    }
}

@Composable
private fun HistorySegmentCard(
    segment: TranscriptSegment,
    baseMs: Long,
    highlighted: Boolean = false,
    onSeek: ((Long) -> Unit)? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val offset = relativeOffsetMs(segment.startMs, baseMs)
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
            TagPill(
                text = formatDuration(offset),
                modifier = if (onSeek != null) {
                    Modifier.clickable { onSeek(offset) }
                } else {
                    Modifier
                },
            )
            segment.language?.let { TagPill(text = it) }
            Spacer(Modifier.weight(1f))
            if (highlighted) {
                StatusPill(text = "播放中", color = scheme.primary)
            } else if (segment.translationState == TranslationState.DONE) {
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

@Composable
private fun correctionLabel(state: CorrectionState): String = when (state) {
    CorrectionState.NONE -> "未订正"
    CorrectionState.RUNNING -> "订正中"
    CorrectionState.DONE -> "已订正"
    CorrectionState.FAILED -> "订正失败（可点“订正记录”重试）"
}
