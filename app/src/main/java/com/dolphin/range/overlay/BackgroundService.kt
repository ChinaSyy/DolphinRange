package com.dolphin.range.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * 「无通知」后台模式用来撑住进程的粘性服务。
 *
 * 悬浮窗本身由 [OverlayService] 绘制；这里只用系统服务把进程留在后台，
 * 服务启动后立刻移除临时通知，界面上看不到任何内容。
 */
class BackgroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被 startForegroundService 拉起时必须先调用 startForeground，再移除通知。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { startForeground(BackgroundNotifications.id, BackgroundNotifications.build(this)) }
            removeForeground()
        }
        val snapshot = OverlaySettingsStore.load(this)
        if (!snapshot.enabled || snapshot.foreground) {
            // 用户切回普通模式或关了浮窗，这个服务没有必要继续。
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun removeForeground() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        fun ensure(context: Context) {
            val intent = Intent(context, BackgroundService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, BackgroundService::class.java)) }
        }
    }
}