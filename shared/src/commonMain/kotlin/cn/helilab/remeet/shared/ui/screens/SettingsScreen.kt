package cn.helilab.remeet.shared.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.helilab.remeet.shared.domain.AppActions
import cn.helilab.remeet.shared.domain.AppSettings
import cn.helilab.remeet.shared.domain.AppUiState
import cn.helilab.remeet.shared.domain.AudioInputPreference
import cn.helilab.remeet.shared.domain.ThemeMode
import cn.helilab.remeet.shared.domain.ThreadMode
import cn.helilab.remeet.shared.domain.TranslationModelPreference
import cn.helilab.remeet.shared.ui.adaptive.pageContentPadding
import cn.helilab.remeet.shared.ui.components.InfoRow
import cn.helilab.remeet.shared.ui.components.SectionCard
import cn.helilab.remeet.shared.ui.components.SegmentedChoice
import cn.helilab.remeet.shared.ui.components.formatMbAsGb
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页：偏好（主题 / 线程 / ASR 量化 / 翻译模型 / 音频输入 / 自动翻译）与设备信息。
 */
@Composable
fun SettingsScreen(
    state: AppUiState,
    actions: AppActions,
    contentPadding: PaddingValues,
) {
    val padding = pageContentPadding(contentPadding, horizontal = 16.dp, extraBottom = 16.dp)
    val settings = state.settings

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionCard(title = "外观", subtitle = "主题模式") {
            SegmentedChoice(
                options = ThemeMode.entries.map { it.label },
                selectedIndex = ThemeMode.entries.indexOf(settings.themeMode),
                onSelected = { actions.updateThemeMode(ThemeMode.entries[it]) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        SectionCard(title = "性能", subtitle = "生成线程数按设备性能核自动换算") {
            SegmentedChoice(
                options = ThreadMode.entries.map { it.label },
                selectedIndex = ThreadMode.entries.indexOf(settings.threadMode),
                onSelected = { actions.updateThreadMode(ThreadMode.entries[it]) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        SectionCard(title = "语音模型", subtitle = "量化档位越高，内存占用与精度越高") {
            val quantizations = listOf("Q4_K_M", "Q5_K_M", "Q6_K", "Q8_0")
            SegmentedChoice(
                options = quantizations,
                selectedIndex = quantizations.indexOf(settings.asrQuantization).coerceAtLeast(0),
                onSelected = { actions.updateAsrQuantization(quantizations[it]) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
            val effective = state.readiness.asr
            if (effective != null && effective.quantization != settings.asrQuantization) {
                Text(
                    text = "当前设备内存不足，已自动使用 ${effective.displayName}",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        SectionCard(title = "翻译模型", subtitle = "AUTO 按设备内存自动选择；7B 需先释放语音模型") {
            val prefs = TranslationModelPreference.entries
            SegmentedChoice(
                options = prefs.map { it.label },
                selectedIndex = prefs.indexOf(settings.translationPreference),
                onSelected = { actions.updateTranslationPreference(prefs[it]) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        SectionCard(title = "音频输入") {
            val inputs = AudioInputPreference.entries
            SegmentedChoice(
                options = inputs.map { it.label },
                selectedIndex = inputs.indexOf(settings.audioInput),
                onSelected = { actions.updateAudioInput(inputs[it]) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        SectionCard(title = "翻译行为") {
            SwitchPreference(
                checked = settings.translationEnabled,
                onCheckedChange = { actions.toggleTranslation(it) },
                title = "启用翻译",
                summary = "关闭后仅进行本地转写，不加载翻译模型",
            )
            SwitchPreference(
                checked = settings.autoTranslateOnSilence,
                onCheckedChange = { actions.updateAutoTranslateOnSilence(it) },
                title = "长静音触发翻译",
                summary = "检测到较长停顿即提交当前段落翻译",
            )
            SwitchPreference(
                checked = settings.autoTranslationWindow,
                onCheckedChange = { actions.updateAutoTranslationWindow(it) },
                title = "自动翻译窗口",
                summary = "按句末标点 / 累计字数自动批量翻译（切换模式下会短暂切换模型）",
            )
        }

        SectionCard(title = "订正与录音", subtitle = "会议结束后的处理") {
            SwitchPreference(
                checked = settings.correctionEnabled,
                onCheckedChange = { actions.updateCorrectionEnabled(it) },
                title = "自动订正会议记录",
                summary = if (state.readiness.correctionReady) {
                    "会议结束后用 Qwen3.8-4B 本地模型订正转写稿"
                } else {
                    "需先安装订正模型且内存充足（当前不可用）"
                },
            )
            SwitchPreference(
                checked = settings.keepAudioRecording,
                onCheckedChange = { actions.updateKeepAudioRecording(it) },
                title = "保存会议录音",
                summary = "采集时同步写入 WAV，结束后可在历史页导出",
            )
        }

        SectionCard(title = "设备与引擎", subtitle = "由系统实时读取") {
            InfoRow(label = "设备形态", value = if (state.deviceProfile.isTablet) "平板" else "手机")
            InfoRow(label = "运行内存", value = formatMbAsGb(state.deviceProfile.totalRamMb))
            InfoRow(label = "可用内存", value = formatMbAsGb(state.deviceProfile.availRamMb))
            InfoRow(label = "CPU 核心", value = "${state.deviceProfile.cpuCount}（性能核 ${state.deviceProfile.performanceCores}）")
            InfoRow(label = "部署形态", value = state.readiness.engineMode.name)
            InfoRow(label = "语音引擎", value = if (state.nativeInfo.asrAvailable) "可用 ${state.nativeInfo.asrVersion}" else "不可用")
            InfoRow(label = "翻译引擎", value = if (state.nativeInfo.mtAvailable) "可用 ${state.nativeInfo.mtVersion}" else "不可用")
            InfoRow(label = "订正模型", value = if (state.readiness.correctionReady) "就绪" else "未就绪")
        }
    }
}
