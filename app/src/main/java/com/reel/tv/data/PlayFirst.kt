package com.reel.tv.data

import android.os.SystemClock

/** From pressing Play until the picture's up, everything else in the app holds still: this TV can't do both quickly. */
object PlayFirst {
    @Volatile private var since = 0L

    val on: Boolean get() = since != 0L && SystemClock.elapsedRealtime() - since < 15_000

    fun begin() { since = SystemClock.elapsedRealtime() }
    fun done() { since = 0L }

    /** For heavy background work, called now and then along the way (never on the main thread). */
    fun hold() { while (on) try { Thread.sleep(150) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return } }

    suspend fun wait() { while (on) kotlinx.coroutines.delay(200) }
}
