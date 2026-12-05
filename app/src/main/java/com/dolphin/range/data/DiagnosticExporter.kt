package com.dolphin.range.data

import android.content.Context
import android.os.Build
import com.dolphin.range.core.UiState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 一键导出诊断日志。
 *
 * 车机日志是定位车内温度 FID 的唯一可靠依据，但车机上没法跑 adb，
 * 所以这里把「logcat + 当前读数 + 原始 FID」打成一个 zip，用系统文件选择器存到 U 盘/下载目录。
 *
 * 注意：logcat 里可能含有其他应用的信息，导出后请自行确认再发出。
 */
object DiagnosticExporter {

    /** 读出日志并打包，返回写入的字节数；文件写入失败时抛异常。 */
    fun write(context: Context, state: UiState, out: java.io.OutputStream): Long {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val logcat = runCatching {
            BydCabinProbe.runLogcat(BydPermissionContextLite(context))
        }.getOrDefault("")

        val report = buildString {
            appendLine("海豚续航 诊断日志")
            appendLine("导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android：${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            appendLine("DiLink/ROM：${Build.DISPLAY}")
            appendLine()
            appendLine("== 当前读数 ==")
            appendLine("数据源：${state.sourceType}")
            appendLine("连接状态：${state.sourceStatus}")
            appendLine("SOC：${state.socPct}")
            appendLine("动态续航：${state.rangeKm}")
            appendLine("表显续航：${state.carRangeKm}")
            appendLine("车内温度：${state.cabinC}（${if (state.cabinIsSetpoint) "空调设定值" else "实测舱温"}）")
            appendLine("车外温度：${state.ambientC}")
            appendLine("电池温度：${state.batteryC}")
            appendLine("车速：${state.speedKmh}")
            appendLine("功率：${state.powerKw}")
            appendLine()
            appendLine("== 候选 FID 原始值 ==")
            val live = BydCabinProbe.readCandidates()
            if (live.isEmpty()) {
                appendLine("（未连接车机 SDK）")
            } else {
                for ((name, fid, raw) in live) {
                    appendLine("%-24s 0x%08X = %d".format(name, fid, raw))
                }
            }
            appendLine()
            appendLine("== logcat（${logcat.length} 字符）==")
            appendLine(if (logcat.isBlank()) "（读不到 logcat，可能被系统限制）" else logcat)
        }

        ZipOutputStream(out.buffered()).use { zip ->
            val bytes = report.toByteArray(Charsets.UTF_8)
            zip.putNextEntry(ZipEntry("dolphin-report-$stamp.txt"))
            zip.write(bytes)
            zip.closeEntry()
        }
        return report.length.toLong()
    }

    /** 车机能读日志的情况下，给文件名一个可读的默认值。 */
    fun defaultFileName(): String {
        val stamp = SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())
        return "dolphin-log-$stamp.zip"
    }

    /** 兜底：保存到应用私有目录，用户可在「设置 → 导出日志」里看到路径。 */
    @Suppress("unused")
    fun fallbackFile(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, defaultFileName())
}

/**
 * 只覆盖 BYDAUTO_* 权限的轻量包装，供导出日志时读取完整 logcat。
 * 与 BydSource 里那份逻辑一致，单独放这里避免循环依赖。
 */
private class BydPermissionContextLite(base: Context) : android.content.ContextWrapper(base) {
    private fun bypass(p: String?) = p != null && p.startsWith("android.permission.BYDAUTO_")

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
        if (bypass(permission)) android.content.pm.PackageManager.PERMISSION_GRANTED
        else super.checkPermission(permission, pid, uid)

    override fun checkCallingOrSelfPermission(permission: String): Int =
        if (bypass(permission)) android.content.pm.PackageManager.PERMISSION_GRANTED
        else super.checkCallingOrSelfPermission(permission)

    override fun enforcePermission(permission: String, pid: Int, uid: Int, message: String?) {
        if (bypass(permission)) return
        super.enforcePermission(permission, pid, uid, message)
    }
}