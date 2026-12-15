package com.dolphin.range.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.Confidence
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.UiState
import com.dolphin.range.ui.components.LabeledSlider
import com.dolphin.range.ui.components.MiniStat
import com.dolphin.range.ui.components.Pill
import com.dolphin.range.ui.components.RangeGauge
import com.dolphin.range.ui.components.Sparkline
import com.dolphin.range.ui.components.StatTile
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.components.fmt
import com.dolphin.range.ui.components.fmtDurationShort
import com.dolphin.range.ui.components.fmtKwhPer100
import com.dolphin.range.ui.components.fmtMinutes
import com.dolphin.range.ui.theme.DolphinPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HomeScreen(state: UiState, core: AppCore, onOpenSettings: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = if (wide) 1180.dp else 640.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { Header(state, core, wide) }
                if (!wide && (state.sourceType == SourceType.DEMO || !state.connected)) {
                    item { SourceBanner(state, onOpenSettings) }
                }
                if (wide) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1.12f),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                GaugeCard(state, compact = true)
                                if (state.sourceType == SourceType.MANUAL) {
                                    ManualControls(state, core)
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                StatsGrid(state)
                                if (state.tirePressureKpa != null) {
                                    TireCard(state)
                                }
                                TrendCard(state)
                                SinceChargeCard(state)
                            }
                        }
                    }
                } else {
                    item { GaugeCard(state) }
                    if (state.sourceType == SourceType.MANUAL) {
                        item { ManualControls(state, core) }
                    }
                    item { StatsGrid(state) }
                    if (state.tirePressureKpa != null) {
                        item { TireCard(state) }
                    }
                    item { SinceChargeCard(state) }
                    item { TrendCard(state) }
                }
                item { TripCard(state, core) }
                item {
                    Text(
                        text = "预估结果仅供参考，请以车辆仪表为准。驾驶中请勿操作屏幕。",
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, start = 12.dp, end = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(state: UiState, core: AppCore, wide: Boolean = false) {
    val overlay = rememberOverlayToggle(core)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "海豚续航",
                color = DolphinPalette.Text,
                fontSize = if (wide) 22.sp else 26.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (wide) {
                    "2021款 比亚迪海豚 · ${state.sourceStatus}"
                } else {
                    "2021款 比亚迪海豚 · 动态预估"
                },
                color = DolphinPalette.Muted,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(
            onClick = { if (overlay.enabled) overlay.onDisable() else overlay.onEnable() },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
        ) {
            Text(
                text = if (overlay.enabled) "浮窗 开" else "浮窗",
                color = if (overlay.enabled) DolphinPalette.Teal else DolphinPalette.Muted,
                fontSize = 12.5.sp
            )
        }
        Spacer(Modifier.width(4.dp))
        SourcePill(state)
    }
}

@Composable
private fun SourcePill(state: UiState) {
    val color = when (state.sourceType) {
        SourceType.DEMO -> DolphinPalette.Amber
        SourceType.MANUAL -> DolphinPalette.Blue
        SourceType.OBD -> if (state.connected) DolphinPalette.Green else DolphinPalette.Red
        SourceType.BROADCAST -> if (state.connected) DolphinPalette.Teal else DolphinPalette.Amber
        SourceType.BYD -> if (state.connected) DolphinPalette.Green else DolphinPalette.Amber
    }
    val text = when {
        state.sourceType == SourceType.OBD && state.connected -> "OBD 已连接"
        state.sourceType == SourceType.OBD -> "OBD 未连接"
        state.sourceType == SourceType.BROADCAST && state.connected -> "车机已接入"
        state.sourceType == SourceType.BROADCAST -> "等待车机"
        state.sourceType == SourceType.BYD && state.connected -> "车机直读"
        state.sourceType == SourceType.BYD -> "等待车机"
        else -> state.sourceType.shortLabel
    }
    Pill(text = text, color = color)
}

@Composable
private fun SourceBanner(state: UiState, onOpenSettings: () -> Unit) {
    val title: String
    val subtitle: String
    when {
        state.sourceType == SourceType.DEMO -> {
            title = "当前为演示模式"
            subtitle = "正在模拟城市 / 高速工况，可体验动态预估。"
        }
        state.sourceType == SourceType.OBD -> {
            title = "OBD 尚未连接"
            subtitle = state.sourceStatus
        }
        state.sourceType == SourceType.BYD -> {
            title = "BYD 车机直读未就绪"
            subtitle = if (state.connected) state.sourceStatus else "仅比亚迪 DiLink 车机可用；手机 / 模拟器读不到车机 SDK。"
        }
        else -> {
            title = "等待车机数据"
            subtitle = "请确认车机 CAN 解码 App 正在发送广播。"
        }
    }
    SurfaceCard(
        borderColor = DolphinPalette.Amber.copy(alpha = 0.35f),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(DolphinPalette.Amber)
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = DolphinPalette.Amber, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    subtitle,
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onOpenSettings) {
                Text("去设置", color = DolphinPalette.Teal, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun GaugeCard(state: UiState, compact: Boolean = false) {
    SurfaceCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("续航概览", color = DolphinPalette.Muted, fontSize = 12.5.sp, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f))
            ConfidencePill(state)
        }
        RangeGauge(
            rangeKm = state.rangeKm,
            socPct = state.socPct,
            connected = state.connected,
            compact = compact,
            title = "动态续航",
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 168.dp else 236.dp)
        )
        if (state.connected) {
            Text(
                text = "SOC ${state.socPct.roundToInt()}% · 按当前工况",
                color = DolphinPalette.TextSecondary,
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        val carRange = state.carRangeKm
        if (state.connected && carRange != null && carRange > 0f) {
            val gap = state.rangeKm - carRange
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "车机表显 ${carRange.roundToInt()} km",
                    color = DolphinPalette.TextSecondary,
                    fontSize = 11.5.sp
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = when {
                        gap > 3f -> "动态预估高 ${gap.roundToInt()} km"
                        gap < -3f -> "动态预估低 ${(-gap).roundToInt()} km"
                        else -> "与车机基本一致"
                    },
                    color = if (kotlin.math.abs(gap) > 15f) DolphinPalette.Amber else DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val dash = "—"
            MiniStat(
                if (state.remainingFromCar) "剩余电量·车机" else "剩余电量",
                if (state.connected) "${fmt(state.remainingKwh, 1)} kWh" else dash
            )
            MiniStat(
                "预测区间",
                if (state.connected) "${state.lowKm.roundToInt()}–${state.highKm.roundToInt()} km" else dash
            )
            MiniStat(
                "预计时长",
                if (state.connected && state.timeRemainingMin > 0) fmtMinutes(state.timeRemainingMin) else dash
            )
        }
    }
}

@Composable
private fun ConfidencePill(state: UiState) {
    if (!state.connected) {
        Pill(text = "等待数据", color = DolphinPalette.Amber)
        return
    }
    if (state.sourceType == SourceType.DEMO) {
        Pill(text = "演示模型 ±${state.uncertaintyPct.roundToInt()}%", color = DolphinPalette.Blue)
        return
    }
    if (state.sourceType == SourceType.MANUAL && state.confidence == Confidence.LOW) {
        Pill(text = "初始模型 ±${state.uncertaintyPct.roundToInt()}%", color = DolphinPalette.Amber)
        return
    }
    val color = when (state.confidence) {
        Confidence.HIGH -> DolphinPalette.Green
        Confidence.MEDIUM -> DolphinPalette.Blue
        Confidence.LOW -> DolphinPalette.Amber
    }
    Pill(
        text = "${state.confidence.label} ±${state.uncertaintyPct.roundToInt()}%",
        color = color
    )
}

@Composable
private fun StatsGrid(state: UiState) {
    // 平均电耗按可信度排序：车机统计值 > 足够长的本次行程 > 当前工况预测。
    val consumption = when {
        state.carConsumptionWhKm != null && state.carConsumptionWhKm > 0.1f ->
            state.carConsumptionWhKm to "近 50 km · 车机"
        state.tripDistanceKm >= 3f ->
            state.tripConsumptionWhKm to "本次行程"
        else ->
            state.consumptionWhKm to "当前工况预测"
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                label = "当前功率",
                value = state.powerKw?.let { fmt(it, 1) } ?: "—",
                unit = if (state.powerKw != null) "kW" else "",
                accent = if ((state.powerKw ?: 0f) < 0f) DolphinPalette.Green else DolphinPalette.Blue,
                modifier = Modifier.weight(1f),
                sub = when {
                    state.powerKw == null -> "该数据源未提供功率"
                    state.charging -> "充电中"
                    (state.powerKw ?: 0f) < -0.2f -> "能量回收"
                    state.speedKmh < 1f && (state.powerKw ?: 0f) < 1.5f -> "驻车 · 表显 0 kW"
                    else -> "驱动输出"
                }
            )
            StatTile(
                label = "平均电耗",
                value = if (state.connected) fmtKwhPer100(consumption.first) else "—",
                unit = if (state.connected) "kWh/100km" else "",
                accent = DolphinPalette.Teal,
                modifier = Modifier.weight(1f),
                sub = consumption.second
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                label = "当前车速",
                value = if (state.connected) state.speedKmh.roundToInt().toString() else "—",
                unit = if (state.connected) "km/h" else "",
                accent = DolphinPalette.Text,
                modifier = Modifier.weight(1f),
                sub = "实时车速"
            )
            StatTile(
                label = "车外温度",
                value = if (state.connected) state.ambientC.roundToInt().toString() else "—",
                unit = if (state.connected) "°C" else "",
                accent = if (state.ambientC < 5f) DolphinPalette.Blue else DolphinPalette.Amber,
                modifier = Modifier.weight(1f),
                sub = when {
                    !state.connected -> "等待车辆数据"
                    state.sourceType == SourceType.BYD -> "车机外温" + when (state.hvacOn) {
                        true -> " · 空调开"
                        false -> " · 空调关"
                        null -> ""
                    }
                    state.sourceType == SourceType.DEMO -> "演示数据"
                    else -> "手动输入"
                }
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                label = "电池温度",
                value = if (state.connected) state.batteryC?.roundToInt()?.toString() ?: "—" else "—",
                unit = if (state.connected && state.batteryC != null) "°C" else "",
                accent = DolphinPalette.Blue,
                modifier = Modifier.weight(1f),
                sub = if (state.batteryC == null) "车机未提供" else "BMS 平均温度"
            )
            StatTile(
                label = "可用容量",
                value = fmt(state.settings.capacityKwh * (state.carSohPct ?: state.settings.sohPct.roundToInt()) / 100f, 1),
                unit = "kWh",
                accent = DolphinPalette.Green,
                modifier = Modifier.weight(1f),
                sub = "${fmt(state.settings.capacityKwh, 1)} × ${state.carSohPct ?: state.settings.sohPct.roundToInt()}%"
            )
        }
    }
}

@Composable
private fun TireCard(state: UiState) {
    val values = state.tirePressureKpa ?: return
    if (values.size != 4) return
    val labels = listOf("左前", "右前", "左后", "右后")
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("胎压", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Pill("冷胎 kPa", DolphinPalette.Blue, dot = false)
            Spacer(Modifier.weight(1f))
            Text("车机直读", color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            labels.forEachIndexed { index, label ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, color = DolphinPalette.Muted, fontSize = 11.5.sp)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = values[index].toString(),
                        color = when {
                            values[index] < 200 -> DolphinPalette.Amber
                            values[index] > 300 -> DolphinPalette.Red
                            else -> DolphinPalette.Text
                        },
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun TrendCard(state: UiState) {
    val trend = state.trend
    val start = trend.firstOrNull()
    val now = trend.lastOrNull() ?: state.rangeKm
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("续航趋势", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text("最近 12 分钟", color = DolphinPalette.Muted, fontSize = 11.5.sp)
            }
            if (trend.size >= 2) {
                val delta = state.trendDeltaKm
                val negative = delta < -0.5f
                val label = when {
                    delta > 0.5f -> "+${fmt(delta, 0)} km"
                    delta < -0.5f -> "${fmt(delta, 0)} km"
                    else -> "基本持平"
                }
                Pill(
                    text = label,
                    color = if (negative) DolphinPalette.TextSecondary else DolphinPalette.Green,
                    dot = false
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Sparkline(values = trend, color = DolphinPalette.Teal)
        if (start != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("起点 ${start.roundToInt()} km", color = DolphinPalette.Muted, fontSize = 11.5.sp)
                Text("现在 ${now.roundToInt()} km", color = DolphinPalette.TextSecondary, fontSize = 11.5.sp)
            }
        } else {
            Text("正在采集趋势数据…", color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun TripCard(state: UiState, core: AppCore) {
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("本次行程", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            if (state.charging) {
                Pill("充电中", DolphinPalette.Green)
            } else if (state.tripDistanceKm > 0.1f) {
                Pill("记录中", DolphinPalette.Blue)
            }
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val longEnough = state.tripDistanceKm >= 1.5f
            TripMetric("里程", fmt(state.tripDistanceKm, 1), "km")
            TripMetric(
                "平均电耗",
                if (longEnough) fmtKwhPer100(state.tripConsumptionWhKm) else "—",
                if (longEnough) "kWh/100km" else ""
            )
            // 车机行程页的「耗电 kW·h」没有对应的 SDK 接口，这里统一用本 App 自己统计的
            // 里程 × 电耗，属于估算，不能和车机数字逐位对账。
            TripMetric(
                "耗电",
                fmt(state.tripEnergyWh / 1000f, 2),
                "kWh"
            )
            TripMetric("时长", fmtDurationShort(state.tripDurationMs), "")
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "均速 ${fmt(state.tripAvgSpeed, 0)} km/h · 环境 ${fmt(state.ambientC, 0)}°C",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { core.finishTrip() },
                enabled = state.tripDistanceKm > 0.2f
            ) {
                Text(
                    text = "结束并保存",
                    color = if (state.tripDistanceKm > 0.2f) DolphinPalette.Teal else DolphinPalette.Muted,
                    fontSize = 13.5.sp
                )
            }
        }
    }
}

@Composable
private fun SinceChargeCard(state: UiState) {
    val manualOverride = state.settings.sourceType == SourceType.MANUAL &&
        state.settings.manualTripKm.trim().toFloatOrNull()?.let { it > 0.05f } == true
    val sinceText = remember(state.sinceChargeSinceMs, manualOverride) {
        when {
            manualOverride -> "手动输入"
            state.sinceChargeSinceMs <= 0L -> "从开始记录起累计"
            else -> SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(state.sinceChargeSinceMs)) + " 之后"
        }
    }
    val whPerKm = if (state.sinceChargeKm > 0.5f) state.sinceChargeWh / state.sinceChargeKm else 0f
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自上次充电", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            if (state.sinceChargeKm > 0.5f) {
                Pill("累计", DolphinPalette.Teal, dot = false)
            }
            Spacer(Modifier.weight(1f))
            Text(sinceText, color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TripMetric("里程", fmt(state.sinceChargeKm, 1), "km")
            TripMetric("耗电", fmt(state.sinceChargeWh / 1000f, 2), "kWh")
            TripMetric(
                "平均电耗",
                if (whPerKm > 0.5f) fmtKwhPer100(whPerKm) else "—",
                if (whPerKm > 0.5f) "kWh/100km" else ""
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "充完电自动归零。只统计本机记录的行程，掉电、空调待机等驻车消耗不计入。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun TripMetric(label: String, value: String, unit: String) {
    Column {
        Text(label, color = DolphinPalette.Muted, fontSize = 11.5.sp, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = DolphinPalette.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (unit.isNotEmpty()) {
                Spacer(Modifier.width(3.dp))
                Text(unit, color = DolphinPalette.Muted, fontSize = 10.5.sp, modifier = Modifier.padding(bottom = 2.dp))
            }
        }
    }
}

@Composable
private fun ManualControls(state: UiState, core: AppCore) {
    val s = state.settings
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("手动输入", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Pill("实时预览", DolphinPalette.Blue)
        }
        Spacer(Modifier.height(6.dp))
        LabeledSlider(
            label = "电池 SOC",
            valueText = "${s.manualSoc.roundToInt()}%",
            value = s.manualSoc,
            range = 5f..100f,
            onValueChange = { v -> core.updateSettings { it.copy(manualSoc = v) } }
        )
        LabeledSlider(
            label = "当前车速",
            valueText = "${s.manualSpeed.roundToInt()} km/h",
            value = s.manualSpeed,
            range = 0f..130f,
            onValueChange = { v -> core.updateSettings { it.copy(manualSpeed = v) } }
        )
        LabeledSlider(
            label = "环境温度",
            valueText = "${s.manualTempC.roundToInt()} °C",
            value = s.manualTempC,
            range = -20f..45f,
            accent = DolphinPalette.Amber,
            onValueChange = { v -> core.updateSettings { it.copy(manualTempC = v) } }
        )

        // 手动模式没有真车数据，行程跟踪只能跟着滑块一点点攒。
        // 这里留三个可填的格子，填了就按填的数显示「本次行程」，
        // 用来核对浮窗和行程页在长行程（500 km / 40 kWh / 250 min）下的排版。
        Spacer(Modifier.height(12.dp))
        Text(
            "本次行程（可选）",
            color = DolphinPalette.TextSecondary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "填了就按这里显示浮窗和行程页的里程、耗电、时长；留空则按滑块模拟出的实际值。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(
                label = "里程 km",
                value = s.manualTripKm,
                modifier = Modifier.weight(1f)
            ) { v -> core.updateSettings { it.copy(manualTripKm = v) } }
            NumberField(
                label = "耗电 kWh",
                value = s.manualTripKwh,
                modifier = Modifier.weight(1f)
            ) { v -> core.updateSettings { it.copy(manualTripKwh = v) } }
            NumberField(
                label = "时长 min",
                value = s.manualTripMin,
                modifier = Modifier.weight(1f)
            ) { v -> core.updateSettings { it.copy(manualTripMin = v) } }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw ->
            // 只允许数字和一个小数点，避免车机输入法给出奇怪的字符。
            val cleaned = raw.filter { it.isDigit() || it == '.' }.take(7)
            onChange(cleaned)
        },
        label = { Text(label, fontSize = 10.5.sp, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.5.sp),
        modifier = modifier,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = DolphinPalette.Teal,
            unfocusedBorderColor = DolphinPalette.Outline,
            focusedLabelColor = DolphinPalette.Teal,
            unfocusedLabelColor = DolphinPalette.Muted,
            cursorColor = DolphinPalette.Teal,
            focusedTextColor = DolphinPalette.Text,
            unfocusedTextColor = DolphinPalette.Text
        )
    )
}
