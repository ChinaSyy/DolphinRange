package com.dolphin.range.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 充电记录本机存储。最多保留 100 条，含一条进行中的记录（ongoing = true）。 */
class ChargeStore(context: Context) {
    private val prefs = context.getSharedPreferences("dolphin_charges", Context.MODE_PRIVATE)

    fun load(): List<ChargeRecord> {
        val raw = prefs.getString("items", null) ?: return emptyList()
        return parse(raw)
    }

    /** 解析存储/备份里的 JSON 数组；格式不对时返回空列表，不抛异常。 */
    fun parse(raw: String): List<ChargeRecord> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    ChargeRecord(
                        id = o.optLong("id"),
                        startMs = o.optLong("start"),
                        endMs = o.optLong("end"),
                        startSoc = o.optDouble("startSoc", 0.0).toFloat(),
                        endSoc = o.optDouble("endSoc", 0.0).toFloat(),
                        energyKwh = o.optDouble("energy", 0.0).toFloat(),
                        peakPowerKw = if (o.has("peakPower") && !o.isNull("peakPower")) {
                            o.optDouble("peakPower", 0.0).toFloat()
                        } else {
                            null
                        },
                        source = runCatching {
                            SourceType.valueOf(o.optString("source", SourceType.DEMO.name))
                        }.getOrDefault(SourceType.DEMO),
                        ongoing = o.optBoolean("ongoing", false),
                        deliveredWh = o.optDouble("delivered", 0.0).toFloat(),
                        samples = runCatching {
                            val sampleArr = o.optJSONArray("samples") ?: JSONArray()
                            buildList {
                                for (j in 0 until sampleArr.length()) {
                                    val s = sampleArr.optJSONObject(j) ?: continue
                                    add(
                                        ChargeSample(
                                            socPct = s.optDouble("soc", 0.0).toFloat(),
                                            powerKw = s.optDouble("power", 0.0).toFloat(),
                                            atMs = s.optLong("t", 0L)
                                        )
                                    )
                                }
                            }
                        }.getOrDefault(emptyList())
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    fun encodeJson(items: List<ChargeRecord>): String = encode(items).toString()

    private fun encode(items: List<ChargeRecord>): JSONArray {
        val arr = JSONArray()
        items.take(100).forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("start", r.startMs)
                    .put("end", r.endMs)
                    .put("startSoc", r.startSoc.toDouble())
                    .put("endSoc", r.endSoc.toDouble())
                    .put("energy", r.energyKwh.toDouble())
                    .put("peakPower", r.peakPowerKw?.toDouble() ?: JSONObject.NULL)
                    .put("source", r.source.name)
                    .put("ongoing", r.ongoing)
                    .put("delivered", r.deliveredWh.toDouble())
                    .put(
                        "samples",
                        JSONArray().apply {
                            r.samples.takeLast(180).forEach { s ->
                                put(
                                    JSONObject()
                                        .put("soc", s.socPct.toDouble())
                                        .put("power", s.powerKw.toDouble())
                                        .put("t", s.atMs)
                                )
                            }
                        }
                    )
            )
        }
        return arr
    }

    fun save(items: List<ChargeRecord>) {
        prefs.edit().putString("items", encodeJson(items)).apply()
    }

    fun clear() {
        prefs.edit().remove("items").apply()
    }
}
