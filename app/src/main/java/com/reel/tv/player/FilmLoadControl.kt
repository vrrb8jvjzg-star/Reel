package com.reel.tv.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * How much to have ready before a film starts, or carries on after a jump.
 *
 * Starting with one second in hand is right when the link is quick, but after a jump the connection is new and slow to
 * get going, so on a big file that second ran out at once and it stopped again (and again). This watches how fast the
 * file is actually arriving: a quick link still starts after a second, a slower one gets a few seconds in hand first,
 * so there's one short wait instead of several.
 */
@OptIn(UnstableApi::class)
internal class FilmLoadControl private constructor(private val pool: DefaultAllocator, private val targetBytes: Int) : DefaultLoadControl(
    pool,
    /* min: topped up all the time, not left to run down */ 90_000, 90_000, /* max */ 120_000, 120_000,
    /* start */ 1_000, 1_000, /* after running dry */ 2_500, 2_500,
    targetBytes, false, false, /* behind */ 0, false,
) {
    private var lastCall = 0L
    private var from = 0L         // when video began arriving
    private var fromUs = 0L       // how much there was then
    private var heldSince = 0L    // since when it could have started
    private var lastHave = 0L
    @Volatile private var jumpedAt = 0L
    /** How fast the file was arriving when it last started: seconds of film a second. */
    @Volatile var lastRate = 0.0
        private set

    /**
     * Fast forwarded or rewound somewhere that has to be fetched. The first moments of a new connection say little about
     * how fast it'll be, so for the next minute there's a bit more in hand before starting: one wait, not several.
     */
    fun jumped() { jumpedAt = SystemClock.elapsedRealtime() }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val now = SystemClock.elapsedRealtime()
        val have = parameters.bufferedDurationUs
        // Asked many times a second while waiting; a gap (or less in hand than before) means a new wait has begun.
        if (now - lastCall > 1_000 || have < lastHave - 200_000) { from = 0L; heldSince = 0L }
        lastCall = now; lastHave = have
        if (from == 0L) { from = now; fromUs = have }
        if (have - fromUs < 20_000 && heldSince == 0L) from = now // nothing has arrived yet: don't count the connecting time
        if (!super.shouldStartPlayback(parameters)) return false
        if (heldSince == 0L) heldSince = now
        // Seconds of film arriving per second.
        val rate = (have - fromUs) / 1000.0 / (now - from).coerceAtLeast(1)
        if (jumpedAt > 0L && now - jumpedAt < 60_000) {
            val need = when {
                parameters.rebuffering -> 10_000_000L
                now - from < 700 -> 5_000_000L
                rate >= 3.0 -> 2_500_000L
                rate >= 1.6 -> 5_000_000L
                else -> 10_000_000L
            }
            return (have >= need || pool.totalBytesAllocated >= targetBytes / 10 * 9 || now - heldSince > (if (parameters.rebuffering) 10_000 else 7_000))
                .also { if (it) lastRate = rate }
        }
        val need = when {
            rate >= 3.0 -> 0L
            rate >= 1.6 -> 3_000_000L
            else -> 6_000_000L
        }.let { if (parameters.rebuffering) maxOf(it, 4_000_000L) else it }
        return have >= need ||
            pool.totalBytesAllocated >= targetBytes / 10 * 9 || // no room for more
            now - heldSince > (if (parameters.rebuffering) 6_000 else 3_500) // never hold it up for long
    }

    companion object {
        fun create(): FilmLoadControl {
            // As far ahead as this TV's memory comfortably allows (the biggest files fill 64 MB in about 7 seconds).
            val bytes = (Runtime.getRuntime().maxMemory() / 4).coerceIn(64L * 1024 * 1024, 128L * 1024 * 1024).toInt()
            return FilmLoadControl(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), bytes)
        }
    }
}
