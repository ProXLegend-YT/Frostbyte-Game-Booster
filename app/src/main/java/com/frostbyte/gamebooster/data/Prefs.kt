package com.frostbyte.gamebooster.data

import android.content.Context
import android.provider.Settings

/** All settings live in one small local SharedPreferences file. Nothing leaves the phone. */
object Prefs {
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("frostbyte", Context.MODE_PRIVATE)

    fun profile(c: Context, gameId: String): GameProfile =
        GameProfile.entries.firstOrNull { it.name == sp(c).getString("profile_$gameId", null) } ?: GameProfile.BALANCED

    fun setProfile(c: Context, gameId: String, p: GameProfile) {
        sp(c).edit().putString("profile_$gameId", p.name).apply()
    }

    fun custom(c: Context): Effective = sp(c).let {
        Effective(it.getBoolean("c_notif", true), it.getBoolean("c_calls", false), it.getBoolean("c_awake", false))
    }

    fun setCustom(c: Context, e: Effective) {
        sp(c).edit().putBoolean("c_notif", e.blockNotifications).putBoolean("c_calls", e.blockCalls)
            .putBoolean("c_awake", e.keepAwake).apply()
    }

    fun opacity(c: Context): Float = sp(c).getFloat("opacity", 0.78f)
    fun setOpacity(c: Context, v: Float) { sp(c).edit().putFloat("opacity", v).apply() }

    fun reducedMotion(c: Context): Boolean = sp(c).getBoolean("reduced_motion", false)
    fun setReducedMotion(c: Context, v: Boolean) { sp(c).edit().putBoolean("reduced_motion", v).apply() }

    fun pingEnabled(c: Context): Boolean = sp(c).getBoolean("ping", true)
    fun setPingEnabled(c: Context, v: Boolean) { sp(c).edit().putBoolean("ping", v).apply() }

    fun customGames(c: Context): Set<String> = HashSet(sp(c).getStringSet("custom_games", emptySet()) ?: emptySet())
    fun addCustomGame(c: Context, pkg: String) { sp(c).edit().putStringSet("custom_games", customGames(c) + pkg).apply() }
    fun removeCustomGame(c: Context, pkg: String) { sp(c).edit().putStringSet("custom_games", customGames(c) - pkg).apply() }

    // Do Not Disturb bookkeeping so we can restore the user's own setting afterwards.
    fun dndOwned(c: Context): Boolean = sp(c).getBoolean("dnd_owned", false)
    fun savedDnd(c: Context): Int = sp(c).getInt("dnd_saved", 1)
    fun setDnd(c: Context, owned: Boolean, saved: Int) { sp(c).edit().putBoolean("dnd_owned", owned).putInt("dnd_saved", saved).apply() }

    fun sessionsJson(c: Context): String = sp(c).getString("sessions", "[]") ?: "[]"
    fun setSessionsJson(c: Context, s: String) { sp(c).edit().putString("sessions", s).apply() }

    // ---- panel customisation ----
    val ALL_CARDS: Set<String> = setOf("perf", "thermal", "mem", "batt", "net", "block")
    val ALL_SHORTCUTS: Set<String> = setOf("lock", "shot", "rec", "afk", "vol", "net", "settings")

    fun panelCards(c: Context): Set<String> = HashSet(sp(c).getStringSet("panel_cards", null) ?: ALL_CARDS)
    fun setPanelCards(c: Context, s: Set<String>) { sp(c).edit().putStringSet("panel_cards", HashSet(s)).apply() }
    fun shortcuts(c: Context): Set<String> = HashSet(sp(c).getStringSet("panel_shortcuts", null) ?: ALL_SHORTCUTS)
    fun setShortcuts(c: Context, s: Set<String>) { sp(c).edit().putStringSet("panel_shortcuts", HashSet(s)).apply() }

    fun panelAccent(c: Context): Int = sp(c).getInt("panel_accent", 0xFF38D0FF.toInt())
    fun panelBg(c: Context): Int = sp(c).getInt("panel_bg", 0xFF060C18.toInt())
    fun panelCard(c: Context): Int = sp(c).getInt("panel_card", 0xFF122238.toInt())
    fun setPanelColors(c: Context, accent: Int, bg: Int, card: Int) {
        sp(c).edit().putInt("panel_accent", accent).putInt("panel_bg", bg).putInt("panel_card", card).apply()
    }

    fun preset(c: Context): String = sp(c).getString("preset", "frost") ?: "frost"
    fun setPreset(c: Context, id: String) { sp(c).edit().putString("preset", id).apply() }

    fun amoled(c: Context): Boolean = sp(c).getBoolean("amoled", false)
    fun setAmoled(c: Context, v: Boolean) { sp(c).edit().putBoolean("amoled", v).apply() }

    // ---- looping background music ("My Ordinary Life" by The Living Tombstone) ----
    fun musicEnabled(c: Context): Boolean = sp(c).getBoolean("music_enabled", false)
    fun setMusicEnabled(c: Context, v: Boolean) { sp(c).edit().putBoolean("music_enabled", v).apply() }

    // ---- AFK mode ----
    fun afkTouchLock(c: Context): Boolean = sp(c).getBoolean("afk_lock", false)
    fun setAfkTouchLock(c: Context, v: Boolean) { sp(c).edit().putBoolean("afk_lock", v).apply() }
    fun afkLowPower(c: Context): Boolean = sp(c).getBoolean("afk_lowpower", true)
    fun setAfkLowPower(c: Context, v: Boolean) { sp(c).edit().putBoolean("afk_lowpower", v).apply() }
    fun afkStopBattery(c: Context): Int = sp(c).getInt("afk_stop_batt", 15)
    fun setAfkStopBattery(c: Context, v: Int) { sp(c).edit().putInt("afk_stop_batt", v).apply() }
    fun afkStopHot(c: Context): Boolean = sp(c).getBoolean("afk_stop_hot", true)
    fun setAfkStopHot(c: Context, v: Boolean) { sp(c).edit().putBoolean("afk_stop_hot", v).apply() }

    // ---- clicker touch shield: "armed" while a shield session is live, so an overnight AFK session can be
    // restored if Android restarts the accessibility service, instead of leaving the phone exposed to ghost touches.
    fun clickerArmed(c: Context): Boolean = sp(c).getBoolean("clicker_armed", false)
    fun clickerArmedAt(c: Context): Long = sp(c).getLong("clicker_armed_at", 0L)
    fun setClickerArmed(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("clicker_armed", on)
            .putLong("clicker_armed_at", if (on) System.currentTimeMillis() else 0L).apply()
    }

    fun clickerRunning(c: Context): Boolean = sp(c).getBoolean("clicker_running", false)
    fun setClickerRunning(c: Context, v: Boolean) { sp(c).edit().putBoolean("clicker_running", v).apply() }

    // ---- auto clicker (generic helpers used by Clicker.kt and MultiClicker.kt) ----
    fun getInt(c: Context, key: String, def: Int): Int = sp(c).getInt(key, def)
    fun putInt(c: Context, key: String, v: Int) { sp(c).edit().putInt(key, v).apply() }
    fun getBool(c: Context, key: String, def: Boolean): Boolean = sp(c).getBoolean(key, def)
    fun putBool(c: Context, key: String, v: Boolean) { sp(c).edit().putBoolean(key, v).apply() }
    fun getLong(c: Context, key: String, def: Long): Long = sp(c).getLong(key, def)
    fun putLong(c: Context, key: String, v: Long) { sp(c).edit().putLong(key, v).apply() }
    fun stringSet(c: Context, key: String): Set<String> = HashSet(sp(c).getStringSet(key, emptySet()) ?: emptySet())
    fun setStringSet(c: Context, key: String, v: Set<String>) { sp(c).edit().putStringSet(key, HashSet(v)).apply() }
    fun editor(c: Context) = sp(c).edit()

    // ---- Multi Targets Mode: an open-ended list of click points (see MultiClicker.kt), separate from the two
    // fixed Single Target Mode clickers above. "Session"/"running" mirror the clicker_session pattern so the
    // floating bar and the tap loops come back by themselves if Android restarts the accessibility service.
    fun multiSession(c: Context): Boolean {
        val s = sp(c)
        if (!s.getBoolean("multi_session", false)) return false
        val fresh = System.currentTimeMillis() - s.getLong("multi_session_at", 0L) < SESSION_TTL_MS
        return fresh && s.getInt("multi_session_boot", -1) == bootCount(c)
    }
    fun setMultiSession(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("multi_session", on)
            .putLong("multi_session_at", if (on) System.currentTimeMillis() else 0L)
            .putInt("multi_session_boot", if (on) bootCount(c) else -1).apply()
    }
    fun multiRunning(c: Context): Boolean = sp(c).getBoolean("multi_running", false)
    fun setMultiRunning(c: Context, v: Boolean) { sp(c).edit().putBoolean("multi_running", v).apply() }
    /** Last place the user dragged the floating bar to, so it reopens where they left it. -1 = not set yet. */
    fun multiBarX(c: Context): Int = sp(c).getInt("multi_bar_x", -1)
    fun multiBarY(c: Context): Int = sp(c).getInt("multi_bar_y", -1)
    fun setMultiBarPos(c: Context, x: Int, y: Int) { sp(c).edit().putInt("multi_bar_x", x).putInt("multi_bar_y", y).apply() }

    // ---- clicker session: "the user wants the clicker controls on screen". Survives the process being killed, so the
    // controls come back by themselves when Android rebinds the accessibility service. Invalid after a reboot or 14 h.
    private const val SESSION_TTL_MS = 14L * 3600_000L

    private fun bootCount(c: Context): Int =
        try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0) } catch (_: Exception) { 0 }

    fun setClickerSession(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("clicker_session", on)
            .putLong("clicker_session_at", if (on) System.currentTimeMillis() else 0L)
            .putInt("clicker_session_boot", if (on) bootCount(c) else -1).apply()
    }

    fun clickerSession(c: Context): Boolean {
        val s = sp(c)
        if (!s.getBoolean("clicker_session", false)) return false
        val fresh = System.currentTimeMillis() - s.getLong("clicker_session_at", 0L) < SESSION_TTL_MS
        return fresh && s.getInt("clicker_session_boot", -1) == bootCount(c)
    }

    // ---- diagnostics: why the FrostByte process died last time (Android 11+ keeps this record)
    fun lastExit(c: Context): String = sp(c).getString("last_exit", "") ?: ""
    fun setLastExit(c: Context, ts: Long, text: String) { sp(c).edit().putLong("last_exit_ts", ts).putString("last_exit", text).apply() }
    fun lastExitTs(c: Context): Long = sp(c).getLong("last_exit_ts", 0L)

    // ---- boost: free RAM by clearing other apps' background processes when Gaming Mode starts
    fun boostFreeRam(c: Context): Boolean = sp(c).getBoolean("boost_free_ram", true)
    fun setBoostFreeRam(c: Context, v: Boolean) { sp(c).edit().putBoolean("boost_free_ram", v).apply() }

    // ---- macro recorder ("Tiny Task for phones")
    fun macroGapSec(c: Context): Int = sp(c).getInt("macro_gap", 4)
    fun setMacroGapSec(c: Context, v: Int) { sp(c).edit().putInt("macro_gap", v).apply() }
    fun macroSpeed(c: Context): Float = sp(c).getFloat("macro_speed", 1f)
    fun setMacroSpeed(c: Context, v: Float) { sp(c).edit().putFloat("macro_speed", v).apply() }
    /** Try live recording (needs root) before falling back to capture mode. */
    fun macroLive(c: Context): Boolean = sp(c).getBoolean("macro_live", true)
    fun setMacroLive(c: Context, v: Boolean) { sp(c).edit().putBoolean("macro_live", v).apply() }
    /** While recording, let each finished touch reach the game too (so menus advance as you record). */
    fun macroForward(c: Context): Boolean = sp(c).getBoolean("macro_forward", true)
    fun setMacroForward(c: Context, v: Boolean) { sp(c).edit().putBoolean("macro_forward", v).apply() }

    /** "The macro bar is on screen" and "the loop is running" survive the process being killed, like the clicker session. */
    fun setMacroSession(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("macro_session", on)
            .putLong("macro_session_at", if (on) System.currentTimeMillis() else 0L)
            .putInt("macro_session_boot", if (on) bootCount(c) else -1).apply()
    }
    fun macroSession(c: Context): Boolean {
        val s = sp(c)
        if (!s.getBoolean("macro_session", false)) return false
        val fresh = System.currentTimeMillis() - s.getLong("macro_session_at", 0L) < SESSION_TTL_MS
        return fresh && s.getInt("macro_session_boot", -1) == bootCount(c)
    }
    fun macroLooping(c: Context): Boolean = sp(c).getBoolean("macro_looping", false)
    fun setMacroLooping(c: Context, v: Boolean) { sp(c).edit().putBoolean("macro_looping", v).apply() }

    // ---- fishing loop: Clicker 1 = HOLD key, Clicker 2 = FAST-TAP key, repeated again and again
    fun fishMode(c: Context): Boolean = sp(c).getBoolean("fish_mode", false)
    fun setFishMode(c: Context, v: Boolean) { sp(c).edit().putBoolean("fish_mode", v).apply() }
    /** How long the hold key is held (the cast charge meter fills while you hold). */
    fun fishHoldMs(c: Context): Int = sp(c).getInt("fish_hold_ms", 1200)
    fun setFishHoldMs(c: Context, v: Int) { sp(c).edit().putInt("fish_hold_ms", v).apply() }
    /** Wait after letting go of the hold key, until the "tap fast" prompt shows up. */
    fun fishWaitMs(c: Context): Int = sp(c).getInt("fish_wait_ms", 3000)
    fun setFishWaitMs(c: Context, v: Int) { sp(c).edit().putInt("fish_wait_ms", v).apply() }
    /** Fast taps per second. */
    fun fishRate(c: Context): Int = sp(c).getInt("fish_rate", 8)
    fun setFishRate(c: Context, v: Int) { sp(c).edit().putInt("fish_rate", v).apply() }
    /** How long the fast tapping lasts. */
    fun fishBurstMs(c: Context): Int = sp(c).getInt("fish_burst_ms", 6000)
    fun setFishBurstMs(c: Context, v: Int) { sp(c).edit().putInt("fish_burst_ms", v).apply() }
    /** Pause after the taps, before the next cast. */
    fun fishPauseMs(c: Context): Int = sp(c).getInt("fish_pause_ms", 2000)
    fun setFishPauseMs(c: Context, v: Int) { sp(c).edit().putInt("fish_pause_ms", v).apply() }

    /** Steal an Egg shows a catch/reward popup after reeling; tapping it dismisses it so the next cast works. */
    fun fishDismiss(c: Context): Boolean = sp(c).getBoolean("fish_dismiss", true)
    fun setFishDismiss(c: Context, v: Boolean) { sp(c).edit().putBoolean("fish_dismiss", v).apply() }
    /** Where to tap the catch popup, in percent of screen width / height (default: centre). */
    fun fishDismissX(c: Context): Int = sp(c).getInt("fish_dismiss_x", 50)
    fun setFishDismissX(c: Context, v: Int) { sp(c).edit().putInt("fish_dismiss_x", v).apply() }
    fun fishDismissY(c: Context): Int = sp(c).getInt("fish_dismiss_y", 50)
    fun setFishDismissY(c: Context, v: Int) { sp(c).edit().putInt("fish_dismiss_y", v).apply() }
    /** How many taps to send at the popup (1-3). */
    fun fishDismissTaps(c: Context): Int = sp(c).getInt("fish_dismiss_taps", 1)
    fun setFishDismissTaps(c: Context, v: Int) { sp(c).edit().putInt("fish_dismiss_taps", v).apply() }
    /** Re-arm the touch shield automatically when you press ■, so ghost touches can't restart the loop. */
    fun autoShieldOnStop(c: Context): Boolean = sp(c).getBoolean("auto_shield_stop", true)
    fun setAutoShieldOnStop(c: Context, v: Boolean) { sp(c).edit().putBoolean("auto_shield_stop", v).apply() }
    /** Send Android Back once when stopping, to clear a fishing popup that got stuck on screen. */
    fun clearPopupOnStop(c: Context): Boolean = sp(c).getBoolean("clear_popup_stop", true)
    fun setClearPopupOnStop(c: Context, v: Boolean) { sp(c).edit().putBoolean("clear_popup_stop", v).apply() }
    /** How long after reeling before the dismiss tap fires (ms). */
    fun fishDismissDelayMs(c: Context): Int = sp(c).getInt("fish_dismiss_delay", 400)
    fun setFishDismissDelayMs(c: Context, v: Int) { sp(c).edit().putInt("fish_dismiss_delay", v).apply() }
    /** Root/Magisk: switch the physical touchscreen off while the shield is on (zero ghost touches). */
    fun rootGhostGuard(c: Context): Boolean = sp(c).getBoolean("root_ghost_guard", true)
    fun setRootGhostGuard(c: Context, v: Boolean) { sp(c).edit().putBoolean("root_ghost_guard", v).apply() }
}
