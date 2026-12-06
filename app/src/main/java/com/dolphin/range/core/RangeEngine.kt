package com.dolphin.range.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 续航预测引擎。
 *
 * 思路：
 *  1. 用「最近真实行驶数据」学习一个归一化基准电耗 baseWhKm（20°C、50km/h）。
 *  2. 预测时按当前温度、车速把基准电耗还原成当前工况电耗。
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

    /** 显示用续航：在原始估算后面再加一层慢速平滑，接近主流车机的「表显续航」手感。 */
    private var shownRange = -1f
    private var shownMs = 0L
    private var shownSource: SourceType? = null
    private var shownSig = ""
    private var shownConsumption = -1f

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
        // 车速平滑窗口拉长到 ~25 秒：车机表显续航不会跟着瞬时车速跳。
        val speedAlpha = (dt / 25f).coerceIn(0.02f, 1f)
        if (firstUpdate) {
            filteredSpeed = rawSpeed
            filteredTemp = reading.ambientTempC ?: cfg.manualTempC
            firstUpdate = false
        } else {
            filteredSpeed += (rawSpeed - filteredSpeed) * speedAlpha
        }

        val ambient = (reading.ambientTempC ?: cfg.manualTempC).coerceIn(-35f, 55f)
        filteredTemp += (ambient - filteredTemp) * (dt / 60f).coerceIn(0.01f, 1f)

        val soc = (reading.socPct ?: current.socPct.takeIf { it > 0f } ?: cfg.manualSoc)
            .coerceIn(0f, 100f)

        // 只按温度和车速修正电耗，不引入任何空调相关估算。
        val vPred = if (filteredSpeed > 5f) max(filteredSpeed, 30f) else 30f
        val fT = tempFactor(filteredTemp)
        val fV = speedFactor(vPred)
        val consumption = (baseWhKm * fT * fV).coerceIn(50f, 400f)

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

        // ---- 表显续航平滑 ----
        // 主流车机的续航是个「慢变量」：往下跟着真实消耗走，往上恢复得非常慢，
        // 不会因为松一脚电门就跳回几十公里。这里先低通，再做变化率限制。
        val sig = "${cfg.capacityKwh}|${cfg.sohPct}|${cfg.reservePct}"
        val socRise = current.socPct > 0f && soc > current.socPct + 0.8f
        val changedSource = shownSource != null && shownSource != reading.source
        val bigJump = shownRange >= 0f && shownRange - range > 25f
        // 手动模式是拖滑块预览，必须即时跟手；真实车辆数据才做慢速平滑。
        val manualPreview = reading.source == SourceType.MANUAL
        val snap = shownRange < 0f || changedSource || sig != shownSig || socRise || bigJump || manualPreview
        if (snap) {
            shownRange = range
        } else {
            val elapsed = ((nowMs - shownMs) / 1000f).coerceIn(0f, 30f)
            // 向下约 25 秒时间常数，向上约 90 秒；恢复慢是刻意的。
            val tau = if (range > shownRange) 90f else 25f
            var next = shownRange + (range - shownRange) * (elapsed / tau).coerceIn(0f, 1f)
            // 变化率上限：下降最快 ~4.8 km/min（220km/h 也跟得上），上升最快 ~0.7 km/min。
            next = if (next < shownRange) {
                max(next, shownRange - 0.08f * elapsed)
            } else {
                min(next, shownRange + 0.012f * elapsed)
            }
            // 停着不动时续航不往上爬（车机上也是这个观感）。
            if (next > shownRange && filteredSpeed < 2f) next = shownRange
            shownRange = next
        }
        shownMs = nowMs
        shownSource = reading.source
        shownSig = sig
        val shown = shownRange.coerceIn(0f, 999f)

        // 平均电耗同样慢一点，避免首页数字跟着车速跳。
        val consShown = if (shownConsumption < 0f) {
            consumption
        } else {
            shownConsumption + (consumption - shownConsumption) *
                (dt / 30f).coerceIn(0f, 1f)
        }
        shownConsumption = consShown

        val isDemo = reading.source == SourceType.DEMO
        val relC = (sqrt(variance) / baseWhKm).coerceIn(0.035f, 0.22f)
        val rel = if (isDemo) {
            0.08f
        } else {
            (relC * (1f + 1.0f / (1f + learnedKm / 120f))).coerceIn(0.05f, 0.24f)
        }
        val low = (shown * (1f - rel)).coerceAtLeast(0f)
        val high = shown * (1f + rel)

        val confidence = when {
            isDemo -> Confidence.HIGH
            learnedKm >= 200f && relC <= 0.105f -> Confidence.HIGH
            learnedKm >= 50f -> Confidence.MEDIUM
            else -> Confidence.LOW
        }

        if (nowMs - lastTrendMs >= 8_000L) {
            lastTrendMs = nowMs
            trend.addLast(shown)
            while (trend.size > 90) trend.removeFirst()
        }

        val timeMin = if (shown > 0f && filteredSpeed > 3f) {
            (shown / filteredSpeed * 60f).toInt().coerceIn(0, 24 * 60)
        } else 0

        current = RangeSnapshot(
            rangeKm = shown,
            lowKm = low,
            highKm = high,
            socPct = soc,
            ratedRangeKm = rated,
            usableKwh = usable,
            remainingKwh = remaining,
            consumptionWhKm = consShown,
            powerKw = reading.powerKw,
            speedKmh = filteredSpeed,
            ambientC = ambient,
            batteryC = reading.batteryTempC,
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
        avgTempC: Float,
        avgSpeedKmh: Float,
        learningRate: Float
    ) {
        if (distanceKm < 0.5f || energyWh <= 0f) return
        val cons = energyWh / distanceKm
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
        shownRange = -1f
        shownConsumption = -1f
        store.clearModel()
        store.saveModel(LearnedModel(baseWhKm, variance, learnedKm))
    }

    /** 恢复备份后重新读一次学习模型，让续航立即按备份里的基准计算。 */
    fun reloadModel() {
        val saved = store.loadModel()
        if (saved != null && saved.baseWhKm in 40f..300f) {
            baseWhKm = saved.baseWhKm
            variance = saved.variance.coerceAtLeast(1f)
            learnedKm = saved.learnedKm.coerceAtLeast(0f)
        } else {
            baseWhKm = defaultBaseWhKm(store.load().capacityKwh)
            variance = (baseWhKm * 0.10f) * (baseWhKm * 0.10f)
            learnedKm = 0f
        }
        shownRange = -1f
        shownConsumption = -1f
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
