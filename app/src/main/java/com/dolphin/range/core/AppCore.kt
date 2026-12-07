package com.dolphin.range.core

import android.content.Context
import android.os.SystemClock
import com.dolphin.range.boot.BootReceiver
import com.dolphin.range.data.BroadcastSource
import com.dolphin.range.data.BydSource
import com.dolphin.range.data.DemoSource
import com.dolphin.range.data.ManualSource
import com.dolphin.range.data.ObdSource
import com.dolphin.range.data.VehicleSource
import com.dolphin.range.hud.AmapNaviReceiver
import com.dolphin.range.hud.HudServer
import com.dolphin.range.hud.NaviData
import com.dolphin.range.overlay.OverlayService
import com.dolphin.range.overlay.OverlaySettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class AppCore(context: Context) {
    private val appContext = context.applicationContext
    private val settingsStore = SettingsStore(appContext)
    private val tripStore = TripStore(appContext)
    private val chargeStore = ChargeStore(appContext)
    private val alerts = AlertNotifier(appContext)

    @Volatile private var cfg: AppSettings = settingsStore.load()

    private val engine = RangeEngine(settingsStore, cfg)
    private val tracker = TripTracker(engine)

    @Volatile private var tripsCache: List<TripRecord> = tripStore.load()
    private val storedCharges: List<ChargeRecord> = chargeStore.load()
    @Volatile private var chargesCache: List<ChargeRecord> = storedCharges.filterNot { it.ongoing }
    @Volatile private var activeCharge: ChargeRecord? = storedCharges.firstOrNull { it.ongoing }
    @Volatile private var sinceChargeKm = 0f
    @Volatile private var sinceChargeWh = 0f
    @Volatile private var sinceChargeSinceMs = 0L
    @Volatile private var source: VehicleSource = createSource(cfg.sourceType)

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hudServer = HudServer(scope, appContext)
    private var hudCollectJob: Job? = null
    private var demoNaviJob: Job? = null
    private var lastTickMs = System.currentTimeMillis()
    private var lastSoc = -1f
    /** 最近一次拿到有效数据的时刻；用来判断「车辆已下电」。 */
    private var lastDataMs = 0L
    private var chargingUntil = 0L
    private var lastChargeActivityMs = 0L
    private var chargePersistMs = 0L
    private var lastChargeSampleMs = 0L
    /** 车机明确说「不在充电」的起始时刻，连续一段时间才真正结束，避免状态抖动。 */
    private var notChargingSinceMs = 0L
    /** 自动备份节流：最近一次写入时间和内容，避免重复写同一份数据。 */
    private var lastAutoBackupMs = 0L
    private var lastAutoBackupJson: String? = null
    private var lowSocAlerted = false
    private var tempHighAlerted = false
    private var tempLowAlerted = false

    /** 1~2 km 的短行程先攒着，下一趟来了一起保存。 */
    private var pendingShortTrip: TripRecord? = null

    init {
        source.start()
        BootReceiver.setEnabled(appContext, cfg.autoStartEnabled)
        OverlaySettingsStore.mirror(appContext, cfg.overlayEnabled, cfg.overlayOpacity, cfg.overlayForeground)
        expireStaleCharge()
        recomputeSinceCharge()
        // 更新安装成功后，把下载/另存的 APK 删掉，避免白占十几 MB。
        scope.launch(Dispatchers.IO) { runCatching { UpdateChecker.cleanupAfterUpdate(appContext) } }
        if (cfg.overlayEnabled) OverlayService.start(appContext)
        hudServer.setEnabled(cfg.hudEnabled)
        AmapNaviReceiver.callback = { data -> hudServer.offerNavi(data) }
        applyFastSpeed()
        restartHudCollect()
        publish(engine.snapshot(), source.reading.value, System.currentTimeMillis())
        maybeAutoBackup(force = true)
        scope.launch {
            while (isActive) {
                // 车速、电耗要跟仪表同步，250ms 汇总一次，四条/秒。
                delay(TICK_MS)
                runCatching { tick() }.onFailure {
                    _state.value = _state.value.copy(sourceStatus = "运行异常：${it.message ?: "未知"}")
                }
            }
        }
    }

    fun currentSettings(): AppSettings = cfg

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val old = cfg
        val new = transform(old)
        if (new == old) return
        cfg = new
        settingsStore.save(new)

        if (old.overlayEnabled != new.overlayEnabled) {
            if (new.overlayEnabled) {
                OverlayService.start(appContext)
                // 当前正在 App 界面里，新浮窗先藏起来，退出后再出现。
                OverlayService.setVisibleForApp(appContext, hidden = true)
            } else {
                OverlayService.stop(appContext)
            }
        } else if (new.overlayEnabled &&
            (old.overlayOpacity != new.overlayOpacity || old.overlayForeground != new.overlayForeground)
        ) {
            // 透明度 / 后台方式可以直接下发给正在运行的浮窗，不必重启服务。
            OverlayService.applySettingsAtRuntime(appContext, new.overlayOpacity, new.overlayForeground)
        }
        OverlaySettingsStore.mirror(appContext, new.overlayEnabled, new.overlayOpacity, new.overlayForeground)
        if (old.autoStartEnabled != new.autoStartEnabled) {
            BootReceiver.setEnabled(appContext, new.autoStartEnabled)
        }

        val now = System.currentTimeMillis()
        if (old.sourceType != new.sourceType) {
            // 切换数据源前先保存当前行程，避免丢失。
            tracker.commit(now, old, old.sourceType, engine.snapshot().socPct)?.let { saveTrip(it) }
            switchSource(new.sourceType)
        } else {
            if (old.capacityKwh != new.capacityKwh && engine.learnedKm() < 1f) {
                // 首次选择车型版本时，让基准电耗跟随电池版本默认值。
                engine.resetLearning()
            }
            when (new.sourceType) {
                SourceType.MANUAL -> (source as? ManualSource)?.refresh(new)
                SourceType.OBD -> {
                    if (old.obdPollMs != new.obdPollMs ||
                        old.obdSocPid != new.obdSocPid ||
                        old.obdSpeedPid != new.obdSpeedPid ||
                        old.obdTempPid != new.obdTempPid ||
                        old.obdSocScale != new.obdSocScale
                    ) {
                        (source as? ObdSource)?.reconfigure()
                    }
                }
                else -> Unit
            }
        }

        if (old.hudEnabled != new.hudEnabled) {
            hudServer.setEnabled(new.hudEnabled)
            applyFastSpeed()
        }

        val reading = source.reading.value
        val snap = if (reading.valid) engine.update(reading, new, now) else engine.recalc(new, now)
        publish(snap, reading, now)
    }

    fun setSource(type: SourceType) {
        updateSettings { it.copy(sourceType = type) }
    }

    fun connectObd(device: BtDeviceInfo) {
        val oldType = cfg.sourceType
        cfg = cfg.copy(
            sourceType = SourceType.OBD,
            obdAddress = device.address,
            obdName = device.name
        )
        settingsStore.save(cfg)
        if (oldType != SourceType.OBD) {
            switchSource(SourceType.OBD)
        } else {
            (source as? ObdSource)?.connect(device.address)
        }
        _events.tryEmit("正在连接 ${device.name}")
        _state.value = _state.value.copy(sourceType = SourceType.OBD, settings = cfg)
    }

    fun disconnectObd() {
        (source as? ObdSource)?.disconnect()
        _events.tryEmit("已断开 OBD")
    }

    fun refreshPairedDevices() {
        val list = ObdSource.pairedDevices()
        _state.value = _state.value.copy(obdPaired = list)
    }

    fun finishTrip() {
        val now = System.currentTimeMillis()
        val soc = engine.snapshot().socPct
        val record = tracker.commit(now, cfg, cfg.sourceType, soc)
        if (record != null) {
            saveTrip(record)
        } else {
            _events.tryEmit("本次行程太短，未保存")
        }
        publish(engine.recalc(cfg, now), source.reading.value, now)
    }

    fun clearTrips() {
        tripStore.clear()
        tripsCache = emptyList()
        recomputeSinceCharge()
        _state.value = _state.value.copy(trips = tripsCache)
        _events.tryEmit("行程记录已清空")
    }

    /** 手动结束本次充电并保存。 */
    fun finishChargeNow() {
        val current = activeCharge
        if (current == null) {
            _events.tryEmit("当前没有进行中的充电")
            return
        }
        val now = System.currentTimeMillis()
        val soc = engine.snapshot().socPct
        finishCharge(now, soc, current)
        _events.tryEmit("本次充电已保存")
        publish(engine.recalc(cfg, now), source.reading.value, now)
    }

    fun clearCharges() {
        chargeStore.clear()
        chargesCache = emptyList()
        activeCharge = null
        recomputeSinceCharge()
        _state.value = _state.value.copy(charges = chargesCache, activeCharge = null)
        _events.tryEmit("充电记录已清空")
    }

    /**
     * 导出当前全部本机数据（设置、学习模型、行程、充电记录）为 JSON 文本。
     * 只给用户自己保存，不上传。
     */
    fun exportBackupJson(): String = BackupStore.encode(
        settings = cfg,
        model = settingsStore.loadModel(),
        trips = tripsCache,
        charges = listOfNotNull(activeCharge) + chargesCache,
        tripStore = tripStore,
        chargeStore = chargeStore
    )

    /**
     * 从备份文本恢复。返回 null 表示成功，否则返回错误提示。
     * 覆盖前会先把当前数据自动备份一份，防止点错。
     */
    fun restoreBackup(text: String): String? {
        val data = BackupStore.decode(text, tripStore, chargeStore) ?: return "备份文件无法识别"
        runCatching { BackupStore.autoBackup(appContext, exportBackupJson()) }

        val old = cfg
        cfg = data.settings
        settingsStore.save(cfg)
        if (data.model != null) settingsStore.saveModel(data.model) else settingsStore.clearModel()
        engine.reloadModel()

        if (old.overlayEnabled != cfg.overlayEnabled) {
            if (cfg.overlayEnabled) OverlayService.start(appContext) else OverlayService.stop(appContext)
        }
        OverlaySettingsStore.mirror(appContext, cfg.overlayEnabled, cfg.overlayOpacity, cfg.overlayForeground)
        if (old.autoStartEnabled != cfg.autoStartEnabled) {
            BootReceiver.setEnabled(appContext, cfg.autoStartEnabled)
        }

        // 先切数据源（它会结束旧的进行中充电），再放回备份里的记录。
        if (old.sourceType != cfg.sourceType) switchSource(cfg.sourceType)
        hudServer.setEnabled(cfg.hudEnabled)
        applyFastSpeed()
        restartHudCollect()

        tripStore.save(data.trips)
        tripsCache = data.trips
        val ongoing = data.charges.firstOrNull { it.ongoing }
        activeCharge = ongoing
        chargesCache = data.charges.filterNot { it.ongoing }.sortedByDescending { it.startMs }
        chargeStore.save(listOfNotNull(activeCharge) + chargesCache)

        recomputeSinceCharge()
        lastSoc = -1f
        chargingUntil = 0L
        notChargingSinceMs = 0L
        val now = System.currentTimeMillis()
        val reading = source.reading.value
        val snap = if (reading.valid) engine.update(reading, cfg, now) else engine.recalc(cfg, now)
        publish(snap, reading, now)
        lastAutoBackupJson = null
        maybeAutoBackup(force = true)
        return null
    }

    /** 自动备份当前数据到「下载/海豚续航备份」，数据为空时不写。 */
    private fun maybeAutoBackup(force: Boolean = false) {
        if (tripsCache.isEmpty() && chargesCache.isEmpty() && activeCharge == null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoBackupMs < 10 * 60_000L) return
        val json = exportBackupJson()
        if (json == lastAutoBackupJson) {
            lastAutoBackupMs = now
            return
        }
        lastAutoBackupMs = now
        lastAutoBackupJson = json
        scope.launch { BackupStore.autoBackup(appContext, json) }
    }

    fun resetLearning() {
        engine.resetLearning()
        engine.resetTripTrend()
        _events.tryEmit("预测学习数据已重置")
        publish(engine.recalc(cfg, System.currentTimeMillis()), source.reading.value, System.currentTimeMillis())
    }

    fun resetDemo() {
        (source as? DemoSource)?.reset()
        val soc = source.reading.value.socPct ?: 72f
        tracker.reset(System.currentTimeMillis(), soc)
        _events.tryEmit("演示行程已重置")
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        val dt = ((now - lastTickMs) / 1000f).coerceIn(0.2f, 5f)
        lastTickMs = now

        val cfgNow = cfg
        val reading = source.reading.value
        // 手动输入没有实时数据流，不能按「30 秒没更新」判为断开。
        val stale = cfgNow.sourceType != SourceType.MANUAL && reading.valid &&
            reading.timestampMs > 0L && now - reading.timestampMs > 30_000L
        if (!reading.valid || stale) {
            // 车辆上电才有数据流：连续一段时间完全没数据，就当作已经下电，
            // 把「这次上电」的行程收尾。中途停车、等红灯不会切段。
            if (lastDataMs > 0L && now - lastDataMs >= POWER_OFF_COMMIT_MS) {
                tracker.commit(now, cfgNow, cfgNow.sourceType, tracker.currentSoc)
                    ?.let { saveTrip(it) }
                lastDataMs = 0L
            }
            _state.value = _state.value.copy(
                sourceType = cfgNow.sourceType,
                sourceStatus = if (stale) "数据已中断 · 请检查连接" else reading.status,
                connected = false,
                settings = cfgNow
            )
            return
        }
        lastDataMs = now

        val snap = engine.update(reading, cfgNow, now)
        val speed = (reading.speedKmh ?: 0f).coerceIn(0f, 220f)
        val soc = snap.socPct
        val distance = speed * dt / 3600f

        var energyWh = 0f
        when {
            // 瞬时功率偶尔会有尖峰，先夹到物理合理范围再积分。
            reading.powerKw != null ->
                energyWh = reading.powerKw.coerceIn(-40f, 150f) * dt * 1000f / 3600f
            cfgNow.sourceType.providesRealVehicleData() &&
                lastSoc >= 0f && soc < lastSoc - 0.0001f && speed > 0.5f -> {
                val dSoc = (lastSoc - soc).coerceAtMost(2f)
                energyWh = cfgNow.capacityKwh * cfgNow.sohPct / 100f * dSoc * 10f
            }
            speed > 0.5f -> energyWh = snap.consumptionWhKm * distance
        }

        // 车机 BMS 的「充电中」最可靠；其次是真实充电功率；都没有时退回 SOC 上升判断。
        // 放电中（状态 3 / 11）一票否决：即便个别功率残值非空，也不许开充电记录。
        val carDischarging = reading.chargeBatteryState == 3 || reading.chargeBatteryState == 11
        val carCharging = reading.chargeBatteryState == 1
        val realCharging = !carDischarging &&
            ((reading.chargePowerKw ?: 0f) > 0.2f || carCharging)
        val socRiseCharging = !carDischarging &&
            lastSoc >= 0f && soc > lastSoc + 0.35f && speed < 2f
        val chargingNow = cfgNow.sourceType.providesRealVehicleData() &&
            speed < 2f && (realCharging || socRiseCharging)
        if (chargingNow) {
            tracker.commit(now, cfgNow, cfgNow.sourceType, soc)?.let { saveTrip(it) }
            chargingUntil = now + 45_000L
            trackCharge(now, cfgNow, reading, soc)
        } else {
            maybeFinishCharge(now, soc, speed, reading)
            if (cfgNow.sourceType != SourceType.MANUAL &&
                (speed > 1f || (reading.powerKw ?: 0f) > 0.3f)
            ) {
                tracker.add(
                    distanceKm = distance,
                    energyWh = energyWh,
                    speedKmh = speed,
                    tempC = snap.ambientC,
                    soc = soc,
                    nowMs = now,
                    dtSec = dt,
                    cfg = cfgNow,
                    source = cfgNow.sourceType,
                    learningEnabled = cfgNow.sourceType.providesRealVehicleData(),
                    // 250ms 内位移小于 1 米时基本是车速噪声，只更新均速/温度，不记里程。
                    skipShort = distance < 0.001f,
                    carTotalKwh = reading.carTotalKwh
                )
            }
        }

        lastSoc = soc

        val chargingActive = realCharging || now < chargingUntil || activeCharge != null
        checkAlerts(cfgNow, snap, chargingActive)

        if (now > chargingUntil && activeCharge == null) {
            tracker.maybeAutoCommit(now, cfgNow, cfgNow.sourceType, soc)?.let { saveTrip(it) }
        }

        publish(snap, reading, now)
    }

    private fun trackCharge(
        now: Long,
        cfg: AppSettings,
        reading: VehicleReading,
        soc: Float
    ) {
        lastChargeActivityMs = now
        notChargingSinceMs = 0L
        val power = reading.chargePowerKw?.takeIf { it > 0.2f }
        val current = activeCharge
        if (current == null) {
            activeCharge = ChargeRecord(
                id = now,
                startMs = now,
                endMs = now,
                startSoc = soc,
                endSoc = soc,
                energyKwh = 0f,
                peakPowerKw = power,
                source = cfg.sourceType,
                ongoing = true,
                samples = listOfNotNull(power?.let { ChargeSample(soc, it, now) })
            )
            chargePersistMs = 0L
            lastChargeSampleMs = now
        } else {
            val endSoc = maxOf(current.endSoc, soc)
            // 充电功率对时间积分，得到「桩端实际灌进电池的度数」。
            // 只在两次采样间隔 ≤10 秒时累加，避免 App 被系统挂起后把空档当成满功率。
            val dtH = if (lastChargeSampleMs > 0L) {
                (now - lastChargeSampleMs) / 3_600_000f
            } else {
                0f
            }
            val deliveredWh = if (power != null && dtH in 0f..(10f / 3600f)) {
                current.deliveredWh + power * dtH * 1000f
            } else {
                current.deliveredWh
            }
            // 曲线每 60 秒或 SOC 涨 1% 记一个点，最多留 180 个，够一次完整充电。
            val lastSample = current.samples.lastOrNull()
            val addSample = power != null && (
                lastSample == null ||
                    now - lastSample.atMs >= 60_000L ||
                    soc - lastSample.socPct >= 1f
                )
            val samples = if (addSample) {
                (current.samples + ChargeSample(soc, power, now)).takeLast(180)
            } else {
                current.samples
            }
            activeCharge = current.copy(
                endMs = now,
                endSoc = endSoc,
                energyKwh = chargeEnergyKwh(cfg, current.startSoc, endSoc),
                peakPowerKw = listOfNotNull(current.peakPowerKw, power).maxOrNull(),
                source = cfg.sourceType,
                deliveredWh = deliveredWh,
                samples = samples
            )
            lastChargeSampleMs = now
        }
        if (now - chargePersistMs >= 30_000L) {
            persistCharges()
            chargePersistMs = now
        }
    }

    private fun maybeFinishCharge(now: Long, soc: Float, speed: Float, reading: VehicleReading) {
        val current = activeCharge ?: return
        // 进程重启后先给 20 分钟宽限，避免刚恢复就误判充电结束。
        if (lastChargeActivityMs == 0L) {
            lastChargeActivityMs = now
            return
        }
        // 车机明确说不在充电（结束 / 就绪 / 放电）时，连续 3 分钟就收尾，
        // 不用再等满 20 分钟的兜底超时。
        val carSaysNotCharging = reading.chargeBatteryState != null &&
            reading.chargeBatteryState != 1
        if (carSaysNotCharging) {
            if (notChargingSinceMs == 0L) notChargingSinceMs = now
        } else {
            notChargingSinceMs = 0L
        }
        val endedByCar = notChargingSinceMs > 0L &&
            now - notChargingSinceMs >= 3 * 60_000L
        val unplugged = reading.chargeGunConnected == false
        val idleMs = now - lastChargeActivityMs
        if (speed > 3f || idleMs > 20 * 60_000L || endedByCar ||
            (unplugged && idleMs > 3 * 60_000L)
        ) {
            // 结束时间取最后一次真正在充电的时刻，避免把检测宽限期算进充电时长。
            finishCharge(now, soc, current, endMs = lastChargeActivityMs)
        }
    }

    private fun finishCharge(now: Long, soc: Float, current: ChargeRecord, endMs: Long = now) {
        val endSoc = maxOf(current.endSoc, soc)
        val record = current.copy(
            endMs = endMs.coerceAtLeast(current.startMs),
            endSoc = endSoc,
            energyKwh = chargeEnergyKwh(cfg, current.startSoc, endSoc),
            ongoing = false
        )
        activeCharge = null
        lastChargeActivityMs = 0L
        notChargingSinceMs = 0L
        if (record.socAdded >= 0.8f || record.energyKwh >= 0.3f) {
            chargesCache = (listOf(record) + chargesCache).take(100)
        }
        persistCharges()
        // 充电结束＝「自上次充电以来」重新计数。
        recomputeSinceCharge()
    }

    /** 以最近一次充电结束时刻为起点，汇总之后的行程（已保存 + 正在进行的）。 */
    private fun recomputeSinceCharge() {
        val since = chargesCache.maxByOrNull { it.endMs }?.endMs ?: 0L
        sinceChargeSinceMs = since
        var km = 0f
        var wh = 0f
        for (t in tripsCache) {
            if (t.startMs >= since) {
                km += t.distanceKm
                wh += t.energyWh
            }
        }
        sinceChargeKm = km
        sinceChargeWh = wh
    }

    private fun chargeEnergyKwh(cfg: AppSettings, startSoc: Float, endSoc: Float): Float =
        (cfg.capacityKwh * cfg.sohPct / 100f * ((endSoc - startSoc) / 100f)).coerceAtLeast(0f)

    private fun persistCharges() {
        chargeStore.save(listOfNotNull(activeCharge) + chargesCache)
        maybeAutoBackup()
    }

    private fun expireStaleCharge() {
        val current = activeCharge ?: return
        val now = System.currentTimeMillis()
        if (now - current.endMs <= 12 * 3_600_000L) return
        activeCharge = null
        val record = current.copy(
            energyKwh = chargeEnergyKwh(cfg, current.startSoc, current.endSoc),
            ongoing = false
        )
        if (record.socAdded >= 0.8f || record.energyKwh >= 0.3f) {
            chargesCache = (listOf(record) + chargesCache).take(100)
        }
        persistCharges()
    }

    private fun checkAlerts(cfg: AppSettings, snap: RangeSnapshot, charging: Boolean) {
        val real = cfg.sourceType.providesRealVehicleData()
        if (!real) {
            lowSocAlerted = false
            tempHighAlerted = false
            tempLowAlerted = false
            return
        }

        if (!cfg.alertLowSocEnabled) {
            lowSocAlerted = false
        } else if (!charging && snap.socPct <= AlertNotifier.LOW_SOC_PCT) {
            if (!lowSocAlerted) {
                alerts.lowSoc(snap.socPct.toInt())
                lowSocAlerted = true
            }
        } else if (snap.socPct > AlertNotifier.LOW_SOC_PCT + 5f || charging) {
            lowSocAlerted = false
        }

        val temp = snap.batteryC
        if (!cfg.alertBatteryTempEnabled || temp == null) {
            tempHighAlerted = false
            tempLowAlerted = false
            return
        }
        if (temp >= AlertNotifier.TEMP_HIGH_C) {
            if (!tempHighAlerted) {
                alerts.batteryTemp(temp.toInt())
                tempHighAlerted = true
            }
        } else if (temp < AlertNotifier.TEMP_HIGH_C - 3) {
            tempHighAlerted = false
        }
        if (temp <= AlertNotifier.TEMP_LOW_C) {
            if (!tempLowAlerted) {
                alerts.batteryTemp(temp.toInt())
                tempLowAlerted = true
            }
        } else if (temp > AlertNotifier.TEMP_LOW_C + 4) {
            tempLowAlerted = false
        }
    }

    private fun publish(snap: RangeSnapshot, reading: VehicleReading, now: Long) {
        val tripDistance = tracker.distanceKm
        val tripEnergy = tracker.energyWh.coerceAtLeast(0f)
        // 短行程里 Z 字积分很容易被几个尖峰带偏。完全按 BYDMate 的 computeKwh：
        //  1) 车机累计电表差（车机自己的口径）；
        //  2) SOC 差 × 容量；
        //  3) 都没有时才用逐秒积分。
        val bydEnergy = tracker.bydmateEnergyWh(cfg, snap.socPct)
        val robustEnergy = bydEnergy?.first ?: tripEnergy
        val energyFromCar = bydEnergy?.second == true
        val tripConsumption = if (tripDistance > 0.3f) {
            (robustEnergy / tripDistance).coerceIn(0f, 500f)
        } else {
            snap.consumptionWhKm
        }
        val stale = reading.timestampMs > 0L && now - reading.timestampMs > 30_000L
        val connected = when (cfg.sourceType) {
            SourceType.DEMO, SourceType.MANUAL -> true
            SourceType.OBD, SourceType.BROADCAST, SourceType.BYD -> reading.valid && !stale
        }

        // 车机 BMS 直接给的剩余电量优先；超出物理范围就当没读到，回退到「容量 × SOC」。
        val carRemain = reading.carRemainKwh
            ?.takeIf { it > 0.2f && it <= cfg.capacityKwh * 1.2f + 1f }

        _state.value = UiState(
            ready = true,
            sourceType = cfg.sourceType,
            sourceStatus = reading.status,
            connected = connected,
            rangeKm = snap.rangeKm,
            lowKm = snap.lowKm,
            highKm = snap.highKm,
            socPct = snap.socPct,
            ratedRangeKm = snap.ratedRangeKm,
            carRangeKm = reading.carRangeKm,
            usableKwh = snap.usableKwh,
            remainingKwh = carRemain ?: snap.remainingKwh,
            remainingFromCar = carRemain != null,
            carSohPct = reading.carSohPct,
            consumptionWhKm = snap.consumptionWhKm,
            tripConsumptionWhKm = tripConsumption,
            tripEnergyFromCar = energyFromCar,
            carConsumptionWhKm = reading.carConsumptionWhKm,
            carTripEnergyWh = reading.carTripEnergyWh,
            powerKw = reading.powerKw,
            speedKmh = snap.speedKmh,
            ambientC = snap.ambientC,
            batteryC = snap.batteryC,
            hvacOn = reading.hvacOn,
            chargePowerKw = reading.chargePowerKw,
            dischargePowerKw = reading.dischargePowerKw,
            chargeRemainMin = reading.chargeRemainMin,
            chargeGunConnected = reading.chargeGunConnected,
            chargeGunLabel = reading.chargeGunLabel,
            chargeVoltageV = reading.chargeVoltageV,
            chargeCurrentA = reading.chargeCurrentA,
            chargeBatteryState = reading.chargeBatteryState,
            hudConnected = hudServer.clientConnected.value,
            tirePressureKpa = reading.tirePressureKpa,
            activeCharge = activeCharge,
            charges = chargesCache,
            confidence = snap.confidence,
            uncertaintyPct = snap.uncertaintyPct,
            trend = snap.trend,
            trendDeltaKm = snap.trendDeltaKm,
            timeRemainingMin = snap.timeRemainingMin,
            tripDistanceKm = tripDistance,
            tripEnergyWh = tripEnergy,
            tripDurationMs = tracker.durationMs(now),
            tripAvgSpeed = tracker.avgSpeed(),
            charging = !(reading.chargeBatteryState == 3 || reading.chargeBatteryState == 11) &&
                ((reading.chargePowerKw ?: 0f) > 0.2f ||
                    reading.chargeBatteryState == 1 ||
                    now < chargingUntil || activeCharge != null),
            learnedBaseWhKm = engine.learnedBase(),
            learnedKm = engine.learnedKm(),
            settings = cfg,
            trips = tripsCache,
            sinceChargeKm = sinceChargeKmForDisplay(tripDistance),
            sinceChargeWh = sinceChargeWhForDisplay(robustEnergy),
            sinceChargeSinceMs = sinceChargeSinceMs,
            obdPaired = _state.value.obdPaired
        )
    }

    /** 已保存行程的汇总 + 正在进行且开始于上次充电之后的这一趟。 */
    private fun sinceChargeKmForDisplay(activeTripKm: Float): Float =
        sinceChargeKm + if (tracker.startMs > 0L && tracker.startMs >= sinceChargeSinceMs) activeTripKm else 0f

    private fun sinceChargeWhForDisplay(activeTripWh: Float): Float =
        sinceChargeWh + if (tracker.startMs > 0L && tracker.startMs >= sinceChargeSinceMs) activeTripWh else 0f

    private fun saveTrip(record: TripRecord) {
        // 内部采集提到 250ms 后 1 km 就会产生一条记录，太碎；
        // 短于 1 km 的行程直接丢，1~2 km 的并入下一条，避免行程列表被碎片刷屏。
        if (record.distanceKm < 1f) return
        if (record.distanceKm < 2f) {
            pendingShortTrip = pendingShortTrip?.let { mergeTrips(it, record) } ?: record
            return
        }
        pendingShortTrip?.let {
            tripStore.add(it)
            pendingShortTrip = null
        }
        tripStore.add(record)
        tripsCache = tripStore.load()
        recomputeSinceCharge()
        maybeAutoBackup()
        _events.tryEmit(
            String.format(
                Locale.US,
                "行程已保存 · %.1f km",
                record.distanceKm
            )
        )
    }

    /** 两段短行程拼成一段：里程、电量、SOC 连续，均速按加权平均。 */
    private fun mergeTrips(a: TripRecord, b: TripRecord): TripRecord {
        val dist = a.distanceKm + b.distanceKm
        val dur = (b.endMs - a.startMs).coerceAtLeast(1L)
        return a.copy(
            endMs = b.endMs,
            distanceKm = dist,
            energyWh = a.energyWh + b.energyWh,
            socEnd = b.socEnd,
            avgSpeedKmh = if (dur > 0L) (dist / (dur / 3_600_000f)).coerceIn(0f, 220f) else 0f,
            tempC = (a.tempC + b.tempC) / 2f
        )
    }

    /** HUD 开启时让 BYD 直读以 50ms 只读车速，其他数据源本身的节奏不变；演示模式下顺带喂模拟导航。 */
    private fun applyFastSpeed() {
        (source as? BydSource)?.setFastSpeedEnabled(cfg.hudEnabled)
        restartDemoNavi()
    }

    /**
     * 演示模式下每秒生成一条假导航数据轮播（巡航→直行→靠左→左转→右转带测速），
     * 方便不开车先在家验证手机 HUD 的导航行显示。只在演示模式+HUD 开启时跑，
     * 真实数据源下完全不存在。
     */
    private fun restartDemoNavi() {
        demoNaviJob?.cancel()
        demoNaviJob = null
        if (!cfg.hudEnabled || cfg.sourceType != SourceType.DEMO) return
        demoNaviJob = scope.launch {
            var step = 0
            while (isActive) {
                hudServer.offerNavi(demoNaviStep(step))
                step++
                delay(1_000L)
            }
        }
    }

    private fun demoNaviStep(step: Int): NaviData {
        val now = SystemClock.elapsedRealtime()
        // 模拟位置沿路线持续往前走（每步约 40 米），不然地图页收到数据也不知道往哪动。
        val simLat = 31.298886 + step * 0.00035
        val simLng = 121.485000 + step * 0.00018
        fun base(
            icon: Int,
            arrow: Int,
            naviType: Int,
            seg: Int = 0,
            curRoad: String = "中山路",
            nextRoad: String = "",
            heading: Int = 45
        ): NaviData = NaviData(
            icon = icon,
            arrow = arrow,
            naviType = naviType,
            segRemainDistM = seg,
            routeRemainDistM = 5_200 - seg,
            routeRemainTimeSec = 900,
            etaText = "14:30",
            curRoad = curRoad,
            nextRoad = nextRoad,
            destName = "市民中心",
            speedLimit = 60,
            carDirection = heading,
            lat = simLat,
            lng = simLng,
            updatedAtElapsedMs = now
        )
        return when (step % 6) {
            0 -> base(icon = 0, arrow = 0, naviType = 0)
            1 -> base(icon = 59, arrow = 0, naviType = 1, seg = 800, nextRoad = "人民路")
                .apply {
                    laneIcons = listOf(0, 0, 0)
                    laneAdvised = listOf(false, true, false)
                }
            2 -> base(icon = 2, arrow = 4, naviType = 1, seg = 350, nextRoad = "环城西路", heading = 80)
                .apply {
                    laneIcons = listOf(0, 1, 2)
                    laneAdvised = listOf(false, false, true)
                }
            3 -> base(icon = 17, arrow = 1, naviType = 1, seg = 200, nextRoad = "解放大道", heading = 90)
                .apply {
                    laneIcons = listOf(2, 2, 0)
                    laneAdvised = listOf(true, false, false)
                }
            4 -> base(icon = 17, arrow = 1, naviType = 1, seg = 80, nextRoad = "解放大道", heading = 95)
                .apply {
                    laneIcons = listOf(2, 0)
                    laneAdvised = listOf(true, false)
                }
            else -> base(icon = 26, arrow = 2, naviType = 1, seg = 1200, nextRoad = "滨江路", heading = 180)
                .apply {
                    cameraSpeed = 60
                    cameraDistM = 300
                    laneIcons = listOf(0, 3)
                    laneAdvised = listOf(false, true)
                }
        }
    }

    /**
     * 直接收集当前数据源的 reading 流喂给 HUD，绕开 250ms 的 tick 汇总，
     * 这样车速一变（直读模式下最快约 50ms 一帧）就能立刻推送。
     * 数据无效时不 offer，HudServer 的缓存会过期并改发无车速行。
     */
    private fun restartHudCollect() {
        hudCollectJob?.cancel()
        hudCollectJob = scope.launch {
            source.reading.collect { reading ->
                if (reading.valid) {
                    hudServer.offer(reading.speedKmh, reading.socPct, reading.powerKw)
                }
            }
        }
    }

    private fun switchSource(type: SourceType) {
        val now = System.currentTimeMillis()
        activeCharge?.let { finishCharge(now, engine.snapshot().socPct, it) }
        runCatching { source.stop() }
        source = createSource(type)
        source.start()
        applyFastSpeed()
        restartHudCollect()
        lastSoc = -1f
        chargingUntil = 0L
        engine.resetTripTrend()
        val soc = source.reading.value.socPct ?: engine.snapshot().socPct
        tracker.reset(System.currentTimeMillis(), soc)
    }

    private fun createSource(type: SourceType): VehicleSource = when (type) {
        SourceType.DEMO -> DemoSource { cfg.capacityKwh }
        SourceType.MANUAL -> ManualSource(cfg)
        SourceType.OBD -> ObdSource(appContext) { cfg }
        SourceType.BROADCAST -> BroadcastSource(appContext)
        SourceType.BYD -> BydSource(appContext)
    }

    private companion object {
        /** App 汇总周期：车速、电耗四条/秒，和车机仪表同步。 */
        const val TICK_MS = 250L
        /** 数据流中断多久算车辆已下电（并给行程收尾）。 */
        const val POWER_OFF_COMMIT_MS = 3 * 60_000L
    }
}

/** OBD / 广播 / BYD 直读都来自真实车辆，可用于行程与学习。 */
private fun SourceType.providesRealVehicleData(): Boolean =
    this == SourceType.OBD || this == SourceType.BROADCAST || this == SourceType.BYD
