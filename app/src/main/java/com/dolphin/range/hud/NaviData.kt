package com.dolphin.range.hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import com.dolphin.range.core.NavDebug

/**
 * 高德车机版导航数据（只读）。
 *
 * 高德在导航/巡航时通过标准广播 `AUTONAVI_STANDARD_BROADCAST_SEND` 发数据，
 * 其中 KEY_TYPE=10001 是导航信息主体：转向图标、距下一转向点距离、
 * 剩余总距离/时间、当前/下一道路名、限速、摄像头、目的地等。
 * 字段名来自 AmapAuto 标准广播协议（Navi-Link 等公开实现验证过）。
 */
data class NaviData(
    var icon: Int = -1,
    /** 归一化箭头：0 直行、1 左转、2 右转、3 掉头、4 靠左、5 靠右、6 左前方、7 右前方。 */
    var arrow: Int = 0,
    /** 1 导航中、0 巡航（icon==0） */
    var naviType: Int = 0,
    var segRemainDistM: Int = 0,
    var routeRemainDistM: Int = 0,
    var routeAllDistM: Int = 0,
    var routeRemainTimeSec: Int = 0,
    var etaText: String = "",
    var curRoad: String = "",
    var nextRoad: String = "",
    var destName: String = "",
    var speedLimit: Int = 0,
    var cameraSpeed: Int = 0,
    var cameraDistM: Int = 0,
    /** 车头朝向角度 0–359（高德 CAR_DIRECTION），-1 未知。 */
    var carDirection: Int = -1,
    var lat: Double = 0.0,
    var lng: Double = 0.0,
    var isNight: Boolean = false,
    var updatedAtElapsedMs: Long = 0L
)

/** 高德广播解析器：在上一份数据上增量更新（广播是分多次发的，字段不全）。 */
object AmapNaviParser {

    const val KEY_TYPE_NAVI_INFO = 10001
    const val KEY_TYPE_DAY_NIGHT = 10019

    fun parse(bundle: Bundle, current: NaviData?): NaviData {
        val data = current?.copy() ?: NaviData()
        data.updatedAtElapsedMs = SystemClock.elapsedRealtime()
        when (bundle.getInt("KEY_TYPE", -1)) {
            KEY_TYPE_NAVI_INFO -> parseNaviInfo(bundle, data)
            KEY_TYPE_DAY_NIGHT -> data.isNight = bundle.getInt("EXTRA_STATE", -1) == 38
            else -> Unit // 红绿灯/车道线/TMC 本期 HUD 不用，只计数
        }
        return data
    }

    private fun parseNaviInfo(bundle: Bundle, data: NaviData) {
        var icon = bundle.getInt("NEW_ICON", -1)
        if (icon <= 0) icon = bundle.getInt("ICON", -1)
        data.icon = icon
        data.arrow = mapArrow(icon)
        data.naviType = if (icon != 0) 1 else 0

        bundle.getInt("LIMITED_SPEED", 0).takeIf { it > 0 }?.let { data.speedLimit = it }
        bundle.getString("CUR_ROAD_NAME")?.takeIf { it.isNotBlank() }?.let { data.curRoad = it }
        bundle.getString("NEXT_ROAD_NAME")?.takeIf { it.isNotBlank() }?.let { data.nextRoad = it }
        bundle.getInt("CAMERA_SPEED", 0).takeIf { it > 0 }?.let { data.cameraSpeed = it }
        bundle.getInt("CAMERA_DIST", 0).takeIf { it > 0 }?.let { data.cameraDistM = it }
        bundle.getInt("CAR_DIRECTION", -1).takeIf { it in 0..359 }?.let { data.carDirection = it }
        bundle.getDouble("LAT", 0.0).takeIf { it != 0.0 }?.let { data.lat = it }
        bundle.getDouble("LNG", 0.0).takeIf { it != 0.0 }?.let { data.lng = it }

        if (icon == 0) return // 巡航模式：上面这些基础字段就是全部

        bundle.getString("SEG_REMAIN_DIS_AUTO")?.let {
            parseDistanceMeters(it).takeIf { v -> v > 0 }?.let { v -> data.segRemainDistM = v }
        }
        val routeRemain = bundle.getInt("ROUTE_REMAIN_DIS", -1)
        if (routeRemain > 0) {
            data.routeRemainDistM = routeRemain
        } else {
            bundle.getString("ROUTE_REMAIN_DIS_AUTO")?.let {
                parseDistanceMeters(it).takeIf { v -> v > 0 }?.let { v -> data.routeRemainDistM = v }
            }
        }
        bundle.getInt("ROUTE_ALL_DIS", 0).takeIf { it > 0 }?.let { data.routeAllDistM = it }
        bundle.getString("ROUTE_REMAIN_TIME_AUTO")?.let {
            parseRemainSeconds(it).takeIf { v -> v > 0 }?.let { v -> data.routeRemainTimeSec = v }
        }
        bundle.getString("ETA_TEXT")?.takeIf { it.isNotBlank() }?.let { data.etaText = it }
        bundle.getString("endPOIName")?.takeIf { it.isNotBlank() }?.let { data.destName = it }
    }

    /** 高德转向图标编号 → 归一化箭头（图标按方向连续编排，见公开协议实现）。 */
    private fun mapArrow(icon: Int): Int = when (icon) {
        in 1..8 -> 4    // 靠左
        in 9..16 -> 5   // 靠右
        in 17..25 -> 1  // 左转
        in 26..34 -> 2  // 右转
        in 35..42 -> 6  // 左前方
        in 43..50 -> 7  // 右前方
        in 51..58 -> 3  // 掉头
        else -> 0       // 直行（含 icon==0 巡航）
    }

    private fun parseDistanceMeters(text: String): Int {
        val trimmed = text.trim()
        return try {
            when {
                trimmed.endsWith("公里") ->
                    (trimmed.removeSuffix("公里").toDouble() * 1000).toInt()
                trimmed.endsWith("千米") ->
                    (trimmed.removeSuffix("千米").toDouble() * 1000).toInt()
                trimmed.endsWith("米") -> trimmed.removeSuffix("米").toIntOrNull() ?: 0
                trimmed.endsWith("km") ->
                    (trimmed.removeSuffix("km").toDouble() * 1000).toInt()
                else -> trimmed.toDoubleOrNull()?.toInt() ?: 0
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun parseRemainSeconds(text: String): Int {
        val trimmed = text.trim()
        return try {
            when {
                trimmed.contains("小时") || trimmed.contains("时") -> {
                    val parts = trimmed.split("小时", "时")
                    val hours = parts[0].toIntOrNull() ?: 0
                    val minutes = parts.getOrNull(1)
                        ?.removeSuffix("分钟")?.removeSuffix("分")?.trim()?.toIntOrNull() ?: 0
                    hours * 3600 + minutes * 60
                }
                trimmed.endsWith("分钟") -> (trimmed.removeSuffix("分钟").toIntOrNull() ?: 0) * 60
                trimmed.endsWith("分") -> (trimmed.removeSuffix("分").toIntOrNull() ?: 0) * 60
                trimmed.endsWith("秒") -> trimmed.removeSuffix("秒").toIntOrNull() ?: 0
                else -> trimmed.toIntOrNull() ?: 0
            }
        } catch (_: Exception) {
            0
        }
    }
}

/** 最新一份导航数据的持有者（广播线程写、HUD 发送协程读）。 */
object AmapNaviState {
    @Volatile
    var current: NaviData? = null
        private set

    fun update(bundle: Bundle): NaviData {
        val updated = AmapNaviParser.parse(bundle, current)
        current = updated
        return updated
    }
}

/**
 * 监听高德标准导航广播。只读，不回发、不控制高德。
 * 注册为 EXPORTED 是因为广播来自高德进程；本应用 targetSdk 较高，
 * Android 13+ 必须显式声明，老系统走普通注册。
 */
class AmapNaviReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ACTION_SEND) return
        val bundle = intent.extras ?: return
        // 忽略某些中转器回放的模拟广播，避免自己转发的再绕回来。
        if (bundle.getBoolean("__SIMULATED_BY_AUTONAVI_TEST_PROXY__", false)) return

        val keyType = bundle.getInt("KEY_TYPE", -1)
        NavDebug.noteKeyType(keyType)
        val data = AmapNaviState.update(bundle)

        if (NavDebug.shouldLogRaw(keyType)) {
            val dump = bundle.keySet().joinToString("；") { key ->
                "$key=${bundle.get(key)?.toString()?.take(160)}"
            }
            NavDebug.log("nav-raw", "KEY_TYPE=$keyType $dump")
        } else if (keyType == AmapNaviParser.KEY_TYPE_NAVI_INFO && NavDebug.isProbing()) {
            NavDebug.log(
                "nav",
                "icon=${data.icon} arrow=${data.arrow} seg=${data.segRemainDistM}m " +
                    "remain=${data.routeRemainDistM}m eta=${data.etaText} " +
                    "cur=${data.curRoad} next=${data.nextRoad} limit=${data.speedLimit} " +
                    "heading=${data.carDirection} " +
                    "cam=${data.cameraSpeed}@${data.cameraDistM}m dest=${data.destName}"
            )
        }
        callback?.invoke(data)
    }

    companion object {
        const val ACTION_SEND = "AUTONAVI_STANDARD_BROADCAST_SEND"

        @Volatile
        var callback: ((NaviData) -> Unit)? = null

        private var instance: AmapNaviReceiver? = null

        fun register(context: Context) {
            synchronized(this) {
                if (instance != null) return
                val receiver = AmapNaviReceiver()
                val filter = IntentFilter(ACTION_SEND)
                val registered = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        @Suppress("UnspecifiedRegisterReceiverFlag")
                        context.registerReceiver(receiver, filter)
                    }
                    true
                }.getOrDefault(false)
                if (registered) instance = receiver
            }
        }
    }
}
