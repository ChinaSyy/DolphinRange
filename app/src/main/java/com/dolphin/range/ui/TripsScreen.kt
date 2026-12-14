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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.TripRecord
import com.dolphin.range.core.UiState
import com.dolphin.range.ui.components.MiniStat
import com.dolphin.range.ui.components.Pill
import com.dolphin.range.ui.components.SectionTitle
import com.dolphin.range.ui.components.Sparkline
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.components.fmt
import com.dolphin.range.ui.components.fmtDuration
import com.dolphin.range.ui.components.fmtDurationShort
import com.dolphin.range.ui.components.fmtKwhPer100
import com.dolphin.range.ui.theme.DolphinPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

private data class MonthStat(
    val key: String,
    val label: String,
    val distanceKm: Float,
    val energyKwh: Float,
    val trips: Int
) {
    val consumptionWhKm: Float
        get() = if (distanceKm > 0.05f) energyKwh * 1000f / distanceKm else 0f
}

/**
 * 一段里程的汇总：总里程、总电耗、时长和平均电耗。
 * [chart] 是按时间从早到晚排列的每段行程电耗（Wh/km）。
 */
private data class SegmentStat(
    val distanceKm: Float = 0f,
    val energyKwh: Float = 0f,
    val durationMs: Long = 0L,
    val consumptionWhKm: Float = 0f,
    val chart: List<Float> = emptyList()
)

@Composable
fun TripsScreen(state: UiState, core: AppCore) {
    var showClearDialog by remember { mutableStateOf(false) }
    var windowKm by rememberSaveable { mutableIntStateOf(150) }

    val trips = remember(state.trips) { state.trips.sortedByDescending { it.endMs } }
    val totals = remember(trips) { segmentStats(trips) }
    val window = remember(trips, windowKm) { segmentStats(trips, windowKm.toFloat()) }
    val months = remember(trips) { monthlyStats(trips) }
    val currentKey = remember { SimpleDateFormat("yyyy-MM", Locale.CHINA).format(Date()) }
    val thisMonth = months.firstOrNull { it.key == currentKey }

    // 「自充电以来」从最近一次充电结束算起；还没充过电就从本机最早的记录算起。
    val sinceMs = remember(state.charges, state.activeCharge) {
        val lastEnd = state.charges.maxOfOrNull { it.endMs } ?: 0L
        maxOf(lastEnd, state.activeCharge?.startMs ?: 0L)
    }
    val since = remember(trips, sinceMs) {
        segmentStats(trips.filter { it.endMs >= sinceMs })
    }
    // 「当前驾驶」：里程和电耗都按「这次上电」算。耗电里包含停车开空调/热管理的部分，
    // 和浮窗「已用电」是同一个数。
    val currentDriveKwh = if (state.currentDriveWh > 0f) {
        state.currentDriveWh / 1000f
    } else {
        state.tripEnergyWh / 1000f
    }
    val currentKm = state.tripDistanceKm.takeIf { it > 0.05f }
    val current = SegmentStat(
        distanceKm = state.tripDistanceKm,
        energyKwh = currentDriveKwh,
        durationMs = state.tripDurationMs,
        consumptionWhKm = when {
            currentKm != null && currentDriveKwh * 1000f / currentKm in 1f..500f ->
                currentDriveKwh * 1000f / currentKm
            state.tripConsumptionWhKm > 0.1f -> state.tripConsumptionWhKm
            else -> 0f
        }
    )
    val monthSeg = thisMonth?.let {
        SegmentStat(
            distanceKm = it.distanceKm,
            energyKwh = it.energyKwh,
            consumptionWhKm = it.consumptionWhKm
        )
    } ?: SegmentStat()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = if (wide) 980.dp else 640.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("行程", color = DolphinPalette.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                            Text("能耗、月度报告与单段行程", color = DolphinPalette.Muted, fontSize = 12.5.sp)
                        }
                        if (trips.isNotEmpty()) {
                            TextButton(onClick = { showClearDialog = true }) {
                                Text("清空", color = DolphinPalette.Red, fontSize = 13.5.sp)
                            }
                        }
                    }
                }

                item {
                    EnergyHero(
                        state = state,
                        totals = totals,
                        window = window,
                        windowKm = windowKm,
                        wide = wide,
                        onWindowChange = { windowKm = it }
                    )
                }

                item {
                    SummaryGrid(
                        wide = wide,
                        cards = listOf(
                            "自充电以来" to since,
                            "当前驾驶" to current,
                            "本月" to monthSeg,
                            "累计" to totals
                        )
                    )
                }

                if (months.isNotEmpty()) {
                    item {
                        MonthReportCard(months = months, currentMonth = thisMonth)
                    }
                }

                item { SectionTitle("行程记录 · ${trips.size} 段") }

                if (trips.isEmpty()) {
                    item { EmptyTrips() }
                } else {
                    items(trips, key = { it.id }) { trip ->
                        TripRow(trip)
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = DolphinPalette.Surface1,
            title = { Text("清空行程记录？") },
            text = { Text("将删除本机保存的全部行程数据，学习到的电耗基准不会重置。") },
            confirmButton = {
                TextButton(onClick = {
                    core.clearTrips()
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
private fun EnergyHero(
    state: UiState,
    totals: SegmentStat,
    window: SegmentStat,
    windowKm: Int,
    wide: Boolean,
    onWindowChange: (Int) -> Unit
) {
    val avg = if (totals.distanceKm > 0.1f) totals.consumptionWhKm else state.consumptionWhKm
    val estimatedKm = when {
        !state.connected -> 0f
        avg > 1f -> state.remainingKwh * 1000f / avg
        else -> state.rangeKm
    }
    val ratedWhKm = if (state.settings.ratedFullKm > 1f) {
        state.settings.capacityKwh * 1000f / state.settings.ratedFullKm
    } else {
        0f
    }
    val diff = ratedWhKm - avg

    SurfaceCard(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("预计里程", color = DolphinPalette.Muted, fontSize = 12.5.sp, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f))
            Pill("基于平均电耗", DolphinPalette.Blue, dot = false)
        }
        Spacer(Modifier.height(4.dp))
        if (wide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HeroInfo(
                    state = state,
                    avg = avg,
                    ratedWhKm = ratedWhKm,
                    diff = diff,
                    window = window,
                    windowKm = windowKm,
                    estimatedKm = estimatedKm,
                    onWindowChange = onWindowChange,
                    modifier = Modifier.weight(1f)
                )
                HeroChart(window = window, modifier = Modifier.weight(1f))
            }
        } else {
            HeroInfo(
                state = state,
                avg = avg,
                ratedWhKm = ratedWhKm,
                diff = diff,
                window = window,
                windowKm = windowKm,
                estimatedKm = estimatedKm,
                onWindowChange = onWindowChange
            )
            Spacer(Modifier.height(12.dp))
            HeroChart(window = window)
        }
    }
}

@Composable
private fun HeroInfo(
    state: UiState,
    avg: Float,
    ratedWhKm: Float,
    diff: Float,
    window: SegmentStat,
    windowKm: Int,
    estimatedKm: Float,
    onWindowChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = if (state.connected) estimatedKm.roundToInt().toString() else "—",
                color = if (state.connected) DolphinPalette.Text else DolphinPalette.Muted,
                fontSize = 49.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = (-2).sp,
                maxLines = 1
            )
            Text(
                text = "km",
                color = DolphinPalette.Muted,
                fontSize = 15.5.sp,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
            )
        }
        Text(
            text = "按本机行程记录的平均电耗估算，和首页动态续航口径不同。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        val carWhKm = state.carConsumptionWhKm
        if (carWhKm != null && carWhKm > 0.1f) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "仪表口径 · 最近 50 km 平均电耗 ${fmtKwhPer100(carWhKm)}（和仪表盘一致）",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("平均电耗", color = DolphinPalette.Muted, fontSize = 11.5.sp)
        Text(
            text = if (avg > 1f) "${fmtKwhPer100(avg)} kWh/100km" else "—",
            color = DolphinPalette.Text,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (ratedWhKm > 0f && avg > 1f) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = when {
                    diff > 0.5f -> "比额定值低 ${fmtKwhPer100(diff)}"
                    diff < -0.5f -> "比额定值高 ${fmtKwhPer100(-diff)}"
                    else -> "与额定值基本一致"
                },
                color = if (diff >= -0.5f) DolphinPalette.Green else DolphinPalette.Amber,
                fontSize = 11.5.sp
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "本趟耗电 ${fmt(window.energyKwh, 2)} kWh",
                color = DolphinPalette.TextSecondary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium
            )
            val coveredKm = min(window.distanceKm, windowKm.toFloat()).roundToInt()
            Text(
                text = "（${fmt(window.distanceKm, 1)} km · 最近 $coveredKm 公里 · 估算）",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        WindowSelector(selected = windowKm, onSelect = onWindowChange)
    }
}

@Composable
private fun HeroChart(window: SegmentStat, modifier: Modifier = Modifier) {
    Column(modifier) {
        if (window.chart.size >= 2) {
            Sparkline(values = window.chart, color = DolphinPalette.Green)
            Text(
                text = "每段行程电耗 · Wh/km",
                color = DolphinPalette.Muted,
                fontSize = 10.5.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        } else {
            Text(
                text = "再保存一段行程，这里会出现每段电耗曲线。",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(vertical = 14.dp)
            )
        }
    }
}

@Composable
private fun WindowSelector(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(DolphinPalette.Surface2)
            .padding(3.dp)
    ) {
        listOf(15, 150, 300).forEach { km ->
            val active = km == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) DolphinPalette.Surface1 else Color.Transparent)
                    .clickable { onSelect(km) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${km}km",
                    color = if (active) DolphinPalette.Text else DolphinPalette.Muted,
                    fontSize = 13.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun SummaryGrid(wide: Boolean, cards: List<Pair<String, SegmentStat>>) {
    if (wide) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cards.chunked(2).forEach { rowCards ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    rowCards.forEach { (title, stat) ->
                        SummaryCard(title, stat, Modifier.weight(1f))
                    }
                    if (rowCards.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cards.forEach { (title, stat) -> SummaryCard(title, stat) }
        }
    }
}

@Composable
private fun SummaryCard(title: String, stat: SegmentStat, modifier: Modifier = Modifier) {
    val hasData = stat.distanceKm > 0.05f
    SurfaceCard(modifier = modifier, contentPadding = PaddingValues(16.dp)) {
        Text(title, color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (hasData) fmtKwhPer100(stat.consumptionWhKm) else "—",
                    color = if (hasData) DolphinPalette.Teal else DolphinPalette.Muted,
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text("kWh/100km", color = DolphinPalette.Muted, fontSize = 10.5.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = if (hasData) "${fmt(stat.distanceKm, 1)} km" else "暂无",
                    color = DolphinPalette.TextSecondary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = when {
                        !hasData -> "本机统计"
                        stat.durationMs > 0L -> fmtDuration(stat.durationMs)
                        else -> "本机统计"
                    },
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "${fmt(stat.energyKwh, 2)} kWh",
            color = DolphinPalette.Muted,
            fontSize = 12.5.sp
        )
    }
}

@Composable
private fun MonthReportCard(months: List<MonthStat>, currentMonth: MonthStat?) {
    val maxDistance = months.maxOfOrNull { it.distanceKm }?.coerceAtLeast(1f) ?: 1f
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("月度能耗报告", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Pill("本机统计", DolphinPalette.Teal, dot = false)
        }
        if (currentMonth != null) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MonthValue("本月里程", "${fmt(currentMonth.distanceKm, 1)} km", DolphinPalette.Text)
                MonthValue("本月电耗", "${fmt(currentMonth.energyKwh, 1)} kWh", DolphinPalette.Teal)
                MonthValue(
                    "平均电耗",
                    "${fmtKwhPer100(currentMonth.consumptionWhKm)} kWh/100km",
                    DolphinPalette.Blue
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        months.take(6).forEachIndexed { index, month ->
            if (index > 0) Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = month.label,
                    color = if (index == 0) DolphinPalette.Text else DolphinPalette.TextSecondary,
                    fontSize = 12.5.sp,
                    modifier = Modifier.width(76.dp)
                )
                Box(
                    Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(DolphinPalette.Outline)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth((month.distanceKm / maxDistance).coerceIn(0.02f, 1f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (index == 0) DolphinPalette.Teal else DolphinPalette.Blue.copy(alpha = 0.65f))
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "${fmt(month.distanceKm, 0)} km · ${month.trips} 次",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.width(82.dp),
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

@Composable
private fun MonthValue(label: String, value: String, color: androidx.compose.ui.graphics.Color) {
    Column {
        Text(label, color = DolphinPalette.Muted, fontSize = 11.5.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = color, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun EmptyTrips() {
    SurfaceCard(contentPadding = PaddingValues(vertical = 36.dp, horizontal = 18.dp)) {
        Text(
            text = "还没有行程记录",
            color = DolphinPalette.TextSecondary,
            fontSize = 16.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "连接车辆开始行驶，或切换到演示模式体验。\n停车 3 分钟后会自动保存行程。",
            color = DolphinPalette.Muted,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TripRow(trip: TripRecord) {
    val dateText = remember(trip.id) {
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(trip.endMs))
    }
    val duration = (trip.endMs - trip.startMs).coerceAtLeast(0L)
    // 以 300 Wh/km 作为条形图上限，超过就顶满，方便横向比较每段行程。
    val barFraction = (trip.consumptionWhKm / 300f).coerceIn(0.04f, 1f)

    SurfaceCard(contentPadding = PaddingValues(15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dateText, color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "时长 ${fmtDurationShort(duration)} · 均速 ${fmt(trip.avgSpeedKmh, 0)} km/h",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = fmt(trip.distanceKm, 1),
                        color = DolphinPalette.Text,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "km",
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(start = 3.dp, bottom = 4.dp)
                    )
                }
                Text(
                    text = "${fmtKwhPer100(trip.consumptionWhKm)} kWh/100km",
                    color = DolphinPalette.Teal,
                    fontSize = 11.5.sp
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(DolphinPalette.Outline)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(barFraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(DolphinPalette.Teal)
            )
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MiniStat("SOC", "${trip.socStart.roundToInt()}% → ${trip.socEnd.roundToInt()}%")
            MiniStat(
                if (trip.energyFromCarMeter) "电耗·车机" else "电耗",
                "${fmt(trip.energyWh / 1000f, 2)} kWh"
            )
            MiniStat("环境", "${fmt(trip.tempC, 0)}°C · ${trip.source.shortLabel}")
        }
    }
}

/**
 * 汇总一段行程列表。传入 [limitKm] 时只取最近的里程，最后一段按比例折算，
 * 这样 15 / 150 / 300 公里切换不会把一整段短途重复计算。
 */
private fun segmentStats(trips: List<TripRecord>, limitKm: Float = Float.MAX_VALUE): SegmentStat {
    var distance = 0f
    var energyWh = 0f
    var duration = 0L
    val chart = mutableListOf<Float>()
    for (trip in trips) {
        if (trip.distanceKm <= 0.02f) continue
        if (distance >= limitKm) break
        val take = min(trip.distanceKm, limitKm - distance)
        val ratio = if (trip.distanceKm > 0f) take / trip.distanceKm else 0f
        distance += take
        energyWh += trip.energyWh * ratio
        duration += ((trip.endMs - trip.startMs).coerceAtLeast(0L) * ratio).toLong()
        chart.add(trip.consumptionWhKm)
    }
    return SegmentStat(
        distanceKm = distance,
        energyKwh = energyWh / 1000f,
        durationMs = duration,
        consumptionWhKm = if (distance > 0.05f) energyWh / distance else 0f,
        // trips 已按时间倒序，反转后才是从左到右的时间顺序。
        chart = chart.asReversed()
    )
}

private fun monthlyStats(trips: List<TripRecord>): List<MonthStat> {
    if (trips.isEmpty()) return emptyList()
    val keyFmt = SimpleDateFormat("yyyy-MM", Locale.CHINA)
    val labelFmt = SimpleDateFormat("yyyy年M月", Locale.CHINA)
    val grouped = LinkedHashMap<String, MutableList<TripRecord>>()
    trips.forEach { trip ->
        val key = keyFmt.format(Date(trip.endMs))
        grouped.getOrPut(key) { mutableListOf() }.add(trip)
    }
    return grouped.entries
        .sortedByDescending { it.key }
        .map { (key, list) ->
            MonthStat(
                key = key,
                label = labelFmt.format(Date(list.first().endMs)),
                distanceKm = list.sumOf { it.distanceKm.toDouble() }.toFloat(),
                energyKwh = list.sumOf { it.energyWh.toDouble() }.toFloat() / 1000f,
                trips = list.size
            )
        }
}
