package com.dolphin.range.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 续航预测引擎。
 *
 * 思路：
 *  1. 用「最近真实行驶数据」学习一个归一化基准电耗 baseWhKm（20°C、50km/h、无空调）。
 *  2. 预测时按当前温度、车速、空调功率把基准电耗还原成当前工况电耗。
 *  3. 剩余电量 = 额定容量 × SOH × SOC（不扣保留电量）。
 *  4. 可用续航 = 额定容量 × SOH × (SOC - 保留电量) / 当前工况电耗；同时给出不确定度区间。
 */
class RangeEngine(
    private val store: SettingsStore,
    initial: AppSettings
) {
    private var baseWhKm: Float
    private var variance: Float
    private var learnedKm: Float

    private var lastReading: VehicleReading? = null
    private var lastUpdateMs = 0L
    private var filteredSpeed = 0f
    private var filteredTemp = 22f
    private var firstUpdate = true

    private val trend = ArrayDeque<Float>()
    private var lastTrendMs = 0L
    private var current = RangeSnapshot()

    init {
        val saved = store.loadModel()
        if (saved != null && saved.baseWhKm in 40f..300f) {
            baseWhKm = saved.baseWhKm
            variance = saved.variance.coerceAtLeast(1f)
            learnedKm = saved.learnedKm.coerceAtLeast(0f)
        } else {
            baseWhKm = defaultBaseWhKm(initial.capacityKwh)
            variance = (baseWhKm * 0.10f) * (baseWhKm * 0.10f)
            learnedKm = 0f
            store.saveModel(LearnedModel(baseWhKm, variance, learnedKm))
        }
        current = RangeSnapshot(
            socPct = initial.manualSoc,
            ratedRangeKm = initial.ratedFullKm * initial.manualSoc / 100f,
            usableKwh = initial.capacityKwh * initial.sohPct / 100f *
                (initial.manualSoc - initial.reservePct).coerceAtLeast(0f) / 100f,
            remainingKwh = initial.capacityKwh * initial.sohPct / 100f *
                initial.manualSoc.coerceIn(0f, 100f) / 100f,
            consumptionWhKm = baseWhKm,
            ambientC = initial.manualTempC,
            confidence = Confidence.LOW,
            updatedMs = System.currentTimeMillis()
        )
    }

    fun snapshot(): RangeSnapshot = current

    fun learnedBase(): Float = baseWhKm
    fun learnedKm(): Float = learnedKm

    fun update(reading: VehicleReading, cfg: AppSettings, nowMs: Long): RangeSnapshot {
        val dt = if (lastUpdateMs == 0L) 1f else ((nowMs - lastUpdateMs) / 1000f).coerceIn(0.1f, 5f)
        lastUpdateMs = nowMs
        lastReading = reading

        val rawSpeed = (reading.speedKmh ?: 0f).coerceIn(0f, 220f)
        val speedAlpha = (dt / 2.5f).coerceIn(0.12f, 1f)
        if (firstUpdate) {
            filteredSpeed = rawSpeed
            filteredTemp = reading.ambientTempC ?: cfg.manualTempC
            firstUpdate = false
        } else {
            filteredSpeed += (rawSpeed - filteredSpeed) * speedAlpha
        }

        val ambient = (reading.ambientTempC ?: cfg.manualTempC).coerceIn(-35f, 55f)
        filteredTemp += (ambient - filteredTemp) * (dt / 8f).coerceIn(0.05f, 1f)

        val soc = (reading.socPct ?: current.socPct.takeIf { it > 0f } ?: cfg.manualSoc)
            .coerceIn(0f, 100f)

        // 只有数据源真的给出空调功率时才计入电耗；读不到就当 0，不做任何估算。
        val hvacKw = reading.hvacKw?.coerceIn(0f, 5f) ?: 0f

        val vPred = if (filteredSpeed > 5f) max(filteredSpeed, 30f) else 30f
        val fT = tempFactor(filteredTemp)
        val fV = speedFactor(vPred)
        val consumption = (baseWhKm * fT * fV + hvacKw * 1000f / max(vPred, 20f))
            .coerceIn(50f, 400f)

        val usable = (cfg.capacityKwh * cfg.sohPct / 100f *
            (soc - cfg.reservePct).coerceAtLeast(0f) / 100f)
            .coerceIn(0f, cfg.capacityKwh * 1.2f)

        // 电池里实际剩下的电量。这里**不能**扣保留电量：
        // 车主看到 28% 就应该对应 28% × 容量，扣掉保留量会显示成 8 度（真实约 12.6 度）。
        val remaining = (cfg.capacityKwh * cfg.sohPct / 100f * soc.coerceIn(0f, 100f) / 100f)
            .coerceIn(0f, cfg.capacityKwh * 1.2f)

        val range = (usable * 1000f / consumption).coerceIn(0f, 999f)
        // 稳定值：完全按 SOC × 满电标称续航，像特斯拉仪表一样不随工况跳动。
        val rated = (cfg.ratedFullKm * soc / 100f).coerceIn(0f, 999f)

        val isDemo = reading.source == SourceType.DEMO
        val relC = (sqrt(variance) / baseWhKm).coerceIn(0.035f, 0.22f)
        val rel = if (isDemo) {
            0.08f
        } else {
            (relC * (1f + 1.0f / (1f + learnedKm / 120f))).coerceIn(0.05f, 0.24f)
        }
        val low = (range * (1f - rel)).coerceAtLeast(0f)
        val high = range * (1f + rel)

        val confidence = when {
            isDemo -> Confidence.HIGH
            learnedKm >= 200f && relC <= 0.105f -> Confidence.HIGH
            learnedKm >= 50f -> Confidence.MEDIUM
            else -> Confidence.LOW
        }

        if (nowMs - lastTrendMs >= 8_000L) {
            lastTrendMs = nowMs
            trend.addLast(range)
            while (trend.size > 90) trend.removeFirst()
        }

        val timeMin = if (range > 0f && filteredSpeed > 3f) {
            (range / filteredSpeed * 60f).toInt().coerceIn(0, 24 * 60)
        } else 0

        current = RangeSnapshot(
            rangeKm = range,
            lowKm = low,
            highKm = high,
            socPct = soc,
            ratedRangeKm = rated,
            usableKwh = usable,
            remainingKwh = remaining,
            consumptionWhKm = consumption,
            powerKw = reading.powerKw,
            speedKmh = filteredSpeed,
            ambientC = ambient,
            batteryC = reading.batteryTempC,
            hvacKw = hvacKw,
            confidence = confidence,
            uncertaintyPct = rel * 100f,
            trend = trend.toList(),
            trendDeltaKm = if (trend.size >= 2) trend.last() - trend.first() else 0f,
            timeRemainingMin = timeMin,
            updatedMs = nowMs
        )
        return current
    }

    fun learn(
        distanceKm: Float,
        energyWh: Float,
        hvacEnergyWh: Float,
        avgTempC: Float,
        avgSpeedKmh: Float,
        learningRate: Float
    ) {
        if (distanceKm < 0.5f || energyWh <= 0f) return
        val baseEnergy = (energyWh - hvacEnergyWh).coerceAtLeast(energyWh * 0.35f)
        val cons = baseEnergy / distanceKm
        if (cons !in 35f..400f) return

        val norm = cons / (tempFactor(avgTempC) * speedFactor(avgSpeedKmh.coerceIn(15f, 130f)))
        val weight = (distanceKm / 8f).coerceIn(0.15f, 1f)
        val alpha = (0.35f * learningRate.clamp01() * weight).coerceIn(0.02f, 0.40f)

        baseWhKm += alpha * (norm - baseWhKm)
        val diff = norm - baseWhKm
        variance = (1f - alpha) * variance + alpha * diff * diff
        learnedKm += distanceKm
        store.saveModel(LearnedModel(baseWhKm, variance, learnedKm))
    }

    fun resetLearning() {
        baseWhKm = defaultBaseWhKm(store.load().capacityKwh)
        variance = (baseWhKm * 0.10f) * (baseWhKm * 0.10f)
        learnedKm = 0f
        store.clearModel()
        store.saveModel(LearnedModel(baseWhKm, variance, learnedKm))
    }

    fun recalc(cfg: AppSettings, nowMs: Long): RangeSnapshot {
        val r = lastReading ?: VehicleReading(
            socPct = cfg.manualSoc,
            speedKmh = 0f,
            ambientTempC = cfg.manualTempC,
            valid = true,
            source = cfg.sourceType
        )
        return update(r, cfg, nowMs)
    }

    fun resetTripTrend() {
        trend.clear()
        lastTrendMs = 0L
    }

    companion object {
        fun tempFactor(t: Float): Float = when {
            t >= 20f -> 1f + 0.004f * min(t - 20f, 20f)
            t >= 0f -> 1f + 0.010f * (20f - t)
            else -> 1.20f + 0.025f * (-t)
        }

        fun speedFactor(v: Float): Float {
            val high = 0.007f * max(0f, v - 50f) +
                0.00006f * max(0f, v - 80f) * max(0f, v - 80f)
            val low = 0.004f * max(0f, 20f - v)
            return 1f + high + low
        }

        private fun Float.clamp01(): Float = coerceIn(0f, 1f)
    }
}
