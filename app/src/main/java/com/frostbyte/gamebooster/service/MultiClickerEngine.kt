package com.frostbyte.gamebooster.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.frostbyte.gamebooster.data.MultiClickerStore
import com.frostbyte.gamebooster.data.MultiTarget
import com.frostbyte.gamebooster.data.Prefs
import com.frostbyte.gamebooster.util.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Multi Targets Mode: unlike the two fixed Single Target Mode clickers, this is an open-ended list of tap
 * points. A small floating bar lets you add a target, drag it onto a button in your game, tap it to set
 * its own speed, and remove it again. It shares [ClickerService]'s overlay window, accessibility-gesture
 * dispatch, keep-alive notification, ghost-touch shield and crash-recovery watchdog.
 *
 * Touch handling is the same rule as the existing Single Target markers: a target circle is only touchable
 * (so you can drag or tap it) while the bar is in its unlocked "edit" state. The moment you press Play, every
 * marker gets `FLAG_NOT_TOUCHABLE` so your real finger taps land on the game underneath, even on a spot the
 * marker is sitting on top of \u2014 the overlay never swallows your own touches while it's actually tapping.
 */
class MultiClickerEngine(private val svc: ClickerService) {

    companion object {
        private const val DRAG_SLOP_EXTRA = 6   // a drag shorter than this (plus system touch slop) still opens the config card
    }

    // ---- floating bar
    private var bar: LinearLayout? = null
    private var barLp: WindowManager.LayoutParams? = null
    private var btnPlay: TextView? = null
    private var btnShield: TextView? = null

    // ---- markers
    private val markers = HashMap<Int, View>()
    private var editing = true
    private var deleteArmed = false

    // ---- modal card (config / settings)
    private var modalRoot: FrameLayout? = null

    // ---- running
    @Volatile
    var running = false
        private set
    private val jobs = ArrayList<Job>()

    val barVisible: Boolean get() = bar != null

    private val accent = Color.parseColor("#38D0FF")
    private val orange = Color.parseColor("#FF8A3D")
    private val crit = Color.parseColor("#FF4D5E")
    private val good = Color.parseColor("#3DDC84")

    private fun dp(v: Int) = svc.dp(v)

    // ------------------------------------------------------------------ public API

    fun show(quiet: Boolean = false) {
        Prefs.setMultiSession(svc, true)
        if (bar == null) buildBar(quiet)
        editing = true
        refreshMarkers()
        svc.startWatchdog()
        svc.startKeepAlive()
    }

    fun hide() {
        stopTapping(persist = true)
        removeModal()
        markers.values.forEach { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        markers.clear()
        bar?.let { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        bar = null
        barLp = null
        btnPlay = null
        btnShield = null
        Prefs.setMultiSession(svc, false)
        svc.maybeStopKeepAlive()
    }

    /** Called from [ClickerService.restoreSession] after the process was restarted while this mode was on screen. */
    fun restore() {
        show(quiet = true)
        if (Prefs.multiRunning(svc)) startTapping(quiet = true)
    }

    fun teardown(forgetSession: Boolean) {
        stopTapping(persist = false)
        removeModal()
        markers.values.forEach { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        markers.clear()
        bar?.let { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        bar = null
        barLp = null
        btnPlay = null
        btnShield = null
        if (forgetSession) {
            Prefs.setMultiSession(svc, false)
            Prefs.setMultiRunning(svc, false)
        }
    }

    /** Called by [ClickerService] right before Single Target Mode or the macro player starts tapping. */
    fun stopForOther() = stopTapping(persist = true)

    /** Quietly puts the bar and markers back if Android tore them down (called from the shared watchdog). */
    fun heal() {
        if (bar == null) return
        val b = bar
        if (b == null || !b.isAttachedToWindow) {
            if (b != null) try { svc.wm.removeView(b) } catch (_: Exception) { }
            bar = null; barLp = null; btnPlay = null; btnShield = null
            buildBar(quiet = true)
            svc.bumpShield()
        }
        val wanted = MultiClickerStore.count(svc)
        if (bar != null && (markers.size != wanted || markers.values.any { !it.isAttachedToWindow })) {
            refreshMarkers()
        }
        if (running && jobs.none { it.isActive }) {
            stopTapping(persist = false)
            startTapping(quiet = true)
        }
    }

    // ------------------------------------------------------------------ bar

    private fun buildBar(quiet: Boolean) {
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = svc.pill()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val size = LinearLayout.LayoutParams(dp(46), dp(46))
        fun btn(label: String, color: Int = Color.WHITE, onClick: () -> Unit): TextView = TextView(svc).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            gravity = Gravity.CENTER
            setTextColor(color)
            setOnClickListener { onClick() }
        }

        val play = btn("\u25B6") { togglePlay() }
        btnPlay = play
        box.addView(play, size)
        box.addView(btn("\u2795", good) { addTarget() }, size)
        box.addView(btn("\u270E") { toggleEdit() }, size)
        box.addView(btn("\uD83D\uDDD1") { toggleDeleteMode() }, size)
        box.addView(btn("\u2699") { openSettingsCard() }, size)
        val shield = btn("\uD83D\uDEE1") { svc.toggleShield(); refreshShieldButton() }
        btnShield = shield
        box.addView(shield, size)
        box.addView(btn("\u2715", crit) { hide() }, size)

        val (sw, sh) = svc.screenSize()
        val startX = Prefs.multiBarX(svc).takeIf { it >= 0 } ?: (sw - dp(64))
        val startY = Prefs.multiBarY(svc).takeIf { it >= 0 } ?: (sh / 6)
        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, svc.overlayFlags(), PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = startX; y = startY }

        val handle = btn("\u2725") { }
        var offX = 0f
        var offY = 0f
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { offX = e.rawX - lp.x; offY = e.rawY - lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (e.rawX - offX).toInt()
                    lp.y = (e.rawY - offY).toInt()
                    try { svc.wm.updateViewLayout(box, lp) } catch (_: Exception) { }
                }
                MotionEvent.ACTION_UP -> Prefs.setMultiBarPos(svc, lp.x, lp.y)
            }
            true
        }
        box.addView(handle, size)

        try {
            svc.wm.addView(box, lp)
            bar = box
            barLp = lp
            refreshShieldButton()
            updatePlayButton()
        } catch (_: Exception) {
            if (!quiet) svc.toast("Couldn't show the Multi Targets bar")
        }
    }

    private fun updatePlayButton() {
        btnPlay?.text = if (running) "\u23F8" else "\u25B6"
        btnPlay?.setTextColor(if (running) good else Color.WHITE)
    }

    private fun refreshShieldButton() {
        btnShield?.alpha = if (svc.hasShield()) 1f else 0.55f
    }

    private fun toggleEdit() {
        if (running) stopTapping(persist = true)
        deleteArmed = false
        editing = !editing
        applyMarkerMode()
        svc.toast(if (editing) "Drag targets to move them, or tap one to set its speed" else "Targets locked \u00B7 your taps now reach the game")
    }

    private fun toggleDeleteMode() {
        if (!editing) { editing = true; applyMarkerMode() }
        deleteArmed = !deleteArmed
        svc.toast(if (deleteArmed) "Tap a target to remove it" else "Remove mode off")
    }

    private fun togglePlay() {
        if (running) stopTapping(persist = true) else startTapping()
    }

    // ------------------------------------------------------------------ markers

    fun refreshMarkers() {
        if (bar == null) return
        markers.values.forEach { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        markers.clear()
        MultiClickerStore.all(svc).forEachIndexed { i, t -> addMarker(t, i + 1) }
    }

    private fun addMarker(t0: MultiTarget, label: Int) {
        var t = t0
        val size = dp(56)
        val (sw, sh) = svc.screenSize()
        val cx = if (t.placed) t.x else sw / 2 + ((t.id % 5) * dp(70)) - dp(140)
        val cy = if (t.placed) t.y else sh / 2 + ((t.id / 5) * dp(70))
        if (!t.placed) { MultiClickerStore.setPos(svc, t.id, cx, cy); t = t.copy(x = cx, y = cy) }

        val v = TextView(svc).apply {
            text = "$label"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setTextColor(orange)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(90, 30, 136, 255))
                setStroke(dp(3), accent)
            }
            alpha = if (editing) 0.9f else 0.5f
        }
        val lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            svc.overlayFlags(if (editing) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE), PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = cx - size / 2; y = cy - size / 2 }

        var offX = 0f
        var offY = 0f
        var downX = 0f
        var downY = 0f
        val slop = ViewConfiguration.get(svc).scaledTouchSlop + DRAG_SLOP_EXTRA
        v.setOnTouchListener { view, e ->
            if (!editing) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    offX = e.rawX - lp.x; offY = e.rawY - lp.y
                    downX = e.rawX; downY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (e.rawX - offX).toInt()
                    lp.y = (e.rawY - offY).toInt()
                    try { svc.wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                }
                MotionEvent.ACTION_UP -> {
                    val moved = Math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble()) > slop
                    if (moved) {
                        MultiClickerStore.setPos(svc, t.id, lp.x + size / 2, lp.y + size / 2)
                    } else if (deleteArmed) {
                        removeTarget(t.id)
                    } else {
                        openTargetCard(t.id)
                    }
                }
            }
            true
        }
        try {
            svc.wm.addView(v, lp)
            markers[t.id] = v
        } catch (_: Exception) { }
    }

    /** Markers are draggable/tappable while editing, and let touches straight through to the game once locked. */
    private fun applyMarkerMode() {
        markers.values.forEach { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            lp.flags = if (editing) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            v.alpha = if (editing) 0.9f else 0.5f
            try { svc.wm.updateViewLayout(v, lp) } catch (_: Exception) { }
        }
    }

    private fun addTarget() {
        val id = MultiClickerStore.add(svc)
        if (id == null) {
            svc.toast("That's enough targets for one session (max ${MultiClickerStore.MAX_TARGETS})")
            return
        }
        MultiClickerStore.setDelay(svc, id, Prefs.getLong(svc, "mc_default_delay", MultiClickerStore.DEFAULT_DELAY_MS))
        if (running) stopTapping(persist = true)
        editing = true
        applyMarkerMode()
        refreshMarkers()
        svc.toast("New target added \u2014 drag it onto a button, then tap it to set its speed")
    }

    private fun removeTarget(id: Int) {
        MultiClickerStore.remove(svc, id)
        markers.remove(id)?.let { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        refreshMarkers()
    }

    // ------------------------------------------------------------------ running

    private fun startTapping(quiet: Boolean = false) {
        if (running) return
        svc.stopSingleClickerForOther()
        val active = MultiClickerStore.all(svc).filter { it.placed }
        if (active.isEmpty()) {
            svc.toast("Add a target and drag it onto a button first")
            return
        }
        running = true
        Prefs.setMultiRunning(svc, true)
        editing = false
        deleteArmed = false
        applyMarkerMode()
        active.forEach { t ->
            jobs += svc.scope.launch {
                val gap = t.delayMs.coerceAtLeast(10L)
                var next = SystemClock.elapsedRealtime() + gap
                while (isActive) {
                    val wait = next - SystemClock.elapsedRealtime()
                    if (wait > 0) delay(wait)
                    safeTap(t)
                    next += gap
                    val now = SystemClock.elapsedRealtime()
                    if (next < now) next = now + gap   // fell behind (phone slept): don't fire a burst of taps
                }
            }
        }
        updatePlayButton()
        if (!quiet) svc.toast("Multi Targets Mode ON \u00B7 ${active.size} target${if (active.size == 1) "" else "s"} tapping")
    }

    private fun stopTapping(persist: Boolean) {
        if (!running && jobs.isEmpty()) return
        running = false
        if (persist) Prefs.setMultiRunning(svc, false)
        jobs.forEach { it.cancel() }
        jobs.clear()
        updatePlayButton()
    }

    private suspend fun safeTap(t: MultiTarget) {
        try {
            tapAt(t)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // one bad tap must never take the whole loop (or the app) down
        }
    }

    /** One tap. If the ghost-touch shield is on, it opens only a tiny hole around this target — the rest of
     *  the screen stays protected, same as Single Target Mode. */
    private suspend fun tapAt(t: MultiTarget) {
        if (!t.placed) return
        val dueAt = SystemClock.elapsedRealtime()
        val hold = t.holdMs.toLong().coerceIn(1L, GestureDescription.getMaxGestureDuration())
        val marker = markers[t.id]
        marker?.alpha = 1f
        var opened = false
        try {
            if (svc.hasShield()) {
                delay(maxOf(0L, dueAt - 60L - SystemClock.elapsedRealtime()))
                opened = svc.openShieldHole(t.x, t.y)
                delay(maxOf(0L, dueAt - SystemClock.elapsedRealtime()))
            }
            for (attempt in 0..1) {
                val done = CompletableDeferred<Unit>()
                val path = Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()) }
                val stroke = GestureDescription.StrokeDescription(path, 0, hold)
                val sent = svc.dispatchGesture(
                    GestureDescription.Builder().addStroke(stroke).build(),
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(Unit) }
                        override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(Unit) }
                    },
                    null,
                )
                if (sent) { withTimeoutOrNull(hold + 250L) { done.await() }; break }
                delay(40)
            }
            delay(maxOf(0L, dueAt + hold + 30L - SystemClock.elapsedRealtime()))
        } finally {
            if (opened) svc.closeShieldHole()
            marker?.alpha = if (editing) 0.9f else 0.5f
        }
    }

    // ------------------------------------------------------------------ modal cards (per-target config + settings)

    private fun removeModal() {
        modalRoot?.let { try { svc.wm.removeView(it) } catch (_: Exception) { } }
        modalRoot = null
    }

    /** A small centred card over a tap-to-dismiss scrim. Used for both the per-target speed card and \u2699 settings. */
    private fun showModal(build: (LinearLayout, () -> Unit) -> Unit) {
        removeModal()
        val root = FrameLayout(svc)
        root.setBackgroundColor(Color.argb(140, 0, 0, 0))
        val close = { removeModal() }
        root.setOnClickListener { close() }

        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(250, 8, 16, 28))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.argb(140, 56, 208, 255))
            }
            setPadding(dp(18), dp(16), dp(18), dp(16))
            isClickable = true   // swallow taps so they don't fall through to the scrim behind it
        }
        build(card, close)
        root.addView(
            card,
            FrameLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )

        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, svc.overlayFlags(), PixelFormat.TRANSLUCENT,
        )
        try {
            svc.wm.addView(root, lp)
            modalRoot = root
        } catch (_: Exception) {
            svc.toast("Couldn't open that")
        }
    }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(svc).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** Label + value + minus/plus. [onStep] receives the delta already clamped by the caller's range. */
    private fun stepperRow(label: String, valueText: () -> String, onStep: (Long) -> Unit, coarse: Long, fine: Long): LinearLayout {
        val row = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        row.addView(tv(label, 12f, Color.parseColor("#8DA6BD")), lpTop(10))
        val valueRow = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val valueView = tv(valueText(), 15f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        fun step(d: Long) { onStep(d); valueView.text = valueText() }
        fun stepBtn(label: String, d: Long): TextView = tv(label, 16f, accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { step(d) }
        }
        valueRow.addView(stepBtn("\u2212\u2212", -coarse))
        valueRow.addView(stepBtn("\u2212", -fine))
        valueRow.addView(valueView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        valueRow.addView(stepBtn("+", fine))
        valueRow.addView(stepBtn("++", coarse))
        row.addView(valueRow, lpTop(4))
        return row
    }

    private fun lpTop(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun msLabel(ms: Long): String = when {
        ms < 1000 -> "$ms ms"
        ms % 60_000L == 0L -> "${ms / 60_000L} min"
        ms % 1000L == 0L -> "${ms / 1000L} s"
        else -> "%.1f s".format(ms / 1000f)
    }

    private fun openTargetCard(id: Int) {
        showModal { card, close ->
            var t = MultiClickerStore.get(svc, id)
            card.addView(tv("Target speed", 16f, Color.WHITE, true))
            card.addView(
                stepperRow(
                    "Tap every",
                    { msLabel(t.delayMs) },
                    { d -> MultiClickerStore.setDelay(svc, id, t.delayMs + d); t = MultiClickerStore.get(svc, id) },
                    coarse = 500L, fine = 50L,
                ),
            )
            card.addView(
                stepperRow(
                    "Hold each tap for",
                    { "${t.holdMs} ms" },
                    { d -> MultiClickerStore.setHold(svc, id, t.holdMs + d.toInt()); t = MultiClickerStore.get(svc, id) },
                    coarse = 50L, fine = 10L,
                ),
            )
            card.addView(shieldRow(), lpTop(14))
            val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(
                tv("Delete", 13f, crit, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(12))
                    setOnClickListener { removeTarget(id); close() }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                tv("Done", 13f, Color.parseColor("#050B16"), true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(12))
                    background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(12).toFloat() }
                    setOnClickListener { refreshMarkers(); close() }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) },
            )
            card.addView(row, lpTop(14))
        }
    }

    private fun openSettingsCard() {
        showModal { card, close ->
            card.addView(tv("Multi Targets settings", 16f, Color.WHITE, true))
            card.addView(tv("New targets you add with \u2795 start at this speed. Tap \u2699 any time to change it.", 11f, Color.parseColor("#8DA6BD")), lpTop(6))
            var def = Prefs.getLong(svc, "mc_default_delay", MultiClickerStore.DEFAULT_DELAY_MS)
            card.addView(
                stepperRow(
                    "Default tap speed",
                    { msLabel(def) },
                    { d -> def = (def + d).coerceIn(MultiClickerStore.MIN_DELAY_MS, MultiClickerStore.MAX_DELAY_MS); Prefs.putLong(svc, "mc_default_delay", def) },
                    coarse = 500L, fine = 50L,
                ),
            )
            card.addView(shieldRow(), lpTop(14))
            card.addView(
                tv("Remove all targets", 13f, crit, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(12))
                    setOnClickListener { MultiClickerStore.clearAll(svc); refreshMarkers(); close() }
                },
                lpTop(14),
            )
            card.addView(
                tv("Done", 13f, Color.parseColor("#050B16"), true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(12))
                    background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(12).toFloat() }
                    setOnClickListener { close() }
                },
                lpTop(8),
            )
        }
    }

    /** Shared row: the ghost-touch shield, same switch as the \uD83D\uDEE1 button \u2014 shown again here per the request
     *  that it be reachable from a target's own config, not just the toolbar. */
    private fun shieldRow(): LinearLayout {
        val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val status = tv("", 12f, good, true)
        fun refresh() {
            val on = svc.hasShield()
            status.text = if (on) "ON" else "OFF"
            status.setTextColor(if (on) good else Color.parseColor("#8DA6BD"))
        }
        refresh()
        val label = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        label.addView(tv("\uD83D\uDEE1 Ghost-touch shield", 13f, Color.WHITE, true))
        label.addView(tv("Blocks stray taps and re-locks the screen if one wakes it", 10f, Color.parseColor("#8DA6BD")))
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(status)
        row.setOnClickListener { svc.toggleShield(); refresh(); refreshShieldButton() }
        return row
    }
}
