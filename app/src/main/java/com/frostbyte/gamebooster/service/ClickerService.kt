package com.frostbyte.gamebooster.service

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.frostbyte.gamebooster.MainActivity
import com.frostbyte.gamebooster.R
import com.frostbyte.gamebooster.data.ClickTarget
import com.frostbyte.gamebooster.data.ClickerStore
import com.frostbyte.gamebooster.data.Prefs
import com.frostbyte.gamebooster.system.Perms
import com.frostbyte.gamebooster.system.RecentApps
import com.frostbyte.gamebooster.util.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Auto Clicker. An accessibility service used ONLY to perform taps at points you place. It declares no permission
 * to read screen content. Two clickers: repeat every N seconds, or tap N seconds after your internet comes back
 * (for Roblox's Reconnect button). A black "screen-off" shield keeps the game running while the display is dark.
 * While the shield is on, a wake guard instantly re-locks the screen if a ghost touch wakes the phone, and a
 * watchdog + saved session restore the shield and the taps if Android restarts the service overnight.
 */
class ClickerService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClickerService? = null
            private set

        @Volatile
        var running: Boolean = false
            private set

        fun controlsVisible(): Boolean = instance?.controls != null

        /** Hold time to wake from the touch shield. Long on purpose so a ghost touch can't unlock it by accident. */
        private const val SHIELD_HOLD_MS = 5000L

        /** How long a shield session stays restorable after the service dies — covers an overnight AFK. */
        private const val ARMED_TTL_MS = 14L * 3600_000L

        /** Watchdog interval: how often a live session re-arms anything the system tore down. */
        private const val WATCHDOG_PERIOD_MS = 5_000L

        private const val CH_KEEP = "clicker_keepalive"
        private const val NOTIF_KEEP = 3

        /** Minimum time between wake-guard re-locks, so a ghost touch storm can't hammer the system. */
        private const val GUARD_DEBOUNCE_MS = 300L

        /** Radius of the tiny hole the shield opens around the button being pressed (dp). The rest of the
         *  screen stays blocked the whole time — including during multi-second holds and long fast-tap bursts. */
        private const val HOLE_RADIUS_DP = 18

        /** Open the pinhole just before a gesture, and close it right after it finishes. */
        private const val HOLE_LEAD_MS = 60L
        private const val HOLE_TAIL_MS = 30L

        /** While the shield is on, a marker needs this brief deliberate hold before it can be dragged,
         *  so a stray ghost tap can't move your button positions. */
        private const val MARKER_DRAG_HOLD_MS = 350L
    }

    internal val main = Handler(Looper.getMainLooper())
    // A tap loop must never be able to crash the whole app (a crash = the clicker vanishes mid-game).
    private val safety = CoroutineExceptionHandler { _, _ -> }
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main + safety)
    internal var scope = newScope()
    private var foregroundOn = false
    private var sessionOn = false
    private var wakeLock: PowerManager.WakeLock? = null
    private val jobs = ArrayList<Job>()
    internal lateinit var wm: WindowManager

    /** The macro recorder/player ("Tiny Task"). Shares this service's overlays, shield and keep-alive. */
    val macro = MacroEngine(this)

    /** Multi Targets Mode: an open-ended list of click points with their own floating bar. Shares this
     *  service's overlays, shield and keep-alive, same as [macro]. */
    val multi = MultiClickerEngine(this)

    private var controls: View? = null
    private var controlsLp: WindowManager.LayoutParams? = null
    private var btnPlay: TextView? = null
    private val markers = HashMap<Int, View>()
    private var editing = true

    /** The shield is four touch-swallowing windows that tile the screen. Instead of turning the whole shield
     *  off for a tap (which left the entire screen open to ghost touches during a long hold or burst), we punch
     *  a small hole around the pressed button by resizing the four pieces around it. */
    private var shieldPieces: List<View>? = null
    private var shieldPieceLps: List<WindowManager.LayoutParams>? = null
    private var shieldPill: TextView? = null
    private var shieldPillLp: WindowManager.LayoutParams? = null
    private var holeUsers = 0
    private var holeX = -1
    private var holeY = -1
    private var fullHoleUsers = 0   // legacy full pass-through for macro swipes
    private var holdAnimator: android.animation.ValueAnimator? = null
    private var idlePulse: android.animation.ObjectAnimator? = null

    private var netCb: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lostNet = false

    private var wakeGuard: BroadcastReceiver? = null
    private var watchdog: Job? = null
    @Volatile
    private var lastGuardLock = 0L
    private var shieldRetries = 0

    private val accent = Color.parseColor("#38D0FF")

    // ------------------------------------------------------------------ service lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (!scope.isActive) scope = newScope()   // the same object can be re-bound after a teardown
        instance = this
        restoreSession()
        main.post { recordLastExit() }   // a slow system call: never let it delay the restore
    }

    /** Android kills the whole FrostByte process under memory pressure (Roblox is heavy), then re-binds this service.
     *  Before, that left you with no controls. Now the saved session brings back the controls, the numbered markers,
     *  the taps and the armed touch shield. After a reboot or 14 h it stays quiet. */
    private fun restoreSession() {
        val clicker = Prefs.clickerSession(this)
        val macroOn = Prefs.macroSession(this)
        val multiOn = Prefs.multiSession(this)
        if (!clicker && !macroOn && !multiOn) return
        // 1) Shield first: it is a single view and the most important thing to get back on screen quickly.
        //    AFK keeps the screen lit, so a lit screen proves nothing; the shield was armed on purpose.
        //    (A reboot is already ruled out by the session check; holding the pill 5 s still turns it off.)
        if (Prefs.clickerArmed(this)) addShield(quiet = true)
        // 2) Clicker controls + markers + taps.
        if (clicker) {
            sessionOn = true
            showControls()
            if (Prefs.clickerRunning(this)) startClicking(quiet = true)
        }
        // 3) Macro bar, and the loop if it was running.
        if (macroOn) macro.restore()
        // 4) Multi Targets Mode bar, markers and taps.
        if (multiOn) multi.restore()
        bumpShield()   // the shield goes back on top of the controls it was covering before
        val what = if (multiOn && !clicker && !macroOn) "Multi Targets" else if (macroOn && !clicker) "Macro recorder" else "Auto Clicker"
        toast("FrostByte restored your $what")
    }

    /** Android 11+ remembers why our process last died. Saved so the Auto Clicker screen can show the real cause. */
    private fun recordLastExit() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val e = am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() ?: return
            if (e.timestamp <= Prefs.lastExitTs(this)) return
            val why = when (e.reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Android ran low on memory and killed FrostByte"
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "FrostByte crashed"
                ApplicationExitInfo.REASON_ANR -> "FrostByte froze (not responding)"
                ApplicationExitInfo.REASON_SIGNALED -> "Android killed FrostByte (usually memory pressure)"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "FrostByte was force-stopped"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android stopped FrostByte for using too many resources"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission was changed"
                ApplicationExitInfo.REASON_EXIT_SELF -> "FrostByte closed itself"
                else -> "stopped by the system (code ${e.reason})"
            }
            val extra = e.description?.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
            Prefs.setLastExit(this, e.timestamp, "$why$extra")
        } catch (_: Exception) { }
    }

    private var lastTrimClear = 0L

    /** Android warns a foreground process before it starts killing. At the first warning, clear other apps' background
     *  processes (never a force-stop, never the app on screen) so Android frees RAM from them instead of from us. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < 10 || !(sessionOn || macro.barVisible || multi.barVisible) || !Prefs.boostFreeRam(this)) return   // 10 = RUNNING_LOW
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrimClear < 60_000L) return
        lastTrimClear = now
        scope.launch(Dispatchers.Default) {
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                RecentApps.packages(this@ClickerService, emptySet()).forEach {
                    try { am.killBackgroundProcesses(it) } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* we never read the screen */ }

    override fun onInterrupt() { /* nothing to interrupt */ }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        // Still switched on in Settings = Android restarted us (keep the session so it comes back).
        // Switched off = the user turned it off on purpose (forget the session).
        teardown(forgetSession = !Perms.accessibility(this))
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown(forgetSession = false)
        super.onDestroy()
    }

    /** Removes everything we put on screen and stops all work. Only touches saved state when [forgetSession]. */
    private fun teardown(forgetSession: Boolean) {
        if (!::wm.isInitialized) return
        macro.teardown(forgetSession)
        multi.teardown(forgetSession)
        stopClickingInternal(persist = false)
        removeShield(persist = false)
        removeAllViews()
        stopKeepAlive()
        releaseWake()
        sessionOn = false
        if (forgetSession) {
            Prefs.setClickerSession(this, false)
            Prefs.setClickerArmed(this, false)
            Prefs.setClickerRunning(this, false)
        }
        scope.cancel()
        instance = null
    }

    private fun removeAllViews() {
        if (!macro.barVisible && !multi.barVisible) {
            watchdog?.cancel()
            watchdog = null
        }
        markers.values.forEach { try { wm.removeView(it) } catch (_: Exception) { } }
        markers.clear()
        controls?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        controls = null
        controlsLp = null
        btnPlay = null
        editing = true
    }

    // ------------------------------------------------------------------ keep-alive (foreground + wake lock)

    /** A foreground notification raises this process's priority, so Android kills it far later than a plain background
     *  service when a big game fills the RAM. This is the main thing that stops the clicker from disappearing. */
    internal fun startKeepAlive() {
        if (foregroundOn) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CH_KEEP, "Auto Clicker (keeps it running)", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
            val open = PendingIntent.getActivity(
                this, 11, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n: Notification = NotificationCompat.Builder(this, CH_KEEP)
                .setSmallIcon(R.drawable.ic_stat_frost)
                .setContentTitle("FrostByte Auto Clicker")
                .setContentText("Controls are on \u00B7 this notification keeps the clicker alive while you play")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_KEEP, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_KEEP, n)
            foregroundOn = true
        } catch (_: Exception) {
            // refused (for example notifications blocked): the clicker still works, just less protected
        }
    }

    private fun stopKeepAlive() {
        if (!foregroundOn) return
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
        foregroundOn = false
    }

    /** Keeps the CPU awake only while taps are scheduled, so timers don't get delayed when the display is dark. */
    private fun holdWake() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FrostByte:clicker").apply {
                setReferenceCounted(false)
                acquire(12L * 3600_000L)
            }
        } catch (_: Exception) { }
    }

    private fun releaseWake() {
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) { }
        wakeLock = null
    }

    // ------------------------------------------------------------------ helpers shared with the macro recorder

    internal fun hasShield(): Boolean = shieldPieces != null

    internal fun removeShieldForMacro() = removeShield(persist = true)

    /** Only one of Single Target Mode, Multi Targets Mode and the Macro player taps the screen at a time. */
    internal fun stopClickerForMacro() {
        if (running) stopClicking()
        multi.stopForOther()
    }

    /** Called by [multi] right before it starts its own tap loops. */
    internal fun stopSingleClickerForOther() {
        if (running) stopClicking()
        if (macro.busy) macro.stopAll("Macro stopped")
    }

    /** Re-adds the shield pieces and the unlock pill on top of everything else, so controls added after it
     *  can never be pressed by a ghost touch. */
    internal fun bumpShield() {
        val pieces = shieldPieces ?: return
        synchronized(this) {
            pieces.forEachIndexed { i, v ->
                val lp = shieldPieceLps?.get(i) ?: return@forEachIndexed
                try {
                    wm.removeView(v)
                    wm.addView(v, lp)
                } catch (_: Exception) { }
            }
            raiseSetupOverlays()
            shieldPill?.let { p ->
                shieldPillLp?.let { lp ->
                    try {
                        wm.removeView(p)
                        wm.addView(p, lp)
                    } catch (_: Exception) { }
                }
            }
        }
    }

    /** Keeps the control bar and numbered markers reachable while the shield is on. Buttons, the drag handle
     *  and markers all require a brief deliberate hold when shielded, so stray ghost touches can't press ▶
     *  or move your positions. Everything else on screen stays fully shielded. */
    private fun raiseSetupOverlays() {
        if (!hasShield()) return
        controls?.let { c ->
            val lp = c.layoutParams ?: return@let
            try {
                wm.removeView(c)
                wm.addView(c, lp)
            } catch (_: Exception) { }
        }
        if (!running && editing) {
            markers.values.forEach { v ->
                val lp = v.layoutParams ?: return@forEach
                try {
                    wm.removeView(v)
                    wm.addView(v, lp)
                } catch (_: Exception) { }
            }
        }
    }

    /** Opens a small hole in the shield around (x, y) so our own gesture reaches the game. Every other pixel
     *  of the screen stays shielded. Repeated opens are reference-counted, so overlapping taps can't close
     *  another tap's hole early. Returns true only if a shield was actually on. */
    @Synchronized
    internal fun openShieldHole(x: Int, y: Int): Boolean {
        if (shieldPieces == null) return false
        holeUsers++
        if (holeX != x || holeY != y) {
            holeX = x
            holeY = y
            applyShieldLayout()
        }
        return true
    }

    /** Closes the pinhole (once all its users are done) and covers the screen again. */
    @Synchronized
    internal fun closeShieldHole() {
        if (holeUsers == 0) return
        holeUsers--
        if (holeUsers == 0) {
            holeX = -1
            holeY = -1
            applyShieldLayout()
        }
    }

    /** Legacy full pass-through used by macro swipes, whose touch moves across the screen. */
    @Synchronized
    internal fun setShieldTouchable(passThrough: Boolean) {
        fullHoleUsers = if (passThrough) 1 else 0
        applyShieldLayout()
    }

    /** Tiles the four shield windows: four quadrants when idle, four strips around a small hole while a
     *  gesture is due, or fully pass-through while a macro swipe is playing. */
    @Synchronized
    private fun applyShieldLayout() {
        val pieces = shieldPieces ?: return
        val lps = shieldPieceLps ?: return
        val (sw, sh) = screenSize()
        val r = dp(HOLE_RADIUS_DP)
        val passThrough: Boolean
        val rects: Array<IntArray>
        if (fullHoleUsers > 0) {
            passThrough = true
            rects = arrayOf(
                intArrayOf(0, 0, sw, sh),
                intArrayOf(0, 0, 0, 0),
                intArrayOf(0, 0, 0, 0),
                intArrayOf(0, 0, 0, 0),
            )
        } else if (holeUsers > 0 && holeX >= 0 && holeY >= 0) {
            passThrough = false
            val x0 = (holeX - r).coerceIn(0, sw)
            val x1 = (holeX + r).coerceIn(0, sw)
            val y0 = (holeY - r).coerceIn(0, sh)
            val y1 = (holeY + r).coerceIn(0, sh)
            rects = arrayOf(
                intArrayOf(0, 0, sw, y0),                 // above the hole
                intArrayOf(0, y1, sw, sh - y1),           // below the hole
                intArrayOf(0, y0, x0, y1 - y0),           // left of the hole
                intArrayOf(x1, y0, sw - x1, y1 - y0),     // right of the hole
            )
        } else {
            passThrough = false
            val hx = sw / 2
            val hy = sh / 2
            rects = arrayOf(
                intArrayOf(0, 0, hx, hy),
                intArrayOf(hx, 0, sw - hx, hy),
                intArrayOf(0, hy, hx, sh - hy),
                intArrayOf(hx, hy, sw - hx, sh - hy),
            )
        }
        rects.forEachIndexed { i, rc ->
            val (left, top, width, height) = rc
            val v = pieces[i]
            val lp = lps[i]
            val collapsed = width <= 0 || height <= 0
            lp.width = if (collapsed) 1 else width
            lp.height = if (collapsed) 1 else height
            lp.x = if (collapsed) -10000 else left
            lp.y = if (collapsed) -10000 else top
            lp.flags = if (collapsed || passThrough) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
        }
    }

    /** The keep-alive notification stays while the clicker controls, the macro bar, or the multi bar are on screen. */
    internal fun maybeStopKeepAlive() {
        if (!sessionOn && !macro.barVisible && !multi.barVisible) stopKeepAlive()
    }

    // ------------------------------------------------------------------ public API (called from the FrostByte app)

    fun showControls() {
        sessionOn = true
        Prefs.setClickerSession(this, true)
        if (controls == null) buildControls()
        editing = true
        refreshMarkers()
        startWatchdog()
        startKeepAlive()   // after the views are up, so the notification never delays them
    }

    /** The user pressed \u2715 / Hide: stop everything AND forget the session so it doesn't come back by itself. */
    fun hideAll() {
        stopClickingInternal(persist = true)
        if (!macro.barVisible && !multi.barVisible) removeShield(persist = true)   // a shield another mode is using stays on
        sessionOn = false
        removeAllViews()
        maybeStopKeepAlive()
        releaseWake()
        Prefs.setClickerSession(this, false)
    }

    /** Re-draw the numbered markers from saved settings (enabled clickers only). */
    fun refreshMarkers() {
        if (controls == null) return
        markers.values.forEach { try { wm.removeView(it) } catch (_: Exception) { } }
        markers.clear()
        ClickerStore.all(this).filter { it.enabled }.forEach { addMarker(it) }
        raiseSetupOverlays()
    }

    fun testTap(index: Int) {
        scope.launch {
            toast("Testing clicker ${index + 1} in 3 seconds")
            delay(3000)
            tapAt(ClickerStore.get(this@ClickerService, index))
        }
    }

    // ------------------------------------------------------------------ running

    private fun startClicking(quiet: Boolean = false) {
        if (running) return
        if (macro.busy) macro.stopAll("Macro stopped")
        multi.stopForOther()
        if (Prefs.fishMode(this)) { startFishing(quiet); return }
        val active = ClickerStore.all(this).filter { it.enabled && it.placed }
        if (active.isEmpty()) {
            toast("Turn on a clicker in FrostByte and place its marker first")
            return
        }
        running = true
        Prefs.setClickerRunning(this, true)
        editing = false
        holdWake()
        applyMarkerMode()
        registerNetwork()
        active.filter { it.mode == ClickTarget.MODE_REPEAT }.forEach { t ->
            jobs += scope.launch {
                // Fixed-rate schedule: the gap between taps doesn't grow by the time each tap takes.
                val gap = t.secRepeat * 1000L
                var next = SystemClock.elapsedRealtime() + gap
                while (isActive) {
                    val wait = next - SystemClock.elapsedRealtime()
                    if (wait > 0) delay(wait)
                    safeTap(t)
                    next += gap
                    val now = SystemClock.elapsedRealtime()
                    if (next < now) next = now + gap   // we fell behind (phone slept): don't fire a burst of taps
                }
            }
        }
        updatePlayButton()
        if (!quiet) toast("Auto clicker ON")
    }

    // ------------------------------------------------------------------ fishing loop (hold key + fast-tap key)

    /** Clicker 1 is the HOLD key (cast), Clicker 2 is the FAST-TAP key (reel). The loop is: hold, wait, tap fast, pause, repeat.
     *  Every phase is scheduled against a real-time deadline, so the times you set are the times you get even if a
     *  gesture callback comes late. Positions and sliders are re-read at the start of each cycle so changes apply
     *  on the very next cast. */
    private fun startFishing(quiet: Boolean) {
        val first = ClickerStore.get(this, 0)
        val second = ClickerStore.get(this, 1)
        if (!first.placed || !second.placed) {
            toast("Fishing mode needs both markers placed: 1 = hold key, 2 = fast-tap key")
            return
        }
        running = true
        Prefs.setClickerRunning(this, true)
        editing = false
        holdWake()
        applyMarkerMode()
        jobs += scope.launch {
            while (isActive) {
                try {
                    val hold = ClickerStore.get(this@ClickerService, 0)
                    val tap = ClickerStore.get(this@ClickerService, 1)
                    if (!hold.placed || !tap.placed) {
                        toast("Fishing mode needs both markers placed: 1 = hold key, 2 = fast-tap key")
                        delay(1500)
                        continue
                    }
                    val holdMs = Prefs.fishHoldMs(this@ClickerService).toLong().coerceAtLeast(50L)
                    val waitMs = Prefs.fishWaitMs(this@ClickerService).toLong().coerceAtLeast(0L)
                    val rate = Prefs.fishRate(this@ClickerService).coerceIn(1, 20)
                    val burstMs = Prefs.fishBurstMs(this@ClickerService).toLong().coerceAtLeast(100L)
                    val pauseMs = Prefs.fishPauseMs(this@ClickerService).toLong().coerceAtLeast(0L)

                    val castAt = SystemClock.elapsedRealtime()
                    holdAt(hold, holdMs, castAt)
                    // "Wait after letting go" is measured from the exact moment the cast key was released.
                    val reelAt = maxOf(castAt + holdMs, SystemClock.elapsedRealtime()) + waitMs
                    delayUntil(reelAt)
                    burstAt(tap, rate, burstMs, reelAt)
                    val cycleEnd = maxOf(reelAt + burstMs, SystemClock.elapsedRealtime()) + pauseMs
                    delayUntil(cycleEnd)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    delay(500)   // one bad round must never end the loop
                }
            }
        }
        updatePlayButton()
        if (!quiet) toast("Fishing loop ON: hold, wait, fast-tap, repeat")
    }

    /** Waits until a monotonic real-time deadline. Using deadlines instead of chained delays stops small
     *  gesture-callback overhead from adding up and drifting the whole cycle away from the set times. */
    private suspend fun delayUntil(at: Long) {
        val left = at - SystemClock.elapsedRealtime()
        if (left > 0) delay(left)
    }

    /** Presses and holds one spot for exactly [ms], then lets go. Only a small hole around the button opens
     *  in the shield; the rest of the screen stays protected for the entire hold. */
    private suspend fun holdAt(t: ClickTarget, ms: Long, dueAt: Long) {
        val dur = ms.coerceIn(10L, GestureDescription.getMaxGestureDuration())
        val marker = markers[t.index]
        marker?.alpha = 1f
        var opened = false
        try {
            if (hasShield()) {
                delayUntil(dueAt - HOLE_LEAD_MS)
                opened = openShieldHole(t.x, t.y)
                delayUntil(dueAt)
            }
            val path = Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()) }
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, dur)).build()
            sendGesture(g, dur)
            delayUntil(dueAt + dur + HOLE_TAIL_MS)
        } finally {
            if (opened) closeShieldHole()
            marker?.alpha = if (editing) 0.9f else 0.5f
        }
    }

    /** Taps one spot [rate] times a second for [totalMs]. Batches are capped by both Android's stroke count
     *  and max gesture duration (so slow tap rates never silently lose strokes), and every batch is scheduled
     *  against [dueAt] so the fast-tap speed stays exact. */
    private suspend fun burstAt(t: ClickTarget, rate: Int, totalMs: Long, dueAt: Long) {
        val interval = 1000L / rate.coerceIn(1, 20)
        val tapMs = minOf(40L, maxOf(10L, interval - 8L))
        val count = maxOf(1L, totalMs / interval)
        val maxStrokes = GestureDescription.getMaxStrokeCount().coerceIn(1, 20).toLong()
        val maxDur = GestureDescription.getMaxGestureDuration()
        val maxBatch = maxOf(1L, minOf(maxStrokes, (maxDur - tapMs) / interval + 1L))
        val marker = markers[t.index]
        marker?.alpha = 1f
        var opened = false
        try {
            if (hasShield()) {
                delayUntil(dueAt - HOLE_LEAD_MS)
                opened = openShieldHole(t.x, t.y)
                delayUntil(dueAt)
            }
            var i = 0L
            while (i < count) {
                val batch = minOf(maxBatch, count - i).toInt()
                val b = GestureDescription.Builder()
                for (k in 0 until batch) {
                    val path = Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()) }
                    b.addStroke(GestureDescription.StrokeDescription(path, k * interval, tapMs))
                }
                val batchDue = dueAt + i * interval
                val span = (batch.toLong() - 1) * interval + tapMs
                delayUntil(batchDue)
                sendGesture(b.build(), span)
                i += batch
            }
            delayUntil(dueAt + (count - 1) * interval + tapMs + HOLE_TAIL_MS)
        } finally {
            if (opened) closeShieldHole()
            marker?.alpha = if (editing) 0.9f else 0.5f
        }
    }

    /** Sends a gesture and waits until it finishes (with a short safety tail if the callback is lost).
     *  One quick retry if the system was busy. */
    private suspend fun sendGesture(g: GestureDescription, durationMs: Long) {
        val timeout = durationMs + 250L
        for (attempt in 0..1) {
            val done = CompletableDeferred<Unit>()
            val ok = dispatchGesture(
                g,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(Unit) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(Unit) }
                },
                null,
            )
            if (ok) { withTimeoutOrNull(timeout) { done.await() }; return }
            delay(40)
        }
    }

    private fun stopClicking() = stopClickingInternal(persist = true)

    private fun stopClickingInternal(persist: Boolean) {
        if (!running && jobs.isEmpty()) return
        running = false
        if (persist) Prefs.setClickerRunning(this, false)
        jobs.forEach { it.cancel() }
        jobs.clear()
        unregisterNetwork()
        releaseWake()
        updatePlayButton()
    }

    private fun onNetworkBack() {
        if (!running) return
        ClickerStore.all(this).filter { it.enabled && it.placed && it.mode == ClickTarget.MODE_NETWORK }.forEach { t ->
            jobs += scope.launch {
                delay(t.secNet * 1000L)
                if (running) safeTap(t)
            }
        }
    }

    private fun registerNetwork() {
        if (netCb != null) return   // already watching; the watchdog restart path calls this again
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        lostNet = false
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { lostNet = true }
            override fun onAvailable(network: Network) {
                if (lostNet) {
                    lostNet = false
                    main.post { onNetworkBack() }
                }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCb = cb
        } catch (_: Exception) {
            // no network permission or service; repeat-mode clickers still work
        }
    }

    private fun unregisterNetwork() {
        val cb = netCb ?: return
        try {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb)
        } catch (_: Exception) { }
        netCb = null
    }

    private suspend fun safeTap(t: ClickTarget) {
        try {
            tapAt(t)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // one bad tap must never take the clicker (or the app) down
        }
    }

    /** One tap. The shield opens only a small pinhole around the button for the duration of the stroke,
     *  then closes it again — stray touches anywhere else on screen stay blocked. */
    private suspend fun tapAt(t: ClickTarget) {
        if (!t.placed) return
        val dueAt = SystemClock.elapsedRealtime()
        val hold = t.holdMs.toLong().coerceIn(1L, GestureDescription.getMaxGestureDuration())
        val marker = markers[t.index]
        marker?.alpha = 1f
        var opened = false
        try {
            if (hasShield()) {
                delayUntil(dueAt - HOLE_LEAD_MS)
                opened = openShieldHole(t.x, t.y)
                delayUntil(dueAt)
            }
            val path = Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()) }
            val stroke = GestureDescription.StrokeDescription(path, 0, hold)
            sendGesture(GestureDescription.Builder().addStroke(stroke).build(), hold)
            delayUntil(dueAt + hold + HOLE_TAIL_MS)
        } finally {
            if (opened) closeShieldHole()
            marker?.alpha = if (editing) 0.9f else 0.5f
        }
    }

    // ------------------------------------------------------------------ overlays

    internal fun overlayFlags(extra: Int = 0): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or extra

    @Suppress("DEPRECATION")
    internal fun screenSize(): Pair<Int, Int> {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    internal fun pill(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.argb(215, 6, 12, 24))
        cornerRadius = dp(16).toFloat()
        setStroke(dp(1), Color.argb(130, 56, 208, 255))
    }

    private fun buildControls(quiet: Boolean = false) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        fun btn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            var downAt = 0L
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> downAt = SystemClock.elapsedRealtime()
                    MotionEvent.ACTION_UP -> {
                        // With the shield on, a brief hold guards every button against ghost taps.
                        if (!hasShield() || SystemClock.elapsedRealtime() - downAt >= MARKER_DRAG_HOLD_MS) onClick()
                    }
                }
                true
            }
        }
        val size = LinearLayout.LayoutParams(dp(46), dp(46))
        val play = btn("\u25B6") { togglePlay() }
        btnPlay = play
        box.addView(play, size)
        box.addView(btn("\u270E") { toggleEdit() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        box.addView(btn("\uD83D\uDEE1") { toggleShield() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        box.addView(btn("\u2715") { hideAll() }, LinearLayout.LayoutParams(dp(46), dp(46)))

        val (sw, sh) = screenSize()
        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, overlayFlags(), PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = sw - dp(64)
            y = sh / 5
        }
        val handle = TextView(this).apply {
            text = "\u2725"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        var offX = 0f
        var offY = 0f
        var downAt = 0L
        var canDrag = false
        handle.setOnTouchListener { _, e ->
            val guarded = hasShield()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    offX = e.rawX - lp.x
                    offY = e.rawY - lp.y
                    downAt = SystemClock.elapsedRealtime()
                    canDrag = !guarded
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!canDrag && SystemClock.elapsedRealtime() - downAt >= MARKER_DRAG_HOLD_MS) canDrag = true
                    if (canDrag) {
                        lp.x = (e.rawX - offX).toInt()
                        lp.y = (e.rawY - offY).toInt()
                        try { wm.updateViewLayout(box, lp) } catch (_: Exception) { }
                    }
                }
            }
            true
        }
        box.addView(handle, LinearLayout.LayoutParams(dp(46), dp(46)))
        try {
            wm.addView(box, lp)
            controls = box
            controlsLp = lp
        } catch (_: Exception) {
            if (!quiet) toast("Couldn't show the controls")
        }
    }

    private fun togglePlay() {
        if (running) stopClicking() else startClicking()
    }

    private fun toggleEdit() {
        if (running) stopClicking()
        editing = !editing
        applyMarkerMode()
        toast(if (editing) "Drag the numbered circles onto your buttons" else "Markers locked")
    }

    private fun updatePlayButton() {
        btnPlay?.text = if (running) "\u23F8" else "\u25B6"
        btnPlay?.setTextColor(if (running) Color.parseColor("#3DDC84") else Color.WHITE)
    }

    private fun addMarker(t: ClickTarget) {
        val size = dp(56)
        val (sw, sh) = screenSize()
        val cx = if (t.placed) t.x else sw / 2 + (t.index * dp(90))
        val cy = if (t.placed) t.y else sh / 2
        if (!t.placed) ClickerStore.setPos(this, t.index, cx, cy)

        val v = TextView(this).apply {
            text = "${t.index + 1}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FF8A3D"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(90, 30, 136, 255))
                setStroke(dp(3), accent)
            }
            alpha = if (editing) 0.9f else 0.5f
        }
        val lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            overlayFlags(if (editing) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE), PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = cx - size / 2
            y = cy - size / 2
        }
        var offX = 0f
        var offY = 0f
        var downAt = 0L
        var dragReady = false
        v.setOnTouchListener { view, e ->
            if (!editing) return@setOnTouchListener false
            val guarded = hasShield()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = SystemClock.elapsedRealtime()
                    dragReady = !guarded
                    offX = e.rawX - lp.x
                    offY = e.rawY - lp.y
                }
                MotionEvent.ACTION_MOVE -> {
                    // While shielded, a brief deliberate hold unlocks dragging for this touch only.
                    if (!dragReady && SystemClock.elapsedRealtime() - downAt >= MARKER_DRAG_HOLD_MS) dragReady = true
                    if (dragReady) {
                        lp.x = (e.rawX - offX).toInt()
                        lp.y = (e.rawY - offY).toInt()
                        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP -> if (dragReady) ClickerStore.setPos(this, t.index, lp.x + size / 2, lp.y + size / 2)
            }
            true
        }
        try {
            wm.addView(v, lp)
            markers[t.index] = v
        } catch (_: Exception) { }
    }

    /** Markers are draggable while editing, and see-through to taps while running. */
    private fun applyMarkerMode() {
        markers.values.forEach { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            lp.flags = if (editing) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            v.alpha = if (editing) 0.9f else 0.5f
            try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
        }
        raiseSetupOverlays()
    }

    // ------------------------------------------------------------------ touch shield (blocks ghost touches)

    internal fun toggleShield() {
        if (hasShield()) removeShield() else addShield()
    }

    private fun addShield(quiet: Boolean = false) {
        // Four full-screen-covering strips swallow ghost touches. When our own tap is due, we resize them to
        // leave a tiny hole around the button — the rest of the display never stops being shielded.
        val pieces = ArrayList<View>(4)
        val lps = ArrayList<WindowManager.LayoutParams>(4)
        for (i in 0 until 4) {
            val v = FrameLayout(this).apply {
                setBackgroundColor(Color.argb(1, 0, 0, 0))   // effectively invisible, but still blocks touches
                setOnTouchListener { _, _ -> true }   // swallow ghost touches
            }
            val lp = WindowManager.LayoutParams(
                1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, overlayFlags(), PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = -10000
                y = -10000
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            try {
                wm.addView(v, lp)
                pieces += v
                lps += lp
            } catch (_: Exception) {
                pieces.forEach { try { wm.removeView(it) } catch (_: Exception) { } }
                if (!quiet) toast("Couldn't start the shield")
                return
            }
        }
        shieldPieces = pieces
        shieldPieceLps = lps
        holeUsers = 0
        holeX = -1
        holeY = -1
        fullHoleUsers = 0
        applyShieldLayout()
        raiseSetupOverlays()

        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(170, 6, 12, 24))
            setStroke(dp(2), accent)
        }
        val p = TextView(this).apply {
            text = "\uD83D\uDD12  Hold 5s to unlock"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = ring
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> startHoldToUnlock(this)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelHoldToUnlock(this)
                }
                true
            }
        }
        val pillLp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, overlayFlags(), PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(16)
        }
        try {
            wm.addView(p, pillLp)
            shieldPill = p
            shieldPillLp = pillLp
            startIdlePulse(p)
        } catch (_: Exception) {
            // the shield still blocks touches even if the unlock pill couldn't be drawn
        }

        if (!quiet) shieldRetries = 0
        Prefs.setClickerArmed(this, true)
        armWakeGuard()
        startWatchdog()
        if (!quiet) toast("Touch shield on: ghost touches blocked except a tiny hole around each tap. Markers and buttons still work with a brief hold; hold the lock 5s to unlock fully.")
    }

    /** A small idle pulse so the pill reads as "alive" rather than a dead sticker. */
    private fun startIdlePulse(v: View) {
        idlePulse?.cancel()
        val a = android.animation.ObjectAnimator.ofPropertyValuesHolder(
            v,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.08f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.08f),
        )
        a.duration = 1100
        a.repeatMode = android.animation.ValueAnimator.REVERSE
        a.repeatCount = android.animation.ValueAnimator.INFINITE
        a.start()
        idlePulse = a
    }

    /** Fills the ring over 5 real seconds; releasing early cancels it with no effect. */
    private fun startHoldToUnlock(v: TextView) {
        idlePulse?.cancel()
        v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        val ring = v.background as? GradientDrawable ?: return
        holdAnimator?.cancel()
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f)
        anim.duration = SHIELD_HOLD_MS
        anim.addUpdateListener { a ->
            val t = a.animatedValue as Float
            ring.setStroke(dp(2) + (t * dp(4)).toInt(), accent)
            ring.setColor(Color.argb((170 + t * 70).toInt().coerceAtMost(255), 6, 12, 24))
            v.scaleX = 1f + t * 0.1f
            v.scaleY = 1f + t * 0.1f
        }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (holdAnimator === animation) removeShield()
            }
        })
        anim.start()
        holdAnimator = anim
    }

    private fun cancelHoldToUnlock(v: TextView) {
        holdAnimator?.cancel()
        holdAnimator = null
        val ring = v.background as? GradientDrawable
        ring?.setStroke(dp(2), accent)
        ring?.setColor(Color.argb(170, 6, 12, 24))
        v.scaleX = 1f
        v.scaleY = 1f
        startIdlePulse(v)
    }

    private fun removeShield(persist: Boolean = true) {
        synchronized(this) {
            holdAnimator?.cancel()
            holdAnimator = null
            idlePulse?.cancel()
            idlePulse = null
            disarmWakeGuard()
            if (persist) Prefs.setClickerArmed(this, false)
            shieldPieces?.forEach { try { wm.removeView(it) } catch (_: Exception) { } }
            shieldPieces = null
            shieldPieceLps = null
            shieldPill?.let { try { wm.removeView(it) } catch (_: Exception) { } }
            shieldPill = null
            shieldPillLp = null
            holeUsers = 0
            holeX = -1
            holeY = -1
            fullHoleUsers = 0
            shieldRetries = 0
        }
    }

    // ------------------------------------------------------------------ wake guard + watchdog (keep an armed session alive)

    /** While the shield is on, any wake of a screen that was supposed to be asleep gets locked again instantly,
     *  using the accessibility lock action (no extra permission). A ghost touch can light the screen, but it can
     *  no longer swipe past the lock screen into the game. It re-locks on unlock too, in case an insecure keyguard
     *  gets walked through on an OEM that hides overlays from the lock screen. To use the phone for real, hold the
     *  shield pill 5s — that disarms this guard before you unlock. */
    private fun armWakeGuard() {
        if (wakeGuard != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!hasShield()) return
                val now = SystemClock.elapsedRealtime()
                if (now - lastGuardLock < GUARD_DEBOUNCE_MS) return   // don't hammer the system during a touch storm
                lastGuardLock = now
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(r, filter)
            wakeGuard = r
        } catch (_: Exception) { }
    }

    private fun disarmWakeGuard() {
        wakeGuard?.let { try { unregisterReceiver(it) } catch (_: Exception) { } }
        wakeGuard = null
    }

    /** Every few seconds, quietly put back anything the system tore down: the control bar, the numbered markers, the
     *  shield, and the tap loops. Cheap (a few view checks), runs only while the clicker session is on. */
    internal fun startWatchdog() {
        if (watchdog?.isActive == true) return
        watchdog = scope.launch {
            while (isActive) {
                delay(WATCHDOG_PERIOD_MS)
                try { heal() } catch (_: Exception) { }
            }
        }
    }

    private fun heal() {
        if (!::wm.isInitialized) return
        macro.heal()
        multi.heal()
        if (!sessionOn && !macro.barVisible && !multi.barVisible) return

        if (sessionOn) {
            val c = controls
            if (c == null || !c.isAttachedToWindow) {
                if (c != null) try { wm.removeView(c) } catch (_: Exception) { }
                controls = null
                controlsLp = null
                buildControls(quiet = true)
                updatePlayButton()
                bumpShield()
            }

            val wanted = ClickerStore.all(this).count { it.enabled }
            if (controls != null && (markers.size != wanted || markers.values.any { !it.isAttachedToWindow })) {
                refreshMarkers()
                applyMarkerMode()
            }
        }

        if (Prefs.clickerArmed(this)) {
            val intact = shieldPieces?.all { it.isAttachedToWindow } == true &&
                shieldPieceLps?.size == 4 && shieldPill?.isAttachedToWindow != false
            if (!intact) {
                if (shieldRetries < 3) { shieldRetries++; removeShield(persist = false); addShield(quiet = true) }
            } else {
                shieldRetries = 0
            }
        }

        if (sessionOn) {
            val needsLoop = Prefs.fishMode(this) || ClickerStore.all(this).any { it.enabled && it.placed && it.mode == ClickTarget.MODE_REPEAT }
            if (running && needsLoop && jobs.none { it.isActive }) {
                stopClickingInternal(persist = false)
                startClicking(quiet = true)
            }
        }
    }

    internal fun toast(msg: String) {
        main.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }
}
