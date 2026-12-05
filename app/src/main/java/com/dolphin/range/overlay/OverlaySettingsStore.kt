package com.dolphin.range.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.dolphin.range.R
import com.dolphin.range.core.SettingsStore

/**
 * 跨进程共享的浮窗设置（`dolphin_overlay`）。
 *
 * [com.dolphin.range.core.AppCore] 在主进程里管理 SharedPreferences；
 * 后台服务可能独立于主进程被系统拉起，读不到 AppCore 的最新内存状态，
 * 所以这里用同一份 prefs 做一份镜像，保证两边看到的都是最新值。
 */
object OverlaySettingsStore {
    private const val PREFS_NAME = "dolphin_overlay"
    private const val KEY_ENABLED = "overlay_enabled"
    private const val KEY_OPACITY = "overlay_opacity"
    private const val KEY_FOREGROUND = "overlay_foreground"

    data class Snapshot(
        val enabled: Boolean,
        val opacity: Float,
        val foreground: Boolean
    )

    fun load(context: Context): Snapshot {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaults = SettingsStore(context).load()
        return Snapshot(
            enabled = prefs.getBoolean(KEY_ENABLED, defaults.overlayEnabled),
            opacity = prefs.getFloat(KEY_OPACITY, defaults.overlayOpacity).coerceIn(0f, 1f),
            foreground = prefs.getBoolean(KEY_FOREGROUND, defaults.overlayForeground)
        )
    }

    fun mirror(context: Context, enabled: Boolean, opacity: Float, foreground: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putFloat(KEY_OPACITY, opacity)
            .putBoolean(KEY_FOREGROUND, foreground)
            .apply()
    }
}

/** 后台保活服务的通知：最低优先级，启动后立即移除。 */
internal object BackgroundNotifications {
    private const val CHANNEL_ID = "dolphin_overlay_bg"
    private const val NOTIFICATION_ID = 4211

    fun channel(context: Context): String {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.notificationChannels?.any { it.id == CHANNEL_ID } != true) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "后台运行",
                        NotificationManager.IMPORTANCE_MIN
                    ).apply {
                        description = "无通知模式下维持浮窗的后台服务"
                        setShowBadge(false)
                    }
                )
            }
        }
        return CHANNEL_ID
    }

    fun build(context: Context): Notification = NotificationCompat.Builder(context, channel(context))
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("海豚续航")
        .setContentText("后台运行中")
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .build()

    val id: Int get() = NOTIFICATION_ID
}