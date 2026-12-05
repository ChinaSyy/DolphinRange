package com.dolphin.range.boot

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
 *
 * 接收器默认在 Manifest 里关闭，只有设置里打开「随车自启」时才会启用，
 * 避免用户没开这个功能也被系统拉起来。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != ACTION_QUICKBOOT) return

        val appContext = context.applicationContext
        val settings = SettingsStore(appContext).load()
        if (!settings.autoStartEnabled) return

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                if (settings.overlayEnabled && OverlayService.canShow(appContext)) {
                    // 开机后系统还没就绪，等几秒再挂悬浮窗；只起服务，不打开主界面。
                    delay(BOOT_DELAY_MS)
                    OverlayService.start(appContext)
                    return@launch
                }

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

    companion object {
        private const val ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
        private const val BOOT_DELAY_MS = 4_000L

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