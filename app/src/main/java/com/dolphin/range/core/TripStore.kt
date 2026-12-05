package com.dolphin.range.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class TripStore(context: Context) {
    private val prefs = context.getSharedPreferences("dolphin_trips", Context.MODE_PRIVATE)

    fun load(): List<TripRecord> {
        val raw = prefs.getString("items", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        TripRecord(
                            id = o.optLong("id"),
                            startMs = o.optLong("start"),
                            endMs = o.optLong("end"),
                            distanceKm = o.optDouble("dist", 0.0).toFloat(),
                            energyWh = o.optDouble("energy", 0.0).toFloat(),
                            socStart = o.optDouble("socStart", 0.0).toFloat(),
                            socEnd = o.optDouble("socEnd", 0.0).toFloat(),
                            avgSpeedKmh = o.optDouble("avgSpeed", 0.0).toFloat(),
                            tempC = o.optDouble("temp", 0.0).toFloat(),
                            source = runCatching {
                                SourceType.valueOf(o.optString("source", SourceType.DEMO.name))
                            }.getOrDefault(SourceType.DEMO),
                            energyFromCarMeter = o.optBoolean("carMeter", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun add(record: TripRecord) {
        val list = load().toMutableList()
        list.add(0, record)
        val trimmed = list.take(200)
        val arr = JSONArray()
        trimmed.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("start", r.startMs)
                    .put("end", r.endMs)
                    .put("dist", r.distanceKm.toDouble())
                    .put("energy", r.energyWh.toDouble())
                    .put("socStart", r.socStart.toDouble())
                    .put("socEnd", r.socEnd.toDouble())
                    .put("avgSpeed", r.avgSpeedKmh.toDouble())
                    .put("temp", r.tempC.toDouble())
                    .put("source", r.source.name)
                    .put("carMeter", r.energyFromCarMeter)
            )
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove("items").apply()
    }
}
