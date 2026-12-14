package com.dolphin.range.data

/**
 * 最近一次 BYD 直读里充电相关字段的原始返回值，只用于诊断导出。
 * 放在内存里，不落盘、不联网。
 */
object ChargeDebug {
    @Volatile
    var text: String = ""
        private set

    /** 近 50km 电耗等车辆统计字段的原始返回值，浮窗长按提示和诊断日志都会读它。 */
    @Volatile
    var vehicle: String = ""
        private set

    fun set(value: String) {
        text = value
    }

    fun setVehicle(value: String) {
        vehicle = value
    }
}
