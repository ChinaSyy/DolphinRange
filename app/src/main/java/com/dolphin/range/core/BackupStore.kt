package com.dolphin.range.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 本机数据备份：设置、学习模型、行程、充电记录。
 *
 * 只包含 App 自己的数据，不含位置、账号或车辆标识。
 * Android 10 起通过 MediaStore 写到「下载/海豚续航备份」，不需要存储权限；
 * 更老的系统写到公共下载目录，没有权限时静默失败。
 */
object BackupStore {
    private const val FORMAT = 1
    private const val APP_TAG = "DolphinRange"
    private const val DIR_NAME = "海豚续航备份"
    private const val FILE_NAME = "DolphinRange-backup.json"
    private const val PREV_NAME = "DolphinRange-backup-prev.json"
    private const val MIME = "application/json"

    data class Backup(
        val settings: AppSettings,
        val model: LearnedModel?,
        val trips: List<TripRecord>,
        val charges: List<ChargeRecord>,
        val exportedAtMs: Long
    )

    fun encode(
        settings: AppSettings,
        model: LearnedModel?,
        trips: List<TripRecord>,
        charges: List<ChargeRecord>,
        tripStore: TripStore,
        chargeStore: ChargeStore
    ): String {
        val o = JSONObject()
            .put("app", APP_TAG)
            .put("format", FORMAT)
            .put("exportedAt", System.currentTimeMillis())
            .put("settings", encodeSettings(settings))
            .put("trips", JSONArray(tripStore.encodeJson(trips)))
            .put("charges", JSONArray(chargeStore.encodeJson(charges)))
            .put("tripCount", trips.size)
            .put("chargeCount", charges.size)
        o.put("model", model?.let { encodeModel(it) } ?: JSONObject.NULL)
        return o.toString()
    }

    /**
     * 解析备份。只在能确认是海豚续航备份、且记录数量对得上时返回结果，
     * 避免把随便一个 JSON 当成备份去覆盖本机数据。
     */
    fun decode(text: String, trips: TripStore, charges: ChargeStore): Backup? = runCatching {
        val o = JSONObject(text)
        if (o.optString("app") != APP_TAG) return null
        if (o.optInt("format", 0) != FORMAT) return null
        val settingsObj = o.optJSONObject("settings") ?: return null
        val tripArr = o.optJSONArray("trips") ?: JSONArray()
        val chargeArr = o.optJSONArray("charges") ?: JSONArray()
        val parsedTrips = trips.parse(tripArr.toString())
        val parsedCharges = charges.parse(chargeArr.toString())
        // 数量对不上说明文件被截断或改坏了，不恢复。
        if (o.optInt("tripCount", -1) >= 0 && parsedTrips.size != o.optInt("tripCount")) return null
        if (o.optInt("chargeCount", -1) >= 0 && parsedCharges.size != o.optInt("chargeCount")) return null
        return Backup(
            settings = decodeSettings(settingsObj),
            model = o.optJSONObject("model")?.let { decodeModel(it) },
            trips = parsedTrips,
            charges = parsedCharges,
            exportedAtMs = o.optLong("exportedAt", 0L)
        )
    }.getOrNull()

    /** 自动备份：内容为空时不写，避免把已经清空的 App 覆盖掉真正的备份。 */
    fun autoBackup(context: Context, json: String): Boolean {
        if (json.isBlank()) return false
        return runCatching {
            val current = readAutoBackup(context)
            if (!current.isNullOrBlank() && current != json) {
                write(context, PREV_NAME, current)
            }
            write(context, FILE_NAME, json)
            true
        }.getOrDefault(false)
    }

    fun readAutoBackup(context: Context): String? = runCatching {
        read(context, FILE_NAME)
    }.getOrNull()

    fun autoBackupPath(): String = "下载/$DIR_NAME/$FILE_NAME"

    private fun write(context: Context, name: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/$DIR_NAME/"
            val existing = queryDownload(context, name, relative)
            if (existing != null) {
                resolver.openOutputStream(existing, "wt")?.use { it.write(text.toByteArray()) }
                return
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, MIME)
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                DIR_NAME
            )
            if (!dir.exists()) dir.mkdirs()
            File(dir, name).writeText(text)
        }
    }

    private fun read(context: Context, name: String): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/$DIR_NAME/"
            val uri = queryDownload(context, name, relative) ?: return null
            return context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }
        val file = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "$DIR_NAME/$name"
        )
        return if (file.exists()) file.readText() else null
    }

    private fun queryDownload(context: Context, name: String, relative: String): Uri? {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?"
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            arrayOf(name, relative),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
            }
        }
        return null
    }

    private fun encodeSettings(s: AppSettings): JSONObject = JSONObject()
        .put("source", s.sourceType.name)
        .put("capacity", s.capacityKwh.toDouble())
        .put("soh", s.sohPct.toDouble())
        .put("reserve", s.reservePct.toDouble())
        .put("manualTemp", s.manualTempC.toDouble())
        .put("manualSoc", s.manualSoc.toDouble())
        .put("manualSpeed", s.manualSpeed.toDouble())
        .put("manualTripKm", s.manualTripKm)
        .put("manualTripKwh", s.manualTripKwh)
        .put("manualTripMin", s.manualTripMin)
        .put("learningRate", s.learningRate.toDouble())
        .put("overlayEnabled", s.overlayEnabled)
        .put("overlayOpacity", s.overlayOpacity.toDouble())
        .put("overlayForeground", s.overlayForeground)
        .put("autoStart", s.autoStartEnabled)
        .put("alertLowSoc", s.alertLowSocEnabled)
        .put("alertBatteryTemp", s.alertBatteryTempEnabled)
        .put("obdAddress", s.obdAddress)
        .put("obdName", s.obdName)
        .put("obdSocPid", s.obdSocPid)
        .put("obdSpeedPid", s.obdSpeedPid)
        .put("obdTempPid", s.obdTempPid)
        .put("obdPollMs", s.obdPollMs)
        .put("obdSocScale", s.obdSocScale)

    private fun decodeSettings(o: JSONObject): AppSettings {
        val d = AppSettings()
        return AppSettings(
            sourceType = runCatching {
                SourceType.valueOf(o.optString("source", d.sourceType.name))
            }.getOrDefault(d.sourceType),
            capacityKwh = o.optDouble("capacity", d.capacityKwh.toDouble()).toFloat(),
            sohPct = o.optDouble("soh", d.sohPct.toDouble()).toFloat(),
            reservePct = o.optDouble("reserve", d.reservePct.toDouble()).toFloat(),
            manualTempC = o.optDouble("manualTemp", d.manualTempC.toDouble()).toFloat(),
            manualSoc = o.optDouble("manualSoc", d.manualSoc.toDouble()).toFloat(),
            manualSpeed = o.optDouble("manualSpeed", d.manualSpeed.toDouble()).toFloat(),
            manualTripKm = o.optString("manualTripKm", d.manualTripKm),
            manualTripKwh = o.optString("manualTripKwh", d.manualTripKwh),
            manualTripMin = o.optString("manualTripMin", d.manualTripMin),
            learningRate = o.optDouble("learningRate", d.learningRate.toDouble()).toFloat(),
            overlayEnabled = o.optBoolean("overlayEnabled", d.overlayEnabled),
            overlayOpacity = o.optDouble("overlayOpacity", d.overlayOpacity.toDouble())
                .toFloat().coerceIn(0f, 1f),
            overlayForeground = o.optBoolean("overlayForeground", d.overlayForeground),
            autoStartEnabled = o.optBoolean("autoStart", d.autoStartEnabled),
            alertLowSocEnabled = o.optBoolean("alertLowSoc", d.alertLowSocEnabled),
            alertBatteryTempEnabled = o.optBoolean("alertBatteryTemp", d.alertBatteryTempEnabled),
            obdAddress = o.optString("obdAddress", d.obdAddress),
            obdName = o.optString("obdName", d.obdName),
            obdSocPid = o.optString("obdSocPid", d.obdSocPid),
            obdSpeedPid = o.optString("obdSpeedPid", d.obdSpeedPid),
            obdTempPid = o.optString("obdTempPid", d.obdTempPid),
            obdPollMs = o.optInt("obdPollMs", d.obdPollMs),
            obdSocScale = o.optString("obdSocScale", d.obdSocScale)
        )
    }

    private fun encodeModel(m: LearnedModel): JSONObject = JSONObject()
        .put("baseWhKm", m.baseWhKm.toDouble())
        .put("variance", m.variance.toDouble())
        .put("learnedKm", m.learnedKm.toDouble())

    private fun decodeModel(o: JSONObject): LearnedModel? {
        val base = o.optDouble("baseWhKm", 0.0).toFloat()
        if (base !in 40f..300f) return null
        return LearnedModel(
            baseWhKm = base,
            variance = o.optDouble("variance", 0.0).toFloat().coerceAtLeast(1f),
            learnedKm = o.optDouble("learnedKm", 0.0).toFloat().coerceAtLeast(0f)
        )
    }
}
