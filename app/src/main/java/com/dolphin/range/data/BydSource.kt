package com.dolphin.range.data

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.reflect.Method
import java.util.Locale

/**
 * 比亚迪 DiLink 车机数据源。
 *
 * 原厂 DiLink 内部带有 `android.hardware.bydauto.*`，可以直接读到
 * SOC、表显续航、车速、瞬时电耗、电池温度和空调状态。SDK 的 typed getter
 * 会在客户端调用 `enforceCallingOrSelfPermission`，普通 App 没有
 * `BYDAUTO_*` 签名权限，所以这里用一个 [ContextWrapper] 放行这些权限，
 * 再通过反射调用车机 framework 里的真实实现。
 *
 * 注意：
 *  - 只读。绝不调用任何 set/控制接口。
 *  - 只有装到车机上才有这些类；在手机上会显示「未检测到 BYD 车机 SDK」。
 *  - 依赖未公开实现，不同 DiLink 版本可能需要调整。
 */
class BydSource(context: Context) : VehicleSource {
    override val type = SourceType.BYD

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var speedJob: Job? = null

    /** HUD 开启时以 50ms 只读车速，把延迟从全量轮询的 250ms 压到最低；不增加其他字段的读取频率。 */
    @Volatile
    private var fastSpeedEnabled = false

    private val _reading = MutableStateFlow(
        VehicleReading(
            source = SourceType.BYD,
            status = "正在连接 BYD 车机 SDK…",
            valid = false
        )
    )
    override val reading: StateFlow<VehicleReading> = _reading.asStateFlow()

    private var statistic: Any? = null
    private var speed: Any? = null
    private var ac: Any? = null
    private var engine: Any? = null
    private var charging: Any? = null
    private var tyre: Any? = null
    private var power: Any? = null
    private var instrument: Any? = null

    override fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                if (!isBound()) {
                    bind()
                    if (!isBound()) {
                        delay(RETRY_MS)
                        continue
                    }
                }
                val next = runCatching { readOnce() }.getOrElse { errorReading(it) }
                _reading.value = next
                delay(POLL_MS)
            }
        }
    }

    fun setFastSpeedEnabled(on: Boolean) {
        if (fastSpeedEnabled == on) return
        fastSpeedEnabled = on
        if (!on) {
            speedJob?.cancel()
            speedJob = null
            return
        }
        if (speedJob?.isActive == true) return
        speedJob = scope.launch {
            while (isActive && fastSpeedEnabled) {
                val device = speed
                if (device == null) {
                    delay(200L)
                    continue
                }
                val value = runCatching {
                    callDouble(device, "getCurrentSpeed")?.toFloat()
                }.getOrNull()?.takeIf { it in 0f..220f }
                if (value != null) {
                    val current = _reading.value
                    val old = current.speedKmh
                    if (old == null || kotlin.math.abs(value - old) >= 0.05f) {
                        _reading.value = current.copy(
                            speedKmh = value,
                            timestampMs = System.currentTimeMillis()
                        )
                    }
                }
                delay(FAST_SPEED_MS)
            }
        }
    }

    override fun stop() {
        job?.cancel()
        job = null
        speedJob?.cancel()
        speedJob = null
        fastSpeedEnabled = false
        statistic = null
        speed = null
        ac = null
        engine = null
        charging = null
        tyre = null
        power = null
        instrument = null
        _reading.value = _reading.value.copy(valid = false, status = "已停止")
    }

    private fun isBound(): Boolean = statistic != null

    private fun bind() {
        val ctx = BydPermissionContext(appContext)
        try {
            statistic = getInstance(SDK_STATISTIC, ctx)
        } catch (t: Throwable) {
            statistic = null
            _reading.value = VehicleReading(
                source = SourceType.BYD,
                valid = false,
                status = bindMessage(t)
            )
            return
        }

        // 车速、空调、电机功率都是可选的，读不到不影响 SOC / 续航。
        speed = runCatching { getInstance(SDK_SPEED, ctx) }.getOrNull()
        ac = runCatching { getInstance(SDK_AC, ctx) }.getOrNull()
        engine = runCatching { getInstance(SDK_ENGINE, ctx) }.getOrNull()
        charging = runCatching { getInstance(SDK_CHARGING, ctx) }.getOrNull()
        tyre = runCatching { getInstance(SDK_TYRE, ctx) }.getOrNull()
        power = runCatching { getInstance(SDK_POWER, ctx) }.getOrNull()
        instrument = runCatching { getInstance(SDK_INSTRUMENT, ctx) }.getOrNull()

        _reading.value = _reading.value.copy(status = "BYD 车机 SDK 已连接，正在读取…")
    }

    private fun getInstance(className: String, ctx: Context): Any {
        val clz = Class.forName(className)
        val method = findMethod(clz, "getInstance", Context::class.java)
            ?: throw NoSuchMethodException("$className.getInstance(Context)")
        return method.invoke(null, ctx)
            ?: throw IllegalStateException("$className.getInstance 返回 null")
    }

    private fun readOnce(): VehicleReading {
        val soc = callDouble(statistic, "getElecPercentageValue")
            ?.toFloat()
            ?.takeIf { it in 0f..100f }
            ?: rawInt(statistic, DEV_STATISTIC, FID_SOC)
                ?.takeIf { it in 0..100 }
                ?.toFloat()

        if (soc == null) {
            return VehicleReading(
                source = SourceType.BYD,
                valid = false,
                status = "车机 SDK 已找到，但 SOC 读取失败 · 请确认车辆已上电"
            )
        }

        val carRange = (callInt(statistic, "getElecDrivingRangeValue")
            ?: rawInt(statistic, DEV_STATISTIC, FID_RANGE))
            ?.takeIf { it in 0..1000 }
        val speedKmh = callDouble(speed, "getCurrentSpeed")
            ?.toFloat()
            ?.takeIf { it in 0f..220f }
        val consumption = callDouble(statistic, "getInstantElecConValue")
            ?.toFloat()
            ?.takeIf { it in 0f..99.9f }
        val last50 = callDouble(statistic, "getLastElecConPHMValue")
            ?.toFloat()
            ?.takeIf { it in 0.5f..99.9f }

        // 终身累计耗电量（kWh）。单独读出来做差，就是车机电表口径的本趟耗电：
        // 比 SOC 整数百分比细，实测 logcat 里是 6214.9，说明分辨率到 0.1 kWh。
        val carTotalKwh = callDouble(statistic, "getTotalElecConValue")
            ?.toFloat()
            ?.takeIf { it in 0f..999_999f }

        // BYDMate 在 DiLink 5.0 上验证过的两个直接系统字段：
        //  - Power.POWER_BATTERY_REMAIN_ELECTRICITY（dev 1005，0x34A00010，float，kWh）
        //  - Statistic.STATISTIC_BATTERY_HEALTHY_INDEX（dev 1014，0x44400028，int，%）
        // 3.0 上不一定有；读不到就回退到「容量 × SOC」，绝不拿假值顶上。
        val carRemainKwh = sequenceOf(power, statistic, charging)
            .filterNotNull()
            .mapNotNull { rawFloat(it, DEV_POWER, FID_BATTERY_REMAIN) }
            .firstOrNull { it in 0.5f..120f }
        val carSohPct = rawInt(statistic, DEV_STATISTIC, FID_SOH)?.takeIf { it in 1..100 }

        // 整车功率优先用 engine 设备的电机功率（单位 kW）；海豚是纯电，部分 ROM
        // 这里会返回 0 / 8191 之类的哨兵值，所以还要用「瞬时电耗 × 车速」兜底。
        val enginePower = callInt(engine, "getEnginePower")
            ?.takeIf { it in -100..300 && it != 8191 && it != 65535 && it != -10011 }
            ?.toFloat()
            ?.takeIf { it != 0f || speedKmh == null || speedKmh <= 1f }
        // kWh/100km × km/h ÷ 100 = kW
        val derivedPower = if (speedKmh != null && consumption != null && speedKmh > 1f) {
            (consumption * speedKmh / 100f).coerceIn(-50f, 300f)
        } else {
            null
        }
        val powerKw = enginePower?.coerceIn(-100f, 300f)
            ?: derivedPower
            ?: if (speedKmh != null && speedKmh <= 1f) 0f else null

        val batteryTemp = batteryTempC()
        // 车外温度：保留显示，不参与电耗估算。
        val ambient = callInt(ac, "getTemprature", AC_TEMPERATURE_OUT)
            ?.toFloat()
            ?.takeIf { it in -40f..60f }
        val hvacOn = callInt(ac, "getAcStartState") == AC_POWER_ON

        // 充电设备是可选的：部分 DiLink 版本没有充电功率或剩余时间。
        // 功率全部取车机真实值，不靠 SOC 反推，按可信度依次尝试：
        //  1) typed getter（个别 ROM 直接给 W 或 0.1 kW，用 U×I 校正量纲）；
        //  2) 电压 × 电流（V / A 的编码在 3.0 上可能是 0.1 单位，按范围折算）；
        //  3) 仪表「外接充电功率」（0.01 kW 编码，就是仪表盘上显示的那个数）；
        //  4) CHARGING_POWER / CHARGING_CHARGE_POWER_DD 功能码。
        val typedRaw = callDouble(charging, "getChargingPower")?.toFloat()
        // 电压/电流可能是 int、float 或 double 型 FID，两种读法都试；
        // 单位可能是 V/A，也可能是 0.1 V / 0.1 A，用合理范围挑一个。
        val chargeVoltage = chargeValues(charging, FID_CHARGE_VOLT)
            .firstNotNullOfOrNull { normalizeVoltage(it) }
        val chargeCurrent = chargeValues(charging, FID_CHARGE_CURRENT)
            .firstNotNullOfOrNull { normalizeCurrent(it) }
        val computedPower = if (chargeVoltage != null && chargeCurrent != null) {
            (chargeVoltage * chargeCurrent / 1000f).takeIf { it in 0.2f..300f }
        } else {
            null
        }
        val typedPower = resolvePower(listOf(typedRaw ?: Float.NaN), computedPower)
        val fidPower = resolvePower(
            chargeValues(charging, FID_CHARGE_POWER) +
                chargeValues(charging, FID_CHARGE_POWER_DD),
            computedPower
        )
        // 仪表的「外接充电功率」不依赖 BMS 状态（3.0 上 BMS 状态可能读不到），
        // 只接受 0.3–150 kW 的合理值，未充电时车机一般给 0，会被过滤掉。
        val externalPower =
            (deviceValues(instrument, DEV_INSTRUMENT, FID_INSTRUMENT_EXT_POWER) +
                listOfNotNull(callDouble(instrument, "getExternalChargingPower")?.toFloat()))
                .firstNotNullOfOrNull { normalizeExternalPower(it) }
        val batteryState = rawInt(charging, DEV_CHARGING, FID_BATTERY_STATE)
            ?.takeIf { it in 0..15 }
        // 放电中（3 或 DiLink 3.0 实测的 11）时：各功率 FID 实测全是无效值
        // （492=-1、0x32300018=65535、仪表外接=104858），唯一非空的 U×I 约
        // 345V×1A≈0.4kW 并非充电功率，不能拿来判充电，否则会误建充电记录。
        val discharging = batteryState == 3 || batteryState == 11
        val chargePower = if (discharging) {
            null
        } else {
            typedPower ?: computedPower ?: externalPower ?: fidPower
        }
        ChargeDebug.set(buildString {
            appendLine("getChargingPower = ${typedRaw ?: "null"}")
            appendLine("FID 492(float/int) = ${chargeValues(charging, FID_CHARGE_POWER)}")
            appendLine("FID 0x32300018 = ${chargeValues(charging, FID_CHARGE_POWER_DD)}")
            appendLine("电压原始 = ${chargeValues(charging, FID_CHARGE_VOLT)} → $chargeVoltage")
            appendLine("电流原始 = ${chargeValues(charging, FID_CHARGE_CURRENT)} → $chargeCurrent")
            appendLine("U×I = ${computedPower ?: "null"} kW")
            appendLine("仪表外接功率原始 = ${deviceValues(instrument, DEV_INSTRUMENT, FID_INSTRUMENT_EXT_POWER)} → $externalPower")
            appendLine("BMS 状态 = ${batteryState ?: "null"}，枪状态 = ${rawInt(charging, DEV_CHARGING, FID_GUN_CONNECT_STATE)}，放电判定 = $discharging")
            appendLine("最终采用 = ${chargePower ?: "null"} kW（typed=$typedPower, fid=$fidPower${if (discharging) ", 放电中故意不采用 U×I=$computedPower" else ""}）")
        })
        val restHour = rawInt(charging, DEV_CHARGING, FID_FULL_REST_HOUR)
            ?.takeIf { it in 0..24 }
        val restMinute = rawInt(charging, DEV_CHARGING, FID_FULL_REST_MINUTE)
            ?.takeIf { it in 0..59 }
        val remainMin = if (!discharging && (chargePower != null || restHour != null || restMinute != null)) {
            ((restHour ?: 0) * 60 + (restMinute ?: 0)).takeIf { it > 0 }
        } else {
            null
        }
        val gunRaw = rawInt(charging, DEV_CHARGING, FID_GUN_CONNECT_STATE)
        val gunConnected = when (gunRaw) {
            1 -> false
            2, 3, 4, 5 -> true
            else -> null
        }
        val gunLabel = when (gunRaw) {
            2 -> "交流慢充"
            3 -> "直流快充"
            4 -> "交直流双枪"
            5 -> "放电枪"
            else -> null
        }
        val tyrePressures = tirePressuresKpa()
        // 车机行程页的「耗电 kW·h」在 SDK 里没有对应接口：getTotalElecConValue 实测是
        // 终身累计电量（6214.9 kWh），getEVMileageValue 也不可用（1048575）。
        // 所以这里只按「近 100 km 电耗 × 里程」估算，并在 UI 上标注为估算。
        val carTripEnergyWh = run {
            val km = callDouble(statistic, "getEVMileageValue")?.toFloat()
                ?: (call(statistic, "getEVMileageValue") as? Number)?.toFloat()
            val phm = last50
            if (km != null && phm != null && km in 0.1f..2000f) phm * km * 10f else null
        }

        val status = buildString {
            append("BYD 直读")
            append(" · SOC ").append(String.format(Locale.US, "%.0f%%", soc))
            if (carRange != null) append(" · 表显 ").append(carRange).append(" km")
            if (speedKmh != null) {
                append(" · ").append(String.format(Locale.US, "%.0f km/h", speedKmh))
            }
        }

        return VehicleReading(
            socPct = soc,
            carRangeKm = carRange?.toFloat(),
            speedKmh = speedKmh,
            powerKw = powerKw,
            batteryTempC = batteryTemp,
            ambientTempC = ambient,
            carConsumptionWhKm = last50?.times(10f),
            carTotalKwh = carTotalKwh,
            carRemainKwh = carRemainKwh,
            carSohPct = carSohPct,
            carTripEnergyWh = carTripEnergyWh,
            hvacOn = hvacOn,
            chargePowerKw = chargePower,
            // 实测放电时没有可靠功率来源，故意留空，不拿 U×I 的小电流冒充放电功率。
            dischargePowerKw = null,
            chargeRemainMin = remainMin,
            chargeGunConnected = gunConnected,
            chargeGunLabel = gunLabel,
            chargeVoltageV = chargeVoltage,
            chargeCurrentA = chargeCurrent,
            chargeBatteryState = batteryState,
            tirePressureKpa = tyrePressures,
            valid = true,
            status = status,
            source = SourceType.BYD,
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun batteryTempC(): Float? {
        val raw = rawInt(statistic, DEV_STATISTIC, FID_AVG_BATTERY_TEMP) ?: return null
        if (raw == 65535 || raw == -10011 || raw == -1) return null
        // BYD 该 FID 以「实际摄氏度 + 40」编码，0 表示 -40°C。
        val celsius = if (raw in 0..200) raw - 40 else raw
        return celsius.toFloat().takeIf { it in -40f..80f }
    }

    private fun rawInt(device: Any?, deviceType: Int, featureId: Int): Int? =
        rawNumber(device, deviceType, featureId)?.toInt()

    /**
     * 同一个 FID 用 float 系列 getter 和 `get(int, int)` 各读一次，过滤掉非数字值。
     * 两种读法返回的内容可能不同（一种是 float 型，一种是 int 型），调用方再按范围挑选。
     */
    private fun chargeValues(device: Any?, featureId: Int): List<Float> =
        deviceValues(device, DEV_CHARGING, featureId)

    private fun deviceValues(device: Any?, deviceType: Int, featureId: Int): List<Float> =
        listOfNotNull(
            rawFloat(device, deviceType, featureId),
            rawNumber(device, deviceType, featureId)?.toFloat()
        ).filter { it.isFinite() }

    /** 电压按 V 或 0.1 V 编码，取第一个落在 100–900 V 的合理值。 */
    private fun normalizeVoltage(raw: Float): Float? {
        if (!raw.isFinite() || raw <= 0f) return null
        return listOf(raw, raw / 10f).firstOrNull { it in 100f..900f }
    }

    /** 电流按 A 或 0.1 A 编码，取绝对值后挑合理值。 */
    private fun normalizeCurrent(raw: Float): Float? {
        val a = kotlin.math.abs(raw)
        if (!a.isFinite() || a <= 0f) return null
        return listOf(a, a / 10f, a / 100f).firstOrNull { it in 0.5f..400f }
    }

    /**
     * 把车机给的功率原始值折算成 kW。不同 ROM 的编码可能是
     * kW、0.1 kW、0.01 kW 或 W，所以列出几种量纲；
     * 有 U×I 时选最接近的那个，没有时优先按 kW 解释。
     */
    private fun resolvePower(raws: List<Float>, computed: Float?): Float? {
        val variants = raws.asSequence()
            .filter { it.isFinite() && it > 0f && it !in POWER_SENTINELS }
            .flatMap { raw -> sequenceOf(raw, raw / 10f, raw / 100f, raw / 1000f) }
            .filter { it in 0.3f..200f }
            .distinct()
            .toList()
        if (variants.isEmpty()) return null
        if (computed != null && computed in 0.3f..200f) {
            val best = variants.minByOrNull { kotlin.math.abs(it - computed) }
            if (best != null && kotlin.math.abs(best - computed) <= maxOf(computed * 0.3f, 2f)) {
                return best
            }
            return null
        }
        return variants.firstOrNull { it in 0.3f..150f }
    }

    /**
     * 仪表「外接充电功率」按 0.01 kW 编码（SDK 上限 10000 = 100.00 kW）。
     * 小于 200 的值按 kW 处理，兼容个别直接给 kW 的版本。
     */
    private fun normalizeExternalPower(raw: Float?): Float? {
        if (raw == null || !raw.isFinite() || raw <= 0f) return null
        val kw = if (raw > 200f) raw / 100f else raw
        return kw.takeIf { it in 0.3f..150f }
    }

    /** 直接调 `get(deviceType, featureId)`，返回值可能是 Integer / Float / Double。 */
    private fun rawNumber(device: Any?, deviceType: Int, featureId: Int): Number? {
        if (device == null) return null
        return try {
            val method = findMethod(
                device.javaClass,
                "get",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            ) ?: return null
            method.invoke(device, deviceType, featureId) as? Number
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 读 float 类型的 FID（autoservice 里是事务码 7）。
     * 车机 SDK 对应的无参方法名各版本不同，常见 getFloat / getDouble，逐个试。
     */
    private fun rawFloat(device: Any?, deviceType: Int, featureId: Int): Float? {
        if (device == null) return null
        for (name in FLOAT_GETTERS) {
            val method = findMethod(
                device.javaClass,
                name,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            ) ?: continue
            val v = runCatching {
                method.invoke(device, deviceType, featureId) as? Number
            }.getOrNull() ?: continue
            return v.toFloat()
        }
        return null
    }

    private fun callInt(device: Any?, name: String): Int? =
        (call(device, name) as? Number)?.toInt()

    private fun callInt(device: Any?, name: String, arg: Int): Int? = try {
        if (device == null) null else {
            val method = findMethod(device.javaClass, name, Int::class.javaPrimitiveType!!)
            (method?.invoke(device, arg) as? Number)?.toInt()
        }
    } catch (_: Throwable) {
        null
    }

    private fun callDouble(device: Any?, name: String): Double? =
        (call(device, name) as? Number)?.toDouble()

    private fun call(device: Any?, name: String): Any? {
        if (device == null) return null
        return try {
            findMethod(device.javaClass, name)?.invoke(device)
        } catch (_: Throwable) {
            null
        }
    }

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var current: Class<*>? = cls
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, *params).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                current = current.superclass
            }
        }
        return null
    }

    private fun tirePressuresKpa(): List<Int>? {
        val device = tyre ?: return null
        val clz = device.javaClass
        val method = findMethod(
            clz,
            "getTyrePressureValue",
            Int::class.javaPrimitiveType!!
        ) ?: return null
        val areaNames = listOf(
            "TYRE_COMMAND_AREA_LEFT_FRONT",
            "TYRE_COMMAND_AREA_RIGHT_FRONT",
            "TYRE_COMMAND_AREA_LEFT_REAR",
            "TYRE_COMMAND_AREA_RIGHT_REAR"
        )
        val values = buildList {
            for (name in areaNames) {
                val area = runCatching { clz.getField(name).getInt(null) }.getOrNull() ?: return null
                val value = runCatching {
                    (method.invoke(device, area) as? Number)?.toInt()
                }.getOrNull() ?: return null
                add(value)
            }
        }
        // 部分车型只有胎压报警、没有具体数值，接口会一直返回 0。
        return values.takeIf { list -> list.all { it in 50..500 } }
    }

    private fun errorReading(t: Throwable): VehicleReading {
        val message = describe(t)
        return VehicleReading(
            source = SourceType.BYD,
            valid = false,
            status = "BYD 读取失败：$message"
        )
    }

    private fun describe(t: Throwable): String {
        val real = unwrap(t)
        val raw = real.message?.takeIf { it.isNotBlank() } ?: real.javaClass.simpleName
        return raw.take(90)
    }

    private fun unwrap(t: Throwable): Throwable {
        var current = t
        var depth = 0
        while (current is java.lang.reflect.InvocationTargetException &&
            current.cause != null && depth < 4
        ) {
            current = current.cause!!
            depth++
        }
        return current
    }

    private fun bindMessage(t: Throwable): String = when (val real = unwrap(t)) {
        is ClassNotFoundException, is NoClassDefFoundError ->
            "未检测到 BYD 车机 SDK · 请把 App 安装到比亚迪 DiLink 车机"
        is SecurityException ->
            "BYD SDK 权限被拒绝 · 当前车机系统限制了读取"
        else -> "BYD SDK 连接失败：${describe(real)}"
    }

    companion object {
        private const val POLL_MS = 250L
        private const val FAST_SPEED_MS = 50L
        private const val RETRY_MS = 5_000L

        private const val SDK_STATISTIC = "android.hardware.bydauto.statistic.BYDAutoStatisticDevice"
        private const val SDK_SPEED = "android.hardware.bydauto.speed.BYDAutoSpeedDevice"
        private const val SDK_AC = "android.hardware.bydauto.ac.BYDAutoAcDevice"
        private const val SDK_ENGINE = "android.hardware.bydauto.engine.BYDAutoEngineDevice"
        private const val SDK_CHARGING = "android.hardware.bydauto.charging.BYDAutoChargingDevice"
        private const val SDK_TYRE = "android.hardware.bydauto.tyre.BYDAutoTyreDevice"
        private const val SDK_POWER = "android.hardware.bydauto.power.BYDAutoPowerDevice"
        private const val SDK_INSTRUMENT = "android.hardware.bydauto.instrument.BYDAutoInstrumentDevice"

        private const val DEV_STATISTIC = 1014
        private const val DEV_AC = 1000
        private const val DEV_POWER = 1005
        private const val DEV_INSTRUMENT = 1007
        /** Power.POWER_BATTERY_REMAIN_ELECTRICITY：BMS 直接上报的剩余电量（kWh，float）。 */
        private const val FID_BATTERY_REMAIN = 0x34A00010
        /** Statistic.STATISTIC_BATTERY_HEALTHY_INDEX：电池 SOH（%）。 */
        private const val FID_SOH = 0x44400028
        private val FLOAT_GETTERS = listOf("getFloat", "getDouble", "getFloatValue")
        private const val DEV_CHARGING = 1009
        private const val FID_SOC = 1246777400            // 0x4a505038
        private const val FID_RANGE = 1246765118           // 0x4a50203e
        private const val FID_AVG_BATTERY_TEMP = 1148190776 // 0x44700038
        private const val FID_FULL_REST_HOUR = 1146093592   // 0x44500018
        private const val FID_FULL_REST_MINUTE = 1146093600 // 0x44500020
        private const val FID_GUN_CONNECT_STATE = 876609586 // 0x34400032
        private const val FID_CHARGE_VOLT = 1145045000      // 0x44400008
        private const val FID_CHARGE_CURRENT = 1145045016   // 0x44400018
        private const val FID_BATTERY_STATE = 876609560     // 0x34400018
        /** 整车充电功率（kW），对应 BYDAutoChargingDevice.getChargingPower()。 */
        private const val FID_CHARGE_POWER = 492            // 0x1ec
        /** 直流充电时仪表大屏显示的充电功率。 */
        private const val FID_CHARGE_POWER_DD = 842006552   // 0x32300018
        /** 仪表「外接充电功率」，0.01 kW 编码。 */
        private const val FID_INSTRUMENT_EXT_POWER = 1246789648 // 0x4a508010
        /** 车机常见的「无效值」哨兵，不能当成功率。 */
        private val POWER_SENTINELS = setOf(65535f, 6553.5f, 8191f, 4095f, -1f, -10011f)

        private const val AC_POWER_ON = 1
        private const val AC_TEMPERATURE_OUT = 4

        @Volatile private var availability: Boolean? = null

        /** 只在车机上有 `android.hardware.bydauto.*`，手机上恒为 false。 */
        fun isAvailable(): Boolean = availability ?: runCatching {
            Class.forName(SDK_STATISTIC)
            true
        }.getOrDefault(false).also { availability = it }
    }
}

/**
 * 让 BYD SDK 在客户端做的 `BYDAUTO_*` 权限检查直接通过。
 * 车机 framework 的 binder 调用本身在实测 ROM 上没有二次校验。
 */
private class BydPermissionContext(base: Context) : ContextWrapper(base) {
    private fun bypass(permission: String?): Boolean =
        permission != null && permission.startsWith("android.permission.BYDAUTO_")

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
        if (bypass(permission)) PackageManager.PERMISSION_GRANTED
        else super.checkPermission(permission, pid, uid)

    override fun checkCallingPermission(permission: String): Int =
        if (bypass(permission)) PackageManager.PERMISSION_GRANTED
        else super.checkCallingPermission(permission)

    override fun checkCallingOrSelfPermission(permission: String): Int =
        if (bypass(permission)) PackageManager.PERMISSION_GRANTED
        else super.checkCallingOrSelfPermission(permission)

    override fun enforcePermission(permission: String, pid: Int, uid: Int, message: String?) {
        if (bypass(permission)) return
        super.enforcePermission(permission, pid, uid, message)
    }

    override fun enforceCallingPermission(permission: String, message: String?) {
        if (bypass(permission)) return
        super.enforceCallingPermission(permission, message)
    }

    override fun enforceCallingOrSelfPermission(permission: String, message: String?) {
        if (bypass(permission)) return
        super.enforceCallingOrSelfPermission(permission, message)
    }
}
