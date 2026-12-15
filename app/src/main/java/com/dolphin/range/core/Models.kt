package com.dolphin.range.core

enum class SourceType(val label: String, val shortLabel: String) {
    DEMO("演示模式", "演示"),
    MANUAL("手动输入", "手动"),
    OBD("OBD 蓝牙", "OBD"),
    BROADCAST("车机广播", "车机"),
    BYD("BYD 车机直读", "直读")
}

enum class Confidence(val label: String) {
    LOW("低置信度"),
    MEDIUM("中置信度"),
    HIGH("高置信度")
}

data class AppSettings(
    val sourceType: SourceType = SourceType.DEMO,
    val capacityKwh: Float = 44.9f,
    val sohPct: Float = 100f,
    val reservePct: Float = 5f,
    val manualTempC: Float = 22f,
    val manualSoc: Float = 68f,
    val manualSpeed: Float = 50f,
    /**
     * 手动输入模式下的「本次行程」覆盖值（文本，留空表示按拖动实测）。
     * 车机上没有真车数据时，用来核对浮窗和行程页在长/短行程下的排版。
     */
    val manualTripKm: String = "",
    val manualTripKwh: String = "",
    val manualTripMin: String = "",
    val learningRate: Float = 0.6f,
    /** 是否在其他应用上层显示续航浮窗。 */
    val overlayEnabled: Boolean = false,
    /** 浮窗背景不透明度，1 为完全不透明。文字始终不透明，只调这一项。 */
    val overlayOpacity: Float = 0.8f,
    /** 浮窗用前台服务（带常驻通知）。false 为无通知后台模式。 */
    val overlayForeground: Boolean = true,
    /** 车机/手机重启后是否自动启动：浮窗开着就恢复浮窗，否则尝试打开主界面。 */
    val autoStartEnabled: Boolean = false,
    /** 低电量提醒：SOC 低于 15% 时发本地通知。 */
    val alertLowSocEnabled: Boolean = true,
    /** 电池温度提醒：低于 0°C 或高于 45°C 时发本地通知。 */
    val alertBatteryTempEnabled: Boolean = true,
    val obdAddress: String = "",
    val obdName: String = "",
    val obdSocPid: String = "015B",
    val obdSpeedPid: String = "010D",
    val obdTempPid: String = "015C",
    val obdPollMs: Int = 1000,
    val obdSocScale: String = "percent255"
) {
    val variantLabel: String
        get() = when {
            capacityKwh < 36f -> "301km · 30.7kWh"
            capacityKwh in 43f..46.5f -> "405km · 44.9kWh"
            else -> "自定义 · ${"%.1f".format(capacityKwh)}kWh"
        }

    /** 满电标称续航，用于「SOC × 满电续航」的稳定显示，不参与动态学习。 */
    val ratedFullKm: Float
        get() = when {
            capacityKwh < 36f -> 301f
            capacityKwh in 43f..46.5f -> 405f
            else -> (capacityKwh * 9.0f).coerceIn(120f, 800f)
        }
}

data class VehicleReading(
    val socPct: Float? = null,
    val carRangeKm: Float? = null,
    val speedKmh: Float? = null,
    val powerKw: Float? = null,
    val batteryTempC: Float? = null,
    val ambientTempC: Float? = null,
    /** 车机自己统计的平均电耗（Wh/km），BYD 直读取「近 50 km」。 */
    val carConsumptionWhKm: Float? = null,
    /**
     * 车机行程页的「耗电 kW·h」。
     * 注意：实车 logcat 证实 SDK 没有对应接口——getTotalElecConValue 是终身累计电量
     * （实测 6214.9 kWh），不能当本趟耗电用。所以这里只由 App 自己按里程 × 百公里电耗估算。
     */
    val carTripEnergyWh: Float? = null,
    /**
     * 车机终身累计耗电量（kWh），来自 getTotalElecConValue。
     * 它本身不是本趟耗电，但两次读数的差值就是车机电表口径的本趟耗电，
     * 比「容量 × SOC 整数百分比」细 4~5 倍。
     */
    val carTotalKwh: Float? = null,
    /** 车机 BMS 直接上报的电池剩余电量（kWh）。DiLink 5.0 验证过，3.0 需实车确认。 */
    val carRemainKwh: Float? = null,
    /** 车机上报的电池健康度（SOH，%）。 */
    val carSohPct: Int? = null,
    /** 车机上报的空调开关状态（只有车机能提供时才非空），仅用于显示。 */
    val hvacOn: Boolean? = null,
    /** 车机报告的充电功率（kW），仅 BYD 直读等能提供时非空。 */
    val chargePowerKw: Float? = null,
    /** 车机预计充满剩余分钟数。 */
    val chargeRemainMin: Int? = null,
    /** 充电枪是否连接。null 表示数据源未提供。 */
    val chargeGunConnected: Boolean? = null,
    /** 充电枪类型（交流慢充 / 直流快充），车机读不到时为 null。 */
    val chargeGunLabel: String? = null,
    /** 车机上报的充电电压（V）。 */
    val chargeVoltageV: Float? = null,
    /** 车机上报的充电电流（A，取绝对值）。 */
    val chargeCurrentA: Float? = null,
    /** 车机报告的对外放电功率（kW），只有确认有可靠来源时才非空。
     *  2021 海豚实测放电时充电/仪表功率 FID 全是无效值，暂时保持为空。 */
    val dischargePowerKw: Float? = null,
    /** 车机 BMS 的充电状态原值：
     *  0 就绪、1 充电中、2 充电结束、3 放电、4 终止、11 放电中（DiLink 3.0 实测）、15 未充电/放电。
     * 用来判断「真的在充电」以及比 SOC 更早发现充电结束。
     */
    val chargeBatteryState: Int? = null,
    /** 四轮胎压 kPa，顺序为左前、右前、左后、右后。null 表示数据源未提供。 */
    val tirePressureKpa: List<Int>? = null,
    val valid: Boolean = false,
    val status: String = "未连接",
    val source: SourceType = SourceType.DEMO,
    val timestampMs: Long = 0L
)

data class RangeSnapshot(
    val rangeKm: Float = 0f,
    val lowKm: Float = 0f,
    val highKm: Float = 0f,
    val socPct: Float = 0f,
    val ratedRangeKm: Float = 0f,
    val usableKwh: Float = 0f,
    /**
     * 电池里实际剩下的电量：容量 × SOH × SOC。
     * 不扣「保留电量」——保留电量只是不想开到 0% 的心理余量，
     * 属于续航口径，不代表电池里没这度电。
     */
    val remainingKwh: Float = 0f,
    val consumptionWhKm: Float = 0f,
    val powerKw: Float? = null,
    val speedKmh: Float = 0f,
    val ambientC: Float = 22f,
    val batteryC: Float? = null,
    val confidence: Confidence = Confidence.LOW,
    val uncertaintyPct: Float = 0f,
    val trend: List<Float> = emptyList(),
    val trendDeltaKm: Float = 0f,
    val timeRemainingMin: Int = 0,
    val updatedMs: Long = 0L
)

data class TripRecord(
    val id: Long,
    val startMs: Long,
    val endMs: Long,
    val distanceKm: Float,
    val energyWh: Float,
    val socStart: Float,
    val socEnd: Float,
    val avgSpeedKmh: Float,
    val tempC: Float,
    val source: SourceType,
    /** true 表示 energyWh 取自车机累计电表差值（车机口径），false 表示 App 用 SOC 估算。 */
    val energyFromCarMeter: Boolean = false
) {
    val consumptionWhKm: Float
        get() = if (distanceKm > 0.01f) energyWh / distanceKm else 0f
}

data class BtDeviceInfo(val name: String, val address: String)

/**
 * 充电过程中的一次采样：当时 SOC 和充电功率。
 * 曲线横轴是 SOC、纵轴是功率，只记录车机真实给出的功率，不补点。
 */
data class ChargeSample(
    val socPct: Float,
    val powerKw: Float,
    val atMs: Long
)

/**
 * 一次充电记录。充电中使用 [ongoing] = true，[endMs] 是最后一次更新时间。
 * 电量按「可用容量 × SOC 增量」估算，不读取充电桩电量。
 */
data class ChargeRecord(
    val id: Long,
    val startMs: Long,
    val endMs: Long,
    val startSoc: Float,
    val endSoc: Float,
    val energyKwh: Float,
    val peakPowerKw: Float?,
    val source: SourceType,
    val ongoing: Boolean = false,
    /** 充电功率对时间的积分（Wh），用来和「容量 × SOC 增量」对比，看充电损耗。 */
    val deliveredWh: Float = 0f,
    /** 充电过程采样（SOC + 功率），用来画充电曲线。 */
    val samples: List<ChargeSample> = emptyList()
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)

    val socAdded: Float
        get() = (endSoc - startSoc).coerceAtLeast(0f)

    /** 按电量 / 时长算出来的平均功率；少于 1 分钟不计算，避免除零和离谱值。 */
    val avgPowerKw: Float
        get() {
            val hours = durationMs / 3_600_000f
            return if (hours >= 1f / 60f && energyKwh > 0f) energyKwh / hours else 0f
        }
}

data class UiState(
    val ready: Boolean = false,
    val sourceType: SourceType = SourceType.DEMO,
    val sourceStatus: String = "正在启动…",
    val connected: Boolean = false,
    val rangeKm: Float = 0f,
    val lowKm: Float = 0f,
    val highKm: Float = 0f,
    val socPct: Float = 0f,
    val ratedRangeKm: Float = 0f,
    val carRangeKm: Float? = null,
    val usableKwh: Float = 0f,
    /** 电池里实际剩下的电量（容量 × SOH × SOC），不扣保留电量。 */
    val remainingKwh: Float = 0f,
    /** true 表示 [remainingKwh] 是车机 BMS 直接上报的值，而不是 App 用 SOC 算的。 */
    val remainingFromCar: Boolean = false,
    /** 车机上报的 SOH（%），读不到为 null。 */
    val carSohPct: Int? = null,
    val consumptionWhKm: Float = 0f,
    val tripConsumptionWhKm: Float = 0f,
    val carConsumptionWhKm: Float? = null,
    /** 车机终身累计电量（kWh），两次读数做差 = 车机电表口径的本趟耗电。 */
    val carTotalKwh: Float? = null,
    /** true 表示 [tripConsumptionWhKm] 来自车机累计电表做差，而不是 App 用 SOC 估算。 */
    val tripEnergyFromCar: Boolean = false,
    /** 车机统计的本趟累计耗电（Wh），用于和车机行程页「耗电 kW·h」对账。 */
    val carTripEnergyWh: Float? = null,
    val powerKw: Float? = null,
    val speedKmh: Float = 0f,
    val ambientC: Float = 22f,
    val batteryC: Float? = null,
    /** 车机上报的空调开关状态，读不到为 null。只用于显示，不参与电耗估算。 */
    val hvacOn: Boolean? = null,
    val chargePowerKw: Float? = null,
    /** 车机报告的对外放电功率（kW），暂时没有可靠来源，保持为空。 */
    val dischargePowerKw: Float? = null,
    val chargeRemainMin: Int? = null,
    val chargeGunConnected: Boolean? = null,
    val chargeGunLabel: String? = null,
    val chargeVoltageV: Float? = null,
    val chargeCurrentA: Float? = null,
    val chargeBatteryState: Int? = null,
    val tirePressureKpa: List<Int>? = null,
    val activeCharge: ChargeRecord? = null,
    val charges: List<ChargeRecord> = emptyList(),
    val confidence: Confidence = Confidence.LOW,
    val uncertaintyPct: Float = 0f,
    val trend: List<Float> = emptyList(),
    val trendDeltaKm: Float = 0f,
    val timeRemainingMin: Int = 0,
    val tripDistanceKm: Float = 0f,
    val tripEnergyWh: Float = 0f,
    val tripDurationMs: Long = 0L,
    val tripAvgSpeed: Float = 0f,
    val charging: Boolean = false,
    val learnedBaseWhKm: Float = 0f,
    val learnedKm: Float = 0f,
    val settings: AppSettings = AppSettings(),
    val trips: List<TripRecord> = emptyList(),
    /** 自上次充电结束以来的累计（只统计已保存行程；当前行程由 trip* 字段补充）。 */
    val sinceChargeKm: Float = 0f,
    val sinceChargeWh: Float = 0f,
    val sinceChargeSinceMs: Long = 0L,
    val obdPaired: List<BtDeviceInfo> = emptyList()
) {
    /** BMS 状态 3 或 11（DiLink 3.0 实测放电中）。 */
    val isDischarging: Boolean
        get() = chargeBatteryState == 3 || chargeBatteryState == 11
}
