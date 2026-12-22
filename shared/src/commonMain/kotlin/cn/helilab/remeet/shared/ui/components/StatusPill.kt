package cn.helilab.remeet.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 小型状态胶囊（录音中 / 翻译中 / 已暂停 / 已安装 等）。
 *
 * 文本色按底色亮度自动选择深色或白色，调用方无需为橙色 / 黄色单独配前景色；
 * 药丸永远单行，窄栏里也不会被撑成两行文字块。
 *
 * @param text 胶囊文案
 * @param color 胶囊底色（语义色，如 `recordingColor()`、`scheme.primary`）
 * @param dot 是否在文字前显示一个小圆点（用于「录音中」等状态）
 */
@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    contentColor: Color = Color.Unspecified,
    dot: Boolean = false,
) {
    val foreground = if (contentColor == Color.Unspecified) {
        if (color.luminance() > 0.55f) Color(0xFF2A2200) else Color.White
    } else {
        contentColor
    }
    Row(
        modifier = modifier
            .background(color = color, shape = RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(color = foreground, shape = CircleShape),
            )
        }
        Text(
            text = text,
            color = foreground,
            style = MiuixTheme.textStyles.footnote2,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * 中性标签胶囊（语言标签、段数、时间等辅助信息）。
 */
@Composable
fun TagPill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.secondaryContainer,
    contentColor: Color = MiuixTheme.colorScheme.onSurfaceSecondary,
) {
    Row(
        modifier = modifier
            .background(color = color, shape = RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MiuixTheme.textStyles.footnote2,
            maxLines = 1,
            softWrap = false,
        )
    }
}
