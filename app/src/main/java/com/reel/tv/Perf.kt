package com.reel.tv

import android.os.SystemClock

/**
 * Troubleshooting helpers for the smoothness meter (Settings › Trailers › Show smoothness meter):
 * - mark(): the last thing the app did, so a slow frame can be blamed on it ("worst 240ms after DOWN").
 * - play timings: how long each step from pressing Play to the first picture took.
 */
object Perf {
    @Volatile var lastMark: String = ""
    @Volatile var lastMarkAt: Long = 0L

    fun mark(what: String) {
        lastMark = what
        lastMarkAt = SystemClock.uptimeMillis()
    }

    private val steps = ArrayList<Pair<String, Long>>()
    @Volatile private var playAt = 0L

    fun playStart() {
        synchronized(steps) { steps.clear() }
        playAt = SystemClock.uptimeMillis()
    }

    fun step(name: String) {
        val at = playAt
        if (at == 0L) return
        synchronized(steps) { if (steps.none { it.first == name }) steps += name to (SystemClock.uptimeMillis() - at) }
    }

    /** e.g. "links 1.4s · player 1.6s · link 2.3s · ready 5.0s · picture 5.2s", then cleared. */
    fun playSummary(): String? {
        if (playAt == 0L) return null
        playAt = 0L
        return synchronized(steps) { steps.joinToString(" · ") { (n, ms) -> "$n ${"%.1f".format(ms / 1000.0)}s" } }.ifBlank { null }
    }
}
