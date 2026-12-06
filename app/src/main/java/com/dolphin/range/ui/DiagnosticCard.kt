package com.dolphin.range.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.dolphin.range.core.UiState
import com.dolphin.range.data.DiagnosticExporter
import com.dolphin.range.ui.components.SurfaceCard
import com.dolphin.range.ui.theme.DolphinPalette

/**
 * 一键导出诊断日志：把 logcat + 当前读数 + 候选 FID 原始值打成一个 zip，
 * 用系统「另存为」选 U 盘或下载目录，方便直接拷出来。
 */
@Composable
fun DiagnosticCard(state: UiState) {
    val context = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) {
            failed = false
            status = "已取消"
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                DiagnosticExporter.write(context, state, out)
            } ?: error("无法写入文件")
        }.onSuccess {
            failed = false
            status = "已保存，把文件发我就行"
        }.onFailure {
            failed = true
            status = "导出失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    SurfaceCard {
        Text("导出诊断日志", color = DolphinPalette.Text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "打包车机日志、系统状态和当前读数。" +
                "如果是排查某个操作（比如开关一次蓝牙共享网络），先做一遍再马上导出；" +
                "文件会存到系统下载目录或 U 盘。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    status = "正在读取日志…"
                    failed = false
                    launcher.launch(DiagnosticExporter.defaultFileName())
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = DolphinPalette.Teal,
                    contentColor = DolphinPalette.Bg
                )
            ) {
                Text("导出日志", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Text("生成 zip，含 txt 报告", color = DolphinPalette.Muted, fontSize = 11.5.sp)
        }
        status?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                color = if (failed) DolphinPalette.Red else DolphinPalette.Teal,
                fontSize = 12.5.sp
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "日志可能包含其他应用的信息，发给我之前可自行确认。",
            color = DolphinPalette.Muted,
            fontSize = 11.5.sp
        )
    }
}

/** 分享导出文件（备用入口，暂未在界面使用）。 */
@Suppress("unused")
private fun shareZip(context: android.content.Context, path: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, path)
    }
    context.startActivity(Intent.createChooser(intent, "发送日志"))
}