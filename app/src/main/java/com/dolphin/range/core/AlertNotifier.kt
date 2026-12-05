package com.dolphin.range.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dolphin.range.MainActivity
import com.dolphin.range.R

/**
 * 本地提醒：低电量、电池温度异常。
 *
 * 全部在本机计算和展示，不联网、不上传。同一类提醒 30 分钟内不重复，
 * 以免行驶中反复弹通知。
 */
class AlertNotifier(private val context: Context) {
    private val manager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val lastSent = HashMap<Int, Long>()

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "续航与电池提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "低电量、电池温度异常提醒"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun lowSoc(soc: Int) {
        send(
            id = ID_LOW_SOC,
            title = "电量偏低",
            text = "剩余电量 $soc%，建议尽快充电。"
        )
    }

    fun batteryTemp(tempC: Int) {
        if (tempC >= TEMP_HIGH_C) {
            send(
                id = ID_TEMP_HIGH,
                title = "电池温度偏高",
                text = "电池温度 ${tempC}°C，建议停车散热或暂缓快充。"
            )
        } else if (tempC <= TEMP_LOW_C) {
            send(
                id = ID_TEMP_LOW,
                title = "电池温度偏低",
                text = "电池温度 ${tempC}°C，续航和充电功率可能下降。"
            )
        }
    }

    private fun send(id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val now = System.currentTimeMillis()
        val last = lastSent[id] ?: 0L
        if (now - last < COOLDOWN_MS) return
        lastSent[id] = now

        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    companion object {
        private const val CHANNEL_ID = "dolphin_alerts"
        private const val ID_LOW_SOC = 2101
        private const val ID_TEMP_HIGH = 2102
        private const val ID_TEMP_LOW = 2103
        private const val COOLDOWN_MS = 30 * 60_000L

        const val LOW_SOC_PCT = 15f
        const val TEMP_HIGH_C = 45
        const val TEMP_LOW_C = 0
    }
}
