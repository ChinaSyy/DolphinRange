package com.dolphin.range.core

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 高德导航广播探测日志，与 [TetherDebug] 同款做法：
 * 只有点「记录高德导航广播 60 秒」后的 60 秒窗口内才写原始广播字段，
 * 平时只累加各 KEY_TYPE 的计数（内存里，用于诊断时确认接收器在工作）。
 * 内容随诊断日志一起导出。
 */
object NavDebug {

    private const val FILE_NAME = "nav-debug.log"
    private const val MAX_BYTES = 96 * 1024
    private const val KEEP_LINES = 300
    private const val RAW_PER_TYPE = 3

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var probeUntilElapsedMs = 0L

    private val counts = mutableMapOf<Int, Int>()
    private val rawLogged = mutableMapOf<Int, Int>()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun startProbe() {
        probeUntilElapsedMs = SystemClock.elapsedRealtime() + 60_000L
        synchronized(this) { rawLogged.clear() }
        log("probe", "开始记录 60 秒高德导航广播（原始字段）")
    }

    fun isProbing(): Boolean = SystemClock.elapsedRealtime() < probeUntilElapsedMs

    /** 每次收到高德广播都计数；不在探测窗口时也计数，方便诊断确认接收器活着。 */
    fun noteKeyType(keyType: Int) {
        synchronized(this) {
            counts[keyType] = (counts[keyType] ?: 0) + 1
        }
    }

    /** 探测窗口内每种 KEY_TYPE 只 dump 前几条原始字段，避免刷屏。 */
    fun shouldLogRaw(keyType: Int): Boolean {
        if (!isProbing()) return false
        synchronized(this) {
            val used = rawLogged[keyType] ?: 0
            if (used >= RAW_PER_TYPE) return false
            rawLogged[keyType] = used + 1
            return true
        }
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

    fun countersText(): String = synchronized(this) {
        if (counts.isEmpty()) {
            "（进程启动以来还没收到过高德导航广播）"
        } else {
            counts.entries.sortedBy { it.key }
                .joinToString("，") { "KEY_TYPE=${it.key}×${it.value}" }
        }
    }

    fun snapshot(context: Context): String {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) {
            return "（还没有记录。设置 → 手机 HUD 里点「记录高德导航广播 60 秒」后开始一次导航再导出）"
        }
        return runCatching { file.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.ifBlank { "（还没有记录）" }
            ?: "（读取失败）"
    }

    private fun trim(file: File) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        val kept = lines.takeLast(KEEP_LINES)
        file.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    private fun stamp(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}
