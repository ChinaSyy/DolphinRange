package com.dolphin.range.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.dolphin.range.DolphinApp
import com.dolphin.range.MainActivity
import com.dolphin.range.R
import com.dolphin.range.core.UiState
import com.dolphin.range.data.ChargeDebug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 悬浮窗：在其他应用（导航、音乐等）上层显示动态续航、电耗和电池温度。
 *
 * 只读展示，不拦截其他区域触摸；可拖动、点击回到 App、右上角关闭。
 * 需要 SYSTEM_ALERT_WINDOW 权限，由设置页 / 首页的「浮窗」按钮申请。
 *
 * 后台运行两种方式：
 *  - 普通模式：前台服务 + 常驻通知（Android 8+ 的标准做法）；
 *  - 无通知模式：先按要求挂上前台服务，再用 1 像素透明窗把进程判定为「有可见窗口」，
 *    随后停掉前台、移除通知，浮窗保持显示；另起粘性 [BackgroundService] 撑住进程。
 *    该方式依赖车机/手机厂商对 Android 的改动，并非所有设备都支持，设置页会注明。
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlay: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var anchorView: View? = null
    private var rangeText: TextView? = null
    private var infoText: TextView? = null
    private var detailText: TextView? = null
    private var usedText: TextView? = null
    private var tripUsedText: TextView? = null
    private var drivingText: TextView? = null
    /** 上一帧车机电表值，用来算「本次上电以来停车段」用了多少电。 */
    private var prevCarKwh: Float? = null
    /** 本次上电以来停车段（车速 <1 km/h）累加的耗电（Wh），取车机电表差。 */
    private var parkWhSinceCar = 0f
    private var tempText: TextView? = null
    private var opacity = 1f
    private var isForeground = false
    private var lastOpenMs = 0L
    private var appliedForeground: Boolean? = null

    /**
     * App 界面在前台时把浮窗藏起来，回到桌面/导航等应用后再显示。
     * 放在 Activity 的生命周期里比查询「谁在前台」更可靠，也不会误判分屏。
     */
    @Volatile private var hiddenForApp = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences("dolphin_overlay", Context.MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val settings = OverlaySettingsStore.load(this)
        opacity = settings.opacity
        if (settings.foreground) {
            appliedForeground = true
            startForegroundCompat()
        } else {
            appliedForeground = false
            startBackgroundCompat()
            if (!tryBecomeBackground()) {
                // 车机不支持无通知后台，退回前台服务，浮窗照常显示。
                startForegroundCompat()
            }
        }
        addOverlay()
        scope.launch {
            (application as DolphinApp).core.state.collect { render(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 进程被系统回收后 START_STICKY 会以空 Intent 重启，浮窗照常恢复。
        intent?.action?.let { action -> handleAction(action, intent) }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        overlay?.let { runCatching { windowManager.removeView(it) } }
        overlay = null
        anchorView?.let { runCatching { windowManager.removeView(it) } }
        anchorView = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { stopForeground(true) }
        }
        super.onDestroy()
    }

    private fun handleAction(action: String, intent: Intent) {
        when (action) {
            ACTION_APPLY_SETTINGS -> {
                opacity = intent.getFloatExtra(EXTRA_OPACITY, opacity).coerceIn(0f, 1f)
                applyCardBackground()
                val wantForeground = intent.getBooleanExtra(EXTRA_FOREGROUND, isForeground)
                if (wantForeground == appliedForeground) {
                    // 已经处于这种模式，只同步透明度，不重复切换服务状态。
                } else if (wantForeground) {
                    appliedForeground = true
                    startForegroundCompat()
                    BackgroundService.stop(this)
                } else {
                    appliedForeground = false
                    isForeground = false
                    stopForegroundCompat()
                    tryBecomeBackground()
                }
            }
            ACTION_REFRESH -> restartOverlay()
            ACTION_VISIBILITY -> setHiddenForApp(intent.getBooleanExtra(EXTRA_HIDDEN, false))
            ACTION_STOP -> stopSelf()
        }
    }

    // ---------------------------------------------------------------- 悬浮窗 UI

    /**
     * 只改背景色的不透明度，文字和描边始终不透明。
     * 以前是整个卡片设 alpha，文字跟着一起变淡，30% 时几乎看不清；现在分开调。
     */
    private fun applyCardBackground() {
        val card = overlay ?: return
        (card.background as? GradientDrawable)?.setColor(backgroundArgb(opacity))
    }

    /** 底色 #151B22，按设置只调 alpha；下限留一点，避免完全看不见边界。 */
    /** 底色浅灰白 #E9EEF2，配黑色文字；只调 alpha。 */
    private fun backgroundArgb(opacity: Float): Int {
        val a = (opacity.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, 0xE9, 0xEE, 0xF2)
    }

    private fun addOverlay() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(19f).toFloat()
                setStroke(dp(1.5f), Color.parseColor("#6600A88A"))
            }
            setPadding(dp(20f), dp(8f), dp(20f), dp(15f))
        }
        applyCardBackground()

        val close = TextView(this).apply {
            text = "×"
            setTextColor(MUTED)
            textSize = 20f
            // 加大点击热区，悬浮窗里手指不容易点偏。
            setPadding(dp(18f), 0, 0, 0)
            setOnClickListener { closeOverlay() }
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        topRow.addView(close)

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        rangeText = TextView(this).apply {
            text = "—"
            setTextColor(TEXT)
            textSize = 54f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
        }
        val unit = TextView(this).apply {
            text = "km"
            setTextColor(MUTED)
            textSize = 17f
            setPadding(dp(7f), 0, 0, dp(9f))
        }
        rangeRow.addView(rangeText)
        rangeRow.addView(unit)

        infoText = TextView(this).apply {
            text = "等待车辆数据"
            setTextColor(TEXT_SECONDARY)
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2f), 0, 0)
        }
        detailText = TextView(this).apply {
            text = ""
            setTextColor(MUTED)
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        tempText = TextView(this).apply {
            text = ""
            setTextColor(TEXT_SECONDARY)
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4f), 0, 0)
            visibility = View.GONE
        }
        usedText = TextView(this).apply {
            text = ""
            setTextColor(TEXT_SECONDARY)
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4f), 0, 0)
            visibility = View.GONE
        }
        tripUsedText = TextView(this).apply {
            text = ""
            setTextColor(TEXT_SECONDARY)
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4f), 0, 0)
            visibility = View.GONE
        }
        drivingText = TextView(this).apply {
            text = ""
            setTextColor(TEXT_SECONDARY)
            textSize = 13.5f
            setPadding(0, dp(4f), 0, 0)
            visibility = View.GONE
        }

        card.addView(topRow)
        card.addView(rangeRow)
        card.addView(infoText)
        card.addView(detailText)
        card.addView(tripUsedText)
        card.addView(usedText)
        card.addView(drivingText)
        card.addView(tempText)
        card.alpha = if (hiddenForApp) 0f else 1f
        card.visibility = if (hiddenForApp) View.GONE else View.VISIBLE

        val lp = WindowManager.LayoutParams(
            dp(228f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            // 不加 LAYOUT_IN_SCREEN：它会让窗口贴在物理屏幕边缘，和接收触摸的坐标不一致，
            // 部分设备上浮窗能看见却点不到。用 FLAG_NOT_TOUCH_MODAL 只让卡片区域可点。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, dp(12f))
            y = prefs.getInt(KEY_Y, dp(72f))
        }

        attachTouch(card, lp)
        runCatching { windowManager.addView(card, lp) }.onFailure {
            stopSelf()
            return
        }
        overlay = card
        params = lp
        applyCardBackground()

        card.post { clampIntoScreen(card, lp) }
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun attachTouch(card: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        card.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(card, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        clampIntoScreen(card, lp)
                        prefs.edit().putInt(KEY_X, lp.x).putInt(KEY_Y, lp.y).apply()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP &&
                        SystemClock.uptimeMillis() - lastOpenMs > OPEN_DEBOUNCE_MS
                    ) {
                        lastOpenMs = SystemClock.uptimeMillis()
                        openApp()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun clampIntoScreen(card: View, lp: WindowManager.LayoutParams) {
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - card.width).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - card.height).coerceAtLeast(0)
        lp.x = lp.x.coerceIn(0, maxX)
        lp.y = lp.y.coerceIn(0, maxY)
        runCatching { windowManager.updateViewLayout(card, lp) }
    }

    private fun restartOverlay() {
        val old = overlay ?: return
        val lp = params
        runCatching { windowManager.removeView(old) }
        overlay = null
        if (lp != null) {
            lp.x = prefs.getInt(KEY_X, dp(12f))
            lp.y = prefs.getInt(KEY_Y, dp(72f))
        }
        addOverlay()
    }

    private fun render(state: UiState) {
        val connected = state.connected
        rangeText?.text = if (connected) state.rangeKm.roundToInt().toString() else "—"

        val info = when {
            !connected -> state.sourceStatus.take(20)
            else -> {
                val carRange = state.carRangeKm
                if (carRange != null && carRange > 0f) {
                    "表显 ${carRange.roundToInt()} km"
                } else {
                    ""
                }
            }
        }
        infoText?.text = info
        infoText?.visibility = if (info.isEmpty()) View.GONE else View.VISIBLE

        val detail = buildList {
            if (connected && state.charging) add("充电中")
            // 电耗只用车上自己的数据（仪表「最近 50 km 平均电耗」）。
            // App 自己用「耗电 ÷ 里程」算的短途电耗误差太大，任何设备上都不再显示。
            val carWhKm = state.carConsumptionWhKm
            if (connected && carWhKm != null && carWhKm > 0.1f) {
                add("近 50km ${fmt(carWhKm / 10f, 1)} kWh/100km")
            } else if (connected) {
                // 车机暂时没给（刚上电、近 50km 数据没攒够），明说一句，而不是留空白。
                add("近 50km 电耗 —")
            }
        }.joinToString(" · ")
        detailText?.text = detail
        detailText?.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        // 长按这一行能看到车机原始返回值，核对该不该等于仪表盘。
        detailText?.setTooltipText(
            ChargeDebug.vehicle.takeIf { it.isNotBlank() && connected }
        )

        val temps = buildList {
            if (connected) {
                state.batteryC?.let { add("电池 ${it.roundToInt()}°C") }
            }
        }.joinToString(" · ")
        tempText?.text = temps
        tempText?.visibility = if (temps.isEmpty()) View.GONE else View.VISIBLE

        // 已用电：优先用车机电表（getTotalElecConValue 本次上电前后的差），
        // 读不到电表才退回 App 自己的积分。里程用本次上电的行程里程。
        val tripKwh = if (connected) {
            when {
                state.tripEnergyFromCar && state.tripEnergyWh > 50f -> state.tripEnergyWh / 1000f
                state.tripDistanceKm > 0.05f && state.tripConsumptionWhKm > 0.1f ->
                    state.tripDistanceKm * state.tripConsumptionWhKm / 1000f
                else -> null
            }
        } else {
            null
        }
        val tripUsed = if (tripKwh != null && tripKwh >= 0.01f) {
            "已用电 ${fmt(tripKwh, 2)} kWh"
            // 本次里程和「电表 / 估算」来源放到长按提示里，避免这一行被截断。
        } else {
            ""
        }
        // App 自己积分出来的「本次行程电耗」。
        // 注意它不是车机数据：行程页「当前驾驶」那个值就是它算的，所以只在长按提示里
        // 和仪表值并排给出，方便对照，绝不当作车机数据展示。
        val appWhKm = if (connected && state.tripDistanceKm > 0.3f && state.tripConsumptionWhKm > 0.1f) {
            state.tripConsumptionWhKm
        } else {
            null
        }
        val tooltip = if (connected) {
            val parts = buildList {
                state.carConsumptionWhKm?.takeIf { it > 0.1f }?.let {
                    add("车机近 50km 电耗 ${fmt(it / 10f, 1)} kWh/100km")
                }
                appWhKm?.let {
                    add("App 本次行程 ${fmt(it / 10f, 1)} kWh/100km（自算，仅供参考）")
                }
                if (tripKwh != null && tripKwh >= 0.01f) {
                    add("本次耗电 ${fmt(tripKwh, 2)} kWh（${if (state.tripEnergyFromCar) "车机电表差" else "App 估算"}）")
                    if (state.tripDistanceKm > 0.05f) {
                        add("本次里程 ${fmt(state.tripDistanceKm, 1)} km")
                    }
                }
            }
            parts.joinToString("\n")
        } else {
            ""
        }
        tripUsedText?.text = tripUsed
        tripUsedText?.visibility = if (tripUsed.isEmpty()) View.GONE else View.VISIBLE
        tripUsedText?.setTooltipText(tooltip.takeIf { it.isNotEmpty() })

        // 车机大屏「当前驾驶」那张卡搬到浮窗：里程、时长来自行程跟踪，
        // 耗电行驶段取车机电表差，停车段（空调/热管理）用车机电表在停车时的增量补上。
        // 电耗两种口径都写清楚来源，不再出现「两边数字不一样」的误会。
        val parkWh = if (connected) parkChargeWh(state.carTotalKwh, state.speedKmh) else 0f
        val driveWh = if (state.tripEnergyFromCar) state.tripEnergyWh + parkWh else state.tripEnergyWh
        val drivingLines = buildList {
            if (connected && state.tripDistanceKm >= 0.05f) {
                val km = fmt(state.tripDistanceKm, 1)
                val dur = fmtDuration(state.tripDurationMs)
                val energy = if (driveWh >= 10f) " · ${fmt(driveWh / 1000f, 2)} kWh" else ""
                add("当前 $km km · $dur$energy")
                state.carConsumptionWhKm?.takeIf { it > 0.1f }?.let {
                    add("车机近 50km ${fmt(it / 10f, 1)} kWh/100km")
                }
                state.tripConsumptionWhKm?.takeIf { it > 0.1f }?.let {
                    add("App 估算 ${fmt(it / 10f, 1)} kWh/100km")
                }
            }
        }
        drivingText?.text = drivingLines.joinToString("\n")
        drivingText?.visibility = if (drivingLines.isEmpty()) View.GONE else View.VISIBLE
        if (drivingLines.isNotEmpty()) {
            // 卡片变高了，先压回屏幕内，免得底部超出屏幕或被裁掉。
            val card = overlay
            val lp = params
            if (card != null && lp != null) card.post { clampIntoScreen(card, lp) }
        }
        usedText?.visibility = View.GONE
    }

    // ---------------------------------------------------------------- 行为

    /** 隐藏时不挪动窗口（保留记录的位置），只把卡片设为不可见，下次直接恢复。 */
    private fun setHiddenForApp(hidden: Boolean) {
        hiddenForApp = hidden
        val card = overlay ?: return
        if (hidden) {
            card.animate().cancel()
            card.animate().alpha(0f).setDuration(160L).withEndAction {
                if (hiddenForApp) card.visibility = View.GONE
            }.start()
        } else {
            card.animate().cancel()
            card.visibility = View.VISIBLE
            card.animate().alpha(1f).setDuration(200L).start()
        }
    }

    private fun closeOverlay() {
        runCatching {
            (application as DolphinApp).core.updateSettings { it.copy(overlayEnabled = false) }
        }
        stopSelf()
    }

    /**
     * 点击浮窗空白处回到 App。点击只会触发一次：多点几下手势只把界面切到前台，
     * 不会反复重建 Activity。
     */
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        runCatching { startActivity(intent) }.onFailure {
            // 少数车机禁止后台启动界面，改为从通知入口打开。
            val pi = PendingIntent.getActivity(
                this,
                1,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { pi.send() }
        }
    }

    // ---------------------------------------------------------------- 前台 / 后台

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("海豚续航浮窗")
            .setContentText("正在显示动态续航")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.notificationChannels?.any { it.id == CHANNEL_ID } == true) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "续航浮窗",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "在其他应用上层显示续航浮窗"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /** 普通模式：前台服务 + 常驻通知。 */
    private fun startForegroundCompat() {
        ensureChannel()
        isForeground = true
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * 无通知模式：本服务会被 startForegroundService 拉起，必须先满足 5 秒内调用
     * startForeground 的要求，再在 [tryBecomeBackground] 里移除通知。
     */
    private fun startBackgroundCompat() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        ensureChannel()
        runCatching {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
            )
            isForeground = true
        }
    }

    /** 无通知后台：窗口已可见时移除前台身份，通知随之消失。 */
    private fun dropForeground() {
        if (!isForeground) return
        isForeground = false
        scope.launch {
            delay(FOREGROUND_GRACE_MS)
            stopForegroundCompat()
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 无通知模式：标记有可见窗口，起一个粘性后台服务撑住进程，然后移除前台通知。
     * 返回 true 表示已进入后台模式。
     */
    private fun tryBecomeBackground(): Boolean = runCatching {
        if (anchorView == null) {
            val anchor = View(this)
            val lp = WindowManager.LayoutParams(
                1,
                1,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            windowManager.addView(anchor, lp)
            anchorView = anchor
        }
        BackgroundService.ensure(this)
        dropForeground()
        true
    }.getOrDefault(false)

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun fmt(value: Float, digits: Int): String =
        String.format(Locale.US, "%.${digits}f", value)

    /** 「8 分钟」「1 小时 12 分」，和车机行程页的时长写法保持一致。 */
    private fun fmtDuration(ms: Long): String {
        if (ms <= 0L) return "—"
        val min = (ms / 60_000L).toInt()
        return when {
            min < 1 -> "不足 1 分钟"
            min < 60 -> "$min 分钟"
            else -> "${min / 60} 小时 ${min % 60} 分"
        }
    }

    /**
     * 本次上电以来停车段用了多少电（Wh），用车机电表差（getTotalElecConValue）算：
     * 车速 <1 km/h 的采样里，电表每涨 0.1 kWh 就记一笔。车机「当前驾驶」的耗电
     * 往往只算行驶段，停车开空调这部分要单独补上。
     */
    private fun parkChargeWh(carTotalKwh: Float?, speedKmh: Float): Float {
        val now = carTotalKwh
        if (now == null) return parkWhSinceCar
        val prev = prevCarKwh
        prevCarKwh = now
        if (prev == null) return parkWhSinceCar
        if (speedKmh < 1f) {
            val delta = now - prev
            // 电表只到 0.1 kWh；涨了才开始充、掉的是下电/校准，都不算停车耗电。
            if (delta > 0f && delta <= 0.5f) parkWhSinceCar += delta * 1000f
        }
        return parkWhSinceCar
    }

    companion object {
        private const val CHANNEL_ID = "dolphin_overlay"
        private const val NOTIFICATION_ID = 4210
        private const val KEY_X = "window_x"
        private const val KEY_Y = "window_y"
        private const val FOREGROUND_GRACE_MS = 400L
        private const val OPEN_DEBOUNCE_MS = 800L

        const val ACTION_APPLY_SETTINGS = "com.dolphin.range.overlay.APPLY_SETTINGS"
        const val ACTION_REFRESH = "com.dolphin.range.overlay.REFRESH"
        const val ACTION_STOP = "com.dolphin.range.overlay.STOP"
        const val ACTION_VISIBILITY = "com.dolphin.range.overlay.VISIBILITY"
        const val EXTRA_OPACITY = "opacity"
        const val EXTRA_FOREGROUND = "foreground"
        const val EXTRA_HIDDEN = "hidden"

        /**
         * Activity 在前台/后台时调用：在前台就藏起浮窗，离开后恢复。
         * 浮窗没开启或没权限时静默忽略，不会把服务拉起来。
         */
        fun setVisibleForApp(context: Context, hidden: Boolean) {
            if (!Settings.canDrawOverlays(context)) return
            if (!OverlaySettingsStore.load(context).enabled) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_VISIBILITY
                putExtra(EXTRA_HIDDEN, hidden)
            }
            // App 进程在前台，直接 startService 即可；服务没运行时只会收到一条命令，
            // 因为浮窗在 onCreate 里已按 hiddenForApp 隐藏，不会出现多余窗口。
            if (runCatching { context.startService(intent) }.isSuccess) return
            val pi = PendingIntent.getService(
                context,
                22,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { pi.send() }
        }

        private val MUTED = Color.parseColor("#2E3B49")
        private val TEXT = Color.parseColor("#0B0F14")
        private val TEXT_SECONDARY = Color.parseColor("#1E2B38")

        fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, OverlayService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
            BackgroundService.ensure(context)
        }

        /**
         * 把设置变更通过 PendingIntent 发给已运行的服务。
         * 服务没在运行时不会从后台拉起它，返回 false 由调用方决定是否冷启动。
         */
        fun applySettings(
            context: Context,
            opacity: Float,
            foreground: Boolean
        ): Boolean {
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_APPLY_SETTINGS
                putExtra(EXTRA_OPACITY, opacity)
                putExtra(EXTRA_FOREGROUND, foreground)
            }
            val pi = PendingIntent.getService(
                context,
                20,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return runCatching { pi.send() }.isSuccess
        }

        /** 悬浮窗正在前台时（悬浮窗可见），只能听由系统发起的刷新命令。 */
        fun refresh(context: Context) {
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_REFRESH
            }
            val pi = PendingIntent.getService(
                context,
                21,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { pi.send() }
        }

        /**
         * App 在前台时改透明度 / 后台方式：直接 startService 发命令，
         * 服务没在运行就按新设置冷启动。
         */
        fun applySettingsAtRuntime(context: Context, opacity: Float, foreground: Boolean) {
            if (!canShow(context)) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_APPLY_SETTINGS
                putExtra(EXTRA_OPACITY, opacity)
                putExtra(EXTRA_FOREGROUND, foreground)
            }
            val sent = runCatching { context.startService(intent) }.isSuccess
            if (!sent) start(context)
            if (foreground) BackgroundService.stop(context) else BackgroundService.ensure(context)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, OverlayService::class.java)) }
            BackgroundService.stop(context)
        }
    }
}