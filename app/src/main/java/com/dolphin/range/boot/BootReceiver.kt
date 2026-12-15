package com.dolphin.range.boot

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.dolphin.range.MainActivity
import com.dolphin.range.core.SettingsStore
import com.dolphin.range.overlay.OverlayService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 随车自启。
 *
 * 车机重启/上电后：
 *  - 浮窗已开启且有悬浮窗权限：直接在后台恢复浮窗，不打断导航，也不打开主界面；
 *  - 否则尝试打开主界面。
 *  - 覆盖安装（系统或 App 内更新）后同样恢复浮窗，避免升级完浮窗就没了。
 *  - 开机 1 分钟后再自检一次：车机在启动阶段常把后台服务清掉，这一次能把浮窗补回来。
 *
 * 接收器默认在 Manifest 里关闭，只有设置里打开「随车自启」时才会启用，
 * 避免用户没开这个功能也被系统拉起来。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val appContext = context.applicationContext
        val settings = SettingsStore(appContext).load()
        val canShow = OverlayService.canShow(appContext)
        BootLog.record(
            appContext,
            "收到 ${shortName(action)}：自启=${settings.autoStartEnabled} " +
                "浮窗=${settings.overlayEnabled} 悬浮窗权限=$canShow"
        )

        when (action) {
            ACTION_RETRY -> {
                if (!settings.autoStartEnabled || !settings.overlayEnabled) return
                if (!canShow) return
                val started = OverlayService.start(appContext)
                BootLog.record(appContext, "开机自检补启浮窗：${result(started)}")
                return
            }

            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // 升级覆盖安装会杀掉进程，浮窗随之消失；这里自动恢复，和「自启」开关无关。
                if (settings.overlayEnabled && canShow) {
                    val started = OverlayService.start(appContext)
                    BootLog.record(appContext, "覆盖安装后恢复浮窗：${result(started)}")
                }
                return
            }
        }

        if (!settings.autoStartEnabled) return

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                if (settings.overlayEnabled && canShow) {
                    // 开机后系统还没就绪，等几秒再挂悬浮窗；只起服务，不打开主界面。
                    delay(BOOT_DELAY_MS)
                    val started = OverlayService.start(appContext)
                    BootLog.record(appContext, "开机恢复浮窗：${result(started)}")
                    // 车机启动阶段可能顺手把后台服务清掉，1 分钟后再确认一次。
                    scheduleRetry(appContext)
                    return@launch
                }

                BootLog.record(appContext, "没有浮窗权限或浮窗未开启，改为打开主界面")
                val launch = Intent(appContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                // Android 10+ 可能拦截后台启动 Activity；失败时保持安静，
                // 用户仍可从桌面图标打开，浮窗则优先走上面的「无通知后台」路径。
                withContext(Dispatchers.Main) {
                    runCatching { appContext.startActivity(launch) }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun scheduleRetry(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, BootReceiver::class.java).setAction(ACTION_RETRY)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getBroadcast(context, RETRY_REQUEST_CODE, intent, flags)
        val at = System.currentTimeMillis() + RETRY_DELAY_MS
        runCatching {
            // 用 allow-while-idle，免得车机刚启动就进浅睡把这次自检拖到很久以后。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    private fun shortName(action: String): String = when (action) {
        Intent.ACTION_BOOT_COMPLETED -> "BOOT_COMPLETED"
        ACTION_QUICKBOOT -> "QUICKBOOT_POWERON"
        ACTION_RETRY -> "开机自检"
        Intent.ACTION_MY_PACKAGE_REPLACED -> "MY_PACKAGE_REPLACED"
        else -> action
    }

    private fun result(started: Boolean): String = if (started) "已启动" else "启动失败"

    companion object {
        private const val ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
        private const val ACTION_RETRY = "com.dolphin.range.boot.RETRY"
        private const val BOOT_DELAY_MS = 4_000L
        private const val RETRY_DELAY_MS = 60_000L
        private const val RETRY_REQUEST_CODE = 4221

        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT,
            ACTION_RETRY,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )

        /** 按设置启用/禁用接收器，禁用后车机重启不会拉起本应用。 */
        fun setEnabled(context: Context, enabled: Boolean) {
            val component = ComponentName(context, BootReceiver::class.java)
            val state = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    component,
                    state,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
