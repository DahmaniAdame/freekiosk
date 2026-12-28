package com.freekiosk

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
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
import android.widget.FrameLayout
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.abs

/**
 * Applies [NetflixScreenRules] to the live Netflix screen with accessibility overlays, and
 * [DisneyScreenRules] to a Disney+ title opened from a micro-app page.
 */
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
        private const val CLOSE_BUTTON_SIZE_DP = 32
        private const val MAX_NODES = 2000
        private const val PLAYER_ACTIVITY = "com.netflix.mediaclient.ui.player.PlayerActivity"
        private const val START_LIMIT_MS = 15_000L
        private const val PLAYER_CLOSED_MS = 500L
        private const val PROFILE_CHANGE_MS = 4000L
        private const val SHEET_STILL_MS = 250L
        private const val VIDEO_STILL_MS = 1000L
        private const val PREFS = "title_start"
        private const val MUTED = "muted"
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("netflix-child-filter").apply { start() }
    private val worker = Handler(thread.looper)
    private val covers = mutableListOf<FrameLayout>()
    private var shown = emptyList<ScreenBox>()
    private var enabled = true
    private var enabledReadAt = 0L
    private var lastLeaveAt = 0L
    private var playerOnly = false
    private var sheetCovers = emptyList<ScreenBox>()
    private var sheetStillSince = 0L
    private var lastSession: NetflixTitles.Session? = null
    private var readsLayout = false
    private var videoSince = 0L
    @Volatile private var suggestion: String? = null
    private val activityNames = HashMap<String, Boolean>()
    @Volatile private var inPlayer = false
    @Volatile private var scroller: AccessibilityNodeInfo? = null
    @Volatile private var trackUntil = 0L
    @Volatile private var stopped = false
    private val scan = Runnable { runScan() }
    private val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        // Cover and mute at once, before the app has a window or plays its jingle.
        NetflixTitles.onSession = { worker.removeCallbacks(scan); worker.post(scan) }
        // A mute left behind by a FreeKiosk restart is undone by the first scan.
        worker.post(scan)
    }

    fun onEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && event.packageName == DisneyTitles.PACKAGE) {
            val id = event.source?.viewIdResourceName.orEmpty().substringAfter(":id/")
            if (DisneyScreenRules.isSuggestionButton(id)) worker.post(::closeOtherFilm)
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.packageName == PACKAGE) {
            // Only a head start for covering: Android merges close events, so some never arrive.
            val name = event.className?.toString().orEmpty()
            if (activityNames.getOrPut(name) { isNetflixActivity(name) } && name != PLAYER_ACTIVITY) inPlayer = false
        }
        if (event.packageName == PACKAGE || event.packageName == NetflixTitles.session?.packageName ||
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
        NetflixTitles.onSession = null
        setMuted(false)
        thread.quit()
        main.post { show(emptyList()) }
    }

    private fun runScan() {
        worker.removeCallbacks(scan)
        val filterOn = isEnabled()
        val session = playerOnlySession()
        val target = session?.packageName ?: PACKAGE
        readLayout(target == DisneyTitles.PACKAGE)
        setMuted(session != null && !session.ready)
        val root = if (filterOn || session != null) {
            // The node cache is only refreshed by those batched events.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
            appRoot(target)
        } else {
            null
        }
        if (root == null && session != null && !session.ready) {
            if (SystemClock.uptimeMillis() - session.startedAt >= START_LIMIT_MS) OverlayService.leaveNetflixTitle()
            else worker.postDelayed(scan, WINDOW_WAIT_MS)
            showLoading()
            return
        }
        if (root == null && session != null && !otherAppShowing()) {
            // Netflix is swapping pages: keep the cover, or its next page shows for a moment.
            worker.postDelayed(scan, SCAN_DELAY_MS)
            return
        }
        if (root == null) {
            main.post { show(emptyList()) }
            // Between two Netflix pages there is briefly no window; the next page may send no more events.
            if ((filterOn || session != null) && SystemClock.uptimeMillis() < trackUntil) worker.postDelayed(scan, WINDOW_WAIT_MS)
            return
        }
        // Slow polling covers screens that change without an event reaching the service.
        val tracking = SystemClock.uptimeMillis() < trackUntil
        worker.postDelayed(scan, if (tracking) SCAN_DELAY_MS else POLL_MS)
        val verdict = try {
            val budget = intArrayOf(MAX_NODES)
            val reserve = (CLOSE_BUTTON_DP * service.resources.displayMetrics.density).toInt()
            val full = screenBox()
            val screen = if (session == null) snapshot(root, budget, deep = !tracking) else ScreenNode(
                // A dialog over the player is its own window, so look at all of Netflix's windows.
                id = "", text = "", description = "", bounds = full,
                children = service.windows.mapNotNull { it.root }.filter { it.packageName == target }
                    .map { snapshot(it, budget, deep = !tracking) },
            )
            if (session == null) NetflixScreenRules.evaluate(screen, reserve)
            else playerOnlyVerdict(session, screen, reserve, full)
        } catch (error: Exception) {
            Log.w(TAG, "Netflix screen changed during the scan: ${error.message}")
            return
        }
        scroller = verdict.scroller?.source
        val covers = if (session == null) verdict.covers else NetflixScreenRules.keepCloseButton(
            verdict.covers, screenBox(), (CLOSE_BUTTON_SIZE_DP * service.resources.displayMetrics.density).toInt(),
        )
        main.post { show(covers) }
        val now = SystemClock.uptimeMillis()
        if (verdict.leave && now - lastLeaveAt >= LEAVE_INTERVAL_MS) {
            lastLeaveAt = now
            // The WAF guard consumes Back keys, so prefer the page's own button.
            val clicked = verdict.exit?.source?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (!clicked) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            Log.i(TAG, "Left a blocked Netflix page (${if (clicked) "button" else "back"})")
        }
    }

    /** The current launch of an approved title, or null when Netflix is used as a normal app. */
    private fun playerOnlySession(): NetflixTitles.Session? {
        val active = KioskForegroundGuard.getActiveKioskPackage(service)
        // After a FreeKiosk restart the launch is unknown, but the grid still says titles only.
        if (active == PACKAGE && NetflixTitles.session == null && playerOnly) NetflixTitles.session = NetflixTitles.Session(false)
        val session = NetflixTitles.session?.takeIf { it.packageName == active } ?: return null
        if (session !== lastSession) {
            lastSession = session
            inPlayer = false
            videoSince = 0L
            suggestion = null
        }
        return session
    }

    private fun playerOnlyVerdict(
        session: NetflixTitles.Session,
        root: ScreenNode<AccessibilityNodeInfo>,
        reserve: Int,
        full: ScreenBox,
    ): ScreenVerdict<AccessibilityNodeInfo> {
        val now = SystemClock.uptimeMillis()
        val disney = session.packageName == DisneyTitles.PACKAGE
        (if (disney) DisneyScreenRules.isPlayer(root) else NetflixScreenRules.isPlayer(root))?.let { inPlayer = it }
        val verdict = if (disney) DisneyScreenRules.evaluatePlayerOnly(root, inPlayer, full)
        else NetflixScreenRules.evaluatePlayerOnly(root, inPlayer, session.switching, full, reserve)
        if (inPlayer && closesOtherFilm(session, root, disney)) return ScreenVerdict(listOf(full))
        if (verdict.allowed) {
            session.blockedSince = 0L
            if (session.switching) session.ready = true
            else if (inPlayer && !session.ready) {
                val loading = (if (disney) DisneyScreenRules.playerState(root) else NetflixScreenRules.playerState(root)).loading
                if (loading || videoSince == 0L) videoSince = now
                if (!loading) main.post { covers.forEach { (it.getChildAt(0) as PixelLoaderView).finish() } }
                session.ready = now - videoSince >= VIDEO_STILL_MS || now - session.startedAt >= 2 * START_LIMIT_MS
                if (!session.ready) return ScreenVerdict(listOf(full))
                setMuted(false)
            }
            if (inPlayer || session.switching) session.settled = true
            if (!verdict.sheet) return verdict.screen
            if (verdict.screen.covers != sheetCovers) {
                sheetCovers = verdict.screen.covers
                sheetStillSince = now
            }
            // The sheet slides in: moving covers would show the page beside it.
            return if (now - sheetStillSince >= SHEET_STILL_MS) verdict.screen else ScreenVerdict(listOf(full))
        }
        if (session.blockedSince == 0L) session.blockedSince = now
        if (!session.settled && verdict.next != null && now - lastLeaveAt >= LEAVE_INTERVAL_MS) {
            lastLeaveAt = now
            verdict.next.source?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val limit = when {
            !session.settled -> START_LIMIT_MS
            session.switching -> PROFILE_CHANGE_MS
            else -> PLAYER_CLOSED_MS
        }
        if (now - session.blockedSince >= limit) {
            session.blockedSince = now
            Log.i(TAG, "Leaving ${session.packageName} (settled=${session.settled}, micro-app=${session.returnTo != null}) at " +
                root.all().map { it.id.ifEmpty { it.description } }.filter { it.any(Char::isLetter) }.distinct().take(12).joinToString())
            OverlayService.leaveNetflixTitle()
        }
        return verdict.screen
    }

    /** Lets the credits run, and leaves when a film that the micro-app does not offer has started. */
    private fun closesOtherFilm(
        session: NetflixTitles.Session,
        root: ScreenNode<AccessibilityNodeInfo>,
        disney: Boolean,
    ): Boolean {
        val state = if (disney) DisneyScreenRules.playerState(root) else NetflixScreenRules.playerState(root)
        if (disney) DisneyScreenRules.suggestion(root)?.let { suggestion = it }
        if (state.offersOther) session.otherOffered = true
        val now = SystemClock.uptimeMillis()
        if (state.credits != null && now - lastLeaveAt >= LEAVE_INTERVAL_MS) {
            lastLeaveAt = now
            val clicked = state.credits.source?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            Log.i(TAG, "Asked for the credits (${state.credits.id}, $clicked)")
        }
        val title = state.title ?: return false
        val first = session.title ?: title.also { session.title = it }
        // A series changes its title with every episode, so a new one only counts after such an offer.
        if (!session.otherOffered || NetflixTitles.plain(title) == NetflixTitles.plain(first) || session.allows(title)) return false
        Log.i(TAG, "Another film started")
        OverlayService.leaveNetflixTitle()
        return true
    }

    private fun closeOtherFilm() {
        val session = playerOnlySession() ?: return
        val name = suggestion ?: return
        if (session.allows(name)) return
        Log.i(TAG, "Suggested film closed")
        showLoading()
        OverlayService.leaveNetflixTitle()
    }

    private fun showLoading() {
        val boxes = NetflixScreenRules.keepCloseButton(
            listOf(screenBox()), screenBox(), (CLOSE_BUTTON_SIZE_DP * service.resources.displayMetrics.density).toInt(),
        )
        main.post { show(boxes) }
    }

    /** Silences the app's jingle. Remembered on disk, so a FreeKiosk restart cannot leave the tablet mute. */
    @Synchronized
    private fun setMuted(mute: Boolean) {
        if (mute == prefs.getBoolean(MUTED, false)) return
        if (mute && audio.isStreamMute(AudioManager.STREAM_MUSIC)) return
        prefs.edit().putBoolean(MUTED, mute).commit()
        try {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0,
            )
        } catch (error: SecurityException) {
            Log.w(TAG, "Could not change the mute: ${error.message}")
        }
    }

    private fun screenBox(): ScreenBox {
        val size = Point()
        @Suppress("DEPRECATION")
        (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(size)
        return ScreenBox(0, 0, size.x, size.y)
    }

    private fun isNetflixActivity(name: String): Boolean = try {
        service.packageManager.getActivityInfo(ComponentName(PACKAGE, name), 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun otherAppShowing(): Boolean = service.windows.any {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName != null
    }

    private fun appRoot(packageName: String): AccessibilityNodeInfo? =
        service.windows.firstNotNullOfOrNull { window ->
            window.root?.takeIf { it.packageName == packageName }
        }

    /** Disney+'s player is told by plain layout views, which Android leaves out unless asked. */
    private fun readLayout(wanted: Boolean) {
        if (wanted == readsLayout) return
        val info = service.serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        info.flags = if (wanted) info.flags or flag else info.flags and flag.inv()
        service.serviceInfo = info
        readsLayout = wanted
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
            password = node.isPassword,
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
        playerOnly = KioskForegroundGuard.isNetflixPlayerOnly(service)
        enabledReadAt = now
        return enabled
    }

    private fun show(boxes: List<ScreenBox>) {
        val wanted = if (stopped) emptyList() else boxes
        if (wanted == shown) return
        val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        try {
            // Add before moving and move before removing, so nothing is uncovered in between.
            val existing = covers.size
            wanted.drop(existing).forEach { box ->
                val cover = createCover()
                showLoader(cover, box)
                windowManager.addView(cover, layoutFor(box))
                covers += cover
            }
            wanted.take(existing).forEachIndexed { index, box ->
                showLoader(covers[index], box)
                windowManager.updateViewLayout(covers[index], layoutFor(box))
            }
            while (covers.size > wanted.size) windowManager.removeViewImmediate(covers.removeAt(covers.lastIndex))
            shown = wanted
        } catch (error: Exception) {
            Log.e(TAG, "Could not cover Netflix content: ${error.message}")
            covers.forEach { runCatching { windowManager.removeViewImmediate(it) } }
            covers.clear()
            shown = emptyList()
        }
    }

    /** Only a cover over the whole screen is a loading screen. */
    private fun showLoader(cover: FrameLayout, box: ScreenBox) {
        val screen = screenBox()
        val whole = box.right - box.left == screen.right && (box.bottom - box.top) * 2 > screen.bottom
        val loader = cover.getChildAt(0) as PixelLoaderView
        if (whole && loader.visibility != View.VISIBLE) {
            val disney = NetflixTitles.session?.packageName == DisneyTitles.PACKAGE
            loader.start(if (disney) R.drawable.loader_disney else R.drawable.loader_netflix)
        }
        loader.visibility = if (whole) View.VISIBLE else View.GONE
    }

    /** Swallows taps; a vertical drag still scrolls the Netflix feed behind it. */
    private fun createCover() = FrameLayout(service).apply {
        addView(PixelLoaderView(service).apply { visibility = View.GONE })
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
