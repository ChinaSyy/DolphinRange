package com.dolphin.range.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 车机广播数据源。
 *
 * 适用于后装安卓车机：车机自带 CAN 解码 App 可以把车辆数据以广播形式发出来。
 * 约定：
 *   action = com.dolphin.range.VEHICLE_DATA
 *   extras = soc(Float), speed(Float), power(Float), ambient(Float),
 *            cabin_temp(Float), car_consumption(Float), battery_temp(Float),
 *            hvac_kw(Float), hvac(Boolean)
 *   或者 extras = json(String)：{"soc":68,"speed":60,"power":8}
 *
 * 测试命令：
 * adb shell am broadcast -a com.dolphin.range.VEHICLE_DATA \
 *   --ef soc 68 --ef speed 60 --ef power 8 --ef ambient 18
 */
class BroadcastSource(private val context: Context) : VehicleSource {
    override val type = SourceType.BROADCAST

    private val _reading = MutableStateFlow(
        VehicleReading(
            source = SourceType.BROADCAST,
            status = "等待车机广播 · com.dolphin.range.VEHICLE_DATA",
            valid = false
        )
    )
    override val reading: StateFlow<VehicleReading> = _reading.asStateFlow()

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            val json = runCatching {
                intent.getStringExtra("json")?.let { JSONObject(it) }
            }.getOrNull()

            fun num(key: String, jsonKey: String = key): Float? {
                val fromIntent = when (val v = intent.extras?.get(key)) {
                    is Number -> v.toFloat()
                    is String -> v.toFloatOrNull()
                    else -> null
                }
                if (fromIntent != null) return fromIntent
                val v = json?.opt(jsonKey)
                return when (v) {
                    is Number -> v.toFloat()
                    is String -> v.toFloatOrNull()
                    else -> null
                }
            }

            val soc = num("soc")
            val speed = num("speed")
            if (soc == null && speed == null) return

            _reading.value = VehicleReading(
                socPct = soc?.coerceIn(0f, 100f),
                speedKmh = speed?.coerceIn(0f, 220f),
                powerKw = num("power"),
                ambientTempC = num("ambient") ?: num("temp"),
                cabinTempC = num("cabin_temp") ?: num("cabinTemp") ?: num("cabin"),
                carConsumptionWhKm = num("car_consumption") ?: num("carConsumption"),
                batteryTempC = num("battery_temp") ?: num("batteryTemp"),
                hvacKw = num("hvac_kw") ?: num("hvacKw"),
                hvacOn = when (val h = intent.extras?.get("hvac")) {
                    is Boolean -> h
                    is Number -> h.toInt() != 0
                    else -> null
                },
                valid = true,
                status = "车机广播 · 数据已接入",
                source = SourceType.BROADCAST,
                timestampMs = System.currentTimeMillis()
            )
        }
    }

    override fun start() {
        if (registered) return
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(ACTION),
                ContextCompat.RECEIVER_EXPORTED
            )
            registered = true
        }
        _reading.value = _reading.value.copy(
            status = "等待车机广播 · $ACTION",
            valid = _reading.value.socPct != null
        )
    }

    override fun stop() {
        if (registered) {
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
    }

    companion object {
        const val ACTION = "com.dolphin.range.VEHICLE_DATA"
    }
}
