package com.dolphin.range.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.UiState
import com.dolphin.range.data.BydCabinProbe
import com.dolphin.range.ui.components.Pill
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.theme.DolphinPalette

/**
 * 候选字段表格：设备 / 类型 / FID / 数值。
 * 宽屏用固定列宽，窄屏（车机或手机竖屏）允许横向滚动，避免数字被截断。
 */
@Composable
private fun CandidateTable(rows: List<BydCabinProbe.CandidateRow>) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            TableCell("设备", 0.34f, DolphinPalette.Muted, 11.5f)
            TableCell("FID", 0.34f, DolphinPalette.Muted, 11.5f)
            TableCell("数值", 0.22f, DolphinPalette.Muted, 11.5f)
            TableCell("说明", 0.30f, DolphinPalette.Muted, 11.5f)
        }
        androidx.compose.material3.HorizontalDivider(color = DolphinPalette.Outline, thickness = 1.dp)
        for (r in rows) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TableCell(r.device, 0.34f, DolphinPalette.TextSecondary, 12.5f)
                TableCell("0x%08X".format(r.fid), 0.34f, DolphinPalette.Teal, 12.5f, mono = true)
                TableCell(
                    if (r.suspicious) "${r.value}?" else r.value.toString(),
                    0.22f,
                    if (r.suspicious) DolphinPalette.Amber else DolphinPalette.Text,
                    14.5f,
                    mono = true,
                    bold = !r.suspicious
                )
                TableCell(
                    when (r.fid) {
                        0x3D800030 -> "车内温度★"
                        0x40400010 -> "空调开关"
                        0x40400028 -> "主驾设定"
                        0x40400038 -> "车外"
                        else -> if (r.suspicious) "不确定" else "待核对"
                    },
                    0.30f,
                    DolphinPalette.Muted,
                    11.5f
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TableCell(
    text: String,
    weight: Float,
    color: androidx.compose.ui.graphics.Color,
    size: Float,
    mono: Boolean = false,
    bold: Boolean = false
) {
    Text(
        text,
        color = color,
        fontSize = size.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.weight(weight).padding(end = 4.dp)
    )
}

/**
 * 车内温度探测器：用「已知读数反查 FID」。
 *
 * 不再让车主自己拿眼睛去一行行对，而是：
 *  1. 在首页或浮窗看到某个值，点「锁定」，把它连同来自哪台设备一起记下来；
 *  2. 车机里任何其它字段一旦读出同样的数值，就列出来；
 *  3. 加上功能表（按名字反射取号）和日志搜索，三路一起收敛。
 */
@Composable
fun CabinProbeCard(state: UiState) {
    var fidLines by remember { mutableStateOf<List<BydCabinProbe.Readout>>(emptyList()) }
    var matches by remember { mutableStateOf<List<BydCabinProbe.Match>>(emptyList()) }
    var scanHits by remember { mutableStateOf<List<Triple<String, Int, Int>>>(emptyList()) }
    var liveCabinGrouped by remember { mutableStateOf<List<BydCabinProbe.CandidateRow>>(emptyList()) }
    var logText by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }

    // 进入卡片时先列一遍完整候选表（只在车机连上时才有内容）。
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (BydCabinProbe.available) {
            liveCabinGrouped = runCatching { BydCabinProbe.listAllTemperatureCandidates() }
                .getOrDefault(emptyList())
        }
    }

    // 输入框：设备 + 数值。默认从当前首页读数预填，省得手打。
    var device by remember { mutableStateOf("ac") }
    var valueText by remember {
        mutableStateOf(state.cabinC?.let { it.toInt().toString() } ?: "")
    }

    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("车内温度定位", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Pill("只读", DolphinPalette.Amber, dot = false)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "把你在比亚迪 App 或车机上看到的温度填进来，工具会把车机里所有读出同一数值的字段列出来。" +
                "选的那台设备越准（比如当前「车内温度」来自 ac），结果越少。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = device,
                onValueChange = { device = it.filter { c -> c.isLetterOrDigit() }.take(12) },
                label = { Text("设备", fontSize = 11.5.sp) },
                singleLine = true,
                modifier = Modifier.width(110.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.5.sp, fontFamily = FontFamily.Monospace),
                colors = fieldColors()
            )
            OutlinedTextField(
                value = valueText,
                onValueChange = { valueText = it.filter { c -> c.isDigit() || c == '-' }.take(5) },
                label = { Text("读数", fontSize = 11.5.sp) },
                singleLine = true,
                modifier = Modifier.width(110.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.5.sp, fontFamily = FontFamily.Monospace),
                colors = fieldColors()
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = {
                    val v = valueText.toIntOrNull() ?: return@TextButton
                    val type = deviceTypeOf(device)
                    if (type == null) {
                        msg = "不认识的设备名，换 statistic / ac / speed / charging / tyre 之一"
                        return@TextButton
                    }
                    BydCabinProbe.setKnown(type, v, device.lowercase())
                    // 锁定后立刻反查一次，省得再点一下。
                    matches = runCatching { BydCabinProbe.bruteForce(device.lowercase()) }.getOrDefault(emptyList())
                    msg = if (matches.isEmpty()) "已锁定，但暂时没有其它字段读出相同数值。" else null
                }) { Text("锁定", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
            }
        }

        val knownText = BydCabinProbe.knownsText
        if (knownText.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("已锁定：", color = DolphinPalette.Muted, fontSize = 11.5.sp)
            Text(knownText, color = DolphinPalette.TextSecondary, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace)
        }

        Spacer(Modifier.height(10.dp))
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(onClick = {
                msg = null
                matches = runCatching { BydCabinProbe.bruteForce() }
                    .onFailure { msg = "反查失败：${it.message}" }
                    .getOrDefault(emptyList())
            }) { Text("反查 FID", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
            TextButton(onClick = {
                msg = null
                liveCabinGrouped = runCatching { BydCabinProbe.listAllTemperatureCandidates() }
                    .onFailure { msg = "列表失败：${it.message}" }
                    .getOrDefault(emptyList())
                if (liveCabinGrouped.isEmpty() && msg == null) {
                    msg = "没读到候选字段，请确认车机 SDK 已连接。"
                }
            }) { Text("列全部候选", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
            TextButton(onClick = {
                msg = null
                fidLines = BydCabinProbe.readFeatureIds()
                if (fidLines.isEmpty()) msg = "车机的功能表里没找到可读的温度字段，改用「反查 FID」。"
            }) { Text("按名字读", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
            TextButton(onClick = {
                msg = null
                logText = BydCabinProbe.logcatScan()
            }) { Text("搜日志", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
            TextButton(onClick = {
                BydCabinProbe.clearKnown()
                matches = emptyList()
                scanHits = emptyList()
                logText = ""
            }) { Text("清空", color = DolphinPalette.Muted, fontSize = 13.5.sp) }
        }

        if (!BydCabinProbe.available && state.sourceType == SourceType.BYD) {
            Text(
                "当前没连上车机 SDK，请确认数据源是「BYD 车机直读」且已连接。",
                color = DolphinPalette.Amber, fontSize = 11.5.sp
            )
        }

        // 舱温主字段单独打一行，读不到也能看见是什么情况。
        if (BydCabinProbe.available) {
            Spacer(Modifier.height(10.dp))
            val inside = BydCabinProbe.readInsideTemp()
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("车内温度 0x3D800030", color = DolphinPalette.TextSecondary, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                Text(
                    if (inside != null) "$inside °C" else "读不到",
                    color = if (inside != null) DolphinPalette.Green else DolphinPalette.Amber,
                    fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace
                )
            }
            Text(
                if (inside != null) "-BYDMate 验证过的舱温字段，和比亚迪 App 对一下就知道了。"
                else "读不到：空调关着时可能不刷新，先把空调打开再看。",
                color = DolphinPalette.Muted, fontSize = 11.5.sp
            )

            // 电量/电耗：确认车机到底有没有「BMS 剩余电量」这种直接字段。
            Spacer(Modifier.height(10.dp))
            Text("车机电量接口", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                "前三行是 BYDMate 在 DiLink 5.0 上验证过的字段；3.0 上读不到属正常，App 会自动回退到 SOC 换算。",
                color = DolphinPalette.Muted, fontSize = 11.5.sp
            )
            Spacer(Modifier.height(6.dp))
            ProbeValueRow("BMS 剩余电量 0x34A00010", BydCabinProbe.readBmsRemainKwh()?.let { "%.1f kWh".format(it) })
            ProbeValueRow("电池 SOH 0x44400028", BydCabinProbe.readSohPct()?.let { "$it%" })
            ProbeValueRow("车机累计耗电", BydCabinProbe.readTotalKwh()?.let { "%.1f kWh".format(it) })
        }

        // 候选字段完整表：把车机能读到的全部候序列出来，和比亚迪 App 的读数逐个对照。
        if (liveCabinGrouped.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("候选字段完整表", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                "和比亚迪 App 里的车内温度相同的那个，就是它。点「刷新」重读一次。",
                color = DolphinPalette.Muted, fontSize = 11.5.sp
            )
            Spacer(Modifier.height(6.dp))
            CandidateTable(liveCabinGrouped)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    liveCabinGrouped = runCatching { BydCabinProbe.listAllTemperatureCandidates() }
                        .getOrDefault(emptyList())
                }) { Text("刷新", color = DolphinPalette.Teal, fontSize = 14.5.sp) }
                Text("共 ${liveCabinGrouped.size} 个字段", color = DolphinPalette.Muted, fontSize = 11.5.sp)
            }
        }

        if (matches.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("读出相同数值的字段", color = DolphinPalette.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            for (m in matches) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${m.device} · type=${m.deviceType}",
                        color = DolphinPalette.Muted, fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "0x%08X".format(m.unknownFid),
                        color = DolphinPalette.Teal, fontSize = 13.5.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                    Text(
                        "= ${m.known.value}",
                        color = DolphinPalette.TextSecondary, fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "这些是「和已知读数相同」的字段。把车调冷或调热后再锁一次，两次都出现的才是它。",
                color = DolphinPalette.Muted, fontSize = 11.5.sp, lineHeight = 16.sp
            )
        }

        if (fidLines.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("按名字从功能表读出的字段", color = DolphinPalette.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            for (r in fidLines.take(24)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.name, color = DolphinPalette.TextSecondary, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    Text("0x%08X".format(r.fid), color = DolphinPalette.Muted, fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 8.dp))
                    Text(
                        r.byDevice.joinToString(" ") { "${it.first}=${it.second}" },
                        color = DolphinPalette.Teal, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        if (logText.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text("日志命中", color = DolphinPalette.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(
                logText,
                color = DolphinPalette.TextSecondary,
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 15.sp
            )
            Text(BydCabinProbe.logcatHint, color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }

        msg?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = DolphinPalette.Amber, fontSize = 11.5.sp)
        }
    }
}

private fun deviceTypeOf(name: String): Int? = when (name.lowercase().trim()) {
    "statistic" -> 1014
    "ac" -> 1000
    "ac2" -> 1002
    "speed" -> 1001
    "engine" -> 1003
    "charging" -> 1009
    "tyre" -> 1010
    else -> null
}

@Composable
private fun ProbeValueRow(label: String, value: String?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = DolphinPalette.TextSecondary,
            fontSize = 12.5.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            value ?: "读不到",
            color = if (value != null) DolphinPalette.Green else DolphinPalette.Amber,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = DolphinPalette.Text,
    unfocusedTextColor = DolphinPalette.TextSecondary,
    focusedBorderColor = DolphinPalette.Teal,
    unfocusedBorderColor = DolphinPalette.Surface2,
    focusedLabelColor = DolphinPalette.Teal,
    unfocusedLabelColor = DolphinPalette.Muted,
    cursorColor = DolphinPalette.Teal
)