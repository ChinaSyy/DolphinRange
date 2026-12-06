package com.dolphin.range.data

import com.dolphin.range.core.AppSettings
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 手动数据源：用户在首页拖动 SOC / 车速 / 车外温度。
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
        valid = true,
        status = "手动输入 · 可在首页调整",
        source = SourceType.MANUAL,
        timestampMs = System.currentTimeMillis()
    )
}
