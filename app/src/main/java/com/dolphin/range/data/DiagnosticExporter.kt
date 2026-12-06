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
 * 车机上没法跑 adb，所以这里把「logcat + 当前读数」打成一个 zip，
 * 用系统文件选择器存到 U 盘/下载目录。
 *
 * 注意：logcat 里可能含有其他应用的信息，导出后请自行确认再发出。
 */
object DiagnosticExporter {

    /** 读出日志并打包，返回写入的字节数；文件写入失败时抛异常。 */
    fun write(context: Context, state: UiState, out: java.io.OutputStream): Long {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val logcat = runCatching { readLogcat(context) }.getOrDefault("")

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
            appendLine("车外温度：${state.ambientC}")
            appendLine("电池温度：${state.batteryC}")
            appendLine("车速：${state.speedKmh}")
            appendLine("功率：${state.powerKw}")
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

    /**
     * 读系统 logcat。普通 App 只能读自己 uid 的日志，
     * 所以先试完整缓冲区，再按 uid，最后按本应用 tag 兜底。
     */
    private fun readLogcat(context: Context): String {
        fun tryExec(vararg cmd: String): String {
            val p = runCatching { Runtime.getRuntime().exec(cmd) }.getOrNull() ?: return ""
            return runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")
        }
        val rich = tryExec("logcat", "-d", "-v", "threadtime")
        if (rich.isNotBlank()) return rich
        val uid = runCatching { android.os.Process.myUid().toString() }.getOrNull()
        val byUid = if (uid != null) tryExec("logcat", "-d", "-v", "threadtime", "--uid", uid) else ""
        if (byUid.isNotBlank()) return byUid
        return tryExec("logcat", "-d", "-v", "threadtime", "-s", "DolphinRange:*")
    }
}
