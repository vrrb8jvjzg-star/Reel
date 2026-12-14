package com.reel.tv.data.live

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.reel.tv.player.LiveMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Measures a live stream for real: opens it in a hidden, silent player for a few seconds and reads the picture's
 * actual height and frame rate (from the timing of the frames themselves), not what the provider wrote in its name.
 */
object StreamProbe {
    data class Result(val ok: Boolean, val ms: Long, val height: Int, val fps: Int, val note: String)

    suspend fun probe(ctx: Context, url: String, headers: Map<String, String>): Result = withContext(Dispatchers.Main) {
        val t0 = System.currentTimeMillis()
        val reader = ImageReader.newInstance(320, 180, ImageFormat.YUV_420_888, 4)
        reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, Handler(Looper.getMainLooper()))
        val p = ExoPlayer.Builder(ctx).build()
        val st = State()
        // Takes the one connection (stopping any preview); if something else takes it back, this test ends.
        LiveConn.take(st) { st.failed = true; st.interrupted = true }
        try {
            p.volume = 0f
            p.setVideoSurface(reader.surface)
            p.setVideoFrameMetadataListener { pts, _, format, _ ->
                if (st.first < 0) { st.first = pts; st.firstFrameAt = System.currentTimeMillis() }
                st.last = pts; st.frames++
                if (format.height > 0) st.height = format.height
            }
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { st.failed = true }
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.getTrackFormat(0)?.let { if (it.height > 0 && st.height == 0) st.height = it.height }
                }
            })
            p.setMediaSource(LiveMedia.source(url, headers, url.contains(".m3u8")))
            p.prepare()
            p.playWhenReady = true
            // Up to 10 s to start, then about 2 s of frames to time.
            while (!st.failed && System.currentTimeMillis() - t0 < 10_000 && (st.frames < 2 || System.currentTimeMillis() - st.firstFrameAt < 2_000)) delay(100)
        } finally {
            LiveConn.drop(st)
            runCatching { p.release() }
            runCatching { reader.close() }
        }
        val ms = (if (st.firstFrameAt > 0) st.firstFrameAt else System.currentTimeMillis()) - t0
        if (st.failed || st.frames < 2 && st.height == 0) return@withContext Result(false, ms, 0, 0, when { st.interrupted -> "Interrupted"; st.failed -> "Didn't Load"; else -> "No Picture" })
        val fps = if (st.frames >= 10 && st.last > st.first) snap((st.frames - 1) * 1_000_000.0 / (st.last - st.first)) else 0
        val height = st.height
        val q = when { height >= 2000 -> "2160p"; height >= 1000 -> "1080p"; height >= 700 -> "720p"; height > 0 -> "${height}p"; else -> "?" }
        Result(true, ms, height, fps, "$q · ${if (fps > 0) "$fps FPS" else "FPS Unknown"} · ${"%.1f".format(ms / 1000.0)}s")
    }

    private class State {
        @Volatile var first = -1L
        @Volatile var last = -1L
        @Volatile var frames = 0
        @Volatile var height = 0
        @Volatile var failed = false
        @Volatile var interrupted = false
        @Volatile var firstFrameAt = 0L
    }

    /** 49.8 → 50, 29.97 → 30… */
    private fun snap(f: Double): Int = listOf(24, 25, 30, 48, 50, 60).minByOrNull { kotlin.math.abs(it - f) }?.takeIf { kotlin.math.abs(it - f) < 3 } ?: f.toInt()
}
