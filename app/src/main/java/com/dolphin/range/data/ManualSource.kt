package com.dolphin.range.data

import com.dolphin.range.core.AppSettings
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 手动数据源：用户在首页拖动 SOC / 车速 / 温度 / 空调功率。
 */
class ManualSource(initial: AppSettings) : VehicleSource {
    override val type = SourceType.MANUAL

    private val _reading = MutableStateFlow(build(initial))
    override val reading: StateFlow<VehicleReading> = _reading.asStateFlow()

    fun refresh(settings: AppSettings) {
        _reading.value = build(settings)
    }

    override fun start() = Unit
    override fun stop() = Unit

    private fun build(s: AppSettings) = VehicleReading(
        socPct = s.manualSoc,
        speedKmh = s.manualSpeed,
        powerKw = null,
        ambientTempC = s.manualTempC,
        cabinTempC = s.manualTempC,
        hvacKw = if (s.hvacOn) s.manualHvacKw else 0f,
        hvacOn = s.hvacOn,
        valid = true,
        status = "手动输入 · 可在首页调整",
        source = SourceType.MANUAL,
        timestampMs = System.currentTimeMillis()
    )
}
