package com.dolphin.range.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.dolphin.range.ui.components.ChargeCurve
import com.dolphin.range.ui.components.MiniStat
import com.dolphin.range.ui.components.Pill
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
    var expandedId by rememberSaveable { mutableLongStateOf(0L) }

    val charges = remember(state.charges) {
        state.charges.sortedByDescending { it.startMs }
    }
    val totalKwh = charges.sumOf { it.energyKwh.toDouble() }.toFloat()
    val totalMs = charges.sumOf { it.durationMs }
    val averageKwh = if (charges.isNotEmpty()) totalKwh / charges.size else 0f

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (wide) {
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 1080.dp)
                        .fillMaxWidth()
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(start = 18.dp, end = 9.dp, top = 10.dp, bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        headerItem(charges.size) { showClearDialog = true }
                        liveOrIdleItem(state, core)
                        statsItem(totalKwh, totalMs, averageKwh, charges.size)
                        tipsItem()
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(start = 9.dp, end = 18.dp, top = 10.dp, bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        historyItems(charges, expandedId) { id ->
                            expandedId = if (expandedId == id) 0L else id
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    headerItem(charges.size) { showClearDialog = true }
                    liveOrIdleItem(state, core)
                    statsItem(totalKwh, totalMs, averageKwh, charges.size)
                    historyItems(charges, expandedId) { id ->
                        expandedId = if (expandedId == id) 0L else id
                    }
                    tipsItem()
                }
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

private fun LazyListScope.headerItem(
    count: Int,
    onClear: () -> Unit
) {
    item {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("充电", color = DolphinPalette.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "功率曲线 + 单次时长 · 只读记录",
                    color = DolphinPalette.Muted,
                    fontSize = 12.5.sp
                )
            }
            if (count > 0) {
                TextButton(onClick = onClear) {
                    Text("清空", color = DolphinPalette.Red, fontSize = 13.5.sp)
                }
            }
        }
    }
}

private fun LazyListScope.liveOrIdleItem(state: UiState, core: AppCore) {
    item {
        if (state.isDischarging) {
            DischargeCard(state)
        } else if (state.activeCharge != null || state.charging) {
            LiveChargeCard(state, core)
        } else {
            IdleChargeCard(state)
        }
    }
}

private fun LazyListScope.statsItem(
    totalKwh: Float,
    totalMs: Long,
    averageKwh: Float,
    count: Int
) {
    item {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                label = "累计充入",
                value = fmt(totalKwh, 1),
                unit = "kWh",
                accent = DolphinPalette.Green,
                modifier = Modifier.weight(1f),
                sub = if (count > 0) "$count 次 · 平均 ${fmt(averageKwh, 1)} kWh" else "还没有记录"
            )
            StatTile(
                label = "累计充电时长",
                value = if (totalMs > 0L) fmt(totalMs / 3_600_000f, 1) else "—",
                unit = if (totalMs > 0L) "小时" else "",
                accent = DolphinPalette.Teal,
                modifier = Modifier.weight(1f),
                sub = if (count > 0) "来自本机记录" else "插枪后自动开始"
            )
        }
    }
}

private fun LazyListScope.tipsItem() {
    item {
        Text(
            text = "只有车机明确在充电（BMS 状态为充电中，或插枪后功率持续成立）才开记录；" +
                "行驶中、未插枪、车机报未充电时一律不算，残留记录约 1 分钟自动收尾。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, start = 6.dp, end = 6.dp)
        )
    }
}

private fun LazyListScope.historyItems(
    charges: List<ChargeRecord>,
    expandedId: Long,
    onToggle: (Long) -> Unit
) {
    item { SectionTitle("充电记录") }
    if (charges.isEmpty()) {
        item { EmptyCharges() }
    } else {
        items(charges, key = { it.id }) { record ->
            ChargeRow(
                record = record,
                expanded = expandedId == record.id,
                onToggle = { onToggle(record.id) }
            )
        }
    }
}

@Composable
private fun LiveChargeCard(state: UiState, core: AppCore) {
    val record = state.activeCharge
    val soc = state.socPct.coerceIn(0f, 100f)
    val elapsedMs = record?.durationMs ?: 0L
    val added = record?.energyKwh ?: 0f
    val hours = elapsedMs / 3_600_000f

    val carPower = state.chargePowerKw
    val samplePower = record?.samples?.lastOrNull()?.powerKw?.takeIf { it > 0.05f }
    val avgPower = record?.avgPowerKw?.takeIf { it > 0.05f }
    val power = carPower ?: samplePower ?: avgPower
    val powerIsEstimate = carPower == null && power != null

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
    val stateLabel = batteryStateLabel(state.chargeBatteryState)
    val gunLabel = state.chargeGunLabel

    SurfaceCard(borderColor = DolphinPalette.Green.copy(alpha = 0.4f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    !state.charging -> "充电已停止"
                    state.chargeBatteryState == 2 -> "已充满"
                    state.chargeBatteryState == 13 -> "充电暂停"
                    else -> "正在充电"
                },
                color = if (state.charging) DolphinPalette.Green else DolphinPalette.Muted,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(8.dp))
            Pill(gunLabel ?: stateLabel ?: "只读", DolphinPalette.Green, dot = false)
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
                Text(
                    text = if (powerIsEstimate) "充电功率（估算）" else "充电功率",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
                Text(
                    text = power?.let { "${fmt(it, 1)} kW" } ?: "—",
                    color = DolphinPalette.Green,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "本次充入 ${fmt(added, 1)} kWh",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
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
            MiniStat("开始电量", record?.let { "${it.startSoc.roundToInt()}%" } ?: "—")
            MiniStat(
                if (remainIsEstimate) "预计充满（估算）" else "预计充满",
                remain?.let { fmtMinutes(it) } ?: "—"
            )
            MiniStat("本次时长", fmtDurationShort(elapsedMs))
        }
        if (state.chargeVoltageV != null || state.chargeCurrentA != null) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MiniStat("充电电压", state.chargeVoltageV?.let { "${fmt(it, 0)} V" } ?: "—")
                MiniStat("充电电流", state.chargeCurrentA?.let { "${fmt(it, 1)} A" } ?: "—")
                MiniStat("充电枪", gunLabel ?: stateLabel ?: "—")
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    state.chargePowerKw != null ->
                        "功率、电压、电流来自车机充电模块。"
                    state.chargeGunConnected == true ->
                        "车机未提供功率，以上按 SOC 上涨速度估算。"
                    else ->
                        "按 SOC 上涨速度估算，短时间充电可能不够准确。"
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
        if (record != null && record.samples.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            ChargeCurve(record.samples)
        }
        val deliveredKwh = record?.deliveredWh?.div(1000f) ?: 0f
        if (deliveredKwh >= 0.3f && added >= 0.3f) {
            val lossKwh = deliveredKwh - added
            val lossPct = lossKwh / deliveredKwh * 100f
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MiniStat("功率积分", "${fmt(deliveredKwh, 1)} kWh")
                MiniStat("电池增量", "${fmt(added, 1)} kWh")
                MiniStat(
                    "损耗（估算）",
                    if (lossPct in -10f..45f) "${fmt(lossPct, 1)}%" else "—"
                )
            }
        }
    }
}

@Composable
private fun DischargeCard(state: UiState) {
    val soc = state.socPct.coerceIn(0f, 100f)
    val stateLabel = batteryStateLabel(state.chargeBatteryState)
    SurfaceCard(borderColor = DolphinPalette.Amber.copy(alpha = 0.4f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stateLabel ?: "正在对外放电",
                color = DolphinPalette.Amber,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(8.dp))
            Pill(
                if (state.chargeGunConnected == true) "放电枪已连接" else "车机报告放电中",
                DolphinPalette.Amber,
                dot = false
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
                Text(
                    text = "放电功率",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
                Text(
                    text = state.dischargePowerKw?.let { "${fmt(it, 1)} kW" } ?: "车机未提供",
                    color = DolphinPalette.Amber,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "当前剩余 ${fmt(state.remainingKwh, 1)} kWh",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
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
                    .background(DolphinPalette.Amber)
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MiniStat("电池电压", state.chargeVoltageV?.let { "${fmt(it, 0)} V" } ?: "—")
            MiniStat("充电模块电流", state.chargeCurrentA?.let { "${fmt(it, 1)} A" } ?: "—")
            MiniStat("状态", stateLabel ?: "放电中")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "放电时车机各功率字段实测都是无效值，所以不拿电流×电压冒充放电功率，也不会误记成充电；" +
                "接上负载后电流原始值仍会出现在诊断日志里。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun IdleChargeCard(state: UiState) {
    val gunConnected = state.chargeGunConnected
    val stateLabel = batteryStateLabel(state.chargeBatteryState)
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = when {
                        state.chargeBatteryState == 2 -> "本次充电已结束"
                        gunConnected == true -> "充电枪已连接"
                        else -> "未在充电"
                    },
                    color = DolphinPalette.Text,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        state.chargeBatteryState == 2 ->
                            "车机报告充电已结束，记录已保存。拔枪后即可继续行驶。"
                        gunConnected == true ->
                            "等待车机开始充电；检测到充电功率或 SOC 上升后会自动记录。"
                        gunConnected == false ->
                            "充电枪未连接。插枪开始充电后会自动记录本次充电。"
                        else ->
                            "插枪开始充电后，App 会在车机报告充电时自动记录（行驶中一律不算充电）。"
                    },
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
            Pill(
                text = state.chargeGunLabel ?: stateLabel
                    ?: if (gunConnected == true) "已插枪" else "待机",
                color = if (gunConnected == true) DolphinPalette.Green else DolphinPalette.Muted
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "当前 ${state.socPct.roundToInt()}%  ·  剩余 ${fmt(state.remainingKwh, 1)} kWh  ·  " +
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
private fun ChargeRow(record: ChargeRecord, expanded: Boolean, onToggle: () -> Unit) {
    val dateText = remember(record.id) {
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(record.startMs))
    }
    SurfaceCard(
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onToggle),
        contentPadding = PaddingValues(15.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dateText, color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "SOC ${record.startSoc.roundToInt()}% → ${record.endSoc.roundToInt()}%  ·  " +
                        fmtDurationShort(record.durationMs) + "  ·  ${record.source.shortLabel}",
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
            MiniStat(
                "平均功率",
                if (record.avgPowerKw > 0.05f) "${fmt(record.avgPowerKw, 1)} kW" else "—"
            )
        }
        if (record.samples.size >= 2) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (expanded) "收起曲线" else "点击查看充电曲线",
                color = DolphinPalette.Teal,
                fontSize = 11.5.sp
            )
        }
        if (expanded) {
            if (record.samples.size >= 2) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "充电曲线 · 横轴 SOC，纵轴功率",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
                Spacer(Modifier.height(4.dp))
                ChargeCurve(record.samples)
            }
            val deliveredKwh = record.deliveredWh / 1000f
            if (deliveredKwh >= 0.3f && record.energyKwh >= 0.3f) {
                val lossPct = (deliveredKwh - record.energyKwh) / deliveredKwh * 100f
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
}

/** 车机 BMS 充电状态原值转文案；null 表示当前数据源没提供。 */
private fun batteryStateLabel(state: Int?): String? = when (state) {
    0 -> "就绪"
    1 -> "充电中"
    2 -> "已充满"
    3, 11 -> "放电中"
    4 -> "充电终止"
    13 -> "充电暂停"
    15 -> "未充电"
    else -> null
}
