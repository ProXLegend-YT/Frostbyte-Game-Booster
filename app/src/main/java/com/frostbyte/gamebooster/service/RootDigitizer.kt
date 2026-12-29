package com.frostbyte.gamebooster.service

import android.content.Context
import android.provider.Settings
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
            startWatchdog(node, viaShizuku)
            return true
        }
        return false
    }

    /** Detached root safety net: if FrostByte is force-stopped, crashes, or the session ends while
     *  the digitizer is off, restore `enabled=1` within 2 seconds — no reboot or touch needed. */
    private fun startWatchdog(node: String, viaShizuku: Boolean) {
        val script = "setsid sh -c 'n=\"$node\"; i=0; while [ \$i -lt 21600 ]; do sleep 2; i=\$((i+1)); " +
            "if ! pidof com.frostbyte.gamebooster >/dev/null 2>&1 || [ \"\$(cat \"\$n\" 2>/dev/null)\" != \"0\" ]; then " +
            "echo 1 > \"\$n\"; exit 0; fi; done; echo 1 > \"\$n\"' </dev/null >/dev/null 2>&1 &"
        try {
            val p = Priv.spawn(script, viaShizuku)
            try { p.waitFor(3, TimeUnit.SECONDS) } catch (_: Exception) { }
        } catch (_: Exception) { }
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
            if (disabled || RootGuardArmed.get(c)) restore()
        }.start()
    }

    /** Remembers across process death whether we may have left the digitizer disabled.
     *  Tied to the current boot, so after a reboot the flag is ignored and everything is normal. */
    object RootGuardArmed {
        private const val KEY = "root_digitizer_disabled"
        private const val BOOT = "root_digitizer_boot"
        private fun boot(c: Context): Int =
            try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0) } catch (_: Exception) { 0 }
        fun get(c: Context): Boolean {
            val s = c.applicationContext.getSharedPreferences("frostbyte", Context.MODE_PRIVATE)
            return s.getBoolean(KEY, false) && s.getInt(BOOT, -1) == boot(c)
        }
        fun set(c: Context, v: Boolean) {
            val s = c.applicationContext.getSharedPreferences("frostbyte", Context.MODE_PRIVATE)
            s.edit().putBoolean(KEY, v).putInt(BOOT, if (v) boot(c) else -1).apply()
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
