package com.dolphin.range.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.UiState
import com.dolphin.range.ui.components.ChoiceChip
import com.dolphin.range.ui.components.LabeledSlider
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.theme.DolphinPalette
import kotlin.math.roundToInt

/**
 * 车机退出后浮窗是否还在：设置页顶部的一张常驻卡片。
 *
 * 设置页很长，浮窗开关如果埋在下面，用户在车机上关掉 App 后发现浮窗没了，
 * 很难找到原因。这里把「显示浮窗」「随车自启」「运行方式」「透明度」都放在最上面。
 *
 * 浮窗开着时透明度、运行方式直接展开，不用再点一下卡片（以前默认收起，
 * 很多人找不到透明度）。浮窗关着时才收起，点卡片任意位置展开预览。
 */
@Composable
fun LifecycleCard(overlay: OverlayToggle, state: UiState, core: AppCore) {
    val s = state.settings
    var manualExpanded by remember { mutableStateOf<Boolean?>(null) }
    // 默认值跟随开关状态：开着就展开，关着就收起；用户手动点过以后以手动为准。
    val expanded = manualExpanded ?: overlay.enabled
    SurfaceCard {
        Box(
            Modifier.fillMaxWidth().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { manualExpanded = !expanded }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "退出应用后显示续航浮窗",
                        color = DolphinPalette.Text,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        switchSummary(overlay, s.autoStartEnabled, s.overlayForeground, s.overlayOpacity),
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp
                    )
                }
                Switch(
                    checked = overlay.enabled,
                    onCheckedChange = { v ->
                        manualExpanded = null
                        if (v) overlay.onEnable() else overlay.onDisable()
                    },
                    colors = switchColors()
                )
            }
        }

        if (!expanded) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "点这里展开：浮窗透明度、运行方式。",
                color = DolphinPalette.Teal,
                fontSize = 12.5.sp
            )
        }

        if (expanded) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = when {
                    overlay.enabled -> "浮窗已开启：拖动可换位置，点空白处回到 App，右上角 × 关闭。"
                    !overlay.canShow -> "首次开启需要允许「显示在其他应用上层」。"
                    else -> "当前已关闭，导航、音乐等应用上层不会显示浮窗。"
                },
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )

            Spacer(Modifier.height(12.dp))
            LabeledSlider(
                label = "浮窗背景透明度",
                valueText = "${(s.overlayOpacity * 100).roundToInt()}%",
                value = s.overlayOpacity,
                range = 0f..1f,
                steps = 19,
                onValueChange = { v ->
                    core.updateSettings { it.copy(overlayOpacity = (v * 20).roundToInt() / 20f) }
                }
            )
            Text(
                text = "只调底板深浅，文字始终清晰。0% 时只剩文字和描边。",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )

            Spacer(Modifier.height(8.dp))
            Text("运行方式", color = DolphinPalette.TextSecondary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(
                    text = "通知栏常驻",
                    selected = s.overlayForeground,
                    onClick = { core.updateSettings { it.copy(overlayForeground = true) } }
                )
                ChoiceChip(
                    text = "后台无通知",
                    selected = !s.overlayForeground,
                    onClick = { core.updateSettings { it.copy(overlayForeground = false) } }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (s.overlayForeground) {
                    "前台服务显示常驻通知（Android 8 以上的标准做法），最稳定。"
                } else {
                    "不显示常驻通知，浮窗靠后台服务保持。部分车机会强制清理无通知的后台应用，" +
                        "若浮窗十几分钟后消失，请换回「通知栏常驻」。"
                },
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("随车自启", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !s.autoStartEnabled -> "关闭中：车机重启后不会自动启动。"
                        overlay.enabled -> "已开启：车机重启后只在后台恢复浮窗，不打开主界面。"
                        else -> "已开启：车机重启后自动启动，打开首页。"
                    },
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
            Switch(
                checked = s.autoStartEnabled,
                onCheckedChange = { v -> core.updateSettings { it.copy(autoStartEnabled = v) } },
                colors = switchColors()
            )
        }
        // 车机上到底有没有被系统拉起来，只有车机的开机日志知道。
        // 这里把最近一条自启记录直接摆出来，不用导出诊断日志也能判断。
        if (s.autoStartEnabled) {
            val context = LocalContext.current
            val last = remember(s.autoStartEnabled, overlay.enabled) {
                runCatching {
                    com.dolphin.range.boot.BootLog.read(context)
                        .lineSequence()
                        .lastOrNull { it.isNotBlank() }
                        ?.trim()
                }.getOrNull()
            }
            if (last != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "上次记录：$last",
                    color = DolphinPalette.Muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
    }
}

private fun switchSummary(overlay: OverlayToggle, autoStart: Boolean, foreground: Boolean, opacity: Float): String {
    val mode = if (foreground) "通知栏常驻" else "后台无通知"
    val pct = (opacity * 100).roundToInt()
    return when {
        overlay.enabled && autoStart -> "已开启 · $mode · 背景 $pct% · 车机重启后自动恢复"
        overlay.enabled -> "已开启 · $mode · 背景 $pct% · 车机重启后需手动打开"
        else -> "关闭时退出应用就不再有浮窗；可在这里或首页右上角打开"
    }
}

@Composable
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = DolphinPalette.Bg,
    checkedTrackColor = DolphinPalette.Teal,
    uncheckedThumbColor = DolphinPalette.Muted,
    uncheckedTrackColor = DolphinPalette.Surface2
)

