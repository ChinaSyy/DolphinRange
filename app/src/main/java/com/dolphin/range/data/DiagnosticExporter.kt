package com.dolphin.range.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.dolphin.range.core.NavDebug
import com.dolphin.range.core.TetherDebug
import com.dolphin.range.core.UiState
import com.dolphin.range.hud.AmapNaviState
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
        val systemState = runCatching { readSystemState(context) }.getOrDefault("")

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
            appendLine("== 充电 ==")
            appendLine("充电功率：${state.chargePowerKw}")
            appendLine("放电功率：${state.dischargePowerKw}")
            appendLine("剩余分钟：${state.chargeRemainMin}")
            appendLine("枪连接：${state.chargeGunConnected} / ${state.chargeGunLabel}")
            appendLine("充电电压：${state.chargeVoltageV} V")
            appendLine("充电电流：${state.chargeCurrentA} A")
            appendLine("BMS 状态：${state.chargeBatteryState}")
            if (ChargeDebug.text.isNotBlank()) {
                appendLine("-- 车机原始返回值 --")
                appendLine(ChargeDebug.text)
            } else {
                appendLine("（还没有 BYD 直读数据）")
            }
            appendLine()
            appendLine("== 系统状态（定位网络共享用）==")
            appendLine(if (systemState.isBlank()) "（系统状态读取失败或被限制）" else systemState)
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

    /**
     * 没有系统「另存为」界面的车机（部分 DiLink 没装 DocumentsUI）直接存到
     * 「下载/海豚续航日志/」，返回给人看的位置。
     */
    fun saveToDownloads(context: Context, state: UiState, name: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/$DIR/"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建下载文件")
            resolver.openOutputStream(uri)?.use { write(context, state, it) }
                ?: error("无法写入下载文件")
            return "下载/$DIR/$name"
        }
        // Android 9 及以下用应用自己的外部目录，不需要存储权限。
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
            DIR
        ).apply { mkdirs() }
        val target = File(dir, name)
        target.outputStream().use { write(context, state, it) }
        return target.absolutePath
    }

    /** 兜底：保存到应用私有目录，用户可在「设置 → 导出日志」里看到路径。 */
    @Suppress("unused")
    fun fallbackFile(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, defaultFileName())

    /**
     * 读系统 logcat。普通 App 只能读自己 uid 的日志，
     * 所以先试所有缓冲区，再按 uid，最后按本应用 tag 兜底。
     */
    private fun readLogcat(context: Context): String {
        fun tryExec(vararg cmd: String): String {
            val p = runCatching { Runtime.getRuntime().exec(cmd) }.getOrNull() ?: return ""
            return runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")
        }
        // -b all 把 main/system/crash 都带上：系统服务的共享网络日志通常在 system 缓冲区。
        val rich = tryExec("logcat", "-b", "all", "-d", "-v", "threadtime")
        if (rich.isNotBlank()) return rich
        val byUid = runCatching {
            tryExec(
                "logcat", "-b", "all", "-d", "-v", "threadtime",
                "--uid", android.os.Process.myUid().toString()
            )
        }.getOrDefault("")
        if (byUid.isNotBlank()) return byUid
        return tryExec("logcat", "-d", "-v", "threadtime", "-s", "DolphinRange:*")
    }

    /**
     * 网络共享相关的系统状态。
     * 车机上系统服务日志通常读不到，所以再抓一份 dumpsys / settings，
     * 至少能看出共享开关当前状态、系统版本和蓝牙服务状态。
     */
    private fun readSystemState(context: Context): String {
        fun execCap(command: String, maxChars: Int = 160_000): String {
            val p = runCatching {
                ProcessBuilder("sh", "-c", command)
                    .redirectErrorStream(true)
                    .start()
            }.getOrNull() ?: return ""
            val sb = StringBuilder()
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (sb.length + line.length + 1 > maxChars) {
                            sb.appendLine("…（已截断）")
                            break
                        }
                        sb.appendLine(line)
                    }
                }
            }
            runCatching { p.waitFor() }
            return sb.toString()
        }

        fun global(key: String): String = runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, key)
        }.getOrNull() ?: "(读不到)"

        /** 某个 Action 最终由哪个 Activity 承接；车机缺页面时这里会显示「(无)」。 */
        fun resolveAction(action: String): String = runCatching {
            context.packageManager.resolveActivity(Intent(action), 0)
                ?.activityInfo?.let { "${it.packageName}/${it.name}" }
        }.getOrNull() ?: "(无)"

        /** 系统设置的包名（车机可能不是 com.android.settings）。 */
        fun settingsPackageName(): String? = runCatching {
            context.packageManager
                .resolveActivity(Intent(android.provider.Settings.ACTION_SETTINGS), 0)
                ?.activityInfo?.packageName
        }.getOrNull()

        /** 设置包里名字带 Tether 的页面，用来判断车机有没有直达的共享页。 */
        fun tetherPages(pkg: String): List<String> = runCatching {
            context.packageManager
                .getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES)
                .activities.orEmpty()
                .map { it.name }
                .filter { it.contains("tether", ignoreCase = true) }
        }.getOrNull().orEmpty()

        val out = StringBuilder()
        out.appendLine("Android：${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        out.appendLine("产品：${Build.PRODUCT} · 指纹：${Build.FINGERPRINT}")
        out.appendLine("bluetooth_on=${global("bluetooth_on")}")
        out.appendLine("tether_dun_required=${global("tether_dun_required")}")
        out.appendLine("tether_enable=${global("tether_enable")}")
        out.appendLine("tethering_state=${global("tethering_state")}")
        out.appendLine()
        out.appendLine("---- 本应用被授予的相关权限 ----")
        for (perm in listOf(
            "android.permission.TETHER_PRIVILEGED",
            "android.permission.BLUETOOTH_PRIVILEGED",
            "android.permission.READ_LOGS",
            "android.permission.DUMP"
        )) {
            val granted = runCatching {
                context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            out.appendLine("$perm = $granted")
        }
        out.appendLine()
        out.appendLine("---- 网络共享设置入口 ----")
        out.appendLine("TETHER_SETTINGS=${resolveAction("android.settings.TETHER_SETTINGS")}")
        out.appendLine(
            "WIRELESS_SETTINGS=${resolveAction(android.provider.Settings.ACTION_WIRELESS_SETTINGS)}"
        )
        val settingsPkg = settingsPackageName()
        out.appendLine("设置包=${settingsPkg ?: "(解析不到)"}")
        if (settingsPkg != null) {
            val pages = tetherPages(settingsPkg)
            if (pages.isEmpty()) {
                out.appendLine("含 Tether 的页面：（没有）")
            } else {
                out.appendLine("含 Tether 的页面：")
                pages.forEach { out.appendLine("  $settingsPkg/$it") }
            }
        }
        out.appendLine()
        out.appendLine("---- 最近打开过的系统设置页（需「使用情况访问」）----")
        out.appendLine(TetherDebug.recentPages(context))
        out.appendLine()
        out.appendLine("---- 共享调试记录 ----")
        out.appendLine(TetherDebug.snapshot(context))
        out.appendLine()
        out.appendLine("---- 高德导航探测 ----")
        out.appendLine(navProbeInfo(context))
        out.appendLine()
        out.appendLine("---- 导航广播记录（探测窗口内）----")
        out.appendLine(NavDebug.snapshot(context))
        out.appendLine()
        out.appendLine("---- dumpsys tethering ----")
        out.appendLine(execCap("dumpsys tethering").ifBlank { "（被拒绝或没有输出）" })
        out.appendLine()
        out.appendLine("---- dumpsys bluetooth_manager ----")
        out.appendLine(execCap("dumpsys bluetooth_manager").ifBlank { "（被拒绝或没有输出）" })
        out.appendLine()
        out.appendLine("---- logcat system 缓冲区（最近 80 行）----")
        out.appendLine(
            execCap("logcat -b system -d -v threadtime | tail -n 80", 24_000)
                .ifBlank { "（不可读）" }
        )
        return out.toString()
    }

    /** 导航侧静态探测：高德是否安装、比亚迪导航 SDK 类是否存在、广播接收计数、最新一份导航数据。 */
    private fun navProbeInfo(context: Context): String {
        val out = StringBuilder()
        val pm = context.packageManager
        for ((pkg, label) in listOf(
            "com.autonavi.amapauto" to "高德地图车机版",
            "com.baidu.mapauto" to "百度地图车机版",
            "com.baidu.BaiduMap" to "百度地图"
        )) {
            val version = runCatching {
                pm.getPackageInfo(pkg, 0).versionName
            }.getOrNull()
            out.appendLine("$label ($pkg)：${version ?: "未安装"}")
        }
        val sdkCandidates = listOf(
            "android.hardware.bydauto.navigation.BYDAutoNavigationDevice",
            "android.hardware.bydauto.navi.BYDAutoNaviDevice",
            "android.hardware.bydauto.automotive.navigation.BYDAutoNavigationDevice"
        )
        out.appendLine(
            "比亚迪导航 SDK 类：" + sdkCandidates.joinToString("；") { candidate ->
                "$candidate=${runCatching { Class.forName(candidate); "有" }.getOrDefault("无")}"
            }
        )
        out.appendLine("高德广播接收计数（进程启动以来）：${NavDebug.countersText()}")
        val latest = AmapNaviState.current
        if (latest != null) {
            out.appendLine(
                "最新导航数据：icon=${latest.icon} arrow=${latest.arrow} seg=${latest.segRemainDistM}m " +
                    "remain=${latest.routeRemainDistM}m eta=${latest.etaText} " +
                    "cur=${latest.curRoad} next=${latest.nextRoad} limit=${latest.speedLimit} " +
                    "heading=${latest.carDirection} " +
                    "cam=${latest.cameraSpeed}@${latest.cameraDistM}m dest=${latest.destName}"
            )
        } else {
            out.appendLine("最新导航数据：（还没收到过，在高德里开始一次导航再导出）")
        }
        return out.toString().trim()
    }

    /** 无「另存为」界面时的落盘目录。 */
    private const val DIR = "海豚续航日志"
}
