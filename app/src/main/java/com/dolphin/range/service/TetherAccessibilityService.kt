package com.dolphin.range.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.dolphin.range.core.TetherDebug
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 只做一件事：在 App 请求后的 60 秒内，到系统设置页把「蓝牙共享网络」拨到打开。
 *
 * 约束：
 * - 不申请按键过滤，不接管方向盘；
 * - 只有前台是 `com.android.settings` 时才读窗口；
 * - 只找带 Bluetooth/蓝牙 + Tether/共享 的那一个开关，点一下就结束；
 * - 没有请求时什么都不做。
 */
class TetherAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false
    private var stamp = 0L
    private var firstEventAt = 0L
    private var lastScanAt = 0L
    private var lastClickAt = 0L
    private var clickCount = 0
    private var offSeenAt = 0L
    /** 从 Wi-Fi/网络页点进「热点和网络共享」的次数与时间。 */
    private var navClicks = 0
    private var lastNavAt = 0L
    private var scrolls = 0
    private var lastScrollAt = 0L
    /** 调试记录用：避免同一页面/同一窗口反复写日志。 */
    private var pageSig = ""
    private var pagesLogged = 0
    private var windowSig = ""
    private var windowsLogged = 0

    /**
     * 事件只用来「唤醒」轮询：设置页稳定后往往就没有新事件了，
     * 光靠回调会在 SETTLE_MS 结束前收完事件，永远等不到扫描时机。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (DEBUG) {
            Log.d(TAG, "event pkg=${event?.packageName} type=${event?.eventType} req=${TetherAuto.isRequested(applicationContext)}")
        }
        if (!TetherAuto.isRequested(applicationContext)) {
            handler.removeCallbacks(tick)
            return
        }
        event?.let { logWindow(it) }
        ensureTicker()
    }

    private val tick = object : Runnable {
        override fun run() {
            ticking = false
            val ctx = applicationContext
            if (!TetherAuto.isRequested(ctx)) return
            val now = SystemClock.elapsedRealtime()
            // 每次新请求（含「记录 60 秒」）都从头开始记，避免沿用上一次页面的去重状态。
            if (TetherAuto.requestStamp(ctx) != stamp) {
                stamp = TetherAuto.requestStamp(ctx)
                firstEventAt = now
                lastClickAt = 0L
                clickCount = 0
                offSeenAt = 0L
                navClicks = 0
                lastNavAt = 0L
                scrolls = 0
                lastScrollAt = 0L
                pageSig = ""
                pagesLogged = 0
                windowSig = ""
                windowsLogged = 0
            }
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString()
            if (root != null && pkg != null && isSettingsPackage(pkg)) {
                // 先记下当前页（只有请求窗口内、且是设置类应用），再决定要不要点。
                logPage(root, pkg)
                if (!TetherAuto.isProbeOnly(ctx)) scan(root, now)
            }
            if (TetherAuto.isRequested(ctx)) ensureTicker()
        }
    }

    private fun ensureTicker() {
        if (ticking) return
        ticking = true
        handler.postDelayed(tick, SCAN_GAP_MS)
    }

    private fun scan(root: AccessibilityNodeInfo, now: Long) {
        if (now - lastScanAt < SCAN_GAP_MS) return
        lastScanAt = now

        // 页面刚出现时列表还没绑定真实状态，这时读到的 checked 可能是默认值。
        // 等一会儿再动手，避免把「本来开着」的开关点成关闭。
        if (now - firstEventAt < SETTLE_MS) return

        // 刚点过「热点和网络共享」入口，等新页面绑定完再继续。
        if (lastNavAt > 0L && now - lastNavAt < SETTLE_MS) return

        val label = findTetherLabel(root)
        if (label == null) {
            // 蓝牙没开时系统会弹「打开蓝牙？」确认框，顺手点掉。
            if (clickDialogButton(root)) return
            // 车机没有直达的共享页时，落点常常是 Wi-Fi/网络页，先点进「热点和网络共享」。
            if (clickTetherEntry(root, now)) return
            if (scrollForTether(root, now)) return
            if (TetherAuto.elapsedMs(applicationContext) > NOT_FOUND_MS) {
                TetherAuto.finish(applicationContext, "没找到「蓝牙共享网络」开关，请手动打开", false)
            }
            return
        }

        val toggle = findToggle(root, label)
        if (toggle == null) {
            // 少数 ROM 整行可点，没有独立开关节点。
            if (clickCount == 0 && clickClickableAncestor(label)) {
                clickCount++
                lastClickAt = now
                Log.d(TAG, "clicked row instead of switch")
                return
            }
            if (clickCount > 0 && now - lastClickAt > VERIFY_MS) {
                TetherAuto.finish(applicationContext, "已点击蓝牙共享，请确认开关是否打开", true)
            }
            return
        }

        Log.d(
            TAG,
            "label=${label.text} toggle=${toggle.className} checked=${toggle.isChecked} " +
                "bounds=${boundsOf(toggle)}"
        )

        if (toggle.isChecked) {
            offSeenAt = 0L
            TetherAuto.finish(
                applicationContext,
                if (clickCount > 0) "蓝牙共享已打开" else "蓝牙共享已经是打开状态",
                true
            )
            return
        }

        // 连续两次都读到「关」才动手，躲开刚打开页面时的空状态。
        if (offSeenAt == 0L) {
            offSeenAt = now
            return
        }
        if (now - offSeenAt < CONFIRM_MS) return

        // 刚点过，等开关反应过来再判断。
        if (clickCount > 0 && now - lastClickAt < VERIFY_MS) return

        if (clickCount >= MAX_CLICKS) {
            TetherAuto.finish(applicationContext, "点了 $MAX_CLICKS 次仍没打开，请手动确认", false)
            return
        }

        // 有的 ROM 开关本身不吃 ACTION_CLICK，要退回到整行点击。
        val actionClicked = toggle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val clicked = actionClicked ||
            clickClickableAncestor(toggle) ||
            clickClickableAncestor(label)
        Log.d(TAG, "performAction=$actionClicked clicked=$clicked")
        TetherDebug.log("click", "点击蓝牙共享开关 action=$actionClicked clicked=$clicked")
        if (clicked) {
            clickCount++
            lastClickAt = now
            offSeenAt = 0L
        } else {
            TetherAuto.finish(applicationContext, "开关点不动，请手动打开", false)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.d(TAG, "service connected")
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        ticking = false
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    // ---- 查找 ----

    /**
     * 找「蓝牙共享网络」那一行。
     * AOSP 英文叫 Bluetooth tethering，中文 ROM 常见「蓝牙共享网络」「蓝牙网络共享」。
     */
    private fun findTetherLabel(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val raw = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty()).lowercase(Locale.ROOT)
            if (raw.isNotBlank() && isTetherText(raw)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun isTetherText(text: String): Boolean {
        val bluetooth = text.contains("bluetooth") || text.contains("蓝牙")
        val tether = text.contains("tether") || text.contains("共享")
        return bluetooth && tether
    }

    /**
     * 找「蓝牙共享网络」那一行的开关。
     *
     * 不能只按「标题的某个祖先里有可勾选节点」来找：在 AOSP 设置里往上爬两层就是整个
     * RecyclerView，会先撞到「Wi-Fi 热点」的开关。这里改成按屏幕位置匹配：
     * 取与标题处于同一水平带、且垂直中心最近的那个可勾选节点。
     */
    private fun findToggle(
        root: AccessibilityNodeInfo,
        label: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        if (label.isCheckable) return label

        val labelBounds = Rect()
        label.getBoundsInScreen(labelBounds)
        if (labelBounds.isEmpty) return ancestorToggle(label)

        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MAX_VALUE
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isCheckable) {
                val b = Rect()
                node.getBoundsInScreen(b)
                // 与标题行有垂直重叠，才算同一行。
                val overlap = min(b.bottom, labelBounds.bottom) -
                    max(b.top, labelBounds.top)
                if (!b.isEmpty && overlap > 0) {
                    val score = abs(b.centerY() - labelBounds.centerY())
                    if (score < bestScore) {
                        bestScore = score
                        best = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return best ?: ancestorToggle(label)
    }

    /** 位置信息不可用时的退路：从标题往上找 4 层，取第一个可勾选节点。 */
    private fun ancestorToggle(label: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = label.parent
        var level = 0
        while (parent != null && level < 4) {
            findCheckable(parent, 0)?.let { return it }
            parent = parent.parent
            level++
        }
        return null
    }

    private fun findCheckable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (node.isCheckable) return node
        if (depth >= 4) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findCheckable(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun clickClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var level = 0
        while (current != null && level < 5) {
            if (current.isClickable &&
                current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            current = current.parent
            level++
        }
        return false
    }

    /** 「打开蓝牙」确认框的按钮，只认这几个短词，避免误点别的行。 */
    private fun clickDialogButton(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (text in DIALOG_TEXTS && node.isVisibleToUser && clickClickableAncestor(node)) {
                return true
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    /**
     * 点开「热点和网络共享」（Wi-Fi 页里的入口）。
     *
     * 只认含「共享 / tethering」又不是蓝牙那一行的节点，开关本身（isCheckable）不点，
     * 所以不会把 Wi-Fi 热点拨起来。最多点 [MAX_NAV_CLICKS] 次。
     */
    private fun clickTetherEntry(root: AccessibilityNodeInfo, now: Long): Boolean {
        if (navClicks >= MAX_NAV_CLICKS) return false
        if (lastNavAt > 0L && now - lastNavAt < NAV_GAP_MS) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isCheckable) continue
            val text = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty()).lowercase(Locale.ROOT)
            if (text.isNotBlank() && isTetherEntryText(text) && clickClickableAncestor(node)) {
                navClicks++
                lastNavAt = now
                offSeenAt = 0L
                scrolls = 0
                Log.d(TAG, "navigated: ${node.text}")
                TetherDebug.log("nav", "点开入口：${node.text}")
                return true
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun isTetherEntryText(text: String): Boolean {
        if (!text.contains("共享") && !text.contains("tether")) return false
        // 「蓝牙共享网络」本身不算入口，交给开关逻辑处理。
        if (text.contains("蓝牙") || text.contains("bluetooth")) return false
        return true
    }

    /** 入口在屏幕外时向下翻两下再找。 */
    private fun scrollForTether(root: AccessibilityNodeInfo, now: Long): Boolean {
        if (scrolls >= MAX_SCROLLS) return false
        if (lastScrollAt > 0L && now - lastScrollAt < SCROLL_GAP_MS) return false
        val scrollable = findScrollable(root) ?: return false
        val ok = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        if (ok) {
            scrolls++
            lastScrollAt = now
        }
        return ok
    }

    private fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    // ---- 调试记录 ----

    private fun isSettingsPackage(pkg: String): Boolean =
        pkg == SETTINGS_PKG ||
            pkg.contains("settings", ignoreCase = true) ||
            // 比亚迪自家的蓝牙管理页，蓝牙共享开关就在这里。
            pkg.contains("btsetting", ignoreCase = true)

    /** 记下当前设置页：包名、根节点类名、可见文字（最多 12 条短文字）。 */
    private fun logPage(root: AccessibilityNodeInfo, pkg: String) {
        if (pagesLogged >= MAX_PAGE_LOGS) return
        val texts = pageTexts(root)
        val sig = "$pkg|${root.className}|$texts"
        if (sig == pageSig) return
        pageSig = sig
        pagesLogged++
        TetherDebug.log("page", "pkg=$pkg root=${root.className} texts=$texts")
    }

    /** 记下设置类应用的窗口切换事件，className 往往就是具体页面。 */
    private fun logWindow(event: AccessibilityEvent) {
        if (windowsLogged >= MAX_WINDOW_LOGS) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || !isSettingsPackage(pkg)) return
        val cls = event.className?.toString().orEmpty()
        val sig = "$pkg|$cls"
        if (sig == windowSig) return
        windowSig = sig
        windowsLogged++
        TetherDebug.log("window", "pkg=$pkg class=$cls")
    }

    private fun pageTexts(root: AccessibilityNodeInfo): String {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val out = LinkedHashSet<String>()
        while (queue.isNotEmpty() && visited < MAX_NODES && out.size < 12) {
            val node = queue.removeFirst()
            visited++
            val text = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (text != null && text.length <= 24) out += text
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return out.joinToString(" / ")
    }

    private fun boundsOf(node: AccessibilityNodeInfo): String {
        val r = Rect()
        node.getBoundsInScreen(r)
        return "[${r.left},${r.top}][${r.right},${r.bottom}]"
    }

    private companion object {
        const val TAG = "DolphinTether"
        const val DEBUG = false
        const val SETTINGS_PKG = "com.android.settings"
        const val SCAN_GAP_MS = 250L
        /** 等设置页把真实状态绑定完再动手。 */
        const val SETTLE_MS = 1_200L
        /** 连续读到「关」这么久才点。 */
        const val CONFIRM_MS = 600L
        const val VERIFY_MS = 4_000L
        const val NOT_FOUND_MS = 20_000L
        const val MAX_CLICKS = 2
        const val MAX_NODES = 500
        /** 从网络页点进「热点和网络共享」的最多次数与间隔。 */
        const val MAX_NAV_CLICKS = 2
        const val NAV_GAP_MS = 1_500L
        const val MAX_SCROLLS = 2
        const val SCROLL_GAP_MS = 700L
        /** 单次请求最多记多少条页面/窗口，避免日志过长。 */
        const val MAX_PAGE_LOGS = 15
        const val MAX_WINDOW_LOGS = 20

        val DIALOG_TEXTS = setOf(
            "turn on", "turn on bluetooth", "ok", "allow",
            "打开", "开启", "确定", "是", "允许"
        )
    }
}
