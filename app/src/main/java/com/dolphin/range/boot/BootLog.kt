package com.dolphin.range.boot

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 开机自启记录。
 *
 * 车机是否真的把 BOOT_COMPLETED 送到本应用、送到的时刻、当时自启/浮窗设置和悬浮窗权限，
 * 只有车机上才知道。这里把它们按时间记到 filesDir/boot.log，随诊断日志一起导出，
 * 下次「重启后浮窗没出来」时能直接看出是没收到广播，还是收到了但启动失败。
 *
 * 只写本机文件，不联网，不做任何上传。
 */
object BootLog {

    private const val FILE_NAME = "boot.log"
    private const val MAX_BYTES = 16 * 1024
    private const val KEEP_BYTES = 8 * 1024

    fun record(context: Context, message: String) {
        runCatching {
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            val file = File(context.filesDir, FILE_NAME)
            file.appendText("$stamp  $message\n")
            if (file.length() > MAX_BYTES) {
                // 只留最后一段，避免车机长期不清理把文件撑大。
                val keep = file.readText().takeLast(KEEP_BYTES)
                file.writeText(keep.substringAfter('\n', keep))
            }
        }
    }

    fun read(context: Context): String = runCatching {
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists()) file.readText() else ""
    }.getOrDefault("")
}
