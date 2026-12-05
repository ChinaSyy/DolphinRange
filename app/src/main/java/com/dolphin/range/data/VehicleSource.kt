package com.dolphin.range.data

import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.flow.StateFlow

interface VehicleSource {
    val type: SourceType
    val reading: StateFlow<VehicleReading>
    fun start()
    fun stop()
}
