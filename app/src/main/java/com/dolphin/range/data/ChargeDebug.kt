package com.dolphin.range.data

/**
 * 最近一次 BYD 直读里充电相关字段的原始返回值，只用于诊断导出。
 * 放在内存里，不落盘、不联网。
 */
object ChargeDebug {
    @Volatile
    var text: String = ""
        private set

    fun set(value: String) {
        text = value
    }
}
