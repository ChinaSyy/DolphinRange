package com.dolphin.range.data

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.dolphin.range.core.AppSettings
import com.dolphin.range.core.BtDeviceInfo
import com.dolphin.range.core.SourceType
import com.dolphin.range.core.VehicleReading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * OBD-II 数据源，通过蓝牙 SPP 连接 ELM327 类适配器。
 *
 * 默认 PID：
 *   010D 车速
 *   015B 动力电池 SOC（标准 Mode 01；部分车型可能不支持）
 *   015C 动力电池温度
 *
 * 不同年款/版本的比亚迪 BMS 可能使用厂家自定义 PID，可在设置里改成
 * 22xxxx 之类的自定义命令，并调整 SOC 缩放方式。
 */
class ObdSource(
    @Suppress("unused") private val context: Context,
    private val cfgProvider: () -> AppSettings
) : VehicleSource {
    override val type = SourceType.OBD

    private val _reading = MutableStateFlow(
        VehicleReading(source = SourceType.OBD, status = "未选择 OBD 设备", valid = false)
    )
    override val reading: StateFlow<VehicleReading> = _reading.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    override fun start() {
        val address = cfgProvider().obdAddress
        if (address.isBlank()) {
            _reading.value = VehicleReading(
                source = SourceType.OBD,
                status = "尚未选择 ELM327 适配器",
                valid = false
            )
            return
        }
        connect(address)
    }

    fun connect(address: String) {
        closeQuietly()
        job?.cancel()
        job = null
        _reading.value = VehicleReading(
            source = SourceType.OBD,
            status = "正在连接 OBD…",
            valid = false
        )
        job = scope.launch { runLoop(address) }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closeQuietly()
        _reading.value = VehicleReading(
            source = SourceType.OBD,
            status = "已断开 OBD",
            valid = false
        )
    }

    fun reconfigure() {
        val address = cfgProvider().obdAddress
        if (address.isNotBlank()) connect(address)
    }

    override fun stop() {
        job?.cancel()
        job = null
        closeQuietly()
    }

    private suspend fun runLoop(address: String) {
        while (currentCoroutineContext().isActive) {
            try {
                val adapter = BluetoothAdapter.getDefaultAdapter()
                    ?: throw IllegalStateException("此设备不支持蓝牙")
                if (!adapter.isEnabled) throw IllegalStateException("蓝牙未开启")
                val device = adapter.getRemoteDevice(address)
                adapter.cancelDiscovery()

                var s: BluetoothSocket? = null
                _reading.value = VehicleReading(
                    source = SourceType.OBD,
                    status = "正在连接 ${device.name ?: "OBD"}…",
                    valid = false
                )
                try {
                    s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                    socket = s
                    s.connect()
                } catch (e: Exception) {
                    // 部分廉价 ELM327 克隆只支持 channel 1，SPP UUID 连接会失败。
                    runCatching { s?.close() }
                    s = createChannel1Socket(device)
                    socket = s
                    s.connect()
                }
                val ready = s ?: throw IllegalStateException("无法创建蓝牙连接")
                input = ready.inputStream
                output = ready.outputStream
                initElm()
                pollLoop(device.name ?: "OBD")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                closeQuietly()
                _reading.value = VehicleReading(
                    source = SourceType.OBD,
                    status = "连接失败：${e.message ?: "未知错误"}，5 秒后重试",
                    valid = false
                )
                delay(5_000)
            }
        }
    }

    private suspend fun pollLoop(deviceName: String) {
        var socMissing = false
        var lastVoltage: Float? = null
        while (currentCoroutineContext().isActive) {
            val cfg = cfgProvider()
            val speedPid = normalizePid(cfg.obdSpeedPid, "010D")
            val socPid = normalizePid(cfg.obdSocPid, "015B")
            val tempPid = normalizePid(cfg.obdTempPid, "015C")

            val speed = query(speedPid)?.firstOrNull()?.toFloat()
            val socBytes = query(socPid)
            val soc = socBytes?.firstOrNull()?.let { scaleSoc(it, cfg.obdSocScale) }
            val temp = query(tempPid)?.firstOrNull()?.minus(40)?.toFloat()
            val voltage = query("0142")?.let { b ->
                if (b.size >= 2) ((b[0] shl 8) + b[1]) / 1000f else null
            }
            if (voltage != null) lastVoltage = voltage
            socMissing = soc == null

            if (soc == null && speed == null) {
                _reading.value = VehicleReading(
                    source = SourceType.OBD,
                    status = "已连接 · 未读到车辆数据（检查 PID/协议）",
                    valid = false
                )
            } else {
                val status = buildString {
                    append("已连接 · ").append(deviceName)
                    if (socMissing) append(" · SOC 未读到")
                    if (temp != null) append(" · 电池 ").append(temp.toInt()).append("°C")
                    lastVoltage?.let { append(" · ").append(String.format("%.1f", it)).append("V") }
                }
                _reading.value = VehicleReading(
                    socPct = soc,
                    speedKmh = speed ?: 0f,
                    powerKw = null,
                    batteryTempC = temp,
                    ambientTempC = null,
                    valid = true,
                    status = status,
                    source = SourceType.OBD,
                    timestampMs = System.currentTimeMillis()
                )
            }
            delay(cfg.obdPollMs.coerceIn(300, 5000).toLong())
        }
    }

    private fun createChannel1Socket(device: android.bluetooth.BluetoothDevice): BluetoothSocket {
        val method = device.javaClass.getMethod(
            "createRfcommSocket",
            Int::class.javaPrimitiveType!!
        )
        return method.invoke(device, 1) as BluetoothSocket
    }

    private fun initElm() {
        sendRaw("ATZ", 1_600)
        sendRaw("ATE0", 500)
        sendRaw("ATL0", 400)
        sendRaw("ATS0", 400)
        sendRaw("ATH0", 400)
        sendRaw("ATSP0", 1_200)
    }

    private fun sendRaw(cmd: String, timeoutMs: Int): String {
        val out = output ?: return ""
        return try {
            out.write((cmd + "\r").toByteArray())
            out.flush()
            readResponse(timeoutMs)
        } catch (e: Exception) {
            ""
        }
    }

    private fun query(cmd: String): IntArray? {
        val response = sendRaw(cmd, 1_400)
        if (response.isBlank()) return null
        return extractData(response, cmd)
    }

    private fun readResponse(timeoutMs: Int): String {
        val inp = input ?: return ""
        val sb = StringBuilder()
        val buffer = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val available = try {
                inp.available()
            } catch (e: Exception) {
                return sb.toString()
            }
            if (available > 0) {
                val n = inp.read(buffer, 0, minOf(available, buffer.size))
                if (n > 0) {
                    sb.append(String(buffer, 0, n))
                    if (sb.indexOf(">") >= 0) break
                }
            } else {
                Thread.sleep(20)
            }
        }
        return sb.toString()
    }

    private fun closeQuietly() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        fun pairedDevices(): List<BtDeviceInfo> = runCatching {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
            adapter.bondedDevices
                ?.map { BtDeviceInfo(it.name ?: "未命名设备", it.address) }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
        }.getOrDefault(emptyList())

        private fun normalizePid(raw: String, fallback: String): String {
            val cleaned = raw.uppercase().replace(Regex("[^0-9A-F]"), "")
            return if (cleaned.length >= 4 && cleaned.length % 2 == 0) cleaned else fallback
        }

        private fun scaleSoc(byte: Int, mode: String): Float {
            val value = when (mode) {
                "percent100" -> byte.toFloat()
                "half" -> byte / 2f
                else -> byte * 100f / 255f
            }
            return value.coerceIn(0f, 100f)
        }

        /**
         * 从 ELM327 返回文本中提取指定命令的数据字节。
         * 例：cmd=010D, response="41 0D 32" -> [0x32]
         */
        fun extractData(response: String, cmd: String): IntArray? {
            if (cmd.length < 4 || cmd.length % 2 != 0) return null
            val mode = cmd.substring(0, 2).toIntOrNull(16) ?: return null
            val pid = cmd.substring(2)
            val marker = String.format("%02X", mode + 0x40) + pid
            val cleaned = response.uppercase()
                .replace("SEARCHING...", " ")
                .replace("SEARCHING", " ")
                .replace("NO DATA", " ")
                .replace("STOPPED", " ")
                .replace("UNABLE TO CONNECT", " ")
                .replace("BUS INIT", " ")
                .replace("ERROR", " ")
                .replace(">", " ")
                .replace(Regex("[^0-9A-F]"), "")
            val idx = cleaned.indexOf(marker)
            if (idx < 0) return null
            val data = cleaned.substring(idx + marker.length)
            if (data.length < 2) return null
            val count = data.length / 2
            return IntArray(count) { i ->
                data.substring(i * 2, i * 2 + 2).toInt(16)
            }
        }
    }
}
