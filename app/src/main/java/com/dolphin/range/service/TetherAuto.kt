package com.dolphin.range.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.dolphin.range.core.TetherDebug

/**
 * 「蓝牙共享网络」自动打开的请求状态。
 *
 * App 点「打开」时调用 [request]，随后跳到系统设置页；
 * [TetherAccessibilityService] 在请求窗口内找到开关就点一下，然后调用 [finish] 记录结果。
 * 回到 App 时用 [consumeResult] 取一次消息做提示。
 *
 * 请求状态落盘到 SharedPreferences：车机内存紧张时进程可能被杀，
 * 无障碍服务重启后还能接着完成这次请求，而不是静默失效。
 *
 * 不做常驻拦截：没有请求时无障碍服务什么都不做。
 */
object TetherAuto {

    /** 请求有效期：从点按钮算起 60 秒。 */
    private const val WINDOW_MS = 60_000L

    private const val PREF = "tether_auto"
    private const val KEY_REQUEST_AT = "request_at"
    private const val KEY_PROBE_ONLY = "probe_only"
    private const val KEY_RESULT = "result"
    private const val KEY_RESULT_OK = "result_ok"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /**
     * 开始一次请求。
     *
     * [probeOnly] 为 true 时只记录看到的前台设置页，不点任何东西，
     * 用来让用户在车机上手动打开一次蓝牙共享，事后从诊断日志里看究竟是哪个页面。
     */
    fun request(context: Context, probeOnly: Boolean = false) {
        prefs(context).edit()
            .putLong(KEY_REQUEST_AT, SystemClock.elapsedRealtime())
            .putBoolean(KEY_PROBE_ONLY, probeOnly)
            .remove(KEY_RESULT)
            .remove(KEY_RESULT_OK)
            .apply()
        TetherDebug.log(
            "request",
            if (probeOnly) "开始记录 60 秒（只记录，不点击）" else "开始自动打开蓝牙共享"
        )
    }

    /** 本次请求是不是「只记录不点击」。 */
    fun isProbeOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROBE_ONLY, false)

    fun cancel(context: Context) {
        prefs(context).edit().remove(KEY_REQUEST_AT).apply()
    }

    private fun requestAt(context: Context): Long =
        prefs(context).getLong(KEY_REQUEST_AT, 0L)

    /** 当前是否还有未完成的请求。 */
    fun isRequested(context: Context): Boolean {
        val at = requestAt(context)
        return at > 0L && SystemClock.elapsedRealtime() - at <= WINDOW_MS
    }

    /** 本次请求已过去的毫秒数；没有请求时返回 Long.MAX_VALUE。 */
    fun elapsedMs(context: Context): Long {
        val at = requestAt(context)
        return if (at == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - at
    }

    /** 请求开始的时间戳，用来让服务在换新请求时重置内部计数。 */
    fun requestStamp(context: Context): Long = requestAt(context)

    /** 服务调用：结束本次请求并留下一条给界面看的消息。 */
    fun finish(context: Context, message: String, ok: Boolean) {
        prefs(context).edit()
            .remove(KEY_REQUEST_AT)
            .remove(KEY_PROBE_ONLY)
            .putString(KEY_RESULT, message)
            .putBoolean(KEY_RESULT_OK, ok)
            .apply()
        TetherDebug.log("result", "$message（ok=$ok）")
    }

    /** 回到 App 时取一次结果；没有就返回 null。 */
    fun consumeResult(context: Context): Pair<String, Boolean>? {
        val p = prefs(context)
        val message = p.getString(KEY_RESULT, null) ?: return null
        val ok = p.getBoolean(KEY_RESULT_OK, false)
        p.edit().remove(KEY_RESULT).remove(KEY_RESULT_OK).apply()
        return message to ok
    }

    /** 无障碍服务是否已在系统里启用。 */
    fun isEnabled(context: Context): Boolean {
        val flat = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull() ?: return false
        if (flat.isBlank()) return false

        val full = ComponentName(context, TetherAccessibilityService::class.java)
            .flattenToString()
        val short = ComponentName(context, TetherAccessibilityService::class.java)
            .flattenToShortString()
        return flat.split(':').any {
            it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true)
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
