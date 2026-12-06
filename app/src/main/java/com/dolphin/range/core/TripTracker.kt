package com.dolphin.range.core

class TripTracker(private val engine: RangeEngine) {
    var distanceKm = 0f
        private set
    var energyWh = 0f
        private set
    var startMs = 0L
        private set
    var currentSoc = 0f
        private set
    var startSoc = 0f
        private set

    /** 行程开始时的车机累计耗电量（kWh），null 表示当次没读到。 */
    var startCarKwh: Float? = null
        private set
    /** 最近一次读到的车机累计耗电量（kWh）。 */
    var lastCarKwh: Float? = null
        private set

    private var movingMs = 0L
    private var speedWeighted = 0f
    private var tempWeighted = 0f
    private var weightSec = 0f
    private var socStart = 0f
    private var lastMoveMs = 0L

    private var learnKm = 0f
    private var learnEnergyWh = 0f
    private var learnHvacWh = 0f
    private var learnSpeedWeighted = 0f
    private var learnTempWeighted = 0f
    private var learnSec = 0f

    fun add(
        distanceKm: Float,
        energyWh: Float,
        hvacEnergyWh: Float,
        speedKmh: Float,
        tempC: Float,
        soc: Float,
        nowMs: Long,
        dtSec: Float,
        cfg: AppSettings,
        source: SourceType,
        learningEnabled: Boolean,
        skipShort: Boolean = false,
        carTotalKwh: Float? = null
    ) {
        // skipShort：采样间隔内走过的距离太短，只算平均速度/温度，不累计里程和电量，
        // 避免 250ms 采样把误差放大成里程。停车或极低速时由调用方打开。
        if (!skipShort) {
            this.distanceKm += distanceKm
            this.energyWh += energyWh

            if (learningEnabled) {
                learnKm += distanceKm
                learnEnergyWh += energyWh
                learnHvacWh += hvacEnergyWh
            }
        }
        if (distanceKm <= 0.00001f && speedKmh < 0.5f && !skipShort) return

        if (startMs == 0L) {
            startMs = nowMs
            socStart = soc
            startSoc = soc
            startCarKwh = carTotalKwh
        }
        if (carTotalKwh != null) lastCarKwh = carTotalKwh
        currentSoc = soc
        lastMoveMs = nowMs

        movingMs += (dtSec * 1000f).toLong()
        speedWeighted += speedKmh * dtSec
        tempWeighted += tempC * dtSec
        weightSec += dtSec

        if (learningEnabled) {
            learnSpeedWeighted += speedKmh * dtSec
            learnTempWeighted += tempC * dtSec
            learnSec += dtSec

            if (learnKm >= 5f) {
                flushLearning(cfg)
            }
        }
    }

    fun idle(nowMs: Long) {
        // 停车时保留行程，等待自动结束或充电判断。
    }

    /**
     * 兜底收尾。
     *
     * 正常的分段靠「上下电」：一次上电到一次下电算一段，由 AppCore 在数据中断时收尾，
     * 中途停车、等红灯都不会切断行程。
     * 这里只在「数据一直在，但车连续停了很久」时保底收一段，避免跨天无限累加。
     */
    fun maybeAutoCommit(
        nowMs: Long,
        cfg: AppSettings,
        source: SourceType,
        socEnd: Float
    ): TripRecord? {
        if (distanceKm > 0.5f && lastMoveMs > 0L && nowMs - lastMoveMs > STANDBY_COMMIT_MS) {
            return commit(nowMs, cfg, source, socEnd)
        }
        return null
    }

    fun commit(
        nowMs: Long,
        cfg: AppSettings,
        source: SourceType,
        socEnd: Float
    ): TripRecord? {
        if (startMs == 0L || distanceKm < 0.3f) {
            reset(nowMs, socEnd)
            return null
        }
        flushLearning(cfg)
        val avgSpeed = if (movingMs > 0L) {
            distanceKm / (movingMs / 3_600_000f)
        } else 0f
        val avgTemp = if (weightSec > 0f) tempWeighted / weightSec else cfg.manualTempC
        // 与首页口径一致：完全按 BYDMate 的 computeKwh：
        // 车机累计电表差 → SOC 差估算 → 逐秒积分兜底。
        val byd = bydmateEnergyWh(cfg, socEnd)
        val useCar = byd?.second == true
        val energyForRecord = byd?.first ?: energyWh
        val record = TripRecord(
            id = nowMs,
            startMs = startMs,
            endMs = nowMs,
            distanceKm = distanceKm,
            energyWh = energyForRecord,
            socStart = socStart,
            socEnd = socEnd,
            avgSpeedKmh = avgSpeed.coerceIn(0f, 220f),
            tempC = avgTemp,
            source = source,
            energyFromCarMeter = useCar
        )
        reset(nowMs, socEnd)
        return record
    }

    fun reset(nowMs: Long, soc: Float) {
        distanceKm = 0f
        energyWh = 0f
        startMs = 0L
        movingMs = 0L
        speedWeighted = 0f
        tempWeighted = 0f
        weightSec = 0f
        socStart = soc
        startSoc = soc
        currentSoc = soc
        lastMoveMs = 0L
        startCarKwh = null
        lastCarKwh = null
        clearLearning()
    }

    fun durationMs(nowMs: Long): Long =
        if (startMs > 0L) (nowMs - startMs).coerceAtLeast(0L) else 0L

    fun avgSpeed(): Float =
        if (movingMs > 0L) distanceKm / (movingMs / 3_600_000f) else 0f

    fun consumptionWhKm(): Float =
        if (distanceKm > 0.01f) energyWh / distanceKm else 0f

    /**
     * BYDMate 的 computeKwh 口径（TripRecorder.kt + TripEnergySanity.kt）：
     *  1) 累计电表差值 > 0 且可信 → 用车机电表（单趟 ≤500 kWh；≥5 km 时百公里 ≤150 kWh）；
     *  2) 否则 SOC 有下降 → (出发SOC − 结束SOC) / 100 × 容量；
     *  3) 都不成立 → null，由调用方决定怎么兜底。
     *
     * @return (能量 Wh, 是否来自车机电表)
     */
    fun bydmateEnergyWh(cfg: AppSettings, endSoc: Float): Pair<Float, Boolean>? {
        val start = startCarKwh
        val end = lastCarKwh
        if (start != null && end != null) {
            val deltaKwh = end - start
            if (deltaKwh > 0f) {
                val plausible = deltaKwh <= 500f &&
                    (distanceKm < 5f || deltaKwh / distanceKm * 100f <= 150f)
                if (plausible) return deltaKwh * 1000f to true
            }
        }
        if (startSoc > endSoc) {
            val kwh = (startSoc - endSoc) / 100f * cfg.capacityKwh
            if (kwh in 0f..500f) return kwh * 1000f to false
        }
        return null
    }

    private fun flushLearning(cfg: AppSettings) {
        if (learnKm >= 0.5f && learnSec > 0f) {
            engine.learn(
                distanceKm = learnKm,
                energyWh = learnEnergyWh,
                hvacEnergyWh = learnHvacWh,
                avgTempC = learnTempWeighted / learnSec,
                avgSpeedKmh = if (learnSec > 0f) learnSpeedWeighted / learnSec else 40f,
                learningRate = cfg.learningRate
            )
        }
        clearLearning()
    }

    private fun clearLearning() {
        learnKm = 0f
        learnEnergyWh = 0f
        learnHvacWh = 0f
        learnSpeedWeighted = 0f
        learnTempWeighted = 0f
        learnSec = 0f
    }

    companion object {
        /** 车一直停着（数据没断）多久后兜底切段，正常使用不会触发。 */
        private const val STANDBY_COMMIT_MS = 6 * 3_600_000L
    }
}
