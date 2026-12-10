package com.reel.tv

import kotlinx.coroutines.asCoroutineDispatcher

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

    // ---- Main-thread watchdog: when the screen freezes for over ~150ms, note what the app was busy doing.
    @Volatile var lastStall: String = ""
    @Volatile private var watching = false

    fun startWatchdog() {
        if (watching) return
        watching = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            while (watching) {
                val done = java.util.concurrent.atomic.AtomicBoolean(false)
                val t0 = SystemClock.uptimeMillis()
                main.post { done.set(true) }
                var captured = false
                while (!done.get()) {
                    Thread.sleep(10)
                    val waited = SystemClock.uptimeMillis() - t0
                    if (!captured && waited > 150) {
                        val st = android.os.Looper.getMainLooper().thread.stackTrace
                        // Waiting for work isn't a freeze (this checker itself was just running late).
                        if (st.firstOrNull()?.methodName == "nativePollOnce") continue
                        captured = true
                        val top = st.firstOrNull()?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "?"
                        val ours = st.firstOrNull { it.className.startsWith("com.reel.tv") }
                            ?.let { "${it.fileName}:${it.lineNumber}" } ?: "-"
                        val lib = st.firstOrNull { !it.className.startsWith("java.") && !it.className.startsWith("android.os") && !it.className.startsWith("com.reel.tv") }
                            ?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "-"
                        lastStall = "frozen in $top · $lib · $ours"
                    }
                }
                val took = SystemClock.uptimeMillis() - t0
                if (captured) lastStall = "${took}ms " + lastStall
                Thread.sleep(40)
            }
        }, "watchdog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun stopWatchdog() { watching = false }
}

/**
 * Background work (trailer look-ups, picture decoding, title details) runs on low-priority threads, so the TV's few
 * slow processor cores always serve the screen first. Without this, a trailer being looked up could starve the
 * screen for half a second at a time.
 */
object Bg {
    private fun pool(n: Int, name: String) = java.util.concurrent.Executors.newFixedThreadPool(n) { r ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, name).apply { isDaemon = true }
    }
    val work: kotlinx.coroutines.CoroutineDispatcher = pool(3, "bg-work").asCoroutineDispatcher()
    val images: kotlinx.coroutines.CoroutineDispatcher = pool(2, "bg-images").asCoroutineDispatcher()
}
