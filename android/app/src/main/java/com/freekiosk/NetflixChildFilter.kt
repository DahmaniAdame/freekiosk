package com.freekiosk

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

/** Applies [NetflixScreenRules] to the live Netflix screen with accessibility overlays. */
class NetflixChildFilter(private val service: AccessibilityService) {
    companion object {
        const val PACKAGE = "com.netflix.mediaclient"
        const val STORAGE_KEY = "@kiosk_netflix_child_filter"
        private const val TAG = "NetflixChildFilter"
        private const val SCAN_DELAY_MS = 16L
        private const val TRACK_MS = 600L
        private const val WINDOW_WAIT_MS = 100L
        private const val POLL_MS = 700L
        private const val LEAVE_INTERVAL_MS = 700L
        private const val SETTING_TTL_MS = 5000L
        private const val CLOSE_BUTTON_DP = 40
        private const val MAX_NODES = 2000
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("netflix-child-filter").apply { start() }
    private val worker = Handler(thread.looper)
    private val covers = mutableListOf<View>()
    private var shown = emptyList<ScreenBox>()
    private var enabled = true
    private var enabledReadAt = 0L
    private var lastLeaveAt = 0L
    @Volatile private var scroller: AccessibilityNodeInfo? = null
    @Volatile private var trackUntil = 0L
    @Volatile private var stopped = false
    private val scan = Runnable { runScan() }

    fun onEvent(event: AccessibilityEvent) {
        if (event.packageName == PACKAGE ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            // Events are batched by 100 ms, too slow for a scrolling row: keep scanning after each one.
            val wasTracking = SystemClock.uptimeMillis() < trackUntil
            trackUntil = SystemClock.uptimeMillis() + TRACK_MS
            if (!wasTracking) {
                worker.removeCallbacks(scan)
                worker.post(scan)
            } else if (!worker.hasCallbacks(scan)) {
                worker.post(scan)
            }
        }
    }

    fun stop() {
        stopped = true
        thread.quit()
        main.post { show(emptyList()) }
    }

    private fun runScan() {
        worker.removeCallbacks(scan)
        val root = if (isEnabled()) {
            // The node cache is only refreshed by those batched events.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
            netflixRoot()
        } else {
            null
        }
        if (root == null) {
            main.post { show(emptyList()) }
            // Between two Netflix pages there is briefly no window; the next page may send no more events.
            if (enabled && SystemClock.uptimeMillis() < trackUntil) worker.postDelayed(scan, WINDOW_WAIT_MS)
            return
        }
        // Slow polling covers screens that change without an event reaching the service.
        val tracking = SystemClock.uptimeMillis() < trackUntil
        worker.postDelayed(scan, if (tracking) SCAN_DELAY_MS else POLL_MS)
        val verdict = try {
            val budget = intArrayOf(MAX_NODES)
            val reserve = (CLOSE_BUTTON_DP * service.resources.displayMetrics.density).toInt()
            NetflixScreenRules.evaluate(snapshot(root, budget, deep = !tracking), reserve)
        } catch (error: Exception) {
            Log.w(TAG, "Netflix screen changed during the scan: ${error.message}")
            return
        }
        scroller = verdict.scroller?.source
        main.post { show(verdict.covers) }
        val now = SystemClock.uptimeMillis()
        if (verdict.leave && now - lastLeaveAt >= LEAVE_INTERVAL_MS) {
            lastLeaveAt = now
            // The WAF guard consumes Back keys, so prefer the page's own button.
            val clicked = verdict.exit?.source?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (!clicked) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            Log.i(TAG, "Left a blocked Netflix page (${if (clicked) "button" else "back"})")
        }
    }

    private fun netflixRoot(): AccessibilityNodeInfo? =
        service.windows.firstNotNullOfOrNull { window ->
            window.root?.takeIf { it.packageName == PACKAGE }
        }

    /** While tracking a scroll, film tiles are not opened: their type is in their own tag. */
    private fun snapshot(
        node: AccessibilityNodeInfo,
        budget: IntArray,
        deep: Boolean,
    ): ScreenNode<AccessibilityNodeInfo> {
        budget[0]--
        val id = node.viewIdResourceName.orEmpty().substringAfter(":id/")
        val children = ArrayList<ScreenNode<AccessibilityNodeInfo>>()
        val childCount = if (!deep && id.startsWith("PinotUIEntity") && ":Video:" in id) 0 else node.childCount
        for (index in 0 until childCount) {
            if (budget[0] <= 0) break
            val child = node.getChild(index) ?: continue
            if (child.isVisibleToUser) children += snapshot(child, budget, deep)
        }
        val rect = Rect().also(node::getBoundsInScreen)
        return ScreenNode(
            id = id,
            text = node.text?.toString().orEmpty(),
            description = node.contentDescription?.toString().orEmpty(),
            bounds = ScreenBox(rect.left, rect.top, rect.right, rect.bottom),
            clickable = node.isClickable,
            selected = node.isSelected,
            children = children,
            source = node,
        )
    }

    private fun isEnabled(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (enabledReadAt != 0L && now - enabledReadAt < SETTING_TTL_MS) return enabled
        try {
            SQLiteDatabase.openDatabase(
                service.getDatabasePath("RKStorage").absolutePath, null, SQLiteDatabase.OPEN_READONLY,
            ).use { database ->
                database.rawQuery(
                    "SELECT value FROM catalystLocalStorage WHERE key = ?", arrayOf(STORAGE_KEY),
                ).use { enabled = !it.moveToFirst() || it.getString(0) != "false" }
            }
        } catch (error: Exception) {
            // Keep the last known choice, so a busy database cannot switch the filter off.
            Log.w(TAG, "Could not read the filter setting: ${error.message}")
        }
        enabledReadAt = now
        return enabled
    }

    private fun show(boxes: List<ScreenBox>) {
        val wanted = if (stopped) emptyList() else boxes
        if (wanted == shown) return
        val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        try {
            while (covers.size > wanted.size) windowManager.removeViewImmediate(covers.removeAt(covers.lastIndex))
            wanted.forEachIndexed { index, box ->
                if (index < covers.size) {
                    windowManager.updateViewLayout(covers[index], layoutFor(box))
                } else {
                    val cover = createCover()
                    windowManager.addView(cover, layoutFor(box))
                    covers += cover
                }
            }
            shown = wanted
        } catch (error: Exception) {
            Log.e(TAG, "Could not cover Netflix content: ${error.message}")
            covers.forEach { runCatching { windowManager.removeViewImmediate(it) } }
            covers.clear()
            shown = emptyList()
        }
    }

    /** Swallows taps; a vertical drag still scrolls the Netflix feed behind it. */
    private fun createCover() = View(service).apply {
        setBackgroundColor(Color.BLACK)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        var downY = 0f
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_UP -> {
                    val delta = event.rawY - downY
                    if (abs(delta) > slop) {
                        scroller?.performAction(
                            if (delta < 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                        )
                    }
                }
            }
            true
        }
    }

    private fun layoutFor(box: ScreenBox) = WindowManager.LayoutParams(
        box.right - box.left,
        box.bottom - box.top,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.OPAQUE,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = box.left
        y = box.top
        windowAnimations = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
    }
}
