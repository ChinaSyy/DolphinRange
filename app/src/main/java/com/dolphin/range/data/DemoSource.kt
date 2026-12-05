package com.dolphin.range.data

import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.sin

/**
 * 演示数据源：模拟城市 + 高速混合工况，用于无车辆数据时体验和验证算法。
 */
class DemoSource(private val capacityKwh: () -> Float) : VehicleSource {
    override val type = SourceType.DEMO

    private val _reading = MutableStateFlow(
        VehicleReading(
            socPct = 72f,
            speedKmh = 32f,
            powerKw = 1.6f,
            batteryTempC = 24f,
            ambientTempC = 16f,
            cabinTempC = 22f,
            hvacKw = 0.5f,
            valid = true,
            status = "演示数据 · 城市/高速循环",
            source = SourceType.DEMO
        )
    )
    override val reading: StateFlow<VehicleReading> = _reading.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var lastNs = 0L

    @Volatile private var soc = 72f
    @Volatile private var speed = 32f
    @Volatile private var elapsed = 20f
    @Volatile private var batteryTemp = 24f
    @Volatile private var lastPower = 1.6f

    override fun start() {
        if (job != null) return
        lastNs = System.nanoTime()
        job = scope.launch {
            while (isActive) {
                val now = System.nanoTime()
                val dt = ((now - lastNs) / 1_000_000_000.0).toFloat().coerceIn(0.05f, 2f)
                lastNs = now
                tick(dt)
                delay(500)
            }
        }
    }

    override fun stop() {
        job?.cancel()
        job = null
    }

    fun reset() {
        soc = 72f
        speed = 32f
        elapsed = 20f
        batteryTemp = 24f
        lastPower = 1.6f
        lastNs = System.nanoTime()
        publish("演示数据 · 城市/高速循环")
    }

    private fun tick(dt: Float) {
        elapsed += dt
        val phase = elapsed % 240f
        val target = when {
            phase < 18f -> 0f
            phase < 70f -> 38f + 9f * sin(phase / 5f)
            phase < 100f -> 62f
            phase < 145f -> 92f + 8f * sin(phase / 9f)
            phase < 175f -> 55f
            phase < 210f -> 28f + 6f * sin(phase / 4f)
            else -> 0f
        }

        val maxUp = 1.8f * dt
        val maxDown = 3.2f * dt
        val dv = (target - speed).coerceIn(-maxDown, maxUp)
        speed += dv

        val accel = (dv / dt) / 3.6f
        val roadLoad = 1.2f + 0.02f * speed + 0.000012f * speed * speed * speed
        val accelPower = 1500f * accel * (speed / 3.6f) / 1000f
        val regen = if (accelPower < 0f) accelPower * 0.35f else accelPower
        val hvac = 0.5f + 0.08f * sin(elapsed / 37f)
        val power = (roadLoad + regen + hvac).coerceIn(-18f, 130f)
        lastPower = power

        val cap = max(capacityKwh(), 10f)
        soc = (soc - power * dt / 3600f / cap * 100f).coerceIn(6f, 96f)
        if (soc <= 6.2f) soc = 72f

        val targetTemp = 22f + power * 0.35f
        batteryTemp += (targetTemp - batteryTemp) * (dt / 45f).coerceIn(0f, 1f)

        val status = when {
            speed < 1f -> "演示数据 · 车辆静止"
            speed > 70f -> "演示数据 · 高速工况"
            else -> "演示数据 · 城市工况"
        }
        publish(status)
    }

    private fun publish(status: String) {
        _reading.value = VehicleReading(
            socPct = soc,
            speedKmh = speed,
            powerKw = lastPower,
            batteryTempC = batteryTemp,
            ambientTempC = 16f,
            cabinTempC = 22f + 1.5f * sin(elapsed / 50f),
            hvacKw = 0.5f,
            valid = true,
            status = status,
            source = SourceType.DEMO,
            timestampMs = System.currentTimeMillis()
        )
    }
}
