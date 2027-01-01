package com.reel.tv.player

import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import com.reel.tv.ui.EpisodesIcon
import com.reel.tv.ui.LinkIcon
import com.reel.tv.ui.MusicIcon
import com.reel.tv.ui.SubtitlesIcon
import java.util.Locale
import com.reel.tv.data.Episode
import com.reel.tv.data.Http
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.PlayRequest
import com.reel.tv.data.Debrid
import com.reel.tv.data.Prefs
import com.reel.tv.data.Segment
import com.reel.tv.data.SegmentKind
import com.reel.tv.data.Segments
import com.reel.tv.data.Source
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import com.reel.tv.data.Trailers
import com.reel.tv.ui.Accent
import com.reel.tv.ui.ReelTheme
import com.reel.tv.ui.Surface2
import com.reel.tv.ui.TextPrimary
import com.reel.tv.ui.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
object TrailerMedia {
    /** A link YouTube refuses stays refused: move on at once instead of asking three more times. */
    private val quickly = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if ((info.exception as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode in 400..499) C.TIME_UNSET
            else super.getRetryDelayMsFor(info)
    }
    private val factory by lazy {
        ProgressiveMediaSource.Factory(ChunkedDataSource.Factory(OkHttpDataSource.Factory(Http.client))).setLoadErrorHandlingPolicy(quickly)
    }

    /** 4K comes in bigger pieces (still under the size where YouTube starts slowing them down), so it isn't always asking for the next. */
    private val bigFactory by lazy {
        val net = OkHttpDataSource.Factory(Http.client)
        ProgressiveMediaSource.Factory(androidx.media3.datasource.DataSource.Factory { ChunkedDataSource(net.createDataSource(), 8L * 1024 * 1024) }).setLoadErrorHandlingPolicy(quickly)
    }

    fun big(st: Trailers.Streams, hdr: Boolean = true): MediaSource? {
        val video = bigFactory.createMediaSource(MediaItem.fromUri((if (hdr) st.full else st.fullSdr) ?: return null))
        return st.audio?.let { MergingMediaSource(video, factory.createMediaSource(MediaItem.fromUri(it))) } ?: video
    }

    fun source(st: Trailers.Streams, withAudio: Boolean): MediaSource {
        val video = factory.createMediaSource(MediaItem.fromUri(st.video))
        val audio = st.audio
        if (!withAudio || audio == null) return video
        return MergingMediaSource(video, factory.createMediaSource(MediaItem.fromUri(audio)))
    }
}

/**
 * Full-screen player: Dolby Vision / HDR10 / HDR10+ via the TV's hardware decoders (SurfaceView),
 * Atmos/TrueHD/DTS passthrough with an FFmpeg fallback, big buffers for remuxes, skip intro/recap/credits,
 * up-next countdown, source fallback, and progress tracking.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_REQUEST = "reel.request"
        const val EXTRA_TRAILER = "reel.trailer"
        const val EXTRA_TRAILER_NAME = "reel.trailer_name"
        private const val UP_NEXT_SECONDS = 10
        private const val MAX_FALLBACKS = 8
        private val foreignDone = LinkedHashMap<String, Pair<List<com.reel.tv.data.OpenSubs.Cue>, String>>()
    }

    data class UpNext(val code: String, val name: String, val still: String?, val secondsLeft: Int)
    data class OverlayState(
        val status: String? = null,
        val skip: Segment? = null,
        val upNext: UpNext? = null,
        val message: String? = null,
        val buffering: Boolean = false,
        /** "No Stream Available" with a single Exit button. */
        val noStream: Boolean = false,
    )

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private val overlay = mutableStateOf(OverlayState())

    private var req: PlayRequest? = null
    private var sourceIndex = 0
    private var attempts = 0
    private var startPos = 0L
    private var lastPos = 0L
    private var playedOnThisSource = false
    private var retriedSameSource = false
    private var switching = false
    private var fpsMatched = false
    private var lastSave = 0L

    private var generation = 0
    private var segments: List<Segment> = emptyList()
    private var nextEp: Episode? = null
    private var pausedInfo: PausedInfo? = null
    private var swallowOkUp = false
    private var upNextDismissed = false
    private var upNextShownAt = 0L
    private var messageJob: Job? = null
    private var fractionSeekDone = false
    private var pausedAt = 0L
    private val hud = mutableStateOf(HudState())
    private var hideJob: Job? = null
    private var scrubJob: Job? = null
    private var showsSeasons: List<Int> = emptyList()
    private var scrobbling = false
    private val autoSkipped = HashSet<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Film first: trailers stop downloading and free their video decoders while we start.
        com.reel.tv.ui.TrailerPlayers.filmPlaying = true
        com.reel.tv.ui.TrailerPlayers.idle()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        player = buildPlayer()
        playerView = PlayerView(this).apply {
            player = this@PlayerActivity.player
            useController = false // our own DebridStream-style controls (PlayerHud)
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER) // our single white spinner covers loading
            keepScreenOn = true
        }
        // Subtitles get the whole screen (not just the picture's frame), so they can sit in the black bars.
        playerView.subtitleView?.let { sv ->
            (sv.parent as? ViewGroup)?.removeView(sv)
            // The player's own one isn't used: the file's subtitles go to ours, with their lines broken our way.
            sv.visibility = View.GONE
            fileSubs = androidx.media3.ui.SubtitleView(this)
            playerView.addView(fileSubs, 1, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Foreign lines we put up ourselves: the very same kind of subtitle, in the same place.
            ownSubs = androidx.media3.ui.SubtitleView(this)
            playerView.addView(ownSubs, 2, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        applySubtitleStyle()
        watchBars()
        lifecycleScope.launch { androidx.compose.runtime.snapshotFlow { hud.value.visible }.collect { up -> liftSubtitles(if (up) 200 else 240) } }
        val overlayView = ComposeView(this).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setContent {
                ReelTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlayerHud(this@PlayerActivity.hud.value) { y -> if (kotlin.math.abs(y - barY) > 1f) { barY = y; liftSubtitles(200) } }
                        PlayerOverlay(this@PlayerActivity.overlay.value)
                        exitSel.value?.let { com.reel.tv.ui.ExitPrompt(it) }
                    }
                }
            }
        }
        val root = FrameLayout(this).apply {
            addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(overlayView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        setContentView(root)
        playerView.requestFocus()

        val trailer = intent.getStringExtra(EXTRA_TRAILER)
        if (trailer != null) {
            startTrailer(trailer, intent.getStringExtra(EXTRA_TRAILER_NAME) ?: "Trailer")
            lifecycleScope.launch { while (isActive) { delay(500); tick() } } // keeps the trailer's seek bar moving
            return
        }

        val r = runCatching { PlayRequest.fromJson(intent.getStringExtra(EXTRA_REQUEST)!!) }.getOrNull()
        if (r == null) { finish(); return }
        player.addListener(listener)
        if (r.sources.isEmpty()) {
            // Opened straight from Continue Watching / Play (DebridStream-style): find the links here, behind the spinner.
            setStatus(r.displayTitle)
            lifecycleScope.launch {
                val found = try {
                    // Never search forever: after 10s with nothing, say so (it was endless dots on new releases).
                    kotlinx.coroutines.withTimeoutOrNull(10_000) { Launcher.get(r.title, r.season, r.episode) }
                        ?: run { setStatus(null); showNoStream(); return@launch }
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    setStatus(null)
                    showNoStream()
                    return@launch
                }
                com.reel.tv.Perf.step("links")
                val full = r.copy(imdbId = found.imdb, sources = found.sources.take(60), subs = found.subs, startIndex = 0)
                req = full
                loadExtras()
                playSource(0, full.resumeMs)
            }
        } else {
            req = r
            loadExtras()
            playSource(r.startIndex.coerceIn(0, r.sources.lastIndex), r.resumeMs)
            if (r.fill) fillLinks(r)
        }
        lifecycleScope.launch {
            while (isActive) { delay(500); tick(); watchForStall() }
        }
    }

    // ---------------------------------------------------------------- player setup

    private var quietBoost = QuietBoost()
    private var filmLoad: FilmLoadControl? = null

    private fun buildPlayer(): ExoPlayer {
        quietBoost = QuietBoost()
        val renderers = object : DefaultRenderersFactory(this) {
            // "Downmix Surround To Stereo": decode everything to stereo PCM instead of passing it through.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
                if (Prefs.downmixStereo) DefaultAudioSink.Builder(context).setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    .setAudioProcessors(arrayOf(quietBoost)).build()
                else if (Prefs.boostDts && !com.reel.tv.data.DeviceCaps.losslessAudio)
                    DecodeDtsHere(DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(quietBoost)).build())
                else super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)

            // The standard video renderer, swapped for one that can skip the Dolby Vision decoder (see DvAsHdr10Renderer).
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                val i = out.indexOfFirst { it is androidx.media3.exoplayer.video.MediaCodecVideoRenderer }
                if (i >= 0) out[i] = DvAsHdr10Renderer(
                    androidx.media3.exoplayer.video.MediaCodecVideoRenderer.Builder(context)
                        .setCodecAdapterFactory(getCodecAdapterFactory())
                        .setMediaCodecSelector(mediaCodecSelector)
                        .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                        .setEnableDecoderFallback(enableDecoderFallback)
                        .setEventHandler(eventHandler)
                        .setEventListener(eventListener)
                        .setMaxDroppedFramesToNotify(50)
                )
            }
        }
            // FFmpeg only when the TV can't decode/pass through, or first if "Force Software Audio" is on.
            .setExtensionRendererMode(
                if (Prefs.forceSoftwareAudio) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            .setEnableDecoderFallback(true) // e.g. DV profile 7 -> plays the HDR10 base layer on non-DV decoders
        val selector = DefaultTrackSelector(this)
        selector.setParameters(
            selector.buildUponParameters()
                .setPreferredAudioLanguage("en")
                // Subtitles start Off, even when a file marks a track as default.
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .apply { if (Prefs.downmixStereo) setMaxAudioChannelCount(2) }
                .build()
        )
        val load = FilmLoadControl.create().also { filmLoad = it }
        val dataSource = PrefetchDataSource.Factory(OkHttpDataSource.Factory(Http.media).setUserAgent(Http.UA))
        return ExoPlayer.Builder(this, renderers)
            .setTrackSelector(selector)
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource, SeekIndex.Factory()))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build().also { p ->
                // With the smoothness meter on: say which video decoder is in use and when it changes, to track
                // down Dolby Vision turning washed-out partway through.
                p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                    override fun onVideoDecoderInitialized(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                        decoderInits++
                        diagDecoder = name
                        if (Prefs.perfOverlay) runOnUiThread { flash("Video Decoder: $name") }
                    }
                    override fun onVideoInputFormatChanged(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, f: androidx.media3.common.Format, r: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                        val hdr0 = when (f.colorInfo?.colorTransfer) { C.COLOR_TRANSFER_ST2084 -> "PQ"; C.COLOR_TRANSFER_HLG -> "HLG"; C.COLOR_TRANSFER_SDR -> "SDR"; else -> "?" }
                        diagFormat = "${f.sampleMimeType?.substringAfter('/')} ${f.codecs ?: ""} $hdr0 ${f.height}p"
                        if (!Prefs.perfOverlay) return
                        val hdr = when (f.colorInfo?.colorTransfer) { C.COLOR_TRANSFER_ST2084 -> "PQ (HDR10/DV)"; C.COLOR_TRANSFER_HLG -> "HLG"; C.COLOR_TRANSFER_SDR -> "SDR"; else -> "Unknown" }
                        runOnUiThread { flash("Video: ${f.sampleMimeType?.substringAfter('/')} ${f.codecs ?: ""} · $hdr") }
                    }
                })
            }
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val b = state == Player.STATE_BUFFERING
            if (state == Player.STATE_READY && jumpAt > 0L) jumpSettled = true
            if (b && lastState == Player.STATE_READY) pauseBegan() else if (!b) pauseOver()
            lastState = state
            bufferingSince = if (!b) 0L else if (bufferingSince == 0L) SystemClock.elapsedRealtime() else bufferingSince
            if (overlay.value.buffering != b) overlay.value = overlay.value.copy(buffering = b)
            if (state == Player.STATE_READY) com.reel.tv.Perf.step("ready")
            if (state == Player.STATE_READY) {
                setStatus(null)
                val r = req
                if (r != null && !fractionSeekDone && r.resumeMs == 0L && r.resumeFraction > 0f && player.duration > 0) {
                    fractionSeekDone = true
                    jumpTo((player.duration * r.resumeFraction).toLong())
                }
            }
            if (state == Player.STATE_ENDED) onEnded()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) maybeLoadForeignParts()
            if (isPlaying) {
                com.reel.tv.Perf.step("playing")
                if (Prefs.perfOverlay) com.reel.tv.Perf.playSummary()?.let { flash("Play Timings: $it", 8000) }
            }
            if (isPlaying) { playedOnThisSource = true; attempts = 0 }
            if (isPlaying) scrobble("start") else if (scrobbling && player.playbackState == Player.STATE_READY) scrobble("pause")
            // "Rewind After Pause": back 5 s when you resume after a break of more than 10 s.
            if (!isPlaying && player.playbackState == Player.STATE_READY) pausedAt = SystemClock.elapsedRealtime()
            if (isPlaying && pausedAt > 0 && Prefs.rewindAfterPause && SystemClock.elapsedRealtime() - pausedAt > 10_000) {
                jumpTo((player.currentPosition - 5_000).coerceAtLeast(0))
            }
            if (isPlaying) pausedAt = 0L
            hud.value = hud.value.copy(playing = isPlaying)
            scheduleHide()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (switching) return
            if (playedOnThisSource && !retriedSameSource) {
                // Mid-film network blip: try the same link once from where we were.
                retriedSameSource = true
                troubleAt = SystemClock.elapsedRealtime()
                pausesNet++; storePauses()
                flash("Connection Dropped, Reconnecting…")
                jumpTo(lastPos)
                player.prepare()
                player.playWhenReady = true
                return
            }
            // It dropped again soon after: ask for a new address for the same file before giving up on it.
            if (playedOnThisSource && !freshLinkTried) { freshLink(); return }
            sourceFailed(error.errorCodeName)
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            if (!quietSubs) {
                // A caption already on the picture in English isn't a foreign part.
                val shown = cueGroup.cues.filterNot { subChoice == SubChoice.FORCED && it.text != null && com.reel.tv.data.ForeignParts.titleCard(it.text.toString()) }.map { wrapped(it) }
                val lines = shown.sumOf { c -> (c.text?.count { it == '\n' } ?: 0) + 1 }
                if (lines > 0 && lines != fileLines) { fileLines = lines; fileSubs?.let { styleSubtitles(it) } }
                fileSubs?.setCues(shown)
                fileShowing = shown.isNotEmpty()
                if (fileShowing) noteShown(cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n"))
                return
            }
            // The file's full subtitles are only being read, to pick out the foreign lines.
            val pos = player.currentPosition
            val text = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
            fileHasWords = cueGroup.cues.any { it.bitmap != null } || com.reel.tv.data.ForeignParts.hasWords(text)
            fileOnlyLabels = !fileHasWords && com.reel.tv.data.ForeignParts.namesALanguage(text)
            if (fileHasWords) { fileSpoke++; fileSpokeAt = SystemClock.elapsedRealtime() }
            quietLine = if (text.isBlank()) { foreignReader.gone(pos); null } else foreignReader.line(text, pos, pos, cueGroup.cues.any { c ->
                (c.text as? android.text.Spanned)?.let { s -> s.getSpans(0, s.length, android.text.style.StyleSpan::class.java).any { it.style == android.graphics.Typeface.ITALIC } } == true
            })
        }

        override fun onRenderedFirstFrame() {
            com.reel.tv.Perf.step("picture")
            com.reel.tv.data.PlayFirst.done()
        }

        override fun onTracksChanged(tracks: Tracks) {
            quietBoost.on = Prefs.boostDts && !com.reel.tv.data.DeviceCaps.losslessAudio && tracks.groups.any { g ->
                g.type == C.TRACK_TYPE_AUDIO && (0 until g.length).any { g.isTrackSelected(it) && QuietBoost.isDts(g.getTrackFormat(it).sampleMimeType) }
            }
            com.reel.tv.Perf.step("tracks")
            player.videoFormat?.frameRate?.let { matchFrameRate(it) }
            reapplySubtitleChoice()
            if (hud.value.panel == HudPanel.SUBTITLES) refreshPanel()
        }
    }

    // ---------------------------------------------------------------- sources

    private fun describe(s: Source): String {
        val res = when (s.resolution) { 2160 -> "4K"; 0 -> ""; else -> "${s.resolution}p" }
        return listOf(res, s.tags.filter { it in setOf("DV", "HDR10+", "HDR", "REMUX") }.joinToString(" "), s.sizeText)
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun playSource(i: Int, startMs: Long) {
        val r = req ?: return
        sourceIndex = i
        startPos = startMs
        FilePrefetch.dropSpot(); skipReady = null
        quietAt = SystemClock.elapsedRealtime()
        playedOnThisSource = false
        retriedSameSource = false
        freshLinkTried = false
        bufferingSince = 0L
        fpsMatched = false
        val src = r.sources[i]
        setStatus("${r.displayTitle}\n${describe(src)}")
        lifecycleScope.launch {
            com.reel.tv.Perf.step("player")
            val url = try {
                kotlinx.coroutines.withTimeoutOrNull(if (i < r.sources.lastIndex) 3_500 else 6_000) { Debrid.resolve(src, r.season, r.episode) }
                    ?.also { com.reel.tv.Perf.step("link") }
                    ?: run { sourceFailed("link timed out"); return@launch }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                sourceFailed(e.message ?: "couldn't open link")
                return@launch
            }
            player.setMediaItem(mediaItem(url), startMs)
            player.prepare()
            player.playWhenReady = true
            matchSubs(url)
            // A link that never starts (still downloading, dead server) moves on to the next one instead of
            // spinning forever.
            val token = ++loadToken
            delay(6_000)
            // Six seconds and not a single frame's worth has arrived: that server isn't answering.
            if (token == loadToken && sourceIndex == i && !playedOnThisSource && i < (req?.sources?.lastIndex ?: 0) &&
                player.playbackState == Player.STATE_BUFFERING && player.totalBufferedDuration == 0L) {
                sourceFailed("nothing arrived"); return@launch
            }
            delay(4_000)
            if (token == loadToken && sourceIndex == i && !playedOnThisSource && player.playbackState != Player.STATE_READY) {
                sourceFailed("link didn't start")
            }
        }
    }
    private var loadToken = 0

    private fun mediaItem(url: String): MediaItem = MediaItem.Builder()
        .setUri(url)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(req?.displayTitle).build())
        .build()

    // ---- the other links

    private var fillJob: kotlinx.coroutines.Job? = null
    private val fillNow = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** Opened with only the link you were on: the rest are looked up once it's playing, or at once if it won't. */
    private fun fillLinks(r: PlayRequest) {
        fillJob = lifecycleScope.launch {
            kotlinx.coroutines.withTimeoutOrNull(8_000) { fillNow.await() }
            val found = runCatching { kotlinx.coroutines.withTimeoutOrNull(10_000) { Launcher.get(r.title, r.season, r.episode) } }.getOrNull() ?: return@launch
            val cur = req ?: return@launch
            if (cur.season != r.season || cur.episode != r.episode || cur.title.key != r.title.key) return@launch
            // The ones it opened with keep their places (one of them is playing); the rest follow.
            val have = cur.sources.map { it.infoHash?.lowercase() to it.filename }.toSet()
            req = cur.copy(sources = (cur.sources + found.sources.filterNot { (it.infoHash?.lowercase() to it.filename) in have }).take(60), subs = (cur.subs + found.subs).distinctBy { it.url })
            if (hud.value.panel == HudPanel.LINKS) refreshPanel()
        }
    }

    // ---- the wrong episode

    /** Where this film or episode was opened: a wrong link's own position means nothing for the right one. */
    private var openedAt = 0L

    /** This link isn't what it says it is: never offered for this again, and the next one starts from the beginning. */
    private fun wrongLink(said: String? = null) {
        val r = req ?: return
        val src = r.sources.getOrNull(sourceIndex) ?: return
        com.reel.tv.data.WrongLinks.mark(r.title, r.season, r.episode, src)
        Launcher.forget(r.title, r.season, r.episode)
        val left = com.reel.tv.data.WrongLinks.filter(r.title, r.season, r.episode, r.sources)
        hud.value = hud.value.copy(panel = null, zone = HudZone.HIDDEN)
        if (left.isEmpty()) {
            fillJob?.takeIf { it.isActive }?.let { job ->
                fillNow.complete(Unit)
                lifecycleScope.launch { job.join(); if (!released && !switching) wrongLink(said) }
                return
            }
            showNoStream(); return
        }
        req = r.copy(sources = left)
        attempts = 0
        fractionSeekDone = false
        lastPos = openedAt
        flash(said ?: "Trying Another Link")
        switchTo(if (sourceIndex < left.size) sourceIndex else 0, openedAt)
    }

    // ---- why it paused

    private var lastState = Player.STATE_IDLE
    /** Last jump or change of link: a wait straight after one is expected, so it isn't counted. */
    private var quietAt = 0L
    private var pausesNet = 0
    private var pausesTv = 0
    private var longestPause = 0L
    private var pauseAt = 0L

    // The minute after fast forwarding or rewinding is watched on its own.
    private var jumpAt = 0L
    private var jumpSettled = false   // it has started again since
    private var jumpPauses = 0        // since this jump
    private var jumpNet = 0
    private var jumpTv = 0

    /**
     * Stopped again soon after a jump. The second time, the file is opened afresh from the same place: the same as
     * leaving and coming back to it, which always cured it.
     */
    private fun pausedAfterJump(net: Boolean) {
        jumpPauses++
        if (net) jumpNet++ else jumpTv++
        Prefs.storeLookup("jump_pauses", jumpText())
        if (jumpPauses >= 2 && !freshLinkTried) playerView.post { if (!released && !switching && player.playbackState == Player.STATE_BUFFERING) { filmLoad?.jumped(); freshLink() } }
    }

    private fun jumpText() = "After Fast Forward ${jumpNet + jumpTv} (Internet $jumpNet, TV $jumpTv" +
        (filmLoad?.lastRate?.takeIf { it > 0 }?.let { String.format(java.util.Locale.UK, ", Speed %.1fx", it) } ?: "") + ")"

    /** It stopped by itself. With video still in hand the TV couldn't keep up; with none, it hadn't arrived in time. */
    private fun pauseBegan() {
        val now = SystemClock.elapsedRealtime()
        if (jumpAt > 0L && jumpSettled && now - jumpAt < 90_000 && !switching && player.playWhenReady) pausedAfterJump(net = player.totalBufferedDuration <= 1_000)
        if (!playedOnThisSource || switching || !player.playWhenReady || hud.value.panel != null || now - quietAt < 5_000) return
        pauseAt = now
        if (player.totalBufferedDuration > 1_000) pausesTv++ else pausesNet++
    }

    private fun pauseOver() {
        if (pauseAt == 0L) return
        longestPause = maxOf(longestPause, SystemClock.elapsedRealtime() - pauseAt)
        pauseAt = 0L
        storePauses()
    }

    private fun pauseText() = "${pausesNet + pausesTv} · Internet $pausesNet, TV $pausesTv" +
        if (longestPause > 0) String.format(java.util.Locale.UK, " · Longest %.1fs", longestPause / 1000.0) else ""

    private fun storePauses() {
        val r = req ?: return
        Prefs.storeLookup("pauses", (if (r.isEpisode) "S${r.season}:E${r.episode}" else r.title.name) + " · " + pauseText())
    }

    private fun pauseItem() = PanelItem(
        "Pauses While Playing",
        sub = (if (pausesNet + pausesTv > 0) pauseText() else "None So Far" + (Prefs.lookup("pauses")?.let { " · Last: $it" } ?: "")) +
            (if (jumpNet + jumpTv > 0) " · " + jumpText() else Prefs.lookup("jump_pauses")?.takeIf { it.isNotEmpty() }?.let { " · Last: $it" } ?: "") +
            " · ${player.totalBufferedDuration / 1000}s Loaded Ahead",
    )

    // ---- keeping it going

    /** When the current wait began (0 = not waiting). */
    private var bufferingSince = 0L
    private var freshLinkTried = false
    /** When it last ran into trouble: after 3 good minutes, it gets its full set of second chances back. */
    private var troubleAt = 0L

    /**
     * Stuck waiting part-way through: after 15 seconds the same file is asked for afresh and carries on from the same
     * place; if that gets stuck as well, the next link takes over from there. (You had to do this by hand.)
     */
    private fun watchForStall() {
        val now = SystemClock.elapsedRealtime()
        if (switching || released || !playedOnThisSource) return
        if (!player.playWhenReady) { if (bufferingSince > 0L) bufferingSince = now; return } // paused: waiting doesn't count
        if (player.isPlaying && troubleAt > 0 && now - troubleAt > 3 * 60_000) { troubleAt = 0L; retriedSameSource = false; freshLinkTried = false }
        if (player.playbackState != Player.STATE_BUFFERING || bufferingSince == 0L || now - bufferingSince < 15_000) return
        bufferingSince = now
        if (!freshLinkTried) freshLink() else sourceFailed("kept buffering")
    }

    /** The same file from a new address, from the same place. */
    private fun freshLink() {
        val r = req ?: return
        val src = r.sources.getOrNull(sourceIndex) ?: return
        freshLinkTried = true
        troubleAt = SystemClock.elapsedRealtime()
        val at = player.currentPosition.takeIf { it > 0 } ?: lastPos
        val i = sourceIndex
        setStatus(r.displayTitle)
        lifecycleScope.launch {
            Debrid.forget(src, r.season, r.episode)
            val url = try {
                kotlinx.coroutines.withTimeoutOrNull(6_000) { Debrid.resolve(src, r.season, r.episode) }
            } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            if (released || switching || sourceIndex != i) return@launch
            if (url == null) { sourceFailed("no new link"); return@launch }
            quietAt = SystemClock.elapsedRealtime()
            matchedFor = url // the same file: its subtitles are already matched
            if (extFor != null) extFor = url // and its foreign parts already worked out (starting again put half-checked lines up for a while)
            player.setMediaItem(mediaItem(url), at)
            player.prepare()
            player.playWhenReady = true
        }
    }

    /**
     * Moves to [ms]. A long jump lands on the nearest full picture (within a few seconds), which starts straight away;
     * an exact spot makes the TV work through every frame since the last full picture first, which on a 4K file was a
     * good part of the wait. Short steps stay close to what you asked for, and skips and resumes are exact.
     */
    private fun jumpTo(ms: Long, scrub: Boolean = false) {
        quietAt = SystemClock.elapsedRealtime()
        val by = ms - player.currentPosition
        if (scrub) {
            jumpAt = SystemClock.elapsedRealtime(); jumpSettled = false; jumpPauses = 0
            // Already in hand: nothing to fetch, so nothing to wait for.
            if (by < 0 || ms > player.bufferedPosition) filmLoad?.jumped()
        } else { jumpAt = 0L }
        player.setSeekParameters(when {
            !scrub -> androidx.media3.exoplayer.SeekParameters.EXACT
            abs(by) >= 45_000 -> androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC
            by > 0 -> androidx.media3.exoplayer.SeekParameters(3_000_000, 7_000_000)
            else -> androidx.media3.exoplayer.SeekParameters(4_000_000, 1_000_000)
        })
        player.seekTo(ms)
    }

    private fun sourceFailed(reason: String) {
        fillJob?.takeIf { it.isActive && sourceIndex >= (req?.sources?.lastIndex ?: 0) }?.let { job ->
            // The other links aren't in yet: get them now, then move on.
            val i = sourceIndex
            fillNow.complete(Unit)
            lifecycleScope.launch { job.join(); if (!released && !switching && sourceIndex == i) sourceFailed(reason) }
            return
        }
        val r = req ?: return
        attempts++
        val next = sourceIndex + 1
        if (attempts <= MAX_FALLBACKS && next < r.sources.size) {
            // Quietly move on to the next link: the spinner just keeps going.
            if (playedOnThisSource) switchTo(next, lastPos) else playSource(next, startPos)
        } else {
            setStatus(null)
            showNoStream()
        }
    }

    /**
     * Part-way through, a different link gets a fresh picture surface: reusing the old one (especially going between
     * Dolby Vision / HDR / SDR files) left the picture black with the sound playing.
     */
    private fun switchTo(i: Int, at: Long) {
        player.stop()
        val sv = playerView.videoSurfaceView
        sv?.visibility = View.GONE
        playerView.post { if (!released) { sv?.visibility = View.VISIBLE; playSource(i, at) } }
    }

    /**
     * OpenSubtitles results: English SRT only. They're read and shown by us, never handed to the player: that meant
     * loading the whole video again whenever the list changed or their timing was moved.
     */
    private fun onlineSubs(): List<com.reel.tv.data.Sub> = req?.subs.orEmpty()
        .filter { it.lang.lowercase() in setOf("en", "eng") && !it.forced }
        .filterNot { it.url.lowercase().let { u -> u.endsWith(".vtt") || u.endsWith(".ass") || u.endsWith(".ssa") } }
        .let { com.reel.tv.data.SubRank.order(it, req?.sources?.getOrNull(sourceIndex)?.release.orEmpty()) }
        .take(4)

    // ---------------------------------------------------------------- subtitle timing (OpenSubtitles files)

    /** How far the OpenSubtitles lines are moved: + later, − earlier. */
    private var subOffsetMs = 0L
    private var timingJob: Job? = null

    /** A downloaded subtitle that's out of step (made for a different copy of the film): every line moves at once. */
    private fun nudgeSubs(deltaMs: Long) {
        subOffsetMs += deltaMs
        refreshPanel()
        timingJob?.cancel()
        timingJob = lifecycleScope.launch {
            delay(1_200)
            fileKey?.let { Prefs.storeLookup("suboff:$it", subOffsetMs.toString()) }
            flash("Subtitle Timing: ${fmtOffset()}")
        }
    }

    // ---- an OpenSubtitles file, shown by us

    private var onlineUrl: String? = null
    private var onlineJob: Job? = null

    private fun stopOnline() {
        onlineJob?.cancel()
        if (onlineUrl != null) showOwnLine(null)
        onlineUrl = null
    }

    private fun startOnline(url: String) {
        stopOnline()
        onlineUrl = url
        onlineJob = lifecycleScope.launch {
            val cues = onlineCues(url)
            if (cues.isEmpty()) { flash("Those Subtitles Couldn't Be Loaded"); return@launch }
            while (isActive) {
                val pos = player.currentPosition - subOffsetMs
                val now = cues.filter { pos >= it.startMs && pos < it.endMs }
                showOwnLine(now.joinToString("\n") { com.reel.tv.data.LineWrap.wrap(it.text) }.ifBlank { null }, now.isNotEmpty() && now.all { it.italic })
                delay(80)
            }
        }
    }

    /** This copy's fingerprint (also the key its timing fix is remembered under). */
    private var fileKey: String? = null
    private var matchedFor: String? = null
    /** All the online subtitles there are going to be for this copy are in the list. */
    private var subsIn = false

    /**
     * Asks OpenSubtitles for subtitles made for this exact copy, using the file's fingerprint. If there are any, they
     * go to the top of the list (as OpenSubtitles 1), and a timing fix saved for this copy is put back. Done early, so
     * the brief reload this needs happens while the film is starting.
     */
    private fun matchSubs(url: String) {
        val r = req ?: return
        if (matchedFor == url || r.imdbId.isBlank()) return
        matchedFor = url
        subsIn = false
        lifecycleScope.launch {
            val hs = withContext(Dispatchers.IO) { SubHash.of(url) }
            if (hs == null) {
                // This copy couldn't be fingerprinted: the ordinary list for the title will do.
                if (r.subs.isEmpty()) {
                    val plain = withContext(Dispatchers.IO) {
                        runCatching { com.reel.tv.data.Addons.subtitles(r.title.type, r.imdbId, r.season, r.episode) }.getOrDefault(emptyList())
                    }
                    val c = req ?: return@launch
                    if (plain.isNotEmpty() && c.season == r.season && c.episode == r.episode && c.subs.isEmpty()) { req = c.copy(subs = plain); subsArrived() }
                }
                if (matchedFor == url) subsIn = true
                return@launch
            }
            fileKey = "${hs.first}:${hs.second}"
            checkEpisode(url, hs.first)
            val saved = Prefs.lookup("suboff:$fileKey")?.toLongOrNull() ?: 0L
            val matched = withContext(Dispatchers.IO) {
                runCatching { com.reel.tv.data.Addons.subtitles(r.title.type, r.imdbId, r.season, r.episode, hs.first, hs.second) }.getOrDefault(emptyList())
            }.filter { it.lang.lowercase() in setOf("en", "eng") }
            val cur = req ?: return@launch
            val merged = (matched + cur.subs).distinctBy { it.url }
            subOffsetMs = saved
            if (merged != cur.subs) req = cur.copy(subs = merged)
            subsArrived()
            if (saved != 0L && onlineUrl != null) flash("Subtitle Timing: ${fmtOffset()} (Remembered)")
        }
    }

    /** The list of online subtitles has come in, or got better. */
    private fun subsArrived() {
        subsIn = true
        val top = onlineSubs().firstOrNull()?.url
        if (subChoice == SubChoice.ENGLISH || subChoice == SubChoice.SDH) {
            if (onlineUrl == null) reapplySubtitleChoice() // carried on from the last episode, waiting for these
            else if (!onlinePicked && top != null && top != onlineUrl && player.currentPosition < 3 * 60_000) startOnline(top)
        }
        if (hud.value.panel == HudPanel.SUBTITLES) refreshPanel()
    }
    /** You chose this very one, so a better match doesn't replace it. */
    private var onlinePicked = false

    /** The file's contents are known to be a different episode, whatever its name says: on to the next link. */
    private fun checkEpisode(url: String, hash: String) {
        val r = req ?: return
        val s = r.season ?: return
        val e = r.episode ?: return
        lifecycleScope.launch {
            val real = withContext(Dispatchers.IO) { runCatching { com.reel.tv.data.OpenSubs.trueEpisode(hash, r.imdbId) }.getOrNull() } ?: return@launch
            val now = req ?: return@launch
            if (real == (s to e) || released || switching || now.season != s || now.episode != e || matchedFor != url) return@launch
            if (player.currentPosition - startPos > 60_000) return@launch // watched this long: it must be right
            wrongLink("That Link Was S${real.first}:E${real.second}, Trying Another")
        }
    }

    private fun fmtOffset() = if (subOffsetMs == 0L) "As Downloaded" else
        (if (subOffsetMs > 0) "+" else "−") + String.format(java.util.Locale.UK, "%.1fs", kotlin.math.abs(subOffsetMs) / 1000.0) +
            if (subOffsetMs > 0) " Later" else " Earlier"

    // ---------------------------------------------------------------- subtitle picker (English SRT + SDH only)

    private data class SubOption(val label: String, val group: Tracks.Group?, val trackIndex: Int, val sdh: Boolean, val forced: Boolean = false, val url: String? = null)
    /** FORCED (the default): only the "foreign parts" subtitles a file carries, shown when non-English is spoken. */
    private enum class SubChoice { OFF, FORCED, ENGLISH, SDH }

    private var subOptions: List<SubOption> = emptyList()
    private var subChoice = SubChoice.FORCED
    private var subAppliedFor: String? = null
    private val sdhLabel = Regex("""(?i)\b(sdh|hi|cc|hearing)\b""")

    private fun subtitleOptions(): List<SubOption> {
        val inFile = mutableListOf<SubOption>()
        val online = onlineSubs().mapIndexed { i, s -> SubOption("English · OpenSubtitles ${i + 1}", null, -1, false, url = s.url) }
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.lowercase() ?: continue
                if (lang != "en" && lang != "eng" && !lang.startsWith("en-")) continue
                // Embedded or downloaded SRT (Media3 reports parsed subtitles' original type in `codecs`).
                val srt = f.sampleMimeType == MimeTypes.APPLICATION_SUBRIP || f.codecs == MimeTypes.APPLICATION_SUBRIP
                if (!srt) continue
                val label = f.label ?: ""
                if ((f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 || label.contains("forced", ignoreCase = true)) continue
                val sdh = (f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0 || sdhLabel.containsMatchIn(label)
                val name = if (sdh) "English SDH" else "English"
                inFile += SubOption("$name · In The File", g, i, sdh)
            }
        }
        return listOf(SubOption("Off", null, -1, false)) +
            listOfNotNull(forcedOption()) +
            inFile.sortedBy { it.sdh } + online.sortedBy { it.sdh }
    }

    /** The file's "forced" English track (subtitles for the non-English parts only), if it has one. */
    private fun forcedOption(): SubOption? {
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.lowercase()
                if (lang != null && lang != "en" && lang != "eng" && !lang.startsWith("en-") && lang != "und") continue
                val label = f.label ?: ""
                val forced = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 ||
                    label.contains("forced", ignoreCase = true) || label.contains("foreign", ignoreCase = true)
                if (forced) return SubOption("Foreign Parts Only", g, i, sdh = false, forced = true)
            }
        }
        return null
    }

    // ---- OpenSubtitles foreign parts: fetched only once the video is playing, and only if the file has no forced track.
    private var extCues: List<com.reel.tv.data.OpenSubs.Cue> = emptyList()
    private var extFor: String? = null
    private var extJob: kotlinx.coroutines.Job? = null

    private fun maybeLoadForeignParts() {
        val r = req ?: return
        val key = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        if (extFor == key || r.imdbId.isBlank()) return
        extFor = key
        extCues = emptyList()
        inPicture = com.reel.tv.data.InPicture(known = pictureKey()?.let { Prefs.lookup(it) } == "auto"); dueNow = null; fileSpoke = 0; fileHasWords = false; fileOnlyLabels = false
        extChecked = 0; extUntranslated = false; extLooking = true
        extJob?.cancel()
        showOwnLine(null)
        // Releases marked as having subtitles burned into the picture (HC / hardsub) never get ours on top.
        val src = r.sources.getOrNull(sourceIndex)
        val name = listOfNotNull(src?.title, src?.filename, src?.name).joinToString(" ")
        if (Regex("""(?i)\bHC\b|hard.?sub|hard.?coded|burned.?in""").containsMatchIn(name)) return
        // Worked out once for each copy: coming back to it has them straight away, checked.
        val doneKey = "${r.imdbId}:${r.season}:${r.episode}:${src?.filename ?: src?.title}"
        extJob = lifecycleScope.launch {
            delay(if (foreignDone.containsKey(doneKey)) 200 else 1500) // let playback settle first
            if (subChoice != SubChoice.FORCED) return@launch
            val done = foreignDone[doneKey]
            if (done != null) { extCues = done.first; extFrom = done.second; extLooking = false }
            else launch {
                var special = withContext(Dispatchers.IO) {
                    runCatching { com.reel.tv.data.OpenSubs.foreignParts(r.imdbId, r.season, r.episode) }.getOrNull()
                }.orEmpty()
                if (special.isNotEmpty()) { extCues = special; extFrom = "OpenSubtitles" }
                // Those can be missing scenes, so they're only the start: full subtitles that say where another language is spoken do the job. The list of
                // them can arrive well after the episode has started, so it's watched for a while, not read once.
                val sets = ArrayList<List<com.reel.tv.data.OpenSubs.Cue>>()
                val shorts = ArrayList<List<com.reel.tv.data.OpenSubs.Cue>>()
                val made = special // OpenSubtitles' own foreign-parts file, if it had one
                val tried = HashSet<String>()
                val began = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - began < 120_000 && tried.size < 10) {
                    val u = req?.subs.orEmpty().filter { it.lang.lowercase() in setOf("en", "eng") && it.url !in tried }.let { l -> l.firstOrNull { it.forced } ?: l.firstOrNull() }
                    if (u == null) {
                        // Everything so far has been read; only wait on while there's been nothing at all to read.
                        if (tried.isNotEmpty() && SystemClock.elapsedRealtime() - began > (if (subsIn) 3_000 else 20_000)) break
                        delay(1_000); continue
                    }
                    tried += u.url
                    val all = onlineCues(u.url)
                    if (all.isEmpty()) continue
                    if (u.forced) {
                        // Made for exactly this: every line in it is a foreign one.
                        val lines = withContext(Dispatchers.Default) { com.reel.tv.data.ForeignParts.whole(all) }
                        shorts += lines
                        special = com.reel.tv.data.ForeignParts.merge(special, lines)
                        extCues = com.reel.tv.data.ForeignParts.merge(extCues, special); extFrom = "A Foreign Parts File Online"
                        continue
                    }
                    val found = withContext(Dispatchers.Default) {
                        if (com.reel.tv.data.ForeignParts.untranslated(all)) extUntranslated = true
                        com.reel.tv.data.ForeignParts.from(all, guess = false) // guesses wait until they can be checked against the rest
                    }
                    extChecked++
                    // Not used on its own word if it disagrees with the ones already read (sorted out properly below).
                    val fits = sets.isEmpty() || withContext(Dispatchers.Default) { sets.any { com.reel.tv.data.ForeignParts.inStep(it, all) } }
                    sets += all
                    if (!fits) continue
                    // Every set is read: one often marks a line that another leaves out.
                    if (found.isNotEmpty()) { extCues = com.reel.tv.data.ForeignParts.merge(extCues, found); extFrom = "Full Subtitles Online" }
                }
                // With all of them read, each is checked against what the others say is in English.
                extCues = withContext(Dispatchers.Default) {
                    val longest = sets.maxOfOrNull { it.size } ?: 0
                    val (short, full) = sets.partition { com.reel.tv.data.ForeignParts.onlyForeign(it, longest) }
                    val same = com.reel.tv.data.ForeignParts.agreeing(full)
                    sets.clear(); sets.addAll(same)
                    special = (listOf(made) + shorts + short.map { com.reel.tv.data.ForeignParts.whole(it) })
                        .filter { it.isNotEmpty() && !com.reel.tv.data.ForeignParts.outOfStep(it, same) }
                        .fold(emptyList()) { a, s -> com.reel.tv.data.ForeignParts.merge(a, s) }
                    // A file made for just the foreign parts knows better than any guess: only lines marked as foreign are added to it.
                    val spoken = sets.flatMap { com.reel.tv.data.ForeignParts.englishAt(it) }
                    val named = sets.flatMap { com.reel.tv.data.ForeignParts.languages(it) }.toSet()
                    sets.fold(special) { a, s -> com.reel.tv.data.ForeignParts.merge(a, com.reel.tv.data.ForeignParts.from(s, spoken, guess = special.isEmpty(), labelled = named)) }
                }
                val joined = withContext(Dispatchers.Default) { com.reel.tv.data.ForeignParts.across(sets) }
                if (joined.isNotEmpty()) { extCues = com.reel.tv.data.ForeignParts.merge(extCues, joined); extFrom = "Full Subtitles Online" }
                // Then the moments covered by foreign-parts subtitles in other languages, which are far more common.
                if (sets.isNotEmpty()) {
                    val times = withContext(Dispatchers.IO) { runCatching { com.reel.tv.data.OpenSubs.foreignTimes(r.imdbId, r.season, r.episode) }.getOrNull() }.orEmpty()
                    val more = withContext(Dispatchers.Default) { com.reel.tv.data.ForeignParts.at(times, sets) }
                    if (more.isNotEmpty()) { extCues = com.reel.tv.data.ForeignParts.merge(extCues, more); extFrom = "Full Subtitles Online" }
                }
                if (special.isNotEmpty() && extCues.isNotEmpty()) extFrom = "A Foreign Parts File And Full Subtitles Online"
                extLooking = false
                if (sets.isNotEmpty()) { foreignDone[doneKey] = extCues to extFrom; while (foreignDone.size > 12) foreignDone.remove(foreignDone.keys.first()) }
            }
            while (isActive) {
                if (onlineUrl != null) { delay(300); continue }
                val show = subChoice == SubChoice.FORCED
                val pos = player.currentPosition - subOffsetMs
                // What's in the file fits it exactly, so it always comes first; anything found online only fills in
                // moments the file says nothing about, and never repeats a line it has just shown.
                val own = if (show && foreignReader.found) quietLine else null
                if (own != null) noteShown(own)
                val now = SystemClock.elapsedRealtime()
                val cue = if (show && own == null && !fileShowing) extCues.firstOrNull { pos >= it.startMs && pos <= it.endMs }
                    ?.takeIf { c -> fromFile.isEmpty() || (now - fromFile.last().second > 1_200 && fromFile.none { it.first == plainWords(c.text) && now - it.second < 15_000 }) } else null
                val due = own ?: cue?.text
                val clear = notInPicture(due, own != null, cue?.startMs)
                showOwnLine(due?.takeIf { clear }?.let { com.reel.tv.data.LineWrap.wrap(it) }, cue?.italic == true)
                delay(120)
            }
        }
    }

    // ---- Translations drawn into the picture itself: a line that's already there isn't put up a second time.
    private var inPicture = com.reel.tv.data.InPicture()
    private var dueNow: Long? = null       // the online line that's due
    private var spokeForIt = false         // the file's own subtitles had words while it was
    private var fileSpoke = 0              // subtitles read from the file so far: a few show they really work
    private var fileHasWords = false       // what the file's own say this moment
    private var fileOnlyLabels = false     // "[speaking Russian]" and nothing more
    private var fileSpokeAt = 0L

    private fun pictureKey() = req?.let { "inpicture:${it.title.type}:${it.title.tmdbId}" }
    /** Chosen in the subtitles panel for this title, or else worked out. */
    private fun alreadyInPicture(): Boolean = when (pictureKey()?.let { Prefs.lookup(it) }) { "1" -> true; "0" -> false; else -> forcedOption() == null && inPicture.yes }

    /** May this foreign line go up? Asked over and over while it's due; never makes it wait. */
    private fun notInPicture(line: String?, fromTheFile: Boolean, id: Long?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val reading = quietSubs && fileSpoke >= 5
        if (id != dueNow) {
            if (dueNow != null && reading && player.isPlaying) {
                val was = inPicture.yes
                inPicture.line(spokeForIt)
                // Remembered for the rest of the show, unless it's been set by hand.
                if (inPicture.yes != was) pictureKey()?.let { k -> if (Prefs.lookup(k) !in setOf("0", "1")) Prefs.storeLookup(k, if (inPicture.yes) "auto" else "") }
            }
            dueNow = id
            spokeForIt = now - fileSpokeAt < 700
        }
        if (fileHasWords) spokeForIt = true
        if (line == null) return true
        if (alreadyInPicture()) return false
        // The file's own say what language it is and leave it at that, here and now.
        return fromTheFile || !(reading && fileOnlyLabels && !spokeForIt && pictureKey()?.let { Prefs.lookup(it) } != "0")
    }

    /** The file's full subtitles are switched on but not shown: they're being read for foreign lines only. */
    private var quietSubs = false
    /** The file's own subtitles are on screen this moment, and the last few lines they showed (and when). */
    private var fileShowing = false
    private val fromFile = ArrayDeque<Pair<String, Long>>()
    private fun plainWords(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun noteShown(s: String) {
        val p = plainWords(s)
        if (fromFile.lastOrNull()?.first == p) fromFile.removeLast()
        fromFile.addLast(p to SystemClock.elapsedRealtime())
        while (fromFile.size > 8) fromFile.removeFirst()
    }
    private var quietLine: String? = null
    private var foreignReader = com.reel.tv.data.ForeignParts.Reader()
    private var extFrom = ""

    private fun setQuiet(on: Boolean) {
        quietSubs = on
        fileShowing = false; fromFile.clear()
        quietLine = null; fileHasWords = false; fileOnlyLabels = false
        foreignReader = com.reel.tv.data.ForeignParts.Reader()
        if (on) fileSubs?.setCues(emptyList())
    }

    /** Back to subtitles for the foreign parts only (picked from the panel). */
    private fun chooseForeignParts() {
        stopOnline()
        subChoice = SubChoice.FORCED
        subAppliedFor = null
        extFor = null
        reapplySubtitleChoice()
        maybeLoadForeignParts()
    }

    private fun foreignFrom(): String = when {
        alreadyInPicture() -> "Already In The Picture, So Not Shown Twice"
        forcedOption() != null -> if (extCues.isNotEmpty()) "In This File, Gaps Filled From $extFrom" else "In This File"
        foreignReader.found -> "Picked Out Of This File's Subtitles"
        extCues.isNotEmpty() -> "From $extFrom"
        quietSubs -> "Watching This File's Subtitles For Them"
        extUntranslated -> "The Subtitles Say It's Foreign But Don't Translate It"
        extLooking -> "Still Looking"
        extChecked > 0 -> "Checked $extChecked Online, None Mark Foreign Speech"
        else -> "No English Subtitles Found For This One"
    }

    private var extChecked = 0
    private var extUntranslated = false
    private var extLooking = false


    private val onlineRead = LinkedHashMap<String, List<com.reel.tv.data.OpenSubs.Cue>>()

    private suspend fun onlineCues(url: String): List<com.reel.tv.data.OpenSubs.Cue> = onlineRead[url] ?: withContext(Dispatchers.IO) {
        runCatching { com.reel.tv.data.OpenSubs.parseSrt(com.reel.tv.data.Http.getText(url)) }.getOrDefault(emptyList())
    }.also { if (it.isNotEmpty()) { onlineRead[url] = it; while (onlineRead.size > 10) onlineRead.remove(onlineRead.keys.first()) } }

    private fun applySub(o: SubOption) {
        setQuiet(false)
        stopOnline()
        val b = player.trackSelectionParameters.buildUpon()
        if (o.group == null) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT)
        } else {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.trackIndex))
        }
        player.trackSelectionParameters = b.build()
        o.url?.let { startOnline(it) }
        subChoice = when { o.url != null -> SubChoice.ENGLISH; o.group == null -> SubChoice.OFF; o.forced -> SubChoice.FORCED; o.sdh -> SubChoice.SDH; else -> SubChoice.ENGLISH }
        subAppliedFor = player.currentMediaItem?.localConfiguration?.uri?.toString()
    }

    /** Keeps English / English SDH on when the next episode or a fallback source starts. */
    private fun reapplySubtitleChoice() {
        if (subChoice == SubChoice.OFF) return
        val key = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        if (key == subAppliedFor) return
        stopOnline()
        if (subChoice == SubChoice.FORCED) {
            // Automatic: subtitles only for the non-English parts, when the file has them.
            forcedOption()?.let { applySub(it); return }
            subAppliedFor = key
            val full = subtitleOptions().filter { it.group != null && !it.forced && !it.label.contains("OpenSubtitles") }
                .let { l -> l.firstOrNull { it.sdh } ?: l.firstOrNull() }
            setQuiet(full != null)
            val b = player.trackSelectionParameters.buildUpon()
            if (full?.group != null) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(full.group.mediaTrackGroup, full.trackIndex))
            else b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT)
            player.trackSelectionParameters = b.build()
            return
        }
        onlinePicked = false
        val opts = subtitleOptions().filter { (it.group != null || it.url != null) && !it.forced }
        if (opts.isEmpty()) return
        val pick = opts.firstOrNull { it.sdh == (subChoice == SubChoice.SDH) } ?: opts.first()
        val keep = subChoice
        applySub(pick)
        subChoice = keep
    }

    // ---------------------------------------------------------------- skip / up next / progress

    private fun loadExtras() {
        val r = req ?: return
        val gen = ++generation
        autoSkipped.clear()
        fractionSeekDone = false
        openedAt = Library.resumePosition(r.title, r.season, r.episode)
        pausesNet = 0; pausesTv = 0; longestPause = 0L; pauseAt = 0L
        segments = emptyList()
        nextEp = null
        upNextDismissed = false
        upNextShownAt = 0L
        lifecycleScope.launch {
            val segs = runCatching { Segments.fetch(r.title, r.imdbId, r.season, r.episode) }.getOrDefault(emptyList())
            if (gen == generation) segments = segs
        }
        if (r.season != null && r.episode != null) {
            lifecycleScope.launch {
                val n = runCatching { Tmdb.nextEpisode(r.title.tmdbId, r.season, r.episode, early = false) }.getOrNull()
                if (gen == generation) nextEp = n
                if (n != null) return@launch
                // By its date there isn't one yet; it may be out all the same. Looked into once this one is playing well.
                delay(20_000)
                val e = runCatching { Tmdb.nextEpisode(r.title.tmdbId, r.season, r.episode) }.getOrNull()
                if (gen == generation) nextEp = e
            }
        }
        subCreditsMs = null
        nextPrefetched = false
        if (r.isEpisode && r.subs.isNotEmpty()) {
            lifecycleScope.launch {
                val t = withContext(Dispatchers.IO) { r.subs.take(2).firstNotNullOfOrNull { lastDialogueMs(it.url) } }
                if (gen == generation) subCreditsMs = t?.plus(4_000)
            }
        }
        // What shows when you pause for a moment: the title's logo, rating, genres, age rating and the episode's plot.
        pausedInfo = null
        lifecycleScope.launch {
            val d = runCatching { Tmdb.details(r.title.tmdbId, r.title.type) }.getOrNull()
            val ep = if (r.season != null && r.episode != null)
                runCatching { Tmdb.season(r.title.tmdbId, r.season) }.getOrNull()?.firstOrNull { it.number == r.episode } else null
            if (gen != generation) return@launch
            pausedInfo = PausedInfo(
                logo = d?.logo?.let { Tmdb.img(it, "w500") },
                name = r.title.name,
                rating = (r.title.rating * 10).toInt().takeIf { it > 0 },
                genres = d?.genres.orEmpty().take(2),
                cert = d?.certification,
                code = if (r.isEpisode) "S${r.season}:E${r.episode}" else r.title.year,
                episodeName = if (r.isEpisode) (ep?.name ?: r.episodeName) else null,
                overview = (if (r.isEpisode) ep?.overview else null)?.ifBlank { null } ?: r.title.overview,
            )
            refreshHud()
        }
    }

    /**
     * Credits guess from the subtitles: when the last line of dialogue ends (credit lines, subtitle-site adverts and
     * song-only lines ignored). Used for the Next Episode pop-up when there's no proper credits timing.
     */
    private var subCreditsMs: Long? = null
    /** Links for the next episode are looked up in the last 8 minutes, so Next Episode starts in a second or two. */
    private var nextPrefetched = false
    private val subAd = Regex("(?i)opensubtitles|subtitles? (by|ripped|synced|corrected)|synced (and|&) corrected|sync(ed)? by|www\\.|https?:|addic7ed|subscene|podnapisi|transcript|caption(s|ing) by|advertise your product")
    private fun lastDialogueMs(url: String): Long? = runCatching {
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", com.reel.tv.data.Http.UA).build()
        val text = com.reel.tv.data.Http.client.newCall(req).execute().use { it.body?.string() } ?: return null
        val time = Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{3})""")
        var last = -1L
        val blocks = text.replace("\r", "").split(Regex("\n\\s*\n"))
        for (b in blocks) {
            val m = time.find(b) ?: continue
            val body = b.substring(m.range.last + 1).trim()
            if (body.isEmpty() || subAd.containsMatchIn(body)) continue
            val letters = body.replace(Regex("<[^>]+>"), "").filter { it.isLetter() }
            if (letters.isEmpty() || body.trim().startsWith("♪") && body.trim().endsWith("♪")) continue
            val g = m.groupValues
            val end = ((g[5].toLong() * 60 + g[6].toLong()) * 60 + g[7].toLong()) * 1000 + g[8].toLong()
            if (end > last) last = end
        }
        last.takeIf { it > 0 }
    }.getOrNull()

    private fun tick() {
        if (released) return
        val r = req ?: run { if (trailerName != null && hud.value.visible) refreshHud(); return }
        if (switching) return
        val dur = player.duration
        val pos = player.currentPosition
        if (dur == C.TIME_UNSET || dur <= 0) return
        if (playedOnThisSource) lastPos = pos

        readySkip(pos, dur)
        val skippable = segments.firstOrNull {
            it.kind != SegmentKind.CREDITS && pos >= it.startMs && pos < (it.endMs ?: (it.startMs + 90_000)) - 1_000
        }
        val credits = segments.firstOrNull { it.kind == SegmentKind.CREDITS }
        val creditsSkip = if (!r.isEpisode && credits != null && pos >= credits.startMs && pos < dur - 5_000) credits else null

        var upNext: UpNext? = null
        val n = nextEp
        // The next episode's links are looked up in the last 8 minutes, and the very link it will use is made ready.
        if (n != null && !nextPrefetched && r.isEpisode && dur - pos < 8 * 60_000) {
            nextPrefetched = true
            lifecycleScope.launch {
                runCatching { Debrid.prewarm(sameRelease(Launcher.get(r.title, n.season, n.number).sources).firstOrNull(), n.season, n.number) }
            }
        }
        if (r.isEpisode && Prefs.autoplayNext && n != null && !upNextDismissed) {
            // Proper credits timing if it's known; otherwise the last 30 seconds.
            val trigger = credits?.startMs?.takeIf { it < dur } ?: (dur - 30_000)
            if (pos >= trigger) {
                if (!player.isPlaying) {
                    upNextShownAt = 0L
                } else {
                    if (upNextShownAt == 0L) upNextShownAt = SystemClock.elapsedRealtime()
                    val left = UP_NEXT_SECONDS - ((SystemClock.elapsedRealtime() - upNextShownAt) / 1000).toInt()
                    if (left <= 0) { playNext(); return }
                    upNext = UpNext("S${n.season}:E${n.number}", n.name, n.still, left)
                }
            } else upNextShownAt = 0L
        }

        if (skippable != null && Prefs.autoSkipIntro && skippable.startMs !in autoSkipped) {
            autoSkipped += skippable.startMs
            skipTo(skippable.endMs ?: (pos + 85_000))
            flash("Skipped ${if (skippable.kind == SegmentKind.RECAP) "Recap" else "Intro"}")
            return
        }

        val cur = overlay.value
        val newSkip = if (upNext == null) skippable ?: creditsSkip else null
        if (cur.skip != newSkip || cur.upNext != upNext) overlay.value = cur.copy(skip = newSkip, upNext = upNext)

        if (SystemClock.elapsedRealtime() - lastSave > 10_000) saveProgress()
        if (hud.value.visible) refreshHud()
    }

    private fun progressPercent(): Double {
        val dur = player.duration
        return if (dur > 0 && dur != C.TIME_UNSET) player.currentPosition * 100.0 / dur else 0.0
    }

    /** Tells Trakt what you're watching: start / pause / stop (stop at ≥80% marks it watched). */
    /**
     * When something counts as watched: the moment its credits start (when we know them), otherwise at 90%.
     * One rule for the app, Continue Watching and Trakt.
     */
    private fun watchedPoint(dur: Long): Long {
        val credits = segments.firstOrNull { it.kind == SegmentKind.CREDITS }?.startMs?.takeIf { it in (dur / 2) until dur }
        return credits ?: (dur * 0.90).toLong()
    }

    private fun reachedWatched(): Boolean {
        val dur = player.duration
        return dur > 0 && dur != C.TIME_UNSET && player.currentPosition >= watchedPoint(dur)
    }

    private fun scrobble(action: String, percent: Double = progressPercent(), finished: Boolean = false) {
        val r = req ?: return
        when (action) {
            "start" -> scrobbling = true
            "stop" -> { if (!scrobbling) return; scrobbling = false }
        }
        // Trakt treats a stop at 80%+ as watched. Keep it in step with our rule: past the watched point → watched;
        // before it → just a saved place, even if that's over 80%.
        // Moving on to the next episode (or skipping the credits) counts as finished, wherever you were.
        val pct = if (action == "stop") { if (finished || reachedWatched()) maxOf(percent, 95.0) else minOf(percent, 79.0) } else percent
        Trakt.scrobble(action, r.title, r.season, r.episode, pct)
    }

    private fun saveProgress(ended: Boolean = false) {
        val r = req ?: return
        val dur = player.duration
        if (dur == C.TIME_UNSET || dur <= 0) return
        // Past the credits (or 90%) counts as finished.
        val pos = if (ended || player.currentPosition >= watchedPoint(dur)) dur else player.currentPosition
        val n = nextEp
        Library.saveProgress(r.title, r.season, r.episode, r.episodeName, pos, dur, n?.let { Triple(it.season, it.number, it.name) })
        lastSave = SystemClock.elapsedRealtime()
        if (playedOnThisSource && !ended) r.sources.getOrNull(sourceIndex)?.let { com.reel.tv.data.LastLink.save(r.title, r.season, r.episode, r.imdbId, it) }
    }

    private fun onEnded() {
        val r = req ?: return
        saveProgress(ended = true)
        scrobble("stop", 100.0, finished = true)
        // Next Episode turned down (Back on the pop-up): the episode plays out, then back to where you were.
        if (r.isEpisode && Prefs.autoplayNext && nextEp != null && !upNextDismissed) playNext() else finish()
    }

    /** The end of the intro this link's video has been fetched for. */
    private var skipReady: Pair<String, Long>? = null

    /**
     * As an intro or recap comes up, the few seconds of video after it are fetched, so skipping doesn't have to go
     * back to the server and wait for them.
     */
    private fun readySkip(pos: Long, dur: Long) {
        val seg = segments.firstOrNull { it.kind != SegmentKind.CREDITS && it.endMs != null && pos >= it.startMs - 15_000 && pos < it.endMs - 2_000 } ?: return
        val end = seg.endMs ?: return
        val url = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        if (skipReady == url to end || !player.isPlaying || end >= dur) return
        if (player.bufferedPosition > end + 3_000) return // already in hand
        if (player.totalBufferedDuration < 5_000) return // what you're watching comes first
        val at = SeekIndex.position(url, end) ?: return
        skipReady = url to end
        val size = req?.sources?.getOrNull(sourceIndex)?.sizeBytes ?: 0L
        val bytes = (if (size > 0) size * 4_000 / dur else 8_000_000L).coerceIn(3_000_000L, 14_000_000L).toInt()
        lifecycleScope.launch(Dispatchers.IO) { FilePrefetch.fetchSpot(url, at, bytes) }
    }

    /** Lands on a full picture right by [ms] when there is one: an exact spot has to be worked up to, frame by frame. */
    private fun skipTo(ms: Long) {
        val url = player.currentMediaItem?.localConfiguration?.uri?.toString()
        val land = url?.let { SeekIndex.landing(it, ms) } ?: run { jumpTo(ms); return }
        quietAt = SystemClock.elapsedRealtime()
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        player.seekTo(land.timeUs / 1000)
    }

    private fun doSkip(seg: Segment) {
        when (seg.kind) {
            SegmentKind.CREDITS -> { saveProgress(ended = true); scrobble("stop", maxOf(progressPercent(), 95.0), finished = true); finish() }
            else -> skipTo(seg.endMs ?: (player.currentPosition + 85_000))
        }
        overlay.value = overlay.value.copy(skip = null)
    }

    /** Keeps the same release group/quality across a binge when possible. */
    private fun sameRelease(l: List<Source>): List<Source> {
        val bg = req?.sources?.getOrNull(sourceIndex)?.bingeGroup ?: return l
        return l.sortedByDescending { it.bingeGroup == bg }
    }

    private fun playNext() {
        val n = nextEp ?: return
        playEpisode(n.season, n.number, n.name, finished = true)
    }

    /** Picked from the Episodes panel. */
    private fun switchEpisode(season: Int, number: Int, name: String) {
        hud.value = hud.value.copy(panel = null, zone = HudZone.HIDDEN)
        playEpisode(season, number, name, finished = false)
    }

    private fun playEpisode(season: Int, number: Int, name: String, finished: Boolean) {
        val r = req ?: return
        val n = Episode(season, number, name, "", null, null, null)
        if (switching) return
        switching = true
        if (finished) {
            saveProgress(ended = true)
            scrobble("stop", maxOf(progressPercent(), 95.0), finished = true)
        } else {
            saveProgress()
            scrobble("stop")
        }
        player.stop()
        overlay.value = OverlayState(status = "${r.title.name}\nS${n.season}:E${n.number} · ${n.name}")
        lifecycleScope.launch {
            try {
                // Already looked up in the last minutes of this episode, so this is normally instant.
                val found = Launcher.get(r.title, n.season, n.number)
                val ordered = sameRelease(found.sources)
                // This episode's own place: the last one's (as a share of its length) used to be carried over to it.
                val at = Library.resumePosition(r.title, n.season, n.number)
                req = r.copy(
                    season = n.season, episode = n.number, episodeName = n.name,
                    sources = ordered.take(60), startIndex = 0, subs = found.subs, resumeMs = at,
                    resumeFraction = if (at > 0) 0f else Library.resumeFraction(r.title, n.season, n.number), fill = false,
                )
                attempts = 0
                loadExtras()
                switching = false
                playSource(0, at)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                switching = false
                setStatus(null)
                flash("Next Episode: ${e.message}")
                delay(4000)
                finish()
            }
        }
    }

    // ---------------------------------------------------------------- display mode

    /** Switch the TV to a refresh rate that's a clean multiple of the film's frame rate (no 24p judder). */
    private fun matchFrameRate(fps: Float) {
        if (!Prefs.matchFrameRate || fps <= 1f || fpsMatched) return
        fpsMatched = true
        runCatching {
            @Suppress("DEPRECATION")
            val display = windowManager.defaultDisplay
            val cur = display.mode
            val best = display.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .filter { m ->
                    val k = (m.refreshRate / fps).roundToInt()
                    k in 1..2 && abs(m.refreshRate - k * fps) < 0.06f
                }
                .maxByOrNull { it.refreshRate }
            if (best != null && best.modeId != cur.modeId) {
                com.reel.tv.Perf.step("refresh-rate switch")
                window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
            }
        }
    }

    // ---------------------------------------------------------------- trailer mode

    private var trailerName: String? = null
    private var trailerStreams: Trailers.Streams? = null
    /** 3 = the best there is (4K HDR, or 4K), 2 = 4K without the HDR, 1 = 1080p, 0 = the light one. */
    private var trailerLevel = 1
    private var trailerPlayed = false
    private var trailerStops = 0

    /** The next picture down, from the same place ([slow]: straight past 4K). False if there isn't one. */
    private fun trailerDown(slow: Boolean = false): Boolean {
        val st = trailerStreams ?: return false
        val source = when {
            trailerLevel == 3 && !slow && st.fullSdr != null -> { trailerLevel = 2; TrailerMedia.big(st, hdr = false) ?: return false }
            trailerLevel >= 2 -> { trailerLevel = 1; TrailerMedia.source(st, withAudio = true) }
            trailerLevel == 1 && st.light != null && st.light != st.video -> { trailerLevel = 0; TrailerMedia.source(st.forHome(), withAudio = true) }
            else -> return false
        }
        val at = player.currentPosition.coerceAtLeast(0)
        player.setMediaSource(source, at)
        player.prepare()
        player.playWhenReady = true
        return true
    }

    private var trailerKey = ""
    private var trailerSharp = true             // false once 4K has proved too slow here
    private val trailerAvoid = mutableSetOf<String>()
    private val trailerRenewed = mutableSetOf<String>()
    private var trailerWatch: Job? = null
    private var trailerNexts = 0

    private fun startTrailer(key: String, name: String) {
        trailerName = name
        trailerKey = key
        setStatus("$name\nTrailer")
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) { setStatus(null); trailerPlayed = true }
                // 4K that can't keep up isn't worth it.
                if (state == Player.STATE_BUFFERING && trailerPlayed && trailerLevel >= 2 && SystemClock.elapsedRealtime() - quietAt > 4_000 && ++trailerStops >= 2)
                    playerView.post { if (!released && trailerLevel >= 2) { trailerSharp = false; trailerDown(slow = true) } }
                if (state == Player.STATE_ENDED) finish()
            }
            override fun onPlayerError(error: PlaybackException) {
                // The next picture down, then new links, then the title's other trailers.
                if (trailerDown()) { watchTrailerStart(); return }
                val code = generateSequence(error as Throwable?) { it.cause }.take(8)
                    .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                nextTrailer(
                    when {
                        code != null -> "YouTube Refused The Video ($code)"
                        error.errorCode in 2000..2999 -> "The Connection To YouTube Dropped"
                        else -> "This TV Couldn't Play It"
                    }, renew = error.errorCode in 2000..2999,
                )
            }
        })
        lifecycleScope.launch { Trailers.resolve(key)?.let { playTrailer(it) } ?: noTrailer(Trailers.whyNot) }
    }

    private fun playTrailer(st: Trailers.Streams, at: Long = 0L) {
        if (released) return
        trailerStreams = st
        trailerPlayed = false; trailerStops = 0
        val big = if (trailerSharp) TrailerMedia.big(st) else null
        trailerLevel = if (big != null) 3 else 1
        player.setMediaSource(big ?: TrailerMedia.source(st, withAudio = true), at)
        player.prepare()
        player.playWhenReady = true
        watchTrailerStart()
    }

    /** Never a long wait for any one of them: 4 seconds for 4K, 8 for the rest. */
    private fun watchTrailerStart() {
        trailerWatch?.cancel()
        if (trailerPlayed) return
        trailerWatch = lifecycleScope.launch {
            while (!released && !trailerPlayed) {
                delay(if (trailerLevel >= 2) 4_000 else 8_000)
                if (released || trailerPlayed) return@launch
                if (trailerLevel >= 2) trailerSharp = false
                if (!trailerDown(slow = true)) { nextTrailer("YouTube Was Too Slow", renew = false); return@launch }
            }
        }
    }

    /** Nothing from this lookup plays: the same trailer with new links once ([renew]), then the title's others. */
    private fun nextTrailer(why: String, renew: Boolean) {
        trailerWatch?.cancel()
        val key = trailerStreams?.key ?: trailerKey
        val at = player.currentPosition.coerceAtLeast(0)
        if (++trailerNexts > 3) { noTrailer(why); return }
        val again = renew && trailerRenewed.add(key)
        if (!again) trailerAvoid += key
        Trailers.invalidate(key); Trailers.invalidate(trailerKey)
        lifecycleScope.launch {
            val st = Trailers.resolve(if (again) key else trailerKey, trailerAvoid)
            if (st == null) noTrailer(why) else playTrailer(st, if (st.key == key) at else 0L)
        }
    }

    private fun noTrailer(why: String?) {
        if (released) return
        player.stop()
        setStatus(null)
        flash(listOfNotNull("Trailer Unavailable", why).joinToString("\n"))
        lifecycleScope.launch { delay(3500); finish() }
    }

    // ---------------------------------------------------------------- controls (PlayerHud)

    private fun hudButtons(): List<HudButton> {
        val r = req
        val audio = currentAudioLabel()
        return buildList {
            add(HudButton("subs", "Subtitles", SubtitlesIcon))
            add(HudButton("audio", audio ?: "Audio", MusicIcon))
            if (r?.isEpisode == true) add(HudButton("episodes", "Episodes", EpisodesIcon))
            add(HudButton("links", null, LinkIcon))
            add(HudButton("options", null, Icons.Default.Settings))
        }
    }

    /** Title, badges (4K · HDR10 · 5.4 GB · Premiumize), position, clock. */
    private fun refreshHud() {
        val r = req ?: run {
            trailerName?.let { name ->
                hud.value = hud.value.copy(
                    title = name, subtitle = listOfNotNull("Trailer", "4K".takeIf { (player.videoFormat?.width ?: 0) >= 3000 },
                        "HDR".takeIf { player.videoFormat?.colorInfo?.colorTransfer.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG } }).joinToString(" · "), buttons = emptyList(), tags = emptyList(), badges = emptyList(), provider = null,
                    playing = player.isPlaying, position = player.currentPosition, duration = player.duration.coerceAtLeast(0),
                    buffered = player.bufferedPosition, clock = System.currentTimeMillis(), info = null, nextLabel = null,
                )
            }
            return
        }
        val src = r.sources.getOrNull(sourceIndex)
        val vf = player.videoFormat
        val res = when {
            (vf?.height ?: 0) >= 1600 || src?.resolution == 2160 -> "4K"
            (vf?.height ?: 0) >= 1000 -> "1080p"
            (vf?.height ?: 0) >= 700 -> "720p"
            src != null && src.resolution > 0 -> "${src.resolution}p"
            else -> null
        }
        val hdr = when {
            vf?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || src?.tags?.contains("DV") == true && vf?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "DOLBY VISION"
            src?.tags?.contains("HDR10+") == true -> "HDR10+"
            vf?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            vf?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        }
        val dur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L
        val bitrate = if (Prefs.showBitrate) {
            val bps = vf?.bitrate?.takeIf { it > 0 }?.toLong()
                ?: if (src != null && src.sizeBytes > 0 && dur > 0) src.sizeBytes * 8 * 1000 / dur else null
            bps?.let { String.format(Locale.UK, "%.1f Mbps", it / 1e6) }
        } else null
        val provider = when {
            Prefs.hideProvider || src == null -> null
            "VOD" in src.tags -> src.addon
            src.cached == true || src.infoHash != null -> Prefs.debridProvider.label
            else -> src.addon
        }
        val n = nextEp
        hud.value = hud.value.copy(
            title = r.title.name,
            subtitle = if (r.isEpisode) "S${r.season}:E${r.episode}" + (r.episodeName?.let { " - $it" } ?: "") else r.title.year,
            badges = emptyList(),
            tags = buildList {
                res?.let { add(HudTag("res", it)) }
                when (hdr) {
                    null -> {}
                    "DOLBY VISION" -> add(HudTag("dolby", "Dolby", "VISION"))
                    else -> add(HudTag("hdr", hdr))
                }
                audioTag()?.let { add(it) }
                src?.sizeText?.ifBlank { null }?.let { add(HudTag("size", it)) }
                bitrate?.let { add(HudTag("plain", it)) }
            },
            info = pausedInfo,
            provider = provider,
            playing = player.isPlaying,
            position = player.currentPosition,
            duration = dur,
            buffered = player.bufferedPosition,
            clock = System.currentTimeMillis(),
            showTimeLeft = Prefs.showTimeLeft,
            // Next Episode only near the end (last 10%, or once the credits/dialogue end is reached): never stuck
            // watching credits waiting for the pop-up.
            nextLabel = nextEp?.takeIf { r.isEpisode && dur > 0 && player.currentPosition >= minOf((dur * 0.9).toLong(),
                segments.firstOrNull { it.kind == SegmentKind.CREDITS }?.startMs ?: Long.MAX_VALUE, subCreditsMs ?: Long.MAX_VALUE) }
                ?.let { "Next Episode" },
            buttons = hudButtons(),
        )
    }

    // What the video is being played with (shown with the meter on whenever the controls open).
    @Volatile private var diagDecoder = "?"
    @Volatile private var diagFormat = "?"
    @Volatile private var decoderInits = 0

    private fun showHud(zone: HudZone = HudZone.SEEK) {
        if (Prefs.perfOverlay) flash("$diagDecoder · $diagFormat · Decoder Starts: $decoderInits", 6000)
        refreshHud()
        hud.value = hud.value.copy(zone = zone, button = hud.value.button.coerceIn(0, (hud.value.buttons.size - 1).coerceAtLeast(0)))
        scheduleHide()
    }

    private fun hideHud() {
        hud.value = hud.value.copy(zone = HudZone.HIDDEN, panel = null, scrubTo = null)
    }

    /** Controls fade after 5 s while playing (never while paused or with a panel open). */
    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = lifecycleScope.launch {
            delay(5_000)
            val h = hud.value
            if (player.isPlaying && h.panel == null && h.scrubTo == null) hideHud()
        }
    }

    /** ◀ ▶ on the seek bar: move a preview marker, jump when you stop pressing. */
    private fun scrub(deltaMs: Long) {
        val dur = player.duration.takeIf { it > 0 } ?: return
        val from = hud.value.scrubTo ?: player.currentPosition
        hud.value = hud.value.copy(scrubTo = (from + deltaMs).coerceIn(0, dur - 1_000))
        scrubJob?.cancel()
        scrubJob = lifecycleScope.launch {
            delay(700)
            commitScrub()
        }
    }

    private fun commitScrub() {
        val to = hud.value.scrubTo ?: return
        scrubJob?.cancel()
        jumpTo(to, scrub = true)
        hud.value = hud.value.copy(scrubTo = null, position = to)
        scheduleHide()
    }

    private fun pressButton(id: String) {
        when (id) {
            "subs" -> openPanel(HudPanel.SUBTITLES)
            "audio" -> openPanel(HudPanel.AUDIO)
            "episodes" -> openPanel(HudPanel.EPISODES)
            "links" -> openPanel(HudPanel.LINKS)
            "options" -> openPanel(HudPanel.OPTIONS)
        }
    }

    // ---- side panels

    private fun openPanel(p: HudPanel, keepIndex: Boolean = false) {
        val items = when (p) {
            HudPanel.SUBTITLES -> subtitleItems()
            HudPanel.AUDIO -> audioItems()
            HudPanel.LINKS -> linkItems()
            HudPanel.OPTIONS -> optionItems()
            HudPanel.EPISODES -> {
                hud.value = hud.value.copy(panel = p, items = emptyList(), panelIndex = 0)
                hideJob?.cancel()
                loadEpisodes(req?.season ?: hud.value.season ?: 1) // always opens on what's playing
                return
            }
        }
        val first = items.indexOfFirst { it.checked && !it.header }.takeIf { it >= 0 } ?: items.indexOfFirst { !it.header }.coerceAtLeast(0)
        val idx = if (keepIndex) hud.value.panelIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)) else first
        hud.value = hud.value.copy(panel = p, items = items, panelIndex = idx)
        hideJob?.cancel()
    }

    private fun refreshPanel() { hud.value.panel?.let { openPanel(it, keepIndex = true) } }

    private fun movePanel(delta: Int) {
        val items = hud.value.items
        if (items.isEmpty()) return
        var i = hud.value.panelIndex
        repeat(items.size) {
            i = (i + delta).coerceIn(0, items.lastIndex)
            if (!items[i].header) { hud.value = hud.value.copy(panelIndex = i); return }
        }
    }

    private fun subtitleItems(): List<PanelItem> {
        subOptions = subtitleOptions()
        val sizes = listOf("Small", "Medium", "Large", "Extra Large")
        fun on(o: SubOption) = if (o.url != null) o.url == onlineUrl else !quietSubs && subChoice != SubChoice.FORCED && o.group?.isTrackSelected(o.trackIndex) == true
        return buildList {
            add(PanelItem("Subtitle Options", "Size: ${sizes[Prefs.subtitleSize.coerceIn(0, 3)]} · press to change", action = {
                Prefs.subtitleSize = (Prefs.subtitleSize + 1) % 4; applySubtitleStyle(); refreshPanel()
            }))
            add(PanelItem("Position", if (Prefs.subtitlesInBar) "In The Black Bar · press to change" else "On The Picture · press to change", action = {
                Prefs.subtitlesInBar = !Prefs.subtitlesInBar; applySubtitleStyle(); refreshPanel()
            }))
            add(PanelItem("Background Box", toggle = Prefs.subtitleBackground, action = {
                Prefs.subtitleBackground = !Prefs.subtitleBackground; applySubtitleStyle(); refreshPanel()
            }))
            val inFile = subOptions.filter { it.group != null && !it.forced && !it.label.contains("OpenSubtitles") }
            val online = subOptions.filter { it.label.contains("OpenSubtitles") }
            add(PanelItem("In This File", header = true))
            add(PanelItem("Foreign Parts Only", sub = foreignFrom(), checked = subChoice == SubChoice.FORCED, action = { chooseForeignParts(); refreshPanel() }))
            if (subChoice == SubChoice.FORCED && forcedOption() == null) add(PanelItem("Already In The Picture", "Turn On If Foreign Lines Appear Twice · Remembered For This Title", toggle = alreadyInPicture(), action = {
                val on = !alreadyInPicture()
                pictureKey()?.let { Prefs.storeLookup(it, if (on) "1" else "0") }; refreshPanel()
            }))
            add(PanelItem("None", checked = subChoice == SubChoice.OFF, action = { applySub(subOptions[0]); refreshPanel() }))
            inFile.forEach { o ->
                add(PanelItem(if (o.sdh) "English - SDH" else "English", tag = null, sub = "SRT", checked = on(o),
                    action = { applySub(o); refreshPanel() }))
            }
            if (online.isNotEmpty()) {
                add(PanelItem("OpenSubtitles · English, most downloaded first", header = true))
                add(PanelItem("Timing: ${fmtOffset()}", "If the words are early or late, nudge them here", header = true))
                add(PanelItem("Show Subtitles Earlier", "−0.5 seconds", action = { nudgeSubs(-500) }))
                add(PanelItem("Show Subtitles Later", "+0.5 seconds", action = { nudgeSubs(500) }))
                online.forEach { o ->
                    add(PanelItem(o.label.substringAfter("· "), sub = "SRT", checked = on(o),
                        action = { onlinePicked = true; applySub(o); refreshPanel() }))
                }
            }
        }
    }

    /** The bottom black bar, as a share of the screen's height (from the frame shape plus bars inside the file). */
    private var barFraction = 0f

    /**
     * Works out the black bars: those from the picture's shape (a 2.39:1 film on a 16:9 screen), and those inside
     * the file itself, read off a tiny copy of the picture now and then. Dark scenes can look like bars, so the
     * smallest of the recent readings is used, and only once two readings agree.
     */
    private fun watchBars() {
        lifecycleScope.launch {
            delay(500)
            while (isActive) {
                val shapeBar = runCatching {
                    val vs = player.videoSize
                    if (vs.width == 0 || vs.height == 0) 0f
                    else {
                        val va = vs.width * vs.pixelWidthHeightRatio / vs.height
                        val w = playerView.width.toFloat(); val h = playerView.height.toFloat()
                        if (w <= 0 || h <= 0 || va <= w / h) 0f else ((h - w / va) / 2f) / h
                    }
                }.getOrDefault(0f)
                val total = shapeBar
                if (kotlin.math.abs(total - barFraction) > 0.01f) { barFraction = total; applySubtitleStyle() }
                delay(1_000)
            }
        }
    }

    private fun applySubtitleStyle() {
        listOfNotNull(fileSubs, ownSubs).forEach { styleSubtitles(it) }
    }

    /**
     * Two lines sit a little lower than one, so both are in the middle of a widescreen film's bottom bar and the top
     * line stays off the picture.
     */
    private fun lower(sv: androidx.media3.ui.SubtitleView) = if ((if (sv === ownSubs) ownLines else fileLines) > 1) 0.022f else 0f
    private var ownLines = 1
    private var fileLines = 1

    private var ownSubs: androidx.media3.ui.SubtitleView? = null
    /** Subtitles from inside the file. */
    private var fileSubs: androidx.media3.ui.SubtitleView? = null

    private fun wrapped(c: androidx.media3.common.text.Cue): androidx.media3.common.text.Cue {
        var text = c.text ?: return c // a picture
        com.reel.tv.data.TextFix.slips(text).takeIf { it.isNotEmpty() }?.let { l ->
            text = android.text.SpannableStringBuilder(text).apply { l.asReversed().forEach { replace(it.start, it.end, it.was) } }
        }
        if (c.line != androidx.media3.common.text.Cue.DIMEN_UNSET) return c.buildUpon().setText(text).build() // placed on purpose (a sign, say)
        val w = com.reel.tv.data.LineWrap.wrap(text.toString())
        if (w == text.toString()) return if (text === c.text) c else c.buildUpon().setText(text).build()
        val s = android.text.SpannableStringBuilder(text)
        for (i in w.indices) if (w[i] != s[i]) s.replace(i, i + 1, w[i].toString())
        return c.buildUpon().setText(s).build()
    }

    /** The middle of the seek bar, from the top of the screen (0 until it's been on once). */
    private var barY = 0f
    private var ownPad = 0f
    private var filePad = 0f

    /** While the controls are up, subtitles sit just above the seek bar instead of behind it. 0 ms: straight there. */
    private fun liftSubtitles(ms: Long) {
        val dp = resources.displayMetrics.density
        listOfNotNull(fileSubs, ownSubs).forEach { sv ->
            val tall = sv.height
            val to = if (!hud.value.visible || tall == 0) 0f else {
                val bar = if (barY > 0f) barY else tall - 78 * dp
                val text = tall * (1f - (if (sv === ownSubs) ownPad else filePad)) // where the writing ends now
                -(text - (bar - 15 * dp)).coerceAtLeast(0f)
            }
            sv.animate().cancel()
            if (ms <= 0L) sv.translationY = to
            else if (sv.translationY != to) sv.animate().translationY(to).setDuration(ms).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    private var ownLine: String? = null

    /** Puts a line of our own up (or takes it down), looking exactly like any other subtitle. */
    private fun showOwnLine(text: String?, italic: Boolean = false) {
        val line: CharSequence? = if (text != null && italic) android.text.SpannableString(text).apply {
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.ITALIC), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else text
        if (text == ownLine) return
        ownLine = text
        val lines = text?.count { it == '\n' }?.plus(1) ?: ownLines
        if (lines != ownLines) { ownLines = lines; ownSubs?.let { styleSubtitles(it) } }
        ownSubs?.setCues(if (line == null) emptyList() else listOf(androidx.media3.common.text.Cue.Builder().setText(line).build()))
    }

    private fun pad(sv: androidx.media3.ui.SubtitleView, fraction: Float) {
        val was = if (sv === ownSubs) ownPad else filePad
        if (sv === ownSubs) ownPad = fraction else filePad = fraction
        sv.setBottomPaddingFraction(fraction)
        if (was != fraction && hud.value.visible) liftSubtitles(0)
    }

    private fun styleSubtitles(sv: androidx.media3.ui.SubtitleView) {
        // Streaming-service look: clean white medium-weight text (Jost, an open-licence font in the Futura style),
        // a soft shadow, a little smaller than Android's default and sitting low in the picture.
        val scale = listOf(0.7f, 0.85f, 1.05f, 1.3f)[Prefs.subtitleSize.coerceIn(0, 3)]
        val normal = 0.038f * scale / 0.85f
        val bar = barFraction
        if (Prefs.subtitlesInBar && (bar == 0f || bar >= 0.11f)) {
            // In the bottom bar of a widescreen film. Bars that are part of the file can't be seen from here, so this is
            // where a 2.39:1 film's bar would be.
            sv.setFractionalTextSize(if (bar >= 0.14f) minOf(normal, bar * 0.40f) else normal)
            pad(sv, ((if (bar >= 0.14f) bar * 0.2f else 0.022f) - lower(sv)).coerceAtLeast(0f))
        } else {
            // On the picture, just above the bar: the same place whatever the film's shape, never half in and half out.
            // With bars that are part of the file (which can't be seen from here), above the deepest usual one.
            // The tails of "p" and "y" end about 0.6% of the screen above this, so they clear the edge by just under 1%.
            sv.setFractionalTextSize(normal)
            pad(sv, ((if (bar > 0f) bar else 0.128f) + 0.003f).coerceAtLeast(0.04f))
        }
        val face = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, com.reel.tv.R.font.subtitle_jost_medium) }.getOrNull()
        sv.setStyle(
            CaptionStyleCompat(
                android.graphics.Color.WHITE,
                if (Prefs.subtitleBackground) android.graphics.Color.argb(150, 0, 0, 0) else android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                android.graphics.Color.argb(200, 0, 0, 0),
                face,
            )
        )
    }

    /** The audio format as a tag like DebridStream's: "Dolby" with DIGITAL+ / ATMOS / TRUEHD under it, or DTS. */
    private fun audioTag(): HudTag? {
        val f = player.audioFormat ?: return null
        val m = f.sampleMimeType ?: return null
        return when {
            m == MimeTypes.AUDIO_E_AC3_JOC || f.codecs?.contains("ec+3") == true -> HudTag("dolby", "Dolby", "ATMOS")
            m == MimeTypes.AUDIO_E_AC3 -> HudTag("dolby", "Dolby", "DIGITAL+")
            m == MimeTypes.AUDIO_AC3 -> HudTag("dolby", "Dolby", "DIGITAL")
            m == MimeTypes.AUDIO_TRUEHD -> HudTag("dolby", "Dolby", if (req?.sources?.getOrNull(sourceIndex)?.tags?.any { it.contains("Atmos", true) } == true) "ATMOS" else "TRUEHD")
            m == MimeTypes.AUDIO_DTS_X -> HudTag("hdr", "DTS:X")
            m == MimeTypes.AUDIO_DTS_HD -> HudTag("hdr", "DTS-HD")
            m == MimeTypes.AUDIO_DTS -> HudTag("hdr", "DTS")
            else -> null
        }
    }

    private fun codecName(f: androidx.media3.common.Format): String {
        val m = f.sampleMimeType ?: ""
        val base = when {
            m == MimeTypes.AUDIO_E_AC3_JOC || f.codecs?.contains("ec+3") == true -> "Dolby Digital+ Atmos"
            m == MimeTypes.AUDIO_E_AC3 -> "Dolby Digital+"
            m == MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            m == MimeTypes.AUDIO_TRUEHD -> "TrueHD"
            m == MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            m == MimeTypes.AUDIO_DTS_X -> "DTS:X"
            m == MimeTypes.AUDIO_DTS -> "DTS"
            m == MimeTypes.AUDIO_AAC -> "AAC"
            m == MimeTypes.AUDIO_OPUS -> "Opus"
            m == MimeTypes.AUDIO_FLAC -> "FLAC"
            else -> m.substringAfter('/').uppercase()
        }
        val ch = when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> if (f.channelCount > 0) "${f.channelCount}ch" else "" }
        return listOf(base, ch).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun langName(code: String?): String =
        code?.let { runCatching { Locale(it).displayLanguage }.getOrNull()?.ifBlank { null } } ?: "Unknown"

    private fun currentAudioLabel(): String? {
        val g = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        val i = (0 until g.length).firstOrNull { g.isTrackSelected(it) } ?: return null
        val f = g.getTrackFormat(i)
        val ch = when (f.channelCount) { 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "" }
        return "${langName(f.language)} $ch".trim()
    }

    private fun audioItems(): List<PanelItem> = buildList {
        add(PanelItem("Audio Options", "Downmix to stereo: ${if (Prefs.downmixStereo) "On" else "Off"} · Software audio: ${if (Prefs.forceSoftwareAudio) "On" else "Off"}",
            action = { openPanel(HudPanel.OPTIONS) }))
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i, true)) continue
                val f = g.getTrackFormat(i)
                add(PanelItem(langName(f.language), tag = null, sub = codecName(f) + (f.label?.let { " · $it" } ?: ""),
                    checked = g.isTrackSelected(i),
                    action = {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                        flash("Audio: ${langName(f.language)} ${codecName(f)}")
                        lifecycleScope.launch { delay(300); refreshPanel(); refreshHud() }
                    }))
            }
        }
    }

    private fun linkItems(): List<PanelItem> {
        val r = req ?: return emptyList()
        val indexed = r.sources.withIndex().toList()
        val debrid = indexed.filter { "VOD" !in it.value.tags }
        val vod = indexed.filter { "VOD" in it.value.tags }
        fun item(iv: IndexedValue<Source>): PanelItem {
            val src = iv.value
            val res = when (src.resolution) { 2160 -> "4K"; 0 -> null; else -> "${src.resolution}p" }
            val name = src.release.ifBlank { src.name }
            val u = name.uppercase()
            fun has(vararg k: String) = k.any { Regex("(^|[^A-Z0-9])" + Regex.escape(it) + "([^A-Z0-9]|$)").containsMatchIn(u) }
            // Where the copy came from, spelled out.
            val service = listOf(
                "NOW" to "NOW", "AMZN" to "Amazon", "NF" to "Netflix", "DSNP" to "Disney+", "ATVP" to "Apple TV+",
                "HMAX" to "Max", "MAX" to "Max", "PCOK" to "Peacock", "HULU" to "Hulu", "PMTP" to "Paramount+",
                "ITVX" to "ITVX", "IP" to "BBC iPlayer", "SKY" to "Sky", "IT" to "iTunes", "STAN" to "Stan", "CRAV" to "Crave",
            ).firstOrNull { svc ->
                // Only look after the resolution (e.g. "…2160p.NOW.WEB-DL"), so titles like "Apocalypse Now" or "It" don't count.
                val tail = Regex("(2160P|1080P|720P|480P|4K|UHD)").find(u)?.let { u.substring(it.range.last + 1) } ?: ""
                Regex("(^|[^A-Z0-9])" + Regex.escape(svc.first) + "([^A-Z0-9]|$)").containsMatchIn(tail)
            }?.second
            val type = when {
                has("REMUX") -> "Remux"
                has("WEB-DL", "WEBDL") -> "WEB-DL"
                has("WEBRIP", "WEB-RIP") -> "WEBRip"
                has("WEB") -> "WEB"
                has("BLURAY", "BLU-RAY", "BDRIP", "BRRIP") -> "Blu-ray"
                has("HDTV") -> "HDTV"
                else -> null
            }
            val heading = listOfNotNull(service, type).joinToString(" · ").ifBlank { name.take(40) }
            val chips = buildList {
                res?.let { add(it) }
                when {
                    "DV" in src.tags || has("DV", "DOVI", "DOLBY VISION") -> add("Dolby Vision")
                    "HDR10+" in src.tags || has("HDR10+", "HDR10PLUS") -> add("HDR10+")
                    "HDR" in src.tags || has("HDR", "HDR10") -> add("HDR")
                }
                when {
                    "HEVC" in src.tags || has("HEVC", "X265", "H265", "H.265") -> add("HEVC")
                    "AV1" in src.tags || has("AV1") -> add("AV1")
                    has("X264", "H264", "H.264", "AVC") -> add("H.264")
                }
                when {
                    "ATMOS" in src.tags || has("ATMOS") -> add("Atmos")
                    "TRUEHD" in src.tags || has("TRUEHD") -> add("TrueHD")
                    "DTS-HD" in src.tags || has("DTS-HD", "DTS-X", "DTSX") -> add("DTS-HD")
                    "DD+" in src.tags || has("DDP", "DD+", "EAC3", "DDP5", "DDP2") || u.contains("DDP5") -> add("Dolby Digital+")
                    has("DD5", "AC3", "DD") -> add("Dolby Digital")
                    has("AAC") -> add("AAC")
                }
            }
            val vod = "VOD" in src.tags
            val bolt = if (!vod && src.cached == true) Prefs.debridProvider.label else null
            val meta = name
            return PanelItem(heading, sub = meta, checked = iv.index == sourceIndex, chips = chips, size = src.sizeText.ifBlank { null },
                bolt = bolt, source = if (vod) src.addon else null, action = {
                if (iv.index != sourceIndex) {
                    flash("Switching Link…")
                    attempts = 0
                    val at = player.currentPosition
                    switchTo(iv.index, at)
                }
                hud.value = hud.value.copy(panel = null)
                showHud(HudZone.SEEK)
            })
        }
        return buildList {
            if (debrid.isNotEmpty()) add(PanelItem(Prefs.debridProvider.label, header = true))
            debrid.forEach { add(item(it)) }
            if (vod.isNotEmpty()) add(PanelItem("Other Sources · IPTV VOD", header = true))
            vod.forEach { add(item(it)) }
        }
    }

    private fun optionItems(): List<PanelItem> {
        fun t(label: String, value: Boolean, sub: String? = null, set: (Boolean) -> Unit) =
            PanelItem(label, sub = sub, toggle = value, action = { set(!value); refreshPanel(); refreshHud() })
        return listOf(
            t("Show Time Left", Prefs.showTimeLeft) { Prefs.showTimeLeft = it },
            t("Hide Provider Name", Prefs.hideProvider) { Prefs.hideProvider = it },
            t("Show Video Bitrate", Prefs.showBitrate) { Prefs.showBitrate = it },
            t("Rewind After Pause", Prefs.rewindAfterPause, "Back 5 Seconds When You Resume") { Prefs.rewindAfterPause = it },
            t("Stop Auto Play Next Episode", !Prefs.autoplayNext) { Prefs.autoplayNext = !it },
            t("Skip Intros Automatically", Prefs.autoSkipIntro) { Prefs.autoSkipIntro = it },
            t("Force Software Audio", Prefs.forceSoftwareAudio, "Decode With FFmpeg Instead Of Passthrough") {
                Prefs.forceSoftwareAudio = it; rebuildPlayer()
            },
            t("Make DTS Sound Louder", Prefs.boostDts, "Matches Dolby More Closely On The TV's Own Speakers") {
                Prefs.boostDts = it; rebuildPlayer()
            },
            t("Downmix Surround Sound To Stereo", Prefs.downmixStereo, "Every Track Decoded And Folded To Two Channels") {
                Prefs.downmixStereo = it; rebuildPlayer()
            },
            PanelItem(if (req?.isEpisode == true) "Wrong Episode" else "Wrong Film", sub = "Try Another Link And Never Use This One Again", action = { wrongLink() }),
            pauseItem(),
        )
    }

    /** Audio settings need a fresh player: rebuild it and carry on from the same spot. */
    private fun rebuildPlayer() {
        val pos = player.currentPosition
        val trackParams = player.trackSelectionParameters
        player.removeListener(listener)
        player.release()
        player = buildPlayer()
        player.trackSelectionParameters = trackParams.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setMaxAudioChannelCount(if (Prefs.downmixStereo) 2 else Int.MAX_VALUE).build()
        player.addListener(listener)
        playerView.player = player
        playSource(sourceIndex, pos)
    }

    private fun loadEpisodes(season: Int) {
        val r = req ?: return
        lifecycleScope.launch {
            if (showsSeasons.isEmpty()) {
                showsSeasons = runCatching { Tmdb.details(r.title.tmdbId, r.title.type).seasons.map { it.number }.filter { it > 0 } }.getOrDefault(listOf(season))
            }
            val eps = runCatching { Tmdb.season(r.title.tmdbId, season) }.getOrDefault(emptyList())
            // Trakt's watched episodes (for the ticks), if they haven't been fetched for this show yet.
            if (Prefs.traktLinked && Library.traktWatched.value[r.title.key] == null) {
                runCatching {
                    val imdb = Tmdb.details(r.title.tmdbId, r.title.type).imdbId
                    if (imdb != null) Trakt.showProgress(imdb)?.let { Library.setTraktWatched(r.title, it.watched) }
                }
            }
            val items = eps.map { ep ->
                val current = ep.season == r.season && ep.number == r.episode
                PanelItem(
                    "${ep.number}. ${ep.name}",
                    sub = listOfNotNull(
                        ep.runtime?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                        if (com.reel.tv.data.EarlyRelease.known(r.title.tmdbId, ep.season, ep.number) && (ep.airDate ?: "") > java.time.LocalDate.now().toString()) "Out Now" else ep.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("d MMM, yyyy", Locale.UK)) }.getOrDefault(d) },
                        if (current) "Now Playing" else null,
                    ).joinToString(" · ") + (if (ep.overview.isNotBlank()) "\n${ep.overview}" else ""),
                    image = Tmdb.img(ep.still, "w300"),
                    checked = current,
                    watched = Library.isWatched(r.title, ep.season, ep.number),
                    action = { if (!current) switchEpisode(ep.season, ep.number, ep.name) else hud.value = hud.value.copy(panel = null) },
                )
            }
            if (hud.value.panel == HudPanel.EPISODES) {
                val idx = items.indexOfFirst { it.checked }.takeIf { it >= 0 } ?: 0
                hud.value = hud.value.copy(items = items, seasons = showsSeasons, season = season, panelIndex = idx)
            }
        }
    }

    // ---- keys

    private val exitSel = androidx.compose.runtime.mutableStateOf<Int?>(null)
    private val exitGate by lazy { com.reel.tv.ui.PlayerExitGate(this, exitSel) }

    private fun showNoStream() {
        runCatching { player.stop() }
        overlay.value = OverlayState(noStream = true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (overlay.value.noStream) {
            // Only one choice: Exit (OK or Back) returns to where you were.
            val c = event.keyCode
            if (event.action == KeyEvent.ACTION_UP && (c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER ||
                    c == KeyEvent.KEYCODE_NUMPAD_ENTER || c == KeyEvent.KEYCODE_BACK)) finish()
            return true
        }
        if (req == null) {
            // Trailers: OK shows the seek bar (OK again or Play/Pause pauses), ◀ ▶ skip 10 s, Back hides the bar, then exits.
            if (trailerName == null) return super.dispatchKeyEvent(event)
            val c = event.keyCode
            val dn = event.action == KeyEvent.ACTION_DOWN
            val upE = event.action == KeyEvent.ACTION_UP
            val ok = c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER || c == KeyEvent.KEYCODE_NUMPAD_ENTER
            when {
                c == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || c == KeyEvent.KEYCODE_MEDIA_PLAY || c == KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (dn) { if (player.isPlaying) player.pause() else player.play(); showHud() }; return true
                }
                ok -> {
                    if (upE) { if (!hud.value.visible) showHud() else { if (player.isPlaying) player.pause() else player.play(); showHud() } }
                    return true
                }
                c == KeyEvent.KEYCODE_DPAD_LEFT || c == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (dn) { showHud(); scrub(if (c == KeyEvent.KEYCODE_DPAD_RIGHT) 10_000 else -10_000) }; return true
                }
                c == KeyEvent.KEYCODE_BACK && hud.value.visible -> { if (upE) hideHud(); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        val o = overlay.value
        val code = event.keyCode
        val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val up = event.action == KeyEvent.ACTION_UP
        val down = event.action == KeyEvent.ACTION_DOWN
        val h = hud.value

        // Media keys work everywhere.
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down) { if (player.isPlaying) player.pause() else player.play(); showHud(h.zone.takeIf { it != HudZone.HIDDEN } ?: HudZone.SEEK) }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) { showHud(HudZone.SEEK); scrub(30_000) }; return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) { showHud(HudZone.SEEK); scrub(-10_000) }; return true }
        }

        // Up Next card (when the controls are hidden)
        if (!h.visible) o.upNext?.let {
            if (isOk) { if (up) playNext(); return true }
            if (code == KeyEvent.KEYCODE_BACK) {
                if (up) { upNextDismissed = true; overlay.value = o.copy(upNext = null) }
                return true
            }
        }

        // A side panel is open: ▲▼ move, OK choose, ◀▶ season (episodes), Back close.
        if (h.panel != null) {
            when {
                code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) movePanel(1)
                code == KeyEvent.KEYCODE_DPAD_UP -> if (down) movePanel(-1)
                isOk -> if (up) h.items.getOrNull(h.panelIndex)?.action?.invoke()
                (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && h.panel == HudPanel.EPISODES -> if (down) {
                    val i = h.seasons.indexOf(h.season ?: -1)
                    val next = h.seasons.getOrNull(i + if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
                    if (next != null) { hud.value = h.copy(season = next, items = emptyList()); loadEpisodes(next) }
                }
                code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_LEFT -> if (up) { hud.value = h.copy(panel = null); scheduleHide() }
            }
            return true
        }

        // Skip Intro / Recap / Credits button (controls hidden)
        val skip = o.skip
        if (skip != null && !h.visible && isOk) { if (up) doSkip(skip); return true }

        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_CAPTIONS) {
            if (up) { showHud(HudZone.BUTTONS); openPanel(HudPanel.SUBTITLES) }
            return true
        }

        when (h.zone) {
            HudZone.HIDDEN -> {
                if (!down) {
                    if (code != KeyEvent.KEYCODE_BACK) return true
                    // Back once: "Press Back Again To Exit"; again within 2 seconds: leave the player.
                    val now = System.currentTimeMillis()
                    if (now - lastBackPress < 2_000) { finish() } else { lastBackPress = now; flash("Press Back Again To Exit", 2_000) }
                    return true
                }
                if (code == KeyEvent.KEYCODE_BACK) return true
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { showHud(HudZone.SEEK); scrub(-10_000) }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { showHud(HudZone.SEEK); scrub(30_000) }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> showHud(HudZone.SEEK)
                    // OK just brings up the controls; it mustn't also pause (its release would land on the seek bar).
                    else -> if (isOk) { showHud(HudZone.SEEK); swallowOkUp = true } else return super.dispatchKeyEvent(event)
                }
                return true
            }
            HudZone.SEEK -> when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> if (down) scrub(if (event.repeatCount > 8) -60_000 else -10_000)
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) scrub(if (event.repeatCount > 8) 120_000 else 30_000)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) hud.value = h.copy(zone = HudZone.BUTTONS)
                code == KeyEvent.KEYCODE_DPAD_UP -> if (down && h.nextLabel != null) hud.value = h.copy(zone = HudZone.NEXT)
                isOk -> if (up) { if (swallowOkUp) swallowOkUp = false else if (h.scrubTo != null) commitScrub() else if (player.isPlaying) player.pause() else player.play() }
                code == KeyEvent.KEYCODE_BACK -> if (up) { if (h.scrubTo != null) hud.value = h.copy(scrubTo = null) else hideHud() }
            }
            HudZone.BUTTONS -> when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> if (down) hud.value = h.copy(button = (h.button - 1).coerceAtLeast(0))
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) hud.value = h.copy(button = (h.button + 1).coerceAtMost(h.buttons.lastIndex))
                code == KeyEvent.KEYCODE_DPAD_UP -> if (down) hud.value = h.copy(zone = HudZone.SEEK)
                isOk -> if (up) h.buttons.getOrNull(h.button)?.let { pressButton(it.id) }
                code == KeyEvent.KEYCODE_BACK -> if (up) hideHud()
            }
            HudZone.NEXT -> when {
                isOk -> if (up) { hideHud(); playNext() }
                code == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) hud.value = h.copy(zone = HudZone.SEEK)
                code == KeyEvent.KEYCODE_BACK -> if (up) hideHud()
            }
        }
        scheduleHide()
        return true
    }

    // ---------------------------------------------------------------- overlay helpers

    private fun setStatus(s: String?) { overlay.value = overlay.value.copy(status = s) }

    private var lastBackPress = 0L

    private fun flash(msg: String, ms: Long = 4000) {
        overlay.value = overlay.value.copy(message = msg)
        messageJob?.cancel()
        messageJob = lifecycleScope.launch {
            delay(ms)
            if (overlay.value.message == msg) overlay.value = overlay.value.copy(message = null)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private var released = false

    /** Frees the video player (its buffer and the 4K decoder) straight away instead of whenever Android gets round to it. */
    private fun releaseNow() {
        if (released) return
        released = true
        extJob?.cancel()
        runCatching { player.removeListener(listener) }
        runCatching { player.stop(); player.clearMediaItems() }
        runCatching { player.release() }
        FilePrefetch.dropSpot()
        runCatching { playerView.player = null }
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing) com.reel.tv.ui.TrailerPlayers.filmPlaying = false // Home takes the final position
        if (req != null && !switching) {
            saveProgress()
            scrobble("stop")
        }
        if (isFinishing) {
            // Leaving playback: let go of everything now, and hold Home's trailers back a moment, so the TV never has
            // a 4K film and a trailer decoding at once (that was running it out of memory).
            com.reel.tv.ui.TrailerGate.holdFor(4_000); com.reel.tv.ui.TrailerPlayers.idle()
            com.reel.tv.ui.TrailerPlayers.filmPlaying = false
        com.reel.tv.data.PlayFirst.done()
            releaseNow()
        }
    }


    override fun onStop() {
        super.onStop()
        com.reel.tv.data.Library.flush()
        if (!released) player.pause()
    }

    override fun onDestroy() {
        com.reel.tv.ui.TrailerPlayers.filmPlaying = false
        com.reel.tv.data.PlayFirst.done()
        releaseNow()
        super.onDestroy()
    }
}

private const val UP_NEXT_TOTAL = 10f

@Composable
private fun PlayerOverlay(s: PlayerActivity.OverlayState) {
    Box(Modifier.fillMaxSize()) {
        // Loading: one plain white spinner, nothing else.
        if (s.status != null || s.buffering) {
            com.reel.tv.ui.PulseDots(Modifier.align(Alignment.Center))
        }
        // Skip Intro / Recap / Credits: a small white button with black text.
        s.skip?.let { seg ->
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 96.dp)
                    .border(2.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
                    .padding(3.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(com.reel.tv.ui.SkipForwardIcon, null, tint = Color(0xFF111111), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(seg.kind.label, color = Color(0xFF111111), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        // Next Episode tile: the episode's still, its full name, and a white Play Now button.
        // The white line under the still runs down with the countdown.
        s.upNext?.let { u ->
            val target = 1f - (u.secondsLeft - 1).coerceAtLeast(0) / UP_NEXT_TOTAL
            val frac by androidx.compose.animation.core.animateFloatAsState(
                target, androidx.compose.animation.core.tween(1000, easing = androidx.compose.animation.core.LinearEasing), label = "upnext",
            )
            // Slim dark pill: a play icon inside a ring that fills as the countdown runs, then "Next · S3:E2" and the name.
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 96.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(Color(0xD90A0D14))
                    .padding(start = 6.dp, end = 18.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.Canvas(Modifier.size(40.dp)) {
                    val sw = 3.dp.toPx()
                    val inset = sw / 2
                    val arc = androidx.compose.ui.geometry.Size(size.width - sw, size.height - sw)
                    val tl = androidx.compose.ui.geometry.Offset(inset, inset)
                    drawArc(Color.White.copy(alpha = 0.25f), 0f, 360f, false, tl, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawArc(Color.White, -90f, 360f * frac.coerceIn(0f, 1f), false, tl, arc,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    val w = size.width; val h = size.height
                    val tri = androidx.compose.ui.graphics.Path().apply {
                        moveTo(w * 0.41f, h * 0.31f); lineTo(w * 0.70f, h * 0.5f); lineTo(w * 0.41f, h * 0.69f); close()
                    }
                    drawPath(tri, Color.White)
                }
                Column(Modifier.padding(start = 12.dp).widthIn(max = 300.dp)) {
                    Text("Next · ${u.code}", color = Color(0xFFAAB3C2), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(u.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp)
                }
            }
        }
        if (s.noStream) {
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp)).background(Color(0xFF16181D))
                    .border(1.dp, Color.White.copy(alpha = 0.27f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 26.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No Stream Available", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                Text(
                    "Exit", color = Color(0xFF111111), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White).padding(horizontal = 30.dp, vertical = 6.dp),
                )
            }
        }
        s.message?.let { m ->
            Text(
                m,
                color = TextPrimary,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 90.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF16181D))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}


/**
 * With "Convert Dolby Vision Profile 7 To HDR10" on, profile 7 files leave out the Dolby Vision decoders and play
 * as their HDR10 picture through the TV's normal HEVC decoder (this TV can't decode profile 7's extra layer).
 * Profiles 5 and 8 always use the Dolby Vision decoder, as in DebridStream.
 */
private class DvAsHdr10Renderer(b: androidx.media3.exoplayer.video.MediaCodecVideoRenderer.Builder) :
    androidx.media3.exoplayer.video.MediaCodecVideoRenderer(b) {
    override fun getDecoderInfos(
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        format: androidx.media3.common.Format,
        requiresSecureDecoder: Boolean,
    ): List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> {
        val all = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
        if (!com.reel.tv.data.Prefs.dvAsHdr10 || format.sampleMimeType != androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION) return all
        val profile = format.codecs?.split('.')?.getOrNull(1)?.toIntOrNull()
        if (profile != 7) return all
        return all.filter { it.mimeType != androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION }.ifEmpty { all }
    }
}
