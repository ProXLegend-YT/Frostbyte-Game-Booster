package com.frostbyte.gamebooster.service

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Hardware-level ghost-touch guard for rooted (Magisk) phones with a faulty digitizer.
 *
 * Android's `AccessibilityService.dispatchGesture` injects touches straight into InputDispatcher —
 * it does NOT go through the physical touchscreen driver. So while the touch shield is armed we can
 * switch the physical touchscreen off via its sysfs `enabled` node: hardware ghost touches are
 * blocked 100%, while FrostByte's own taps still reach the game. Turning the shield off (or closing
 * the app) restores the digitizer immediately.
 */
object RootDigitizer {

    @Volatile
    private var disabled = false

    fun isDisabled(): Boolean = disabled

    /** Finds the touchscreen's `enabled` node, e.g. `/sys/class/input/event1/device/enabled`. */
    private fun findNode(viaShizuku: Boolean): String? = try {
        val cmd = "for p in /sys/class/input/event*/device/enabled; do " +
            "grep -qi touchscreen \"\$(dirname \"\$p\")/name\" 2>/dev/null && echo \"\$p\"; done"
        val p = Priv.spawn(cmd, viaShizuku)
        val out = p.inputStream.bufferedReader().readText()
        try { p.waitFor(5, TimeUnit.SECONDS) } catch (_: Exception) { }
        out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("/sys/class/input/") }
    } catch (_: Exception) {
        null
    }

    private val useShizuku: Boolean get() = Priv.shizukuGranted()

    private fun run(cmd: String, viaShizuku: Boolean): String? = try {
        val p = Priv.spawn(cmd, viaShizuku)
        val out = p.inputStream.bufferedReader().readText().trim()
        try { p.waitFor(8, TimeUnit.SECONDS) } catch (_: Exception) { p.destroy() }
        out
    } catch (_: Exception) {
        null
    }

    /** Switches the physical digitizer off. Returns true only if it was really disabled. */
    fun disable(): Boolean {
        if (disabled) return true
        val viaShizuku = useShizuku
        val node = findNode(viaShizuku) ?: return false
        val res = run("echo 0 > '$node' && cat '$node'", viaShizuku)
        if (res == "0") {
            disabled = true
            return true
        }
        return false
    }

    /** Restores the physical touchscreen so the phone is fully usable again. */
    fun restore(): Boolean {
        val viaShizuku = useShizuku
        val node = findNode(viaShizuku) ?: return false
        val res = run("echo 1 > '$node' && cat '$node'", viaShizuku)
        val ok = res == "1"
        if (ok) disabled = false
        return ok
    }

    /** Restores asynchronously so UI / service teardown never blocks on `su`. */
    fun restoreAsync(c: Context) {
        Thread {
            if (disabled || !RootGuardArmed.get(c)) restore()
        }.start()
    }

    /** Remembers across process death whether we may have left the digitizer disabled. */
    object RootGuardArmed {
        private const val KEY = "root_digitizer_disabled"
        fun get(c: Context): Boolean =
            c.applicationContext.getSharedPreferences("frostbyte", Context.MODE_PRIVATE).getBoolean(KEY, false)
        fun set(c: Context, v: Boolean) {
            c.applicationContext.getSharedPreferences("frostbyte", Context.MODE_PRIVATE).edit().putBoolean(KEY, v).apply()
        }
    }

    suspend fun disableSafely(c: Context): Boolean = withContext(Dispatchers.IO) {
        val ok = disable()
        RootGuardArmed.set(c, ok)
        ok
    }

    suspend fun restoreSafely(c: Context) = withContext(Dispatchers.IO) {
        restore()
        RootGuardArmed.set(c, false)
    }
}
