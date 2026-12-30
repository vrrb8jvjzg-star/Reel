package com.reel.tv.player

import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import com.reel.tv.data.Http
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.Epg
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.LiveConn
import com.reel.tv.ui.Accent
import com.reel.tv.ui.ChannelLogo
import com.reel.tv.ui.Gold
import com.reel.tv.ui.ProgressLine
import com.reel.tv.ui.ReelTheme
import com.reel.tv.ui.Surface2
import com.reel.tv.ui.TextPrimary
import com.reel.tv.ui.TextSecondary
import com.reel.tv.ui.timeOf
import com.reel.tv.ui.timeRange
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
object LiveMedia {
    private val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
    )

    /**
     * Live: starts after 0.75 s of video (2.5 s is the default) and keeps 15–20 s ahead with nothing behind, so the
     * picture comes up quickly and memory stays low. Stalls are covered by the switch to a backup stream.
     */
    fun liveLoadControl(): androidx.media3.exoplayer.LoadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
        .setBufferDurationsMs(15_000, 20_000, 750, 2_000)
        .setBackBuffer(0, false)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    /**
     * Readings of (clock, bytes arrived), taken only while the player is actively downloading. True when under
     * 200 kbit/s arrived: a provider that's down but still "playing" a frozen picture or holding slate. Readings
     * stop (and the window is cleared) whenever the buffer is full and the player pauses downloading on purpose,
     * so that quiet spell can never look like a dead stream.
     */
    fun starved(w: ArrayDeque<Pair<Long, Long>>): Boolean {
        val ms = w.last().first - w.first().first
        return (w.last().second - w.first().second) * 8 / (ms / 1000.0) / 1000.0 < 200
    }

    fun source(url: String, headers: Map<String, String>, hls: Boolean, bytesIn: java.util.concurrent.atomic.AtomicLong? = null): MediaSource {
        val ds = OkHttpDataSource.Factory(Http.client)
            // Counts the data actually arriving, so a stream that's "playing" a frozen picture can be spotted.
            .apply {
                if (bytesIn != null) setTransferListener(object : androidx.media3.datasource.TransferListener {
                    override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
                    override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
                    override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                        if (isNetwork) bytesIn.addAndGet(bytesTransferred.toLong())
                    }
                    override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
                })
            }
            .setUserAgent(headers["User-Agent"] ?: Http.UA)
            .setDefaultRequestProperties(headers - "User-Agent")
        val item = MediaItem.Builder().setUri(url).apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        return DefaultMediaSourceFactory(ds, extractors).createMediaSource(item)
    }
}

/**
 * Full-screen live TV, UHF-style:
 *  ▲/▼ or CH+/CH−  change channel     OK  channel list     ◀/▶  info banner     ☰  last channel
 * Also plays Xtream catch-up (with normal seek controls) when started with [EXTRA_CATCHUP_URL].
 */
@OptIn(UnstableApi::class)
class LivePlayerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CHANNEL = "live.channel"
        const val EXTRA_GROUP = "live.group"
        const val EXTRA_CATCHUP_URL = "live.catchup_url"
        const val EXTRA_CATCHUP_TITLE = "live.catchup_title"
        private const val MAX_RETRIES = 5
        /** A picture with less in it than this (kbit/s) is black (18-31 when tested; real channels run to 500 and far more). */
        private const val BLACK_KBPS = 120
        /** Streams that failed this session, skipped next time (until one plays again). */
        val deadStreams: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    }

    data class Ui(
        val channel: Channel? = null,
        val banner: Boolean = false,
        val listOpen: Boolean = false,
        val listIndex: Int = 0,
        val message: String? = null,
        val clock: Long = System.currentTimeMillis(),
        val favourites: Set<String> = emptySet(),
        val catchupTitle: String? = null,
        val bar: Boolean = false,
        val barIndex: Int = 0,
        /** Connecting: the channel's logo and what's on are shown instead of a black screen. */
        val loading: Boolean = false,
    )

    private lateinit var player: ExoPlayer
    private val meter = PictureMeter()
    private lateinit var playerView: PlayerView
    private val ui = mutableStateOf(Ui())

    private var list: List<Channel> = emptyList()
    private var index = 0
    private var previousKey: String? = null
    private var hls = false
    private var retries = 0
    private var catchupUrl: String? = null
    private var zapJob: Job? = null
    private var bannerJob: Job? = null
    private var messageJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.reel.tv.data.live.LiveStore.ensureLoaded()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        player = ExoPlayer.Builder(
            this,
            meter.factory(this)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true),
        )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .apply { if (intent.getStringExtra(EXTRA_CATCHUP_URL) == null) setLoadControl(LiveMedia.liveLoadControl()) }
            .build()
        player.addListener(listener)
        // Only one stream at a time: this stops the preview (if it hasn't already stopped).
        LiveConn.take(this) { player.stop() }

        catchupUrl = intent.getStringExtra(EXTRA_CATCHUP_URL)
        playerView = PlayerView(this).apply {
            player = this@LivePlayerActivity.player
            useController = catchupUrl != null
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            setShowSubtitleButton(true)
            keepScreenOn = true
        }
        val overlayView = ComposeView(this).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setContent {
                ReelTheme {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                        LiveOverlay(ui.value, list)
                        exitSel.value?.let { com.reel.tv.ui.ExitPrompt(it) }
                    }
                }
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(overlayView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        playerView.requestFocus()

        val key = intent.getStringExtra(EXTRA_CHANNEL)
        val all = LiveStore.channels.value
        val ch = all.firstOrNull { it.key == key }

        val cu = catchupUrl
        if (cu != null) {
            ui.value = Ui(channel = ch, catchupTitle = intent.getStringExtra(EXTRA_CATCHUP_TITLE), banner = true)
            hideBannerLater()
            player.setMediaSource(LiveMedia.source(cu, ch?.let { LiveStore.headersFor(it) } ?: emptyMap(), hls = false))
            player.prepare()
            player.playWhenReady = true
            return
        }

        list = LiveStore.channelsIn(intent.getStringExtra(EXTRA_GROUP) ?: LiveStore.GROUP_ALL).ifEmpty { all }
        index = list.indexOfFirst { it.key == key }.coerceAtLeast(0)
        if (list.isEmpty()) { finish(); return }
        ui.value = Ui(favourites = LiveStore.favourites.value)
        tune(index, immediate = true)
        keepWatch()

        lifecycleScope.launch {
            while (isActive) {
                delay(30_000)
                ui.value = ui.value.copy(clock = System.currentTimeMillis())
            }
        }
    }

    // ------------------------------------------------------------------ tuning

    private fun tune(i: Int, immediate: Boolean) {
        if (list.isEmpty()) return
        val target = ((i % list.size) + list.size) % list.size
        if (target != index) list.getOrNull(index)?.key?.let { previousKey = it }
        index = target
        val ch = list[target]
        ui.value = ui.value.copy(channel = ch, listIndex = target, clock = System.currentTimeMillis())
        showBanner()
        zapJob?.cancel()
        zapJob = lifecycleScope.launch {
            if (!immediate) delay(450) // let fast ▲▼ presses settle before connecting
            start(ch)
        }
    }

    private fun start(ch: Channel) {
        retries = 0
        failedRunning = 0
        autoSwitched = false
        rememberJob?.cancel()
        // A backup that took over recently (same quality and frame rate as the main) starts first; otherwise
        // streams that failed earlier this session are skipped (unless every one has).
        val remembered = StreamMemory.get(this, ch.key)?.let { urlsOf(ch).indexOf(it) }?.takeIf { it > 0 && it !in deadIdx(ch) }
        streamIdx = remembered ?: urlsOf(ch).indexOfFirst { it !in deadStreams }.coerceAtLeast(0)
        hls = urlsOf(ch)[streamIdx].contains(".m3u8")
        LiveStore.markWatched(ch)
        load(ch)
    }

    /** Which of the channel's streams is playing (0 = main, then its backups in order). */
    private var streamIdx = 0
    private var stallJob: kotlinx.coroutines.Job? = null

    private fun urlsOf(ch: Channel) = listOf(ch.url) + ch.backups
    private fun deadIdx(ch: Channel) = urlsOf(ch).indices.filter { urlsOf(ch)[it] in deadStreams }.toSet()

    /** True when backup [i] has been measured at the same quality and frame rate as the main stream. */
    private fun sameAsMain(ch: Channel, i: Int): Boolean {
        val h0 = ch.heights.getOrNull(0) ?: 0; val f0 = ch.fpss.getOrNull(0) ?: 0
        val h = ch.heights.getOrNull(i) ?: 0; val f = ch.fpss.getOrNull(i) ?: 0
        return h0 > 0 && f0 > 0 && h == h0 && kotlin.math.abs(f - f0) <= 1
    }

    /** Set when the main (or a backup) failed and the app moved on by itself; cleared on a manual switch. */
    private var autoSwitched = false
    private var rememberJob: kotlinx.coroutines.Job? = null

    private var playedSinceLoad = false
    private val stalls = ArrayDeque<Long>()

    private fun load(ch: Channel) {
        playedSinceLoad = false
        stalls.clear()
        loadedAt = android.os.SystemClock.elapsedRealtime(); movedAt = 0L; moved = -1L; drawnFrom.clear()
        // Its own 5 seconds: going from one stuck stream to the next isn't a change of state ("buffering" both times),
        // so the listener below never hears of it, and a second stream that stuck as well was left like that.
        stallJob?.cancel()
        val url = urlsOf(ch).getOrElse(streamIdx) { ch.url }
        LiveConn.take(this) { player.stop() }
        if (!ui.value.loading) ui.value = ui.value.copy(loading = true)
        player.setMediaSource(LiveMedia.source(url, LiveStore.headersFor(ch), hls || url.contains(".m3u8"), bytesIn))
        player.prepare()
        player.playWhenReady = true
        watchPicture(ch)
    }

    /**
     * The other way a stream fails: it connects and counts as "playing", but no picture or sound ever arrives (black
     * and silent). That isn't buffering, so the 5-second rule never sees it. This watches the frames actually drawn
     * (and audio actually played): nothing new for about 6 seconds while it should be playing = on to a backup
     * (or, with no backup, a reconnect).
     */
    private var pictureJob: kotlinx.coroutines.Job? = null
    private val bytesIn = java.util.concurrent.atomic.AtomicLong()
    private fun watchPicture(ch: Channel) {
        pictureJob?.cancel()
        if (catchupUrl != null) return
        pictureJob = lifecycleScope.launch {
            var last = -1L
            var still = 0
            // Data arriving, over the last 12 seconds of playing. A live channel brings in megabits a second; a
            // provider that's down but still "playing" a frozen picture or a holding slate brings in almost
            // nothing. Under 200 kbit/s over the window below = treated as a dead stream.
            val window = ArrayDeque<Pair<Long, Long>>()
            while (true) {
                delay(2_000)
                if (list.getOrNull(index)?.key != ch.key) return@launch
                // Buffering, paused or not started yet: the other rules (and you) are in charge.
                if (!player.playWhenReady || player.playbackState != Player.STATE_READY) { still = 0; window.clear(); continue }
                val t = android.os.SystemClock.elapsedRealtime()
                if (!player.isLoading) window.clear() else window.addLast(t to bytesIn.get())
                // Plain .ts streams send data constantly, so 6 seconds is enough. HLS streams arrive in chunks a few
                // seconds apart, so they get 10 seconds to avoid switching a healthy channel between chunks.
                val span = if (hls) 10_000L else 6_000L
                while (window.size > 1 && t - window.first().first > span + 1_000) window.removeFirst()
                if (window.isNotEmpty() && t - window.first().first >= span - 500) {
                    if (LiveMedia.starved(window)) {
                        if (!nextStream(ch, "No Signal")) reconnect(ch)
                        return@launch
                    }
                }
                // Picture frames only: a dead stream can keep sending silent sound, which looked "alive".
                val drawn = (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0).toLong()
                if (drawn != last) { last = drawn; still = 0; continue }
                if (++still >= 3) {
                    if (!nextStream(ch, "No Picture")) reconnect(ch)
                    return@launch
                }
            }
        }
    }

    private var loadedAt = 0L   // when this stream was asked for
    private var movedAt = 0L    // when its picture last moved (0 = hasn't yet)
    private var moved = -1L
    private var failedRunning = 0
    private val drawnFrom = ArrayDeque<Pair<Long, Long>>()   // (clock, bytes of picture), while it plays

    /**
     * The backstop behind the other rules, for as long as you're on a channel: whatever the player says it's doing
     * (playing, buffering, finished, given up), if the picture isn't moving, it goes on to the next stream. It never
     * gives up; once every stream has failed in a row it just tries less often.
     */
    private fun keepWatch() = lifecycleScope.launch {
        while (isActive) {
            delay(1_000)
            val ch = list.getOrNull(index) ?: continue
            if (catchupUrl != null || loadedAt == 0L || zapJob?.isActive == true) continue
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) continue
            val now = android.os.SystemClock.elapsedRealtime()
            // Paused by you, or waiting its turn for the sound: leave it, and start counting afresh afterwards.
            if (!player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) { loadedAt = now; if (movedAt > 0) movedAt = now; continue }
            // Pictures drawn; for a radio channel, how far it has played.
            val n = if (player.videoFormat != null) (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0).toLong() else player.currentPosition / 500
            if (n != moved) {
                if (moved >= 0 && player.playbackState == Player.STATE_READY) { movedAt = now; if (now - loadedAt > 20_000) failedRunning = 0 }
                moved = n
            }
            // Playing, but black: hardly anything in the picture for 9 seconds (a gap between adverts is over sooner).
            if (player.playbackState == Player.STATE_READY && player.videoFormat != null && movedAt > 0) {
                drawnFrom.addLast(now to meter.bytes.get())
                while (now - drawnFrom.first().first > 30_000) drawnFrom.removeFirst()
                val span = if (failedRunning >= urlsOf(ch).size) 29_000L else 9_000L
                val from = drawnFrom.lastOrNull { now - it.first >= span }
                if (from != null && (meter.bytes.get() - from.second) * 8 / (now - from.first) < BLACK_KBPS) {
                    failedRunning++
                    retries = 0
                    if (!nextStream(ch, "No Picture")) { flash("Reconnecting"); load(ch) }
                    continue
                }
            } else drawnFrom.clear()
            val still = now - maxOf(loadedAt, movedAt)
            val limit = when {
                failedRunning >= urlsOf(ch).size -> 30_000L                     // all of them, one after another
                player.playbackState == Player.STATE_ENDED -> 1_500L            // the provider closed it: a live channel never ends
                movedAt == 0L -> 12_000L                                        // still connecting
                else -> 8_000L
            }
            if (still < limit) continue
            failedRunning++
            retries = 0
            val why = if (player.playbackState == Player.STATE_ENDED) "Stream Ended" else if (movedAt == 0L) "Didn't Start" else "Picture Froze"
            if (!nextStream(ch, why)) { flash("Reconnecting"); load(ch) }
        }
    }

    /** A channel with only one stream: try it again (a few times), rather than sit on a dead picture. */
    private fun reconnect(ch: Channel) {
        if (retries++ >= MAX_RETRIES) { flash("This Stream Isn't Working · Try Another Channel"); return }
        flash("Reconnecting")
        load(ch)
    }

    /** Moves to the channel's next stream (wrapping round), quietly. Returns false if it has only one. */
    private fun nextStream(ch: Channel, why: String): Boolean {
        val urls = urlsOf(ch)
        if (urls.size < 2) return false
        deadStreams += urls[streamIdx]
        if (streamIdx > 0) StreamMemory.forget(this, ch.key) // a remembered backup that has now failed
        autoSwitched = why.isNotBlank()
        // On to the next stream that hasn't failed this session; if they all have, simply the next one.
        val order = (1 until urls.size).map { (streamIdx + it) % urls.size }
        streamIdx = order.firstOrNull { urls[it] !in deadStreams } ?: order.first()
        hls = urls[streamIdx].contains(".m3u8")
        flash(when {
            streamIdx == 0 -> "Back To The Main Stream"
            why.isBlank() -> "Stream ${streamIdx + 1} Of ${urls.size}"
            else -> "$why · Switching To Backup $streamIdx"
        })
        load(ch)
        return true
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (ui.value.loading) ui.value = ui.value.copy(loading = false)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) retries = 0
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Something else took the sound and the player stopped itself: carry on once it has had a moment.
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || catchupUrl != null) return
            lifecycleScope.launch {
                delay(3_000)
                if (!player.playWhenReady && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) list.getOrNull(index)?.let { load(it) }
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            // A stream is treated as broken (on to the next one) if it stalls for 5 seconds, or stalls 3 times
            // within a minute.
            stallJob?.cancel()
            if (state == Player.STATE_READY) {
                playedSinceLoad = true
                list.getOrNull(index)?.let { urlsOf(it).getOrNull(streamIdx) }?.let { deadStreams -= it }
                // A backup that took over after a failure, matches the main's quality and frame rate, and plays
                // well for 30 seconds is remembered for 12 hours, so the channel starts on it next time.
                val ch = list.getOrNull(index)
                if (ch != null && autoSwitched && streamIdx > 0 && sameAsMain(ch, streamIdx)) {
                    val idx = streamIdx
                    rememberJob?.cancel()
                    rememberJob = lifecycleScope.launch {
                        delay(30_000)
                        if (list.getOrNull(index)?.key == ch.key && streamIdx == idx && player.playbackState == Player.STATE_READY)
                            StreamMemory.put(this@LivePlayerActivity, ch.key, urlsOf(ch)[idx])
                    }
                }
            }
            if (state == Player.STATE_BUFFERING && catchupUrl == null) {
                val ch = list.getOrNull(index) ?: return
                if (playedSinceLoad) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    stalls.addLast(now)
                    while (stalls.isNotEmpty() && now - stalls.first() > 60_000) stalls.removeFirst()
                    if (stalls.size >= 3) { stalls.clear(); if (!nextStream(ch, "Keeps Buffering")) reconnect(ch); return }
                }
                stallJob = lifecycleScope.launch {
                    delay(5_000)
                    if (player.playbackState == Player.STATE_BUFFERING && list.getOrNull(index)?.key == ch.key && !nextStream(ch, "Buffering")) reconnect(ch)
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            val ch = if (catchupUrl == null) list.getOrNull(index) else null
            if (ch == null) { flash("Can't Play This (${error.errorCodeName})"); return }
            val parsingError = error.errorCode in 3001..3004
            if (parsingError && !hls) {
                // Some providers serve HLS from URLs with no .m3u8 extension.
                hls = true
                load(ch)
                return
            }
            // Your channels: a broken stream moves straight on to the next one behind it.
            if (retries < (ch.backups.size + 1) * 2 && nextStream(ch, "Stream Failed")) { retries++; return }
            if (retries < MAX_RETRIES) {
                retries++
                flash("Reconnecting…")
                lifecycleScope.launch {
                    delay(1500L * retries)
                    if (list.getOrNull(index)?.key == ch.key) load(ch)
                }
            } else {
                flash("${ch.name} Isn't Working Right Now (${error.errorCodeName})")
            }
        }
    }

    // ------------------------------------------------------------------ input

    private val exitSel = androidx.compose.runtime.mutableStateOf<Int?>(null)
    private val exitGate by lazy { com.reel.tv.ui.PlayerExitGate(this, exitSel) }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (exitGate.handle(event)) return true
        if (catchupUrl != null) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val u = ui.value

        if (u.listOpen) {
            when {
                code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) moveList(1); return true }
                code == KeyEvent.KEYCODE_DPAD_UP -> { if (down) moveList(-1); return true }
                code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) moveList(10); return true }
                code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) moveList(-10); return true }
                isOk -> {
                    if (up) {
                        ui.value = ui.value.copy(listOpen = false)
                        if (u.listIndex != index) tune(u.listIndex, immediate = true)
                    }
                    return true
                }
                code == KeyEvent.KEYCODE_MENU -> {
                    if (up) list.getOrNull(u.listIndex)?.let {
                        LiveStore.toggleFavourite(it)
                        ui.value = ui.value.copy(favourites = LiveStore.favourites.value)
                    }
                    return true
                }
                code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (up) ui.value = ui.value.copy(listOpen = false)
                    return true
                }
                else -> return true
            }
        }

        // Control bar (OK): ◀ ▶ pick, OK press, Back hide. ▲▼ still change channel.
        if (u.bar && u.banner) {
            when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) ui.value = u.copy(barIndex = (u.barIndex - 1).coerceAtLeast(0)); hideBannerLater(); return true }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) ui.value = u.copy(barIndex = (u.barIndex + 1).coerceAtMost(LIVE_BAR.lastIndex)); hideBannerLater(); return true }
                isOk -> { if (up) pressBar(LIVE_BAR[u.barIndex]); return true }
                code == KeyEvent.KEYCODE_BACK -> { if (up) ui.value = u.copy(banner = false, bar = false); return true }
            }
        }

        // Number buttons: type a channel number; it tunes 1.5 seconds after the last digit.
        if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (down && event.repeatCount == 0) typeDigit(code - KeyEvent.KEYCODE_0)
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (down) tune(index - 1, immediate = false); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (down) tune(index + 1, immediate = false); return true }
            // ◀ / Last: jump back to the channel you were on before.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_LAST_CHANNEL -> { if (up) previousChannel(); return true }
            // ▶: channel list.
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (up) openList(); return true }
            // ☰ / Guide: the full TV Guide.
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> { if (up) openGuide(); return true }
            KeyEvent.KEYCODE_INFO -> { if (up) showBanner(); return true }
        }
        if (isOk) {
            if (up) {
                ui.value = ui.value.copy(bar = true, barIndex = 0)
                showBanner()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private var typed = ""
    private var typedJob: kotlinx.coroutines.Job? = null
    private fun typeDigit(d: Int) {
        if (typed.length >= 4) typed = ""
        typed += d
        flash("Channel $typed")
        typedJob?.cancel()
        typedJob = lifecycleScope.launch {
            delay(1_500)
            val n = typed.toIntOrNull(); typed = ""
            if (n == null || n == 0) return@launch
            val i = list.indexOfFirst { it.number == n }
            if (i >= 0) { if (i != index) tune(i, immediate = true); return@launch }
            // Not in the list you came from (e.g. a category): switch to All Channels.
            val all = LiveStore.channelsIn(LiveStore.GROUP_ALL)
            val j = all.indexOfFirst { it.number == n }
            if (j < 0) { flash("No Channel $n"); return@launch }
            previousKey = list.getOrNull(index)?.key
            list = all
            index = -1
            tune(j, immediate = true)
        }
    }

    private fun previousChannel() {
        val prev = list.indexOfFirst { it.key == previousKey }
        if (prev >= 0) tune(prev, immediate = true) else flash("No Previous Channel Yet")
    }

    private fun openList() {
        ui.value = ui.value.copy(listOpen = true, listIndex = index, banner = false, bar = false, clock = System.currentTimeMillis())
    }

    private fun openGuide() {
        LiveStore.guideRequest.value = LiveStore.GROUP_ALL
        finish()
    }

    private fun pressBar(id: String) {
        when (id) {
            "last" -> { ui.value = ui.value.copy(bar = false, banner = false); previousChannel() }
            // Your override: on to the channel's next backup stream, whatever the automatic checks think.
            "next" -> list.getOrNull(index)?.let { ch ->
                if (!nextStream(ch, "")) flash("This Channel Has No Backup Streams")
                hideBannerLater()
            }
            "list" -> openList()
            "guide" -> openGuide()
            "fav" -> list.getOrNull(index)?.let {
                LiveStore.toggleFavourite(it)
                ui.value = ui.value.copy(favourites = LiveStore.favourites.value)
                flash(if (it.key in LiveStore.favourites.value) "Added To Favourites" else "Removed From Favourites")
                hideBannerLater()
            }
        }
    }

    private fun moveList(delta: Int) {
        val n = list.size
        if (n == 0) return
        val i = ((ui.value.listIndex + delta) % n + n) % n
        ui.value = ui.value.copy(listIndex = i)
    }

    // ------------------------------------------------------------------ overlay helpers

    private fun showBanner() {
        ui.value = ui.value.copy(banner = true, clock = System.currentTimeMillis())
        hideBannerLater()
    }

    private fun hideBannerLater() {
        bannerJob?.cancel()
        bannerJob = lifecycleScope.launch { delay(if (ui.value.bar) 8000 else 5000); ui.value = ui.value.copy(banner = false, bar = false) }
    }

    private fun flash(msg: String) {
        ui.value = ui.value.copy(message = msg)
        messageJob?.cancel()
        messageJob = lifecycleScope.launch {
            delay(4000)
            if (ui.value.message == msg) ui.value = ui.value.copy(message = null)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onRestart() {
        super.onRestart()
        // Live streams can't be "paused": reconnect when coming back to the app.
        if (catchupUrl == null) list.getOrNull(index)?.let { load(it) } else player.play()
    }

    override fun onStop() {
        super.onStop()
        pictureJob?.cancel()
        if (catchupUrl == null) { player.stop(); LiveConn.drop(this) } else player.pause()
    }

    override fun onDestroy() {
        LiveConn.drop(this)
        player.release()
        super.onDestroy()
    }
}

private val LIVE_BAR = listOf("last", "next", "list", "guide", "fav")

@Composable
private fun LiveOverlay(u: LivePlayerActivity.Ui, list: List<Channel>) {
    Box(Modifier.fillMaxSize()) {
        val ch = u.channel

        if (u.banner && ch != null) {
            val now = Epg.now(ch, u.clock)
            val next = Epg.next(ch, u.clock)
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    // A solid dark panel, so the text reads over any picture.
                    .padding(start = 32.dp, end = 32.dp, bottom = 24.dp)
                    .fillMaxWidth()
                    // Exactly as tall as what's in it (the Up Next divider was stretching it).
                    .height(androidx.compose.foundation.layout.IntrinsicSize.Min)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE60E121E))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 22.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChannelLogo(ch, Modifier.width(96.dp).height(56.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (u.catchupTitle != null) "${ch.name} · Catch-up" else "${ch.number}   ${ch.name}" + if (ch.key in u.favourites) "  ★" else "",
                        color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    )
                    if (u.catchupTitle != null) {
                        Text(u.catchupTitle, color = TextPrimary, fontSize = 16.sp)
                    } else if (now != null) {
                        Text("${timeRange(now)}   ${now.title}", color = TextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ProgressLine(now.progress(u.clock), Modifier.padding(vertical = 6.dp).width(420.dp))
                        if (now.desc.isNotBlank()) Text(now.desc, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text("No Guide Information", color = TextSecondary, fontSize = 14.sp)
                    }
                    if (u.catchupTitle == null) {
                        Spacer(Modifier.height(4.dp))
                        if (u.bar) {
                            Spacer(Modifier.height(6.dp))
                            // Five buttons: kept on one line each, so a tight fit can never stretch the panel.
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LIVE_BAR.forEachIndexed { i, id ->
                                    val sel = i == u.barIndex
                                    val label = when (id) {
                                        "last" -> "↶  Last Channel"
                                        "next" -> "⇄  Next Stream"
                                        "list" -> "☰  Channels"
                                        "guide" -> "▦  TV Guide"
                                        else -> if (ch.key in u.favourites) "★  Favourite" else "☆  Favourite"
                                    }
                                    Text(
                                        label, color = if (sel) Color.Black else TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, softWrap = false,
                                        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (sel) Color.White else Color.White.copy(alpha = 0.12f))
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        } else {
                            Text("▲▼ Channel   ◀ Last Channel   ▶ Channels   ☰ TV Guide   OK More", color = TextSecondary.copy(alpha = 0.7f), fontSize = 11.sp)
                        }
                    }
                }
                // Up Next in its own column on the right.
                if (u.catchupTitle == null && next != null) {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).width(1.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.12f)))
                    Column(Modifier.width(150.dp).align(Alignment.CenterVertically)) {
                        Text("UP NEXT", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(next.title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(timeRange(next), color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        if (u.listOpen) {
            val state = rememberLazyListState()
            // Opens on the playing channel; after that the list glides one row at a time, and only once the
            // highlight nears the top or bottom edge (the list jumping on every press was the flashing).
            var placed by remember { mutableStateOf(false) }
            LaunchedEffect(u.listIndex) {
                if (!placed) { state.scrollToItem((u.listIndex - 5).coerceAtLeast(0)); placed = true; return@LaunchedEffect }
                val vis = state.layoutInfo.visibleItemsInfo
                val first = vis.firstOrNull()?.index ?: 0
                val last = vis.lastOrNull()?.index ?: 0
                when {
                    vis.isEmpty() || u.listIndex < first || u.listIndex > last -> state.scrollToItem((u.listIndex - 5).coerceAtLeast(0))
                    u.listIndex <= first + 1 -> state.animateScrollToItem((u.listIndex - 2).coerceAtLeast(0))
                    u.listIndex >= last - 1 -> state.animateScrollToItem((u.listIndex - (last - first) + 2).coerceAtLeast(0))
                }
            }
            // All the logos are fetched as soon as the list opens, so none pop in while scrolling.
            val ctx = androidx.compose.ui.platform.LocalContext.current
            LaunchedEffect(Unit) {
                list.mapNotNull { it.logo }.distinct().forEach { url ->
                    coil.Coil.imageLoader(ctx).enqueue(coil.request.ImageRequest.Builder(ctx).data(url).build())
                }
            }
            Column(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(420.dp)
                    .fillMaxHeight()
                    .background(Color.Black.copy(alpha = 0.88f))
                    .padding(vertical = 24.dp, horizontal = 16.dp),
            ) {
                Text("Channels", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("OK Watch  ·  ☰ Favourite  ·  ◀ Close", color = TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(10.dp))
                LazyColumn(state = state) {
                    itemsIndexed(list, key = { _, c -> c.key }) { i, c ->
                        val sel = i == u.listIndex
                        val now = Epg.now(c, u.clock)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (sel) Color.White else Color.Transparent)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${c.number}", color = if (sel) Color.DarkGray else TextSecondary, fontSize = 12.sp, modifier = Modifier.width(36.dp))
                            // On a dark tile (as in Live TV and the Guide), so white logos still show on the white highlight.
                            ChannelLogo(c, Modifier.width(50.dp).height(30.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF161A24)).padding(2.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, color = if (sel) Color.Black else TextPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                now?.let { Text(it.title, color = if (sel) Color.DarkGray else TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                            if (c.key in u.favourites) Text("★", color = Gold, fontSize = 13.sp)
                            if (c.key == u.channel?.key) Text("  ●", color = Accent, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        u.message?.let { m ->
            Text(
                m,
                color = TextPrimary,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface2.copy(alpha = 0.9f))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}


/** Backups that took over from a failed main stream, remembered per channel for 12 hours. */
internal object StreamMemory {
    private const val KEEP_MS = 12 * 3600_000L
    private fun sp(c: android.content.Context) = c.getSharedPreferences("live_stream_memory", android.content.Context.MODE_PRIVATE)
    fun get(c: android.content.Context, key: String): String? {
        val v = sp(c).getString(key, null) ?: return null
        val at = v.substringBefore('|').toLongOrNull() ?: return null
        if (System.currentTimeMillis() - at > KEEP_MS) { forget(c, key); return null }
        return v.substringAfter('|')
    }
    fun put(c: android.content.Context, key: String, url: String) = sp(c).edit().putString(key, "${System.currentTimeMillis()}|$url").apply()
    fun forget(c: android.content.Context, key: String) = sp(c).edit().remove(key).apply()
}
