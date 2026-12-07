package com.dolphin.range.core

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「蓝牙共享网络」调试记录。
 *
 * 车机上没法连着 adb，所以把关键步骤写进本应用私有目录的一份小日志：
 * - 调用了哪些 Action / Component，结果是成功还是失败；
 * - 共享助手看到的前台设置页（包名、页面类名、页面上出现的文字）；
 * - 找到开关没有、点没点动。
 *
 * 只在用户点「打开」或「记录 60 秒」时才写，平时不记录任何页面。
 * 内容随「导出诊断日志」一起打包，也可以单独清空。
 */
object TetherDebug {

    private const val FILE_NAME = "tether-debug.log"
    private const val MAX_BYTES = 96 * 1024
    private const val KEEP_LINES = 300

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun log(tag: String, message: String) {
        val ctx = appContext ?: return
        val line = "${stamp()} [$tag] $message"
        synchronized(this) {
            runCatching {
                val file = File(ctx.filesDir, FILE_NAME)
                if (file.exists() && file.length() > MAX_BYTES) trim(file)
                file.appendText(line + "\n", Charsets.UTF_8)
            }
        }
    }

    /** 导出诊断时调用；没有记录就返回一句说明。 */
    fun snapshot(context: Context): String {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return "（还没有记录。点「打开」或「记录 60 秒」后再导出）"
        return runCatching { file.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.ifBlank { "（还没有记录）" }
            ?: "（读取失败）"
    }

    fun clear(context: Context) {
        synchronized(this) {
            runCatching { File(context.filesDir, FILE_NAME).delete() }
        }
    }

    private fun trim(file: File) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        val kept = lines.takeLast(KEEP_LINES)
        file.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    private fun stamp(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())

    // ---- 「使用情况访问」：拿到系统设置的页面类名 ----

    /** 是否已获得「使用情况访问」；没有时只能看到包名，看不到页面类名。 */
    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
        }.getOrNull() ?: return false
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * 最近一段时间里被打开过的设置页（包名/类名 + 时间）。
     * 车机上手动点一遍「蓝牙共享网络」，这里就能看到系统究竟拉起哪个页面。
     */
    fun recentPages(context: Context, minutes: Int = 20): String {
        if (!hasUsageAccess(context)) {
            return "（未授权「使用情况访问」，只能看页面文字，看不到页面类名）"
        }
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return "（系统没有 UsageStatsManager）"
            val end = System.currentTimeMillis()
            val begin = end - minutes * 60_000L
            val events = usm.queryEvents(begin, end) ?: return "（没有事件）"
            val event = UsageEvents.Event()
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            val lines = mutableListOf<String>()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                // 1 = MOVE_TO_FOREGROUND（旧名）/ ACTIVITY_RESUMED（新名）
                if (event.eventType != 1) continue
                val pkg = event.packageName ?: continue
                if (!pkg.contains("settings", ignoreCase = true)) continue
                val cls = event.className ?: continue
                lines += "${fmt.format(Date(event.timeStamp))} $pkg/$cls"
            }
            // 只留最后一段，并合并连续重复项，避免同一个页面刷屏。
            lines.distinct().takeLast(30).joinToString("\n")
                .ifBlank { "（最近 $minutes 分钟没有打开过系统设置页）" }
        }.getOrElse { "（读取失败：${it.message}）" }
    }
}
