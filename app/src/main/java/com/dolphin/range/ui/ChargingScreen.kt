package com.dolphin.range.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.ChargeRecord
import com.dolphin.range.core.UiState
import com.dolphin.range.ui.components.MiniStat
import com.dolphin.range.ui.components.Pill
import com.dolphin.range.ui.components.ChargeCurve
import com.dolphin.range.ui.components.SectionTitle
import com.dolphin.range.ui.components.StatTile
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.components.fmt
import com.dolphin.range.ui.components.fmtDurationShort
import com.dolphin.range.ui.components.fmtMinutes
import com.dolphin.range.ui.theme.DolphinPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ChargingScreen(state: UiState, core: AppCore) {
    var showClearDialog by remember { mutableStateOf(false) }
    val charges = state.charges
    val totalKwh = charges.sumOf { it.energyKwh.toDouble() }.toFloat()

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("充电", color = DolphinPalette.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text("只读记录 · 按 SOC 变化估算充入电量", color = DolphinPalette.Muted, fontSize = 12.5.sp)
                    }
                    if (charges.isNotEmpty()) {
                        TextButton(onClick = { showClearDialog = true }) {
                            Text("清空", color = DolphinPalette.Red, fontSize = 13.5.sp)
                        }
                    }
                }
            }

            item {
                if (state.activeCharge != null || state.charging) {
                    LiveChargeCard(state, core)
                } else {
                    IdleChargeCard(state)
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile(
                        label = "累计充电",
                        value = fmt(totalKwh, 1),
                        unit = "kWh",
                        accent = DolphinPalette.Green,
                        modifier = Modifier.weight(1f),
                        sub = "${charges.size} 次记录"
                    )
                    StatTile(
                        label = "当前电量",
                        value = state.socPct.roundToInt().toString(),
                        unit = "%",
                        accent = DolphinPalette.Teal,
                        modifier = Modifier.weight(1f),
                        sub = "剩余 ${fmt(state.remainingKwh, 1)} kWh"
                    )
                }
            }

            item { SectionTitle("充电记录") }

            if (charges.isEmpty()) {
                item { EmptyCharges() }
            } else {
                items(charges, key = { it.id }) { record ->
                    ChargeRow(record)
                }
            }

            item {
                Text(
                    text = "充电记录按「电池容量 × SOC 增量」估算，和充电桩实际电量可能有差异；" +
                        "充电功率与剩余时间只有车机提供时才显示，否则按本次充电速度推算并标注。",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, start = 8.dp, end = 8.dp)
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = DolphinPalette.Surface1,
            title = { Text("清空充电记录？") },
            text = { Text("将删除本机保存的全部充电记录，正在进行的这次充电不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    core.clearCharges()
                    showClearDialog = false
                }) { Text("清空", color = DolphinPalette.Red) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun LiveChargeCard(state: UiState, core: AppCore) {
    val record = state.activeCharge
    val soc = state.socPct.coerceIn(0f, 100f)
    val elapsedMs = record?.durationMs ?: 0L
    val added = record?.energyKwh ?: 0f
    val hours = elapsedMs / 3_600_000f
    val estimatedPower = if (hours > 0.02f && added > 0.05f) added / hours else null
    val power = state.chargePowerKw ?: estimatedPower
    val powerIsEstimate = state.chargePowerKw == null && estimatedPower != null

    val socPerHour = if (record != null && hours > 0.02f) {
        (soc - record.startSoc) / hours
    } else {
        0f
    }
    val estimatedRemainMin = if (socPerHour > 0.5f) {
        ((100f - soc) / socPerHour * 60f).roundToInt().coerceIn(1, 24 * 60)
    } else {
        null
    }
    val remain = state.chargeRemainMin ?: estimatedRemainMin
    val remainIsEstimate = state.chargeRemainMin == null && estimatedRemainMin != null

    SurfaceCard(borderColor = DolphinPalette.Green.copy(alpha = 0.4f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("正在充电", color = DolphinPalette.Green, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Pill("只读", DolphinPalette.Green, dot = false)
            Spacer(Modifier.weight(1f))
            Text(
                text = if (record != null) fmtDurationShort(elapsedMs) else "刚刚开始",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = soc.roundToInt().toString(),
                color = DolphinPalette.Text,
                fontSize = 49.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp
            )
            Text(
                text = "%",
                color = DolphinPalette.Muted,
                fontSize = 16.5.sp,
                modifier = Modifier.padding(bottom = 9.dp, start = 3.dp)
            )
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("本次充入", color = DolphinPalette.Muted, fontSize = 11.5.sp)
                Text(
                    text = "${fmt(added, 1)} kWh",
                    color = DolphinPalette.Green,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (record != null) {
                    Text(
                        text = "SOC +${fmt(record.socAdded, 1)}%",
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(DolphinPalette.Outline)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(soc / 100f)
                    .height(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(DolphinPalette.Green)
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MiniStat(
                if (powerIsEstimate) "充电功率（估算）" else "充电功率",
                if (power != null) "${fmt(power, 1)} kW" else "—"
            )
            MiniStat(
                if (remainIsEstimate) "预计充满（估算）" else "预计充满",
                if (remain != null) fmtMinutes(remain) else "—"
            )
            MiniStat("开始电量", record?.let { "${it.startSoc.roundToInt()}%" } ?: "—")
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    state.chargePowerKw != null -> "功率和剩余时间来自车机充电模块。"
                    (state.chargeGunConnected == true) -> "充电枪已连接；车机未提供功率，以上按 SOC 上升速度估算。"
                    else -> "按 SOC 上升速度估算，短时间充电可能不够准确。"
                },
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { core.finishChargeNow() }) {
                Text("结束并保存", color = DolphinPalette.Teal, fontSize = 13.5.sp)
            }
        }
        if (state.chargePowerKw != null && record != null) {
            if (record.samples.size >= 2) {
                Spacer(Modifier.height(6.dp))
                ChargeCurve(record.samples)
            }
            val deliveredKwh = record.deliveredWh / 1000f
            if (deliveredKwh >= 0.3f && record.energyKwh >= 0.3f) {
                val lossPct = (deliveredKwh - record.energyKwh) / deliveredKwh * 100f
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MiniStat("功率积分", "${fmt(deliveredKwh, 1)} kWh")
                    MiniStat("电池增量", "${fmt(record.energyKwh, 1)} kWh")
                    MiniStat(
                        "损耗（估算）",
                        if (lossPct in -10f..45f) "${fmt(lossPct, 1)}%" else "—"
                    )
                }
            }
        }
    }
}

@Composable
private fun IdleChargeCard(state: UiState) {
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (state.chargeGunConnected == true) "充电枪已连接" else "未在充电",
                    color = DolphinPalette.Text,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        state.chargeGunConnected == true -> "等待车机开始充电，检测到 SOC 上升后会自动记录。"
                        state.chargeGunConnected == false -> "充电枪未连接。插枪开始充电后会自动记录本次充电。"
                        else -> "插枪开始充电后，App 会根据 SOC 上升自动记录。"
                    },
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
            Pill(
                text = if (state.chargeGunConnected == true) "已插枪" else "待机",
                color = if (state.chargeGunConnected == true) DolphinPalette.Green else DolphinPalette.Muted
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "当前 ${state.socPct.roundToInt()}% · 剩余 ${fmt(state.remainingKwh, 1)} kWh · " +
                "动态续航 ${state.rangeKm.roundToInt()} km",
            color = DolphinPalette.TextSecondary,
            fontSize = 12.5.sp
        )
    }
}

@Composable
private fun EmptyCharges() {
    SurfaceCard(contentPadding = PaddingValues(vertical = 34.dp, horizontal = 18.dp)) {
        Text(
            text = "还没有充电记录",
            color = DolphinPalette.TextSecondary,
            fontSize = 16.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "插枪充电、SOC 开始上升后会自动记录。\n只有车机、OBD 或广播的真实数据会写入记录。",
            color = DolphinPalette.Muted,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ChargeRow(record: ChargeRecord) {
    val dateText = remember(record.id) {
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(record.startMs))
    }
    SurfaceCard(contentPadding = PaddingValues(15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dateText, color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "SOC ${record.startSoc.roundToInt()}% → ${record.endSoc.roundToInt()}% · " +
                        fmtDurationShort(record.durationMs) + " · ${record.source.shortLabel}",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${fmt(record.energyKwh, 1)} kWh",
                    color = DolphinPalette.Green,
                    fontSize = 19.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "+${fmt(record.socAdded, 0)}%",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MiniStat("充电时长", fmtDurationShort(record.durationMs))
            MiniStat(
                "峰值功率",
                record.peakPowerKw?.let { "${fmt(it, 1)} kW" } ?: "车机未提供"
            )
            MiniStat("数据源", record.source.shortLabel)
        }
        if (record.samples.size >= 2) {
            Spacer(Modifier.height(12.dp))
            Text(
                "充电曲线 · 横轴 SOC，纵轴功率",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp
            )
            Spacer(Modifier.height(4.dp))
            ChargeCurve(record.samples)
        }
        val deliveredKwh = record.deliveredWh / 1000f
        if (deliveredKwh >= 0.3f && record.energyKwh >= 0.3f) {
            val lossKwh = deliveredKwh - record.energyKwh
            val lossPct = lossKwh / deliveredKwh * 100f
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MiniStat("功率积分", "${fmt(deliveredKwh, 1)} kWh")
                MiniStat("电池增量", "${fmt(record.energyKwh, 1)} kWh")
                MiniStat(
                    "损耗（估算）",
                    if (lossPct in -10f..45f) "${fmt(lossPct, 1)}%" else "—"
                )
            }
        }
    }
}
