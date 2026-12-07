package com.dolphin.range.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.BackupStore
import com.dolphin.range.core.BtDeviceInfo
import com.dolphin.range.core.NavDebug
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.TetherDebug
import com.dolphin.range.core.UiState
import com.dolphin.range.core.UpdateChecker
import com.dolphin.range.data.BydSource
import com.dolphin.range.data.DiagnosticExporter
import com.dolphin.range.service.TetherAuto
import com.dolphin.range.ui.components.ChoiceChip
import com.dolphin.range.ui.components.LabeledSlider
import com.dolphin.range.ui.components.MiniStat
import com.dolphin.range.ui.components.Pill
import com.dolphin.range.ui.components.SectionTitle
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.components.fmt
import com.dolphin.range.ui.theme.DolphinPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(state: UiState, core: AppCore) {
    var showDeviceDialog by rememberSaveable { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var pendingRestore by remember { mutableStateOf<String?>(null) }
    var pendingRestoreLabel by remember { mutableStateOf("") }
    val context = LocalContext.current

    val btPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            core.refreshPairedDevices()
            showDeviceDialog = true
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val hudPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) core.updateSettings { it.copy(hudEnabled = true) }
    }
    val askHudPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            hudPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    val askNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val openDevicePicker: () -> Unit = {
        val granted = btPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) {
            core.refreshPairedDevices()
            showDeviceDialog = true
        } else {
            permissionLauncher.launch(btPermissions)
        }
    }

    val overlay = rememberOverlayToggle(core)

    LaunchedEffect(Unit) {
        core.refreshPairedDevices()
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("设置", color = DolphinPalette.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("数据源、电池参数与预测算法", color = DolphinPalette.Muted, fontSize = 12.5.sp)
            }

            item { SectionTitle("数据来源") }
            item { SourceSelector(state, core) }
            item { SourceStatusCard(state, core, openDevicePicker) }
            if (state.sourceType == SourceType.OBD) {
                item { ObdAdvancedCard(state, core) }
            }

            item { SectionTitle("车型与电池") }
            item { VehicleCard(state, core) }

            item { SectionTitle("环境与温度") }
            item { EnvironmentCard(state, core) }

            item { SectionTitle("显示与浮窗") }
            item { LifecycleCard(overlay, state = state, core = core) }

            item { SectionTitle("手机 HUD") }
            item { HudCard(state, core, askHudPermission) }

            item { SectionTitle("车机网络") }
            item { NetworkCard() }

            item { SectionTitle("预测算法") }
            item { AlgorithmCard(state, core) { showResetDialog = true } }

            item { SectionTitle("提醒") }
            item {
                AlertsCard(
                    state = state,
                    core = core,
                    onNeedNotificationPermission = askNotificationPermission
                )
            }

            item { SectionTitle("数据备份") }
            item {
                BackupCard(
                    core = core,
                    onRestore = { text, label ->
                        pendingRestore = text
                        pendingRestoreLabel = label
                    }
                )
            }

            item { SectionTitle("关于") }
            item { AboutCard() }
            item { SectionTitle("诊断") }
            item { DiagnosticCard(state) }
        }
    }

    if (showDeviceDialog) {
        DeviceDialog(
            devices = state.obdPaired,
            onRefresh = { core.refreshPairedDevices() },
            onSelect = { device ->
                core.connectObd(device)
                showDeviceDialog = false
            },
            onDismiss = { showDeviceDialog = false }
        )
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = DolphinPalette.Surface1,
            title = { Text("重置预测学习？") },
            text = { Text("将清除根据历史行程学到的电耗基准，恢复到车型默认值。已有行程记录不会被删除。") },
            confirmButton = {
                TextButton(onClick = {
                    core.resetLearning()
                    showResetDialog = false
                }) { Text("重置", color = DolphinPalette.Red) }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("取消") }
            }
        )
    }

    pendingRestore?.let { text ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            containerColor = DolphinPalette.Surface1,
            title = { Text("恢复备份？") },
            text = {
                Text(
                    "将用「$pendingRestoreLabel」里的设置、学习数据和记录替换当前数据。" +
                        "覆盖前会先把当前数据自动备份一份。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val error = core.restoreBackup(text)
                    pendingRestore = null
                    Toast.makeText(
                        context,
                        error ?: "备份已恢复",
                        Toast.LENGTH_LONG
                    ).show()
                }) { Text("恢复", color = DolphinPalette.Green) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SourceSelector(state: UiState, core: AppCore) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceOption(
                type = SourceType.DEMO,
                selected = state.sourceType == SourceType.DEMO,
                modifier = Modifier.weight(1f)
            ) { core.setSource(SourceType.DEMO) }
            SourceOption(
                type = SourceType.MANUAL,
                selected = state.sourceType == SourceType.MANUAL,
                modifier = Modifier.weight(1f)
            ) { core.setSource(SourceType.MANUAL) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceOption(
                type = SourceType.OBD,
                selected = state.sourceType == SourceType.OBD,
                modifier = Modifier.weight(1f)
            ) { core.setSource(SourceType.OBD) }
            SourceOption(
                type = SourceType.BROADCAST,
                selected = state.sourceType == SourceType.BROADCAST,
                modifier = Modifier.weight(1f)
            ) { core.setSource(SourceType.BROADCAST) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceOption(
                type = SourceType.BYD,
                selected = state.sourceType == SourceType.BYD,
                modifier = Modifier.fillMaxWidth()
            ) { core.setSource(SourceType.BYD) }
        }
    }
}

@Composable
private fun SourceOption(
    type: SourceType,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val description = when (type) {
        SourceType.DEMO -> "模拟城市/高速工况，无需硬件"
        SourceType.MANUAL -> "手动拖动 SOC、车速、温度"
        SourceType.OBD -> "ELM327 蓝牙适配器读取"
        SourceType.BROADCAST -> "后装车机 CAN 数据广播"
        SourceType.BYD -> "比亚迪 DiLink 车机内直读（仅车机可用）"
    }
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) DolphinPalette.Teal.copy(alpha = 0.10f) else DolphinPalette.Surface1,
        border = BorderStroke(
            1.dp,
            if (selected) DolphinPalette.Teal.copy(alpha = 0.65f) else DolphinPalette.Outline.copy(alpha = 0.75f)
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (selected) DolphinPalette.Teal else DolphinPalette.Muted)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = type.label,
                    color = if (selected) DolphinPalette.Teal else DolphinPalette.Text,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(description, color = DolphinPalette.Muted, fontSize = 11.5.sp, lineHeight = 14.sp)
        }
    }
}

@Composable
private fun SourceStatusCard(
    state: UiState,
    core: AppCore,
    onPickDevice: () -> Unit
) {
    val dotColor = when {
        state.connected -> DolphinPalette.Green
        state.sourceType == SourceType.DEMO || state.sourceType == SourceType.MANUAL -> DolphinPalette.Blue
        else -> DolphinPalette.Amber
    }
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = state.sourceStatus,
                    color = DolphinPalette.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 15.sp,
                    maxLines = 2
                )
                Text(
                    text = "当前数据源：${state.sourceType.label}",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            if (state.sourceType == SourceType.OBD && state.settings.obdAddress.isNotBlank()) {
                TextButton(onClick = {
                    if (state.connected) core.disconnectObd()
                    else core.connectObd(
                        BtDeviceInfo(state.settings.obdName, state.settings.obdAddress)
                    )
                }) {
                    Text(
                        text = if (state.connected) "断开" else "连接",
                        color = DolphinPalette.Teal,
                        fontSize = 13.5.sp
                    )
                }
            }
        }

        when (state.sourceType) {
            SourceType.OBD -> {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("OBD 设备", color = DolphinPalette.Muted, fontSize = 11.5.sp)
                        Text(
                            text = if (state.settings.obdName.isBlank()) "未选择设备"
                            else "${state.settings.obdName} · ${state.settings.obdAddress}",
                            color = DolphinPalette.TextSecondary,
                            fontSize = 13.5.sp,
                            maxLines = 1
                        )
                    }
                    TextButton(onClick = onPickDevice) {
                        Text("选择设备", color = DolphinPalette.Teal, fontSize = 13.5.sp)
                    }
                }
                Text(
                    text = "提示：先把 ELM327 适配器插到 OBD 口，并在系统蓝牙里配对。",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            SourceType.BROADCAST -> {
                Text(
                    text = "广播 action：com.dolphin.range.VEHICLE_DATA\n" +
                        "支持 soc / speed / power / ambient / battery_temp / hvac，或 json 字段。",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
            SourceType.DEMO -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "演示模式会持续模拟行驶并消耗电量。",
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { core.resetDemo() }) {
                        Text("重置演示", color = DolphinPalette.Teal, fontSize = 13.5.sp)
                    }
                }
            }
            SourceType.MANUAL -> {
                Text(
                    text = "切换到「续航」页，在手动输入卡片里拖动滑块。",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            SourceType.BYD -> {
                val available = BydSource.isAvailable()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (available) {
                            "已检测到 BYD 车机 SDK，正在读取 SOC、车速、电池温度等（只读，不控制车辆）。"
                        } else {
                            "未检测到 BYD 车机 SDK。此模式仅适用于比亚迪 DiLink 车机，手机和模拟器无法读取。"
                        },
                        color = if (available) DolphinPalette.TextSecondary else DolphinPalette.Muted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (!available) {
                        TextButton(onClick = { core.setSource(SourceType.DEMO) }) {
                            Text("切回演示", color = DolphinPalette.Teal, fontSize = 13.5.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ObdAdvancedCard(state: UiState, core: AppCore) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val s = state.settings
    SurfaceCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("OBD 高级设置", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text("PID、SOC 缩放与轮询频率", color = DolphinPalette.Muted, fontSize = 11.5.sp)
            }
            Text(if (expanded) "收起" else "展开", color = DolphinPalette.Teal, fontSize = 12.5.sp)
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "默认 015B 读不到 SOC 时，可改成厂家自定义 PID（如 22xxxx）。修改后会自动重连。",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(8.dp))
            PidField("SOC PID", s.obdSocPid) { v -> core.updateSettings { it.copy(obdSocPid = v) } }
            Spacer(Modifier.height(8.dp))
            PidField("车速 PID", s.obdSpeedPid) { v -> core.updateSettings { it.copy(obdSpeedPid = v) } }
            Spacer(Modifier.height(8.dp))
            PidField("电池温度 PID", s.obdTempPid) { v -> core.updateSettings { it.copy(obdTempPid = v) } }

            Spacer(Modifier.height(10.dp))
            Text("SOC 缩放", color = DolphinPalette.TextSecondary, fontSize = 13.5.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("A×100/255", s.obdSocScale == "percent255") {
                    core.updateSettings { it.copy(obdSocScale = "percent255") }
                }
                ChoiceChip("A×1", s.obdSocScale == "percent100") {
                    core.updateSettings { it.copy(obdSocScale = "percent100") }
                }
                ChoiceChip("A÷2", s.obdSocScale == "half") {
                    core.updateSettings { it.copy(obdSocScale = "half") }
                }
            }
            Spacer(Modifier.height(10.dp))
            LabeledSlider(
                label = "轮询间隔",
                valueText = "${fmt(s.obdPollMs / 1000f, 1)} s",
                value = s.obdPollMs / 1000f,
                range = 0.3f..3f,
                onValueChange = { v -> core.updateSettings { it.copy(obdPollMs = (v * 1000).toInt()) } }
            )
        }
    }
}

@Composable
private fun PidField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw ->
            val cleaned = raw.uppercase()
                .filter { it.isDigit() || it in 'A'..'F' }
                .take(12)
            onChange(cleaned)
        },
        label = { Text(label, fontSize = 12.5.sp) },
        singleLine = true,
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.5.sp),
        modifier = Modifier.fillMaxWidth(),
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

@Composable
private fun VehicleCard(state: UiState, core: AppCore) {
    val s = state.settings
    val is301 = s.capacityKwh in 29f..32.5f
    val is405 = s.capacityKwh in 43f..46.5f
    SurfaceCard {
        Text("电池版本", color = DolphinPalette.TextSecondary, fontSize = 13.5.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("301 km", is301) {
                core.updateSettings { it.copy(capacityKwh = 30.7f) }
            }
            ChoiceChip("405 km", is405) {
                core.updateSettings { it.copy(capacityKwh = 44.9f) }
            }
            ChoiceChip("自定义", !is301 && !is405) { }
        }
        Spacer(Modifier.height(6.dp))
        LabeledSlider(
            label = "电池容量",
            valueText = "${fmt(s.capacityKwh, 1)} kWh",
            value = s.capacityKwh,
            range = 20f..70f,
            onValueChange = { v -> core.updateSettings { it.copy(capacityKwh = v) } }
        )
        LabeledSlider(
            label = "电池健康度 SOH",
            valueText = "${s.sohPct.roundToInt()}%",
            value = s.sohPct,
            range = 70f..100f,
            accent = DolphinPalette.Blue,
            onValueChange = { v -> core.updateSettings { it.copy(sohPct = v) } }
        )
        state.carSohPct?.let { carSoh ->
            Text(
                text = "车机上报 SOH ${carSoh}% · 对应满电容量约 ${fmt(s.capacityKwh * carSoh / 100f, 1)} kWh。" +
                    "这个值由车机 BMS 自己统计，只在 BYD 直读且车机提供时显示。",
                color = DolphinPalette.Green,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(6.dp))
        }
        LabeledSlider(
            label = "保留电量",
            valueText = "${s.reservePct.roundToInt()}%",
            value = s.reservePct,
            range = 0f..20f,
            accent = DolphinPalette.Amber,
            onValueChange = { v -> core.updateSettings { it.copy(reservePct = v) } }
        )
        Text(
            text = "保留电量只影响续航估算（算到这条线为止），不会从「剩余电量」里扣掉。" +
                "BYD 直读时优先用车机 BMS 直接上报的剩余电量，读不到才用品容量 × SOH × SOC 换算。" +
                "SOH 不确定时保持 100%。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun EnvironmentCard(state: UiState, core: AppCore) {
    val s = state.settings
    SurfaceCard {
        LabeledSlider(
            label = "环境温度",
            valueText = "${s.manualTempC.roundToInt()} °C",
            value = s.manualTempC,
            range = -20f..45f,
            accent = DolphinPalette.Amber,
            onValueChange = { v -> core.updateSettings { it.copy(manualTempC = v) } }
        )
        Text(
            text = "车外温度取自车机外温传感器；手动模式下用这里的设定值。续航只按温度和车速修正。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun AlgorithmCard(state: UiState, core: AppCore, onReset: () -> Unit) {
    val s = state.settings
    SurfaceCard {
        LabeledSlider(
            label = "学习强度",
            valueText = "${(s.learningRate * 100).roundToInt()}%",
            value = s.learningRate,
            range = 0f..1f,
            onValueChange = { v -> core.updateSettings { it.copy(learningRate = v) } }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            MiniStat("基准电耗", "${fmt(state.learnedBaseWhKm, 0)} Wh/km")
            MiniStat("学习样本", "${fmt(state.learnedKm, 0)} km")
            MiniStat("当前预测", "${fmt(state.consumptionWhKm / 10f, 1)} kWh/100km")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "基准电耗按 20°C、50km/h 归一化。仅 OBD / 车机广播 / BYD 直读的真实数据参与学习，" +
                "每约 5km 更新一次；学习强度越高越跟随最近路况，越低越稳健。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        TextButton(onClick = onReset) {
            Text("重置学习数据", color = DolphinPalette.Red, fontSize = 13.5.sp)
        }
    }
}

@Composable
private fun NetworkCard() {
    val context = LocalContext.current
    var autoEnabled by remember { mutableStateOf(TetherAuto.isEnabled(context)) }

    // 从系统设置回来时刷新授权状态，并提示自动打开的结果。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        autoEnabled = TetherAuto.isEnabled(context)
        TetherAuto.consumeResult(context)?.let { (message, _) ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    SurfaceCard {
        Text(
            "车机要联网才能检查更新。先在手机打开「蓝牙共享网络」，再在这里打开系统开关，车机就能用手机流量。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "蓝牙共享网络",
                    color = DolphinPalette.TextSecondary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    if (autoEnabled) "已授权：点「打开」会自动拨动开关" else "点「打开」跳转系统设置",
                    color = DolphinPalette.Muted,
                    fontSize = 11.5.sp
                )
            }
            if (!autoEnabled) {
                TextButton(onClick = { TetherAuto.openAccessibilitySettings(context) }) {
                    Text("开启自动", color = DolphinPalette.Teal, fontSize = 13.5.sp)
                }
            }
            TextButton(
                onClick = {
                    if (autoEnabled) TetherAuto.request(context)
                    if (!openTetherSettings(context)) {
                        TetherAuto.cancel(context)
                        Toast.makeText(
                            context,
                            "打不开共享设置页，请手动到系统设置里打开「蓝牙共享网络」",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            ) {
                Text("打开", color = DolphinPalette.Teal, fontSize = 13.5.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = {
                    TetherAuto.request(context, probeOnly = true)
                    TetherDebug.log("probe", "开始记录 60 秒（只记录，不点击）")
                    Toast.makeText(
                        context,
                        "已开始记录 60 秒：请自己到系统设置里打开一次「蓝牙共享网络」（不要再点这里的「打开」），然后回来导出诊断日志",
                        Toast.LENGTH_LONG
                    ).show()
                }
            ) {
                Text("记录 60 秒", color = DolphinPalette.Muted, fontSize = 12.5.sp)
            }
            TextButton(onClick = { openUsageAccessSettings(context) }) {
                Text(
                    if (TetherDebug.hasUsageAccess(context)) "页面名记录：已授权" else "授权读取页面名",
                    color = if (TetherDebug.hasUsageAccess(context)) DolphinPalette.Green else DolphinPalette.Muted,
                    fontSize = 12.5.sp
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "系统只允许在设置页开关共享网络，普通 App 不能直接改。开启「共享助手」无障碍后，" +
                "App 只会在这次请求里点一下「蓝牙共享网络」开关；车机没有直达页面时，" +
                "会先点开「热点和网络共享」。不接管按键，也不读别的页面。" +
                "Android 13 起侧载应用可能要先在「应用信息 → 允许受限设置」里放行。",
            color = DolphinPalette.Muted,
            fontSize = 11.sp,
            lineHeight = 14.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "排查用：点「记录 60 秒」后，自己到系统设置里手动打开一次蓝牙共享（不要再点这里的「打开」），" +
                "日志会记下系统设置的包名、页面和可见文字；授权「使用情况访问」后还能记到页面类名。" +
                "60 秒后自动停止，内容随诊断日志一起导出。",
            color = DolphinPalette.Muted,
            fontSize = 11.sp,
            lineHeight = 14.sp
        )
    }
}

/**
 * 打开「网络共享」设置页。
 *
 * 不能只靠 Action：部分车机（DiLink 3.0）没有注册 `android.settings.TETHER_SETTINGS`，
 * 以前会退到「无线设置」，而车机的「无线设置」就是 Wi-Fi 页面，共享开关根本不在那。
 * 现在顺序是：标准 Action → 设置包里名字带 Tether 的页面直连 → 无线设置 → 设置首页。
 */
private fun openTetherSettings(context: Context): Boolean {
    val candidates = tetherSettingIntents(context)
    TetherDebug.log("open", "候选入口 ${candidates.size} 个")
    for (intent in candidates) {
        val launch = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(launch) }.isSuccess
        TetherDebug.log("open", "${describeIntent(context, intent)} -> ${if (ok) "成功" else "失败"}")
        if (ok) return true
    }
    TetherDebug.log("open", "全部入口都打不开")
    return false
}

/** 把候选入口写成「action=… resolve=包/类」或「component=包/类」，方便日志里对照。 */
private fun describeIntent(context: Context, intent: Intent): String {
    intent.component?.let { return "component=${it.packageName}/${it.className}" }
    val action = intent.action ?: "(无 action)"
    val resolved = runCatching {
        context.packageManager.resolveActivity(intent, 0)?.activityInfo
    }.getOrNull()
    val target = resolved?.let { "${it.packageName}/${it.name}" } ?: "(无)"
    return "action=$action resolve=$target"
}

/** 打开「使用情况访问」授权页；授权后诊断日志才能读到系统设置的页面类名。 */
private fun openUsageAccessSettings(context: Context) {
    val candidates = listOf(
        Settings.ACTION_USAGE_ACCESS_SETTINGS,
        Settings.ACTION_SETTINGS
    )
    for (action in candidates) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

private fun tetherSettingIntents(context: Context): List<Intent> {
    val pm = context.packageManager
    val intents = mutableListOf<Intent>()

    // 1. 标准 Action，AOSP 上直达「热点和网络共享」。
    intents += Intent("android.settings.TETHER_SETTINGS")

    // 2. 比亚迪自家的蓝牙管理页：车机日志里确认系统是从
    //    com.byd.btsetting/.BluetoothManagerDialog 进的蓝牙共享。
    listOf(
        "com.byd.btsetting.BluetoothManagerDialog",
        "com.byd.btsetting.BluetoothManagerActivity"
    ).forEach { intents += Intent().setComponent(ComponentName("com.byd.btsetting", it)) }

    // 3. 设置包里名字带 Tether 的 Activity：有的 ROM 只留了页面，没注册 Action。
    val settingsPackages = buildList {
        runCatching {
            pm.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName
        }.getOrNull()?.let { add(it) }
        add("com.android.settings")
        add("com.byd.settings")
        add("com.byd.btsetting")
    }.distinct()

    data class Page(val pkg: String, val name: String, val rank: Int)

    val pages = mutableListOf<Page>()
    for (pkg in settingsPackages) {
        val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES) }.getOrNull()
            ?: continue
        for (activity in info.activities.orEmpty()) {
            if (!activity.exported) continue
            val lower = activity.name.lowercase(Locale.ROOT)
            // 设置包只认 Tether；比亚迪蓝牙包里还可能有 Manager / Share 之类命名。
            val relevant = if (pkg.contains("byd")) {
                lower.contains("tether") || lower.contains("share") ||
                    lower.contains("hotspot") || lower.contains("bluetoothmanager")
            } else {
                lower.contains("tether")
            }
            if (!relevant) continue
            val rank = when {
                // 专门的蓝牙共享页最理想。
                lower.contains("bluetooth") && lower.contains("tether") -> 0
                lower.contains("tether") && !lower.contains("wifi") && !lower.contains("hotspot") -> 1
                lower.contains("tether") -> 2
                else -> 3
            }
            pages += Page(pkg, activity.name, rank)
        }
    }
    pages.sortedBy { it.rank }
        .distinctBy { "${it.pkg}/${it.name}" }
        .forEach { intents += Intent().setComponent(ComponentName(it.pkg, it.name)) }

    // 4. 兜底：无线设置、设置首页。
    intents += Intent(Settings.ACTION_WIRELESS_SETTINGS)
    intents += Intent(Settings.ACTION_SETTINGS)
    return intents
}

@Composable
private fun HudCard(state: UiState, core: AppCore, onNeedBtPermission: () -> Unit) {
    val s = state.settings
    val context = LocalContext.current
    val hasBtPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    SurfaceCard {
        Text(
            "把车速即时推给已配对的手机 HUD App，本机蓝牙直连、不联网；车机端数据一变就立刻发送，没有周期等待。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(8.dp))
        AlertSwitchRow(
            title = "HUD 车速推送（蓝牙）",
            subtitle = when {
                state.hudConnected -> "手机已连接"
                !s.hudEnabled -> "关闭时不发送任何车辆数据"
                !hasBtPermission -> "缺少蓝牙连接权限，打开时会申请"
                else -> "等待手机连接：先在手机上与车机配对，再打开 HUD App"
            },
            checked = s.hudEnabled,
            onCheckedChange = { enabled ->
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBtPermission) {
                    onNeedBtPermission()
                } else {
                    core.updateSettings { it.copy(hudEnabled = enabled) }
                }
            }
        )
        if (s.hudEnabled && !s.overlayEnabled) {
            Spacer(Modifier.height(8.dp))
            Text(
                "提示：推送随 App 进程存活，建议同时开启上面的悬浮窗保活，退到后台灭屏后也更可靠。",
                color = DolphinPalette.Muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = {
            NavDebug.startProbe()
            Toast.makeText(
                context,
                "已开始记录 60 秒：请在高德里开始一次导航（或巡航），然后回来导出诊断日志",
                Toast.LENGTH_LONG
            ).show()
        }) {
            Text("记录高德导航广播 60 秒", color = DolphinPalette.Teal, fontSize = 13.5.sp)
        }
        Text(
            "记录窗口里会把高德发出的导航广播原始字段写进诊断日志，用来确认转向/距离等字段；导航数据本身在 HUD 开关打开时会实时推给手机。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun AlertsCard(
    state: UiState,
    core: AppCore,
    onNeedNotificationPermission: () -> Unit
) {
    val s = state.settings
    SurfaceCard {
        Text("本地提醒", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "只在车机、OBD 或广播的真实数据下触发，按本机阈值判断，不联网。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(8.dp))
        AlertSwitchRow(
            title = "低电量提醒",
            subtitle = "SOC ≤ 15% 且未在充电时提醒",
            checked = s.alertLowSocEnabled,
            onCheckedChange = { enabled ->
                if (enabled) onNeedNotificationPermission()
                core.updateSettings { it.copy(alertLowSocEnabled = enabled) }
            }
        )
        Spacer(Modifier.height(10.dp))
        AlertSwitchRow(
            title = "电池温度提醒",
            subtitle = "低于 0°C 或高于 45°C 时提醒",
            checked = s.alertBatteryTempEnabled,
            onCheckedChange = { enabled ->
                if (enabled) onNeedNotificationPermission()
                core.updateSettings { it.copy(alertBatteryTempEnabled = enabled) }
            }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "同一类提醒 30 分钟内不会重复。Android 13 及以上需要通知权限，首次打开开关时会申请。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun AlertSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = DolphinPalette.TextSecondary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = DolphinPalette.Bg,
                checkedTrackColor = DolphinPalette.Teal,
                uncheckedThumbColor = DolphinPalette.Muted,
                uncheckedTrackColor = DolphinPalette.Surface2
            )
        )
    }
}

/**
 * 数据备份：导出 / 恢复设置、学习模型、行程和充电记录。
 * 只读写本机文件，不联网；导出位置是「下载/海豚续航备份」。
 */
@Composable
private fun BackupCard(
    core: AppCore,
    onRestore: (String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                Toast.makeText(context, "读取备份文件失败", Toast.LENGTH_LONG).show()
            } else {
                onRestore(text, "所选文件")
            }
        }
    }

    SurfaceCard {
        Text("数据备份", color = DolphinPalette.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "设置、学习数据、行程和充电记录可以导出成一份 JSON 存到本机。卸载 App 会清空所有数据，卸载或换车前建议先导出一份。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            BackupStore.autoBackup(context, core.exportBackupJson())
                        }
                        busy = false
                        Toast.makeText(
                            context,
                            if (ok) "已导出到 ${BackupStore.autoBackupPath()}" else "导出失败，请检查存储空间",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            ) {
                Text(
                    if (busy) "导出中…" else "导出备份",
                    color = if (busy) DolphinPalette.Muted else DolphinPalette.Teal,
                    fontSize = 13.5.sp
                )
            }
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = {
                val picked = runCatching {
                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }.isSuccess
                if (!picked) {
                    Toast.makeText(
                        context,
                        "系统没有文件选择器，请改用「使用最近的自动备份」",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }) {
                Text("从文件恢复", color = DolphinPalette.Teal, fontSize = 13.5.sp)
            }
        }

        TextButton(onClick = {
            val text = BackupStore.readAutoBackup(context)
            if (text.isNullOrBlank()) {
                Toast.makeText(context, "还没有自动备份", Toast.LENGTH_SHORT).show()
            } else {
                onRestore(text, "自动备份")
            }
        }) {
            Text("使用最近的自动备份", color = DolphinPalette.TextSecondary, fontSize = 13.sp)
        }

        Text(
            "自动备份位置：${BackupStore.autoBackupPath()}（数据变化后自动更新，保留上一份）",
            color = DolphinPalette.Muted,
            fontSize = 11.sp,
            lineHeight = 14.sp
        )
    }
}

@Composable
private fun AboutCard() {
    val config = LocalConfiguration.current
    val wide = config.screenWidthDp >= 600
    val context = LocalContext.current
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("海豚续航", color = DolphinPalette.Text, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Pill("v${UpdateChecker.currentVersionName(context)}", DolphinPalette.Teal, dot = false)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "当前窗口 ${config.screenWidthDp} × ${config.screenHeightDp} dp · " +
                if (wide) "车机横屏布局" else "手机竖屏布局",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "适配 2021 款比亚迪海豚，支持 301km / 405km 电池版本，容量可自定义。",
            color = DolphinPalette.TextSecondary,
            fontSize = 12.5.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "• 首页大数字就是动态续航：按当前车外温度、车速和学到的电耗实时估算。\n" +
                "• 行程页是特斯拉式能耗页：预计里程、平均电耗对比额定值、15/150/300 公里曲线和分段卡片。\n" +
                "• 行程按「上电 → 下电」分段：中途停车、等红灯不会切断，一次上电跑的都算一段。\n" +
                "• 低电量、电池温度异常提醒在本机判断，可单独关闭。\n" +
                "• 平均电耗优先显示车机「近 50 km」统计值，短行程不会再用几个采样点硬算。\n" +
                "• 车外温度取自车机外温传感器，手动模式用设定值。\n" +
                "• 设置页顶部的「退出应用后显示续航浮窗」就是浮窗总开关，打开后导航等应用上层会显示续航、当前电耗和电池温度；需要系统悬浮窗权限。\n" +
                "• 回到本应用时浮窗会自动隐藏，退到桌面或其他应用后再出现；点浮窗空白处可回到本应用。\n" +
                "• 浮窗为浅色底、黑色字，背景不透明度可调（文字始终清晰）。\n" +
                "• 打开「随车自启」后，车机重启会在后台恢复浮窗，不打开主界面；部分车机还需在系统「自启动管理」里放行。\n" +
                "• OBD 模式需要 ELM327 类蓝牙适配器。\n" +
                "• BYD 直读仅适用于原厂 DiLink 车机，属于实验性只读实现；读不到时请切回演示或 OBD。\n" +
                "• 后装车机可通过广播接入。\n" +
                "• 所有数据只保存在本机，不上传。\n" +
                "• 续航为算法估算，请以车辆仪表为准。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )
        Spacer(Modifier.height(14.dp))
        UpdateSection()
    }
}

/**
 * 手动检查更新：只有点按钮时联网，读一份静态 JSON，不上传任何数据。
 */
@Composable
private fun UpdateSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var upToDate by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var speed by remember { mutableStateOf(0f) }
    var apk by remember { mutableStateOf<File?>(null) }
    var needPermission by remember { mutableStateOf(false) }
    var installHint by remember { mutableStateOf<String?>(null) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("版本更新", color = DolphinPalette.TextSecondary, fontSize = 13.5.sp)
            Text(
                text = when {
                    upToDate -> "已是最新版本"
                    error != null -> error!!
                    else -> "只在点击时联网，连不上会自动换备用地址"
                },
                color = when {
                    error != null -> DolphinPalette.Amber
                    upToDate -> DolphinPalette.Green
                    else -> DolphinPalette.Muted
                },
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.width(10.dp))
        TextButton(
            enabled = !checking && !downloading,
            onClick = {
                checking = true
                upToDate = false
                error = null
                scope.launch {
                    UpdateChecker.fetch()
                        .onSuccess { latest ->
                            checking = false
                            if (latest.versionCode > UpdateChecker.currentVersionCode(context)) {
                                info = latest
                            } else {
                                upToDate = true
                            }
                        }
                        .onFailure {
                            checking = false
                            error = it.message ?: "检查更新失败"
                        }
                }
            }
        ) {
            Text(
                if (checking) "检查中…" else "检查更新",
                color = if (checking || downloading) DolphinPalette.Muted else DolphinPalette.Teal,
                fontSize = 13.5.sp
            )
        }
    }

    val current = info
    if (current != null) {
        AlertDialog(
            onDismissRequest = {
                if (!downloading) {
                    info = null
                    apk = null
                    needPermission = false
                    installHint = null
                }
            },
            containerColor = DolphinPalette.Surface1,
            title = { Text("发现新版本 v${current.versionName}") },
            text = {
                Column {
                    if (current.notes.isNotBlank()) {
                        Text(
                            current.notes,
                            color = DolphinPalette.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Text(
                        "安装包 ${formatSize(current.sizeBytes)} · 当前 v${UpdateChecker.currentVersionName(context)}",
                        color = DolphinPalette.Muted,
                        fontSize = 11.5.sp
                    )
                    if (downloading) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            buildString {
                                append("正在下载… ${(progress * 100).toInt()}%")
                                if (speed > 0f) append(" · ${formatSpeed(speed)}")
                            },
                            color = DolphinPalette.Teal,
                            fontSize = 12.5.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(DolphinPalette.Outline)
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(DolphinPalette.Teal)
                            )
                        }
                    }
                    if (apk != null && !downloading) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = installHint ?: if (needPermission) {
                                "请在系统设置里允许安装本应用，然后回来再点一次「安装」。"
                            } else {
                                "已下载并通过 SHA-256 校验。"
                            },
                            color = if (needPermission) DolphinPalette.Amber else DolphinPalette.Green,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                        TextButton(
                            enabled = !downloading,
                            onClick = {
                                val downloaded = apk ?: return@TextButton
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        UpdateChecker.exportApk(context, downloaded)
                                    }
                                    installHint = saved.fold(
                                        onSuccess = { "已另存到「$it」，可用系统文件管理器安装。" },
                                        onFailure = { "保存失败：${it.message}" }
                                    )
                                }
                            }
                        ) {
                            Text("另存安装包到下载目录", color = DolphinPalette.Teal, fontSize = 12.5.sp)
                        }
                    }
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(error!!, color = DolphinPalette.Red, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !downloading,
                    onClick = {
                        val downloaded = apk
                        if (downloaded != null) {
                            installHint = null
                            UpdateChecker.install(context, downloaded, current.versionCode)
                                .onSuccess { outcome ->
                                    when (outcome) {
                                        UpdateChecker.InstallOutcome.LAUNCHED -> {
                                            needPermission = false
                                            installHint = "已打开系统安装器，按提示完成安装。安装成功后，下载的安装包会在下次启动时自动删除。"
                                        }
                                        UpdateChecker.InstallOutcome.SETTINGS_OPENED -> {
                                            needPermission = true
                                            installHint = "已打开设置页。如果找不到「安装未知应用」，请点下面的「另存安装包」，再用系统文件管理器安装。"
                                        }
                                    }
                                }
                                .onFailure {
                                    error = "无法启动安装器：${it.message}"
                                }
                        } else {
                            downloading = true
                            progress = 0f
                            speed = 0f
                            error = null
                            scope.launch {
                                UpdateChecker.download(context, current, { progress = it }, { speed = it })
                                    .onSuccess {
                                        downloading = false
                                        speed = 0f
                                        apk = it
                                        installHint = null
                                    }
                                    .onFailure {
                                        downloading = false
                                        speed = 0f
                                        error = it.message ?: "下载失败"
                                    }
                            }
                        }
                    }
                ) {
                    Text(
                        text = when {
                            downloading -> "下载中…"
                            apk != null -> "安装"
                            else -> "下载"
                        },
                        color = if (downloading) DolphinPalette.Muted else DolphinPalette.Teal,
                        fontSize = 14.sp
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !downloading,
                    onClick = {
                        info = null
                        apk = null
                        needPermission = false
                        installHint = null
                    }
                ) { Text("以后再说") }
            }
        )
    }
}

private fun formatSize(bytes: Long): String =
    if (bytes <= 0L) "大小未知" else String.format(java.util.Locale.US, "%.1f MB", bytes / 1024f / 1024f)

private fun formatSpeed(bytesPerSecond: Float): String = when {
    bytesPerSecond >= 1024f * 1024f ->
        String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSecond / 1024f / 1024f)
    bytesPerSecond >= 1024f ->
        String.format(java.util.Locale.US, "%.0f KB/s", bytesPerSecond / 1024f)
    else -> String.format(java.util.Locale.US, "%.0f B/s", bytesPerSecond)
}

@Composable
private fun DeviceDialog(
    devices: List<BtDeviceInfo>,
    onRefresh: () -> Unit,
    onSelect: (BtDeviceInfo) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DolphinPalette.Surface1,
        title = { Text("选择 OBD 设备") },
        text = {
            Column {
                if (devices.isEmpty()) {
                    Text(
                        text = "没有找到已配对的蓝牙设备。\n请先在系统蓝牙设置里配对 ELM327 适配器，再点「刷新」。",
                        color = DolphinPalette.Muted,
                        fontSize = 13.5.sp,
                        lineHeight = 18.sp
                    )
                } else {
                    devices.forEach { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelect(device) }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(device.name, color = DolphinPalette.Text, fontSize = 14.5.sp)
                                Text(device.address, color = DolphinPalette.Muted, fontSize = 11.5.sp)
                            }
                            Text("连接", color = DolphinPalette.Teal, fontSize = 13.5.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRefresh) { Text("刷新", color = DolphinPalette.Teal) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
