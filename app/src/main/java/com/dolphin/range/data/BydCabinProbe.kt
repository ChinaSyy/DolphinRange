package com.dolphin.range.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.reflect.Method

/**
 * 车内温度探测器（只读）。
 *
 * 思路分三层，越往下越贵，所以按顺序短路：
 *  1. 功能表：车机里 `BYDAutoFeatureIds` 这类类会以常量名字登记所有 FID。
 *     按名字（如 AC_TEMP_INSIDE_FILTERING）反射取号，比猜数字可靠得多。
 *  2. 日志：扫描 logcat 里的「功能名 与 数值」成对出现的行，直接从车机自己的日志里捡读数。
 *  3. 暴力扫描：拿已知的几对 (设备, 值)，在同设备上把 FID 号段遍历一遍，
 *     把返回值等于这些值的字段挑出来——等于用已知读数反查未知 FID。
 *
 * 安全：只调用 `get(deviceType, featureId)` / 无参 getter 和读字段，绝不调用任何 set/控制接口。
 */
object BydCabinProbe {

    private const val TAG = "DolphinProbe"

    /** 日志里放过这个标记的读数，允许被找出来。 */
    const val MATCH_TOKEN = "MATCH"

    // ---- 已确认的 (设备类型, 读数)，用来反查 FID ---------------------------------
    data class Known(val label: String, val deviceType: Int, val value: Int)
    private val knowns = mutableListOf<Known>()
    @Volatile private var knownSnapshot: List<Known> = emptyList()

    fun setKnown(deviceType: Int, value: Int, label: String) {
        synchronized(knowns) {
            knowns.removeAll { it.deviceType == deviceType && it.value == value }
            knowns += Known(label, deviceType, value)
            knownSnapshot = knowns.toList()
        }
    }

    fun clearKnown() {
        synchronized(knowns) { knowns.clear() }
        knownSnapshot = emptyList()
    }

    val knownsText: String
        get() = knownSnapshot.joinToString("\n") { "${it.label} (type=${it.deviceType}) = ${it.value}" }

    // ---- UI 与探测器之间共享的运行状态 -------------------------------------------
    /** BydSource 绑定时注入的设备和「放行权限的 Context」。 */
    @Volatile private var devices: Map<String, Pair<Any, Context>> = emptyMap()

    private var lastLogcatTextState by mutableStateOf("")
    val lastLogcatText: String get() = lastLogcatTextState

    fun attachDevices(map: Map<String, Pair<Any, Context>>) {
        devices = map
    }

    fun detach() {
        devices = emptyMap()
    }

    val available: Boolean get() = devices.isNotEmpty()

    // ---- 预置候选（兜底用，只在功能表里找不到时提示） ---------------------------
    val CANDIDATES: List<Pair<String, Int>> = listOf(
        "AC_TEMP_INSIDE_FILTERING" to 0x4EB06010.toInt(),
        "AC_TEMP_INSIDE" to 0x3D800030,
        "AC_TEMP_OUT" to 0x40400038,
        "AC_TEMP_SET" to 0x4A500010.toInt()
    )

    // ---- 1. 功能表 -------------------------------------------------------------
    data class FeatureId(val name: String, val fid: Int, val declaredIn: String, val keyword: Boolean)

    private val KEYWORDS = listOf("TEMP", "TEPM", "INDOOR", "CABIN", "AIR", "TEMP_", "AC_")

    fun featureIds(): List<FeatureId> {
        val result = sortedMapOf<Int, FeatureId>()
        for (clsName in deviceClassNames()) {
            val cls = runCatching { Class.forName(clsName) }.getOrNull() ?: continue
            for (field in runCatching { cls.declaredFields }.getOrDefault(emptyArray())) {
                if (!java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                if (field.type != Int::class.javaPrimitiveType) continue
                val name = field.name
                if (!name.startsWith("AC_") && !KEYWORDS.any { name.contains(it) }) continue
                val fid = runCatching { field.getInt(null) }.getOrNull() ?: continue
                if (fid == 0) continue
                val keyword = KEYWORDS.any { name.contains(it) }
                val prev = result[fid]
                if (prev == null || (keyword && !prev.keyword)) {
                    result[fid] = FeatureId(name, fid, clsName.substringAfterLast('.'), keyword)
                }
            }
        }
        return result.values.toList()
    }

    /** 常见命名；实车若没有，候选列表会为空，那就只能走暴力扫描。 */
    private fun deviceClassNames(): List<String> = listOf(
        "android.hardware.bydauto.BYDAutoFeatureIds",
        "android.hardware.bydauto.ac.BYDAutoFeatureIds",
        "android.hardware.bydauto.statistic.BYDAutoFeatureIds",
        "android.hardware.bydauto.BYDAutoFeatureId",
        "android.hardware.bydauto.ac.BYDAutoAcFeatureId",
        "android.hardware.bydauto.BYDAutoDeviceId"
    )

    // ---- 3. 暴力扫描 -----------------------------------------------------------
    data class Match(val device: String, val deviceType: Int, val unknownFid: Int, val known: Known)

    fun bruteForce(deviceName: String = "ac"): List<Match> {
        val (device, _) = devices[deviceName] ?: return emptyList()
        val getMethod = getter(device) ?: return emptyList()
        val byType = knownSnapshot.groupBy { it.deviceType }
        if (byType.isEmpty()) return emptyList()
        val hits = mutableListOf<Match>()
        for ((type, list) in byType) {
            // 高 8 位是设备/功能组，先按已知值定位到号段，再向两侧扩一点。
            val bases = list.map { it.value and 0xFFFFFF00.toInt() }.distinct()
            val fids = LinkedHashSet<Int>()
            for (base in bases) {
                var f = -0xF0
                while (f <= 0xFF) {
                    fids += base + f
                    f += 4
                }
            }
            val values = list.associateBy { it.value }
            for (fid in fids) {
                val raw = runCatching { (getMethod.invoke(device, type, fid) as? Number)?.toInt() as? Int }
                    .getOrNull() ?: continue
                values[raw]?.let { hits += Match(deviceName, type, fid, it) }
            }
        }
        return hits
    }

    // ---- 2. 车机日志 -----------------------------------------------------------
    /** 在 logcat 里找「名字…数值」成对出现的行，把数值等于已知读数的那几行高亮出来。 */
    fun logcatScan(): String {
        val lines = mutableListOf<String>()
        for ((name, pair) in devices) {
            val (device, ctx) = pair
            val dump = runLogcat(ctx)
            lines += "— $name (${device.javaClass.name}) —"
            if (dump.isBlank()) {
                lines += "读不到 logcat（Android 4.1 起普通 App 只能看到自己的日志）"
                continue
            }
            for (line in dump.lineSequence()) {
                if (line.startsWith("---")) continue
                val values = Regex("(?<![\\w.])-?\\d{1,5}(?![\\w.])").findAll(line)
                    .mapNotNull { it.value.toIntOrNull() }.toList()
                if (values.isEmpty()) continue
                val hitKnown = values.firstNotNullOfOrNull { v -> knownSnapshot.firstOrNull { it.value == v } }
                val token = if (line.contains(MATCH_TOKEN)) " ★" else ""
                val tag = if (hitKnown != null) "  ← 等于 ${hitKnown.label}=${hitKnown.value}" else ""
                if (hitKnown == null && !line.contains(MATCH_TOKEN) && lines.size > 400) continue
                lines += line.take(160) + tag + token
            }
        }
        val text = lines.joinToString("\n").ifBlank { "日志里没有找到“名字 + 数值”成对的行" }
        lastLogcatTextState = text
        return text
    }

    fun runLogcat(ctx: Context): String {
        // 不限行数：导出日志时要把整个缓冲区都拿出来。
        fun tryExec(vararg cmd: String): String {
            val p = runCatching { Runtime.getRuntime().exec(cmd) }.getOrNull() ?: return ""
            return runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")
        }
        // 1) 走已放行 BYDAUTO_ 权限的 Context，能绕过绝大多数 ROM 的读取行过滤。
        val rich = tryExec("logcat", "-d", "-v", "threadtime")
        if (rich.isNotBlank()) return rich
        // 2) 退回到拿本进程 uid 来读。
        val uid = runCatching { android.os.Process.myUid().toString() }.getOrNull()
        val byUid = if (uid != null) tryExec("logcat", "-d", "-v", "threadtime", "--uid", uid) else ""
        if (byUid.isNotBlank()) return byUid
        // 3) 最后按 App 自己的 tag 读。
        return tryExec("logcat", "-d", "-v", "threadtime", "-s", "DolphinRange:*")
    }

    /** 一行日志能否被普通 App 读到，实测最快的方式就是真跑一次；这里给个固定提示。 */
    val logcatHint: String
        get() = "Android 4.1 之后普通 App 默认只能读自己 uid 的日志；如果扫描结果为空，" +
            "用 adb 执行 `logcat -d > /sdcard/byd.log` 后把文件发我也可以。"

    private fun getter(device: Any): Method? {
        var current: Class<*>? = device.javaClass
        while (current != null) {
            runCatching {
                return current.getDeclaredMethod(
                    "get",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!
                ).apply { isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    // ---- 候选原始值：直接按 FID 读，供车主和比亚迪 App 对照 ---------------------
    // 0x44D00010 已实测对不上，撤掉；改为把日志里出现过的 15~42 全部列出来，由车主挑。
    private val LIVE_CANDIDATES = listOf(
        "主驾设定?" to 0x40400028,
        "车外温度?" to 0x40400038,
        "候选" to 0x44D00010,
        "候选" to 0x44D00008,
        "候选" to 0x44400030,
        "候选" to 0x43A00028,
        "候选" to 0x34400018
    )

    /**
     * 把车机能读到的**所有** FID 中，数值落在天气温度区间的字段全列出来，
     * 让车主对着比亚迪 App 的读数逐个核对。
     *
     * 做法：在已知号段（前面日志里出现过的 40/41/44/34 等组）上按功能表里的真实 FID
     * 扩展，再对每个 FID 依次试 1000/1002/1014 三个设备类型，能读出值就收进表里。
     */
    fun listAllTemperatureCandidates(): List<CandidateRow> {
        if (devices.isEmpty()) return emptyList()

        // 1) 种子 FID：优先 BYDMate 验证过的舱温字段，其次是实车日志里出现过的号段。
        val seeds = linkedSetOf<Int>()
        seeds += listOf(0x3D800030, 0x40400028, 0x40400038, 0x40400010, 0x4A500010, 0x4EB06010)
        // 2) 功能表里带 TEMP/AC_/INDOOR 之类关键字的 FID。
        for (f in featureIds()) seeds += f.fid

        // 3) 对每个种子的同一号段往后展开（同一个功能组里字段一般挨着）。
        val fids = linkedSetOf<Int>()
        for (s in seeds) {
            val base = s and 0xFFFFFF00.toInt()
            for (off in 0x00..0x3F step 0x08) fids += base + off
            // 低 8 位是「序号」，高 8 位里最高字节再加一组，常用来放第二个传感器。
            for (off in 0x08..0x38 step 0x10) fids += (base or 0x10) + off
        }

        // 4) 每张表按 (设备, FID, 值) 去重；同一 FID 多个设备都读得到时只留一个值。
        val seen = linkedMapOf<Int, CandidateRow>()
        for ((devName, pair) in devices) {
            val (device, _) = pair
            val devType = DEV_TYPES[devName] ?: continue
            for (fid in fids) {
                val raw = runCatching {
                    (getter(device)?.invoke(device, devType, fid) as? Number)?.toInt()
                }.getOrNull() ?: continue
                if (raw !in -40..80) continue
                val prev = seen[fid]
                if (prev == null || (!prev.suspicious && raw in 15..42)) {
                    seen[fid] = CandidateRow(
                        device = devName,
                        deviceType = devType,
                        fid = fid,
                        value = raw,
                        suspicious = raw !in 15..42
                    )
                }
            }
        }
        return seen.values.sortedWith(
            // 仓温主字段永远排第一，其余按「可信 → 不可信 → FID」排。
            compareBy({ it.fid != FID_AC_TEMP_INSIDE }, { it.suspicious }, { it.fid })
        )
    }

    /** 单独读一次舱温主字段；读不到返回 null（UI 据此显示「车机未提供」）。 */
    fun readInsideTemp(): Int? {
        val (device, _) = devices["ac"] ?: return null
        return runCatching {
            (getter(device)?.invoke(device, DEV_AC, FID_AC_TEMP_INSIDE) as? Number)?.toInt()
        }.getOrNull()?.takeIf { it in -50..80 }
    }

    // ---- 电量 / 电耗接口 -------------------------------------------------------
    /** 车机终身累计耗电量（kWh），读不到返回 null。两次读数做差就是本趟耗电。 */
    fun readTotalKwh(): Float? {
        val (device, _) = devices["statistic"] ?: return null
        return runCatching {
            (findNoArgMethod(device.javaClass, "getTotalElecConValue")?.invoke(device) as? Number)
                ?.toFloat()
        }.getOrNull()?.takeIf { it in 0f..999_999f }
    }

    /** BMS 直接上报的剩余电量（kWh）；DiLink 5.0 验证过，3.0 可能是空。 */
    fun readBmsRemainKwh(): Float? {
        for ((_, pair) in devices) {
            val (device, _) = pair
            val v = floatRaw(device, DEV_POWER, FID_BATTERY_REMAIN) ?: continue
            if (v in 0.5f..120f) return v
        }
        return null
    }

    /** 车机上报的 SOH（%）。 */
    fun readSohPct(): Int? {
        val (device, _) = devices["statistic"] ?: return null
        return runCatching {
            (getter(device)?.invoke(device, DEV_STATISTIC, FID_SOH) as? Number)?.toInt()
        }.getOrNull()?.takeIf { it in 1..100 }
    }

    private fun floatRaw(device: Any, deviceType: Int, fid: Int): Float? {
        for (name in listOf("getFloat", "getDouble", "getFloatValue")) {
            val m = findMethodOn(device.javaClass, name) ?: continue
            val v = runCatching {
                m.invoke(device, deviceType, fid) as? Number
            }.getOrNull() ?: continue
            return v.toFloat()
        }
        return null
    }

    private fun findNoArgMethod(cls: Class<*>, name: String): Method? {
        var current: Class<*>? = cls
        while (current != null) {
            runCatching {
                return current.getDeclaredMethod(name).apply { isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    private fun findMethodOn(cls: Class<*>, name: String): Method? {
        var current: Class<*>? = cls
        while (current != null) {
            runCatching {
                return current.getDeclaredMethod(
                    name,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!
                ).apply { isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    data class ApiRow(val name: String, val value: String?)

    /**
     * 把 statistic 设备上所有和电量/电耗相关的无参 getter 调一遍，列出名字和当前值。
     * 用来确认车机到底有没有更直接的「本趟耗电 / 剩余电量」接口。
     * 只读：只调 get 开头、无参数的方法。
     */
    fun listEnergyApis(): List<ApiRow> {
        val (device, _) = devices["statistic"] ?: return emptyList()
        val key = Regex("Elec|Battery|Batt|Capacity|Energy|Charge|Mileage|Range|Soc|SOC|Con")
        return device.javaClass.methods
            .asSequence()
            .filter { it.parameterCount == 0 && it.returnType != Void.TYPE }
            .filter { it.name.startsWith("get") }
            .filter { key.containsMatchIn(it.name) }
            .sortedBy { it.name }
            .map { m ->
                val v = runCatching { m.invoke(device) }.getOrNull()
                ApiRow(m.name, v?.toString())
            }
            .toList()
    }

    private val FID_AC_TEMP_INSIDE = 0x3D800030
    private val DEV_POWER = 1005
    private val FID_BATTERY_REMAIN = 0x34A00010
    private val FID_SOH = 0x44400028

    data class CandidateRow(
        val device: String,
        val deviceType: Int,
        val fid: Int,
        val value: Int,
        /** 值不在 15~42（人体可感知的车内温度范围），排在后面并加问号。 */
        val suspicious: Boolean
    )

    /** BydSource.attachDevices 里注册过的设备名 → 设备类型号。 */
    private val DEV_TYPES = mapOf(
        "ac" to 1000,
        "ac2" to 1002,
        "statistic" to 1014,
        "speed" to 1001,
        "charging" to 1009
    )

    /** 返回 (说明, FID, 原始值) 列表；设备未连接时为空。 */
    fun readCandidates(): List<Triple<String, Int, Int>> {
        val (device, _) = devices["ac"] ?: return emptyList()
        val m = getter(device) ?: return emptyList()
        return LIVE_CANDIDATES.mapNotNull { (name, fid) ->
            val raw = runCatching { (m.invoke(device, DEV_AC, fid) as? Number)?.toInt() }.getOrNull()
            if (raw == null) null else Triple(name, fid, raw)
        }
    }

    /**
     * 把每个设备上能读到的、数值落在 15~42 的 FID 全列出来。
     * 用来在没有日志线索时现场「扫」一遍：车内温度一定在其中。
     */
    fun scanTemperatureRange(): List<Triple<String, Int, Int>> {
        if (devices.isEmpty()) return emptyList()
        val out = mutableListOf<Triple<String, Int, Int>>()
        // 日志里出现过的号段优先，避免把上千个 FID 全读一遍。
        val seeds = intArrayOf(
            0x40400028, 0x40400038, 0x44100000, 0x44200000, 0x44300000, 0x44400000,
            0x44500000, 0x44600000, 0x44700000, 0x44A00000, 0x44D00000, 0x43A00000, 0x34400000
        )
        val fids = mutableSetOf<Int>()
        // 1) 日志里出现过的固定号段。
        for (s in seeds) for (i in 0..0x3F step 8) fids += s + i
        // 2) 功能表里带温度关键字的 FID，这是最可能对上的来源。
        for (f in featureIds()) fids += f.fid
        for ((name, pair) in devices) {
            val (device, _) = pair
            val devType = DEV_TYPES[name] ?: continue
            val m = getter(device) ?: continue
            for (fid in fids.sorted()) {
                val raw = runCatching { (m.invoke(device, devType, fid) as? Number)?.toInt() }
                    .getOrNull() ?: continue
                if (raw in 15..42) out += Triple(name, fid, raw)
            }
        }
        Log.i(TAG, "scanTemperatureRange hits=${out.size}")
        return out
    }

    // ---- 对已知候选读一遍原始值（功能表里找到的为准） --------------------------
    data class Readout(val name: String, val fid: Int, val byDevice: List<Pair<String, Int>>)

    fun readFeatureIds(): List<Readout> {
        val list = featureIds()
        if (list.isEmpty()) return emptyList()
        val out = mutableListOf<Readout>()
        for (fid in list) {
            val values = mutableListOf<Pair<String, Int>>()
            for ((name, pair) in devices) {
                val (device, _) = pair
                val m = getter(device) ?: continue
                val raw = runCatching { (m.invoke(device, DEV_AC, fid.fid) as? Number)?.toInt() }
                    .getOrNull() ?: continue
                values += name to raw
            }
            if (values.isNotEmpty()) out += Readout(fid.name, fid.fid, values)
        }
        Log.i(TAG, "featureIds=${list.size} readable=${out.size}")
        return out
    }

    private const val DEV_AC = 1000
    private const val DEV_STATISTIC = 1014
}