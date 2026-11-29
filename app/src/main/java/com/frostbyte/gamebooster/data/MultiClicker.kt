package com.frostbyte.gamebooster.data

import android.content.Context

/**
 * One target in Multi Targets Mode. Unlike the two fixed [ClickTarget]s, there can be any number of these:
 * tap the + button on the floating bar to add one, drag it onto a button in your game, tap it to set its
 * own tap speed, remove it when you don't need it any more.
 */
data class MultiTarget(
    val id: Int,
    val x: Int,          // screen pixels, -1 = not placed yet
    val y: Int,
    val delayMs: Long,    // time between taps for this one target
    val holdMs: Int,      // how long each tap is held down
) {
    val placed: Boolean get() = x >= 0 && y >= 0
}

/**
 * Stores an open-ended list of [MultiTarget]s in the same local SharedPreferences file as everything else
 * (see [Prefs]). Each target gets its own small integer id the first time it's added; ids are never reused
 * while the list is non-empty, so a config dialog left open for one target can't end up editing another.
 */
object MultiClickerStore {
    private const val KEY_IDS = "mc_ids"
    private const val KEY_NEXT = "mc_next_id"

    const val DEFAULT_DELAY_MS = 300L
    const val DEFAULT_HOLD_MS = 50
    const val MIN_DELAY_MS = 20L
    const val MAX_DELAY_MS = 600_000L   // 10 minutes
    const val MIN_HOLD_MS = 20
    const val MAX_HOLD_MS = 500
    const val MAX_TARGETS = 20   // generous, but keeps a mis-tap spree from spawning hundreds of taps loops

    private fun ids(c: Context): MutableSet<Int> =
        Prefs.stringSet(c, KEY_IDS).mapNotNull { it.toIntOrNull() }.toMutableSet()

    private fun saveIds(c: Context, s: Set<Int>) = Prefs.setStringSet(c, KEY_IDS, s.map { it.toString() }.toSet())

    fun count(c: Context): Int = ids(c).size

    fun all(c: Context): List<MultiTarget> = ids(c).sorted().map { get(c, it) }

    fun get(c: Context, id: Int): MultiTarget = MultiTarget(
        id = id,
        x = Prefs.getInt(c, "mt${id}_x", -1),
        y = Prefs.getInt(c, "mt${id}_y", -1),
        delayMs = Prefs.getLong(c, "mt${id}_delay", DEFAULT_DELAY_MS),
        holdMs = Prefs.getInt(c, "mt${id}_hold", DEFAULT_HOLD_MS),
    )

    /** Adds a new, unplaced target and returns its id. Caller positions it (e.g. screen centre) right after. */
    fun add(c: Context): Int? {
        val current = ids(c)
        if (current.size >= MAX_TARGETS) return null
        val id = Prefs.getInt(c, KEY_NEXT, 0)
        Prefs.putInt(c, KEY_NEXT, id + 1)
        saveIds(c, current + id)
        return id
    }

    fun remove(c: Context, id: Int) {
        saveIds(c, ids(c) - id)
        val sp = Prefs.editor(c)
        sp.remove("mt${id}_x").remove("mt${id}_y").remove("mt${id}_delay").remove("mt${id}_hold").apply()
    }

    fun clearAll(c: Context) {
        ids(c).forEach { remove(c, it) }
    }

    fun setPos(c: Context, id: Int, x: Int, y: Int) {
        Prefs.putInt(c, "mt${id}_x", x)
        Prefs.putInt(c, "mt${id}_y", y)
    }

    fun setDelay(c: Context, id: Int, ms: Long) = Prefs.putLong(c, "mt${id}_delay", ms.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS))
    fun setHold(c: Context, id: Int, ms: Int) = Prefs.putInt(c, "mt${id}_hold", ms.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS))
}
