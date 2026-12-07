package com.dolphin.range.hud

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.dolphin.range.core.TetherDebug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

/**
 * 蓝牙 SPP 服务端：把车速/SOC/功率以 NDJSON 推给手机 HUD App。
 *
 * 低延迟设计（不是周期轮询）：
 *  - [offer] 只缓存最新值并往一个 conflated Channel 里塞信号，不做 IO；
 *  - 发送协程被信号立刻唤醒就写出，正常一帧延迟只有 SPP 传输本身；
 *  - 只有车速变化 ≥0.3 km/h 或 SOC 整数变化时才发新行，稳速时靠 1 秒
 *    心跳行保活，避免接收端把恒定车速误判成陈旧数据；
 *  - 缓存超过 2 秒没更新（数据源断了）就改发不含 speed 的行，接收端
 *    收到后立刻显示无数据，绝不把最后一帧车速一直挂着骗人。
 *
 * 任何蓝牙异常都就地吞掉回到等待状态，绝不抛给 AppCore。
 * 只读车辆数据、只往已配对的本机手机发，不联网。
 */
class HudServer(
    private val scope: CoroutineScope,
    context: Context
) {
    private val appContext = context.applicationContext

    @Volatile
    private var enabledFlag = false
    val enabled: Boolean get() = enabledFlag

    private val _clientConnected = MutableStateFlow(false)
    val clientConnected: StateFlow<Boolean> = _clientConnected.asStateFlow()

    @Volatile private var cachedSpeedKmh: Float? = null
    @Volatile private var cachedSocPct: Float? = null
    @Volatile private var cachedPowerKw: Float? = null
    @Volatile private var cachedNavi: NaviData? = null
    @Volatile private var cachedAtElapsedMs = 0L

    private val signal = Channel<Unit>(Channel.CONFLATED)

    private var acceptJob: Job? = null
    private var sendJob: Job? = null

    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var clientSocket: BluetoothSocket? = null

    fun setEnabled(on: Boolean) {
        synchronized(this) {
            if (enabledFlag == on) return
            enabledFlag = on
            TetherDebug.log("hud", if (on) "HUD推送开启" else "HUD推送关闭")
            if (on) {
                signal.tryReceive()
                acceptJob = scope.launch(Dispatchers.IO) { acceptLoop() }
                sendJob = scope.launch(Dispatchers.IO) { sendLoop() }
            } else {
                acceptJob?.cancel()
                sendJob?.cancel()
                acceptJob = null
                sendJob = null
                closeClient(clientSocket)
                runCatching { serverSocket?.close() }
                serverSocket = null
                _clientConnected.value = false
            }
        }
    }

    /** 只被 AppCore 的数据流收集协程调用：赋值 + 塞信号，不做 IO。 */
    fun offer(speedKmh: Float?, socPct: Float?, powerKw: Float?) {
        cachedSpeedKmh = speedKmh
        cachedSocPct = socPct
        cachedPowerKw = powerKw
        cachedAtElapsedMs = SystemClock.elapsedRealtime()
        signal.trySend(Unit)
    }

    /** 高德导航广播到达时调用：缓存最新导航数据并立刻唤醒发送协程。 */
    fun offerNavi(data: NaviData) {
        cachedNavi = data
        signal.trySend(Unit)
    }

    private fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun adapter(): BluetoothAdapter? = runCatching {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        @Suppress("DEPRECATION")
        manager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
    }.getOrNull()

    @Volatile
    private var lastHudFailLogAtMs = 0L

    /** 监听失败别每 2 秒刷一条日志：30 秒最多记一次，下次诊断能看到原因又不刷屏。 */
    private fun logHudFail(message: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHudFailLogAtMs < 30_000L) return
        lastHudFailLogAtMs = now
        TetherDebug.log("hud", message)
    }

    private suspend fun acceptLoop() {
        while (coroutineContext.isActive && enabledFlag) {
            // 权限后补授权也能自动恢复，不用关开开关。
            if (!hasConnectPermission()) {
                logHudFail("缺少蓝牙连接权限（BLUETOOTH_CONNECT），等待授权中")
                delay(RETRY_MS)
                continue
            }
            val adapter = adapter()
            if (adapter == null) {
                logHudFail("拿不到蓝牙适配器（设备蓝牙可能没打开）")
                delay(RETRY_MS)
                continue
            }
            if (!adapter.isEnabled) {
                logHudFail("本机蓝牙未打开，等待中")
                delay(RETRY_MS)
                continue
            }
            val serverError = runCatching {
                adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SPP_UUID)
            }.exceptionOrNull()
            val server = runCatching {
                adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SPP_UUID)
            }.getOrNull()
            if (server == null) {
                logHudFail("蓝牙服务端启动失败：${serverError?.message ?: "未知原因"}")
                delay(RETRY_MS)
                continue
            }
            serverSocket = server
            TetherDebug.log("hud", "蓝牙服务端已监听，等待手机连接")
            try {
                while (coroutineContext.isActive && enabledFlag) {
                    // accept 会一直等下一个连接：旧客户端还活着时新连接也能进来并替换它；
                    // 旧连接的存活由发送协程的写失败来发现并关闭。
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    synchronized(this) {
                        runCatching { clientSocket?.close() }
                        clientSocket = client
                    }
                    _clientConnected.value = true
                    TetherDebug.log(
                        "hud",
                        "手机已连接 ${runCatching { client.remoteDevice.address }.getOrNull() ?: "?"}"
                    )
                }
            } finally {
                runCatching { server.close() }
                if (serverSocket === server) serverSocket = null
            }
            delay(RETRY_MS)
        }
    }

    private suspend fun sendLoop() {
        var lastSentAtElapsedMs = 0L
        var lastSentSpeedKmh: Float? = null
        var lastSentSocInt: Int? = null
        var lastSentNavKey: String? = null
        while (coroutineContext.isActive && enabledFlag) {
            val signalled = withTimeoutOrNull(HEARTBEAT_MS) { signal.receive() } != null
            val socket = clientSocket ?: continue
            val now = SystemClock.elapsedRealtime()
            val fresh = cachedAtElapsedMs != 0L && now - cachedAtElapsedMs <= STALE_MS
            val speed = if (fresh) cachedSpeedKmh else null
            val soc = if (fresh) cachedSocPct else null
            val navi = cachedNavi?.takeIf {
                it.updatedAtElapsedMs != 0L && now - it.updatedAtElapsedMs <= NAV_STALE_MS
            }
            val navKey = navi?.let { "${it.arrow}/${it.segRemainDistM}/${it.naviType}" }

            if (signalled && fresh) {
                val lastSpeed = lastSentSpeedKmh
                if (speed != null && lastSpeed != null &&
                    abs(speed - lastSpeed) < CHANGE_EPS_KMH &&
                    soc?.toInt() == lastSentSocInt &&
                    navKey == lastSentNavKey &&
                    now - lastSentAtElapsedMs < HEARTBEAT_MS
                ) {
                    continue
                }
            }

            val json = JSONObject()
            json.put("ts", System.currentTimeMillis())
            if (fresh) {
                speed?.let { json.put("speed", it.toDouble()) }
                soc?.let { json.put("soc", it.toDouble()) }
                cachedPowerKw?.let { json.put("power", it.toDouble()) }
            }
            if (navi != null) {
                json.put("navType", navi.naviType)
                json.put("navArrow", navi.arrow)
                json.put("navIcon", navi.icon)
                if (navi.segRemainDistM > 0) json.put("segDist", navi.segRemainDistM)
                if (navi.routeRemainDistM > 0) json.put("routeDist", navi.routeRemainDistM)
                if (navi.routeRemainTimeSec > 0) json.put("routeTime", navi.routeRemainTimeSec)
                if (navi.etaText.isNotBlank()) json.put("eta", navi.etaText)
                if (navi.curRoad.isNotBlank()) json.put("curRoad", navi.curRoad)
                if (navi.nextRoad.isNotBlank()) json.put("nextRoad", navi.nextRoad)
                if (navi.speedLimit > 0) json.put("speedLimit", navi.speedLimit)
                if (navi.cameraDistM > 0) json.put("cameraDist", navi.cameraDistM)
                if (navi.cameraSpeed > 0) json.put("cameraSpeed", navi.cameraSpeed)
                if (navi.etaText.isNotBlank()) json.put("eta", navi.etaText)
                if (navi.laneIcons.isNotEmpty()) {
                    json.put("lanes", JSONArray(navi.laneIcons))
                    if (navi.laneAdvised.size == navi.laneIcons.size) {
                        val adv = JSONArray()
                        navi.laneAdvised.forEach { adv.put(it) }
                        json.put("laneAdv", adv)
                    }
                }
                if (navi.carDirection in 0..359) json.put("heading", navi.carDirection)
                if (navi.lat != 0.0 && navi.lng != 0.0) {
                    json.put("lat", navi.lat)
                    json.put("lng", navi.lng)
                }
            }
            val line = json.toString() + "\n"
            try {
                val out = socket.outputStream
                out.write(line.toByteArray(Charsets.UTF_8))
                out.flush()
                lastSentAtElapsedMs = now
                lastSentSpeedKmh = speed
                lastSentSocInt = soc?.toInt()
                lastSentNavKey = navKey
            } catch (_: Exception) {
                closeClient(socket)
            }
        }
    }

    private fun closeClient(socket: BluetoothSocket?) {
        if (socket == null) return
        synchronized(this) {
            if (clientSocket === socket) clientSocket = null
        }
        _clientConnected.value = false
        runCatching { socket.close() }
    }

    companion object {
        private const val SERVICE_NAME = "DolphinHUD"
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /** 数据缓存多久没更新算过期：过期后只发不含 speed 的行。 */
        private const val STALE_MS = 2_000L
        /** 高德导航广播多久没新数据算过期：过期后不再带导航字段。 */
        private const val NAV_STALE_MS = 5_000L
        /** 无变化时多久发一帧心跳行保活。 */
        private const val HEARTBEAT_MS = 1_000L
        /** 蓝牙不可用/无权限时的重试间隔。 */
        private const val RETRY_MS = 2_000L
        /** 小于这个变化不立刻发，等心跳一起发即可。 */
        private const val CHANGE_EPS_KMH = 0.3f
    }
}
