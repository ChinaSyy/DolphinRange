package com.dolphin.range.core

import android.content.Context
import android.content.SharedPreferences

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("dolphin_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            sourceType = enumOr(prefs.getString("source", null), d.sourceType),
            capacityKwh = prefs.getFloat("capacity", d.capacityKwh),
            sohPct = prefs.getFloat("soh", d.sohPct),
            reservePct = prefs.getFloat("reserve", d.reservePct),
            manualTempC = prefs.getFloat("manual_temp", d.manualTempC),
            manualSoc = prefs.getFloat("manual_soc", d.manualSoc),
            manualSpeed = prefs.getFloat("manual_speed", d.manualSpeed),
            manualTripKm = prefs.getString("manual_trip_km", d.manualTripKm) ?: d.manualTripKm,
            manualTripKwh = prefs.getString("manual_trip_kwh", d.manualTripKwh) ?: d.manualTripKwh,
            manualTripMin = prefs.getString("manual_trip_min", d.manualTripMin) ?: d.manualTripMin,
            learningRate = prefs.getFloat("learning_rate", d.learningRate),
            overlayEnabled = prefs.getBoolean("overlay_enabled", d.overlayEnabled),
            overlayOpacity = prefs.getFloat("overlay_opacity", d.overlayOpacity).coerceIn(0f, 1f),
            overlayForeground = prefs.getBoolean("overlay_foreground", d.overlayForeground),
            autoStartEnabled = prefs.getBoolean("auto_start_enabled", d.autoStartEnabled),
            alertLowSocEnabled = prefs.getBoolean("alert_low_soc", d.alertLowSocEnabled),
            alertBatteryTempEnabled = prefs.getBoolean("alert_battery_temp", d.alertBatteryTempEnabled),
            obdAddress = prefs.getString("obd_address", d.obdAddress) ?: d.obdAddress,
            obdName = prefs.getString("obd_name", d.obdName) ?: d.obdName,
            obdSocPid = prefs.getString("obd_soc_pid", d.obdSocPid) ?: d.obdSocPid,
            obdSpeedPid = prefs.getString("obd_speed_pid", d.obdSpeedPid) ?: d.obdSpeedPid,
            obdTempPid = prefs.getString("obd_temp_pid", d.obdTempPid) ?: d.obdTempPid,
            obdPollMs = prefs.getInt("obd_poll_ms", d.obdPollMs),
            obdSocScale = prefs.getString("obd_soc_scale", d.obdSocScale) ?: d.obdSocScale
        )
    }

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("source", s.sourceType.name)
            .putFloat("capacity", s.capacityKwh)
            .putFloat("soh", s.sohPct)
            .putFloat("reserve", s.reservePct)
            .putFloat("manual_temp", s.manualTempC)
            .putFloat("manual_soc", s.manualSoc)
            .putFloat("manual_speed", s.manualSpeed)
            .putString("manual_trip_km", s.manualTripKm)
            .putString("manual_trip_kwh", s.manualTripKwh)
            .putString("manual_trip_min", s.manualTripMin)
            .putFloat("learning_rate", s.learningRate)
            .putBoolean("overlay_enabled", s.overlayEnabled)
            .putFloat("overlay_opacity", s.overlayOpacity)
            .putBoolean("overlay_foreground", s.overlayForeground)
            .putBoolean("auto_start_enabled", s.autoStartEnabled)
            .putBoolean("alert_low_soc", s.alertLowSocEnabled)
            .putBoolean("alert_battery_temp", s.alertBatteryTempEnabled)
            .putString("obd_address", s.obdAddress)
            .putString("obd_name", s.obdName)
            .putString("obd_soc_pid", s.obdSocPid)
            .putString("obd_speed_pid", s.obdSpeedPid)
            .putString("obd_temp_pid", s.obdTempPid)
            .putInt("obd_poll_ms", s.obdPollMs)
            .putString("obd_soc_scale", s.obdSocScale)
            .apply()
    }

    fun loadModel(): LearnedModel? {
        if (!prefs.contains("model_base")) return null
        val base = prefs.getFloat("model_base", 0f)
        if (base <= 1f) return null
        return LearnedModel(
            baseWhKm = base,
            variance = prefs.getFloat("model_variance", 0f),
            learnedKm = prefs.getFloat("model_km", 0f)
        )
    }

    fun saveModel(model: LearnedModel) {
        prefs.edit()
            .putFloat("model_base", model.baseWhKm)
            .putFloat("model_variance", model.variance)
            .putFloat("model_km", model.learnedKm)
            .apply()
    }

    fun clearModel() {
        prefs.edit()
            .remove("model_base")
            .remove("model_variance")
            .remove("model_km")
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(value: String?, fallback: T): T =
        runCatching { enumValueOf<T>(value ?: "") }.getOrDefault(fallback)
}

data class LearnedModel(
    val baseWhKm: Float,
    val variance: Float,
    val learnedKm: Float
)

fun defaultBaseWhKm(capacityKwh: Float): Float =
    if (capacityKwh < 36f) 100f else 112f
