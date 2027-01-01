package com.reel.tv.ui

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import android.view.KeyEvent
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import com.reel.tv.data.TitleDetails
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trailers
import com.reel.tv.player.TrailerMedia
import kotlinx.coroutines.delay

/**
 * Base focusable tile: grows and gets a white outline when focused, remembers focus per screen,
 * and supports the remote's Menu (☰) key as a secondary action.
 */
@Composable
fun TvCard(
    app: AppState,
    screen: String,
    focusKey: String,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    isDefault: Boolean = false,
    shape: RoundedCornerShape = RoundedCornerShape(10.dp),
    scaleOnFocus: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onMenu: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused && scaleOnFocus) 1.08f else 1f, label = "cardScale")
    val fr = focusRequester ?: remember { FocusRequester() }
    LaunchedEffect(focusKey) { app.maybeRestore(screen, focusKey, isDefault, fr) }
    val ring by animateFloatAsState(if (focused) 1f else 0f, tween(160), label = "ring")
    Box(
        modifier
            .size(width, height)
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            // Thin white ring just outside the card you're on (shows even on white channel tiles).
            .drawBehind {
                if (ring > 0f) {
                    val gap = 3.5.dp.toPx()
                    val stroke = 2.dp.toPx()
                    val r = shape.topStart.toPx(size, this) + gap
                    drawRoundRect(
                        color = Color.White.copy(alpha = ring),
                        topLeft = androidx.compose.ui.geometry.Offset(-gap, -gap),
                        size = androidx.compose.ui.geometry.Size(size.width + gap * 2, size.height + gap * 2),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                    )
                }
            }
            .clip(shape)
            .background(Surface2)
            .onPreviewKeyEvent { ev ->
                if (onMenu != null && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MENU) {
                    if (ev.nativeKeyEvent.action == KeyEvent.ACTION_UP) onMenu()
                    true
                } else false
            }
            .focusRequester(fr)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) { app.rememberFocus(screen, focusKey); onFocus() }
            }
            .dpadClickable(onClick, onLongClick)
    ) { content(focused) }
}

/** Focus requester that grabs focus when we return to [screen] and this was the last focused item. */
@Composable
fun rememberRestoringFocus(app: AppState, screen: String, key: String, isDefault: Boolean): FocusRequester {
    val fr = remember { FocusRequester() }
    LaunchedEffect(key) { app.maybeRestore(screen, key, isDefault, fr) }
    return fr
}

/** The green tick in the corner of a film this profile has watched (the same as on episodes). */
@Composable
fun BoxScope.WatchedTick(t: Title) {
    if (t.type != com.reel.tv.data.MediaType.MOVIE) return
    val seen by com.reel.tv.data.Library.watchedFilms.collectAsState()
    if (t.tmdbId in seen) Tick(Modifier.align(Alignment.TopEnd).padding(7.dp), 21.dp)
}

@Composable
fun Tick(modifier: Modifier = Modifier, size: Dp) {
    // Dark edge (so it shows on a pale poster), green disc, white tick.
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val d = this.size.minDimension
        drawCircle(Color(0x59000000), d / 2f)
        drawCircle(Color(0xFF2F9E55), d * 0.46f)
        val p = androidx.compose.ui.graphics.Path().apply { moveTo(d * 0.29f, d * 0.52f); lineTo(d * 0.44f, d * 0.66f); lineTo(d * 0.71f, d * 0.36f) }
        drawPath(p, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(d * 0.095f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    }
}

@Composable
fun PosterCard(app: AppState, screen: String, t: Title, isDefault: Boolean = false, onFocus: () -> Unit = {}) {
    TvCard(
        app, screen, focusKey = t.key, width = 120.dp, height = 180.dp,
        isDefault = isDefault, onFocus = onFocus, onClick = { app.openDetails(t) },
    ) {
        AsyncImage(
            model = Tmdb.img(t.poster, "w342"),
            contentDescription = t.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        WatchedTick(t)
    }
}

/** 16:9 tile with a progress bar, used for Continue Watching and episodes. */
@Composable
fun WideCard(
    app: AppState,
    screen: String,
    focusKey: String,
    image: String?,
    label: String,
    sublabel: String?,
    progress: Float,
    watched: Boolean = false,
    isDefault: Boolean = false,
    width: Dp = 220.dp,
    onFocus: () -> Unit = {},
    onMenu: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(Modifier.width(width)) {
        TvCard(
            app, screen, focusKey, width = width, height = width * 9 / 16,
            isDefault = isDefault, onFocus = onFocus, onMenu = onMenu, onLongClick = onLongClick, onClick = onClick,
        ) {
            AsyncImage(model = image, contentDescription = label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (watched) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(RoundedCornerShape(12.dp)).background(Accent),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp)) }
            }
            if (progress > 0.01f && !watched) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Accent))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = TextPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
        if (sublabel != null) Text(sublabel, color = TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Pill button for detail pages and settings. */
@Composable
fun TvButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    focusRequester: FocusRequester? = null,
    iconTint: Color? = null,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when { focused -> Color.White; selected -> Accent; else -> Color.White.copy(alpha = 0.14f) }
    val fg = when { focused -> Color.Black; selected -> OnAccent; else -> Color.White }
    Row(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .dpadClickable(onClick, onLongClick)
            .padding(horizontal = if (text.isEmpty()) 12.dp else 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = text.ifEmpty { null }, tint = if (focused) fg else iconTint ?: fg, modifier = Modifier.size(20.dp))
        if (text.isNotEmpty()) Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "pnum"))
    }
}

@Composable
fun Badge(text: String, color: Color = Color.White.copy(alpha = 0.18f)) {
    Text(
        text,
        color = Color.White,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(color).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun LoadingOverlay(message: String) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        // Just the one white spinner, no text (Back still cancels).
        PulseDots()
    }
}

/** Black-bar sizes already measured, per trailer. */
internal object BarCache {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Pair<Float, Float>>()
    fun get(k: String) = map[k]
    fun put(k: String, v: Pair<Float, Float>) { map[k] = v }
}

/** Holds trailers back for a moment (e.g. straight after leaving playback, while the film's decoder is freed). */
object TrailerGate {
    @Volatile private var until = 0L
    fun holdFor(ms: Long) { until = android.os.SystemClock.uptimeMillis() + ms }
    suspend fun await() { while (android.os.SystemClock.uptimeMillis() < until) kotlinx.coroutines.delay(200) }
}

/** DebridReel's loading indicator: three small white dots pulsing in turn. */
@Composable
fun PulseDots(modifier: Modifier = Modifier) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            tween<Float>(1200, easing = androidx.compose.animation.core.LinearEasing)
        ),
        label = "dotsPhase",
    )
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until 3) {
            Box(
                Modifier.size(10.dp).graphicsLayer {
                    // Each dot peaks in turn (0.15s apart), like a soft wave.
                    val p = ((phase - i * 0.125f) % 1f + 1f) % 1f
                    val k = if (p < 0.4f) 1f - kotlin.math.abs(p - 0.2f) / 0.2f else 0f
                    alpha = 0.25f + 0.75f * k
                    val sc = 0.8f + 0.2f * k
                    scaleX = sc; scaleY = sc
                }.clip(androidx.compose.foundation.shape.CircleShape).background(Color.White)
            )
        }
    }
}

/** Full-bleed backdrop with an auto-playing trailer that fades in over it. */
@Composable
fun HeroBackground(
    title: Title?,
    details: TitleDetails?,
    trailerDelayMs: Long,
    modifier: Modifier = Modifier,
    playTrailer: Boolean = true,
    onTrailerShowing: (Boolean) -> Unit = {},
) {
    Box(modifier.fillMaxSize()) {
        Crossfade(targetState = title?.backdrop, label = "backdrop") { path ->
            // The smaller backdrop (usually already cached) shows straight away; the full-size one fades over it.
            Box(Modifier.fillMaxSize()) {
                // On launch the first hero's picture is already decoded (saved last time), so it's there on frame one.
                HeroPreload.backdropFor(title?.key)?.let {
                    androidx.compose.foundation.Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                // The tile's smaller copy of the same picture shows straight away while the full one loads (no black).
                val url = Tmdb.img(path, "w1280")
                val ctx = androidx.compose.ui.platform.LocalContext.current
                AsyncImage(
                    model = remember(url) { coil.request.ImageRequest.Builder(ctx).data(url).placeholderMemoryCacheKey(url).crossfade(false).build() },
                    contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
                AsyncImage(model = Tmdb.img(path, "original"), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        var playing by remember { mutableStateOf(false) }
        if (Prefs.trailerAutoplay && playTrailer) {
            TrailerLayer(details?.takeIf { it.title.key == title?.key }?.trailerKeys?.firstOrNull(), trailerDelayMs) {
                playing = it; onTrailerShowing(it)
            }
        } else {
            LaunchedEffect(Unit) { playing = false; onTrailerShowing(false) }
        }
        // Shade for the text. While a trailer plays, only a light shade in the bottom-left corner so the video stays bright.
        val edge by animateFloatAsState(if (playing) 0.55f else 0.97f, tween(600), label = "shadeEdge")
        val mid by animateFloatAsState(if (playing) 0.12f else 0.55f, tween(600), label = "shadeMid")
        val bottom by animateFloatAsState(if (playing) 0.45f else 1f, tween(600), label = "shadeBottom")
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to Bg.copy(alpha = edge), 0.45f to Bg.copy(alpha = mid), 0.75f to Color.Transparent)
            )
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Bg.copy(alpha = bottom))))
    }
}

@OptIn(UnstableApi::class)
@Composable
fun TrailerLayer(youtubeKey: String?, delayMs: Long, onShowing: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    // The trailer player lives on its own background thread. Every player call is posted there, so nothing it does
    // (starting, stopping, swapping the picture surface) can ever freeze the screen while you scroll.
    val player = remember { TrailerPlayers.acquire(ctx) }
    var showing by remember { mutableStateOf(false) }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    // Black bars baked into the trailer itself (most films are wider than 16:9), as a fraction of the height.
    var barTop by remember { mutableFloatStateOf(0f) }
    var barBottom by remember { mutableFloatStateOf(0f) }
    var texture by remember { mutableStateOf<TextureView?>(null) }
    // The trailer stays hidden (and silent) until its black bars have been measured, so the zoom is already set
    // when it fades in and never jumps on screen.
    var measured by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(0) }
    val visible = showing && measured
    LaunchedEffect(visible) { onShowing(visible) }
    LaunchedEffect(visible) { player.run { volume = if (visible) 1f else 0f } }
    // Fades in gently, but out quickly when changing trailer, keeping the old one's zoom, so no bars show.
    // A trailer that plays to its end fades back to the picture slowly; switching trailer is quick.
    var ended by remember { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(if (visible) 700 else if (ended) 900 else 150), label = "trailerAlpha")

    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { showing = true; com.reel.tv.Perf.mark("trailer shown") }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { ended = true; showing = false } }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed++ }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (v.height > 0 && v.width > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height
            }
        }
        player.run { addListener(l) }
        onDispose { TrailerPlayers.recycle(player, l) }
    }

    // Stop when another screen/activity (e.g. the player) covers us.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) { player.run { stop() }; showing = false }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(youtubeKey) { failed = 0; ended = false }
    // A trailer link that stops working (YouTube links expire) is looked up afresh, up to twice.
    LaunchedEffect(youtubeKey, failed.coerceAtMost(3)) {
        if (failed > 2) return@LaunchedEffect
        if (failed > 0) youtubeKey?.let { Trailers.invalidate(it) }
        showing = false
        measured = false
        player.run { stop(); clearMediaItems() }
        if (youtubeKey == null) return@LaunchedEffect
        delay(if (failed > 0) 300 else delayMs)
        TrailerGate.await()
        val streams = Trailers.resolve(youtubeKey) ?: return@LaunchedEffect
        player.run {
            volume = 0f // sound comes up when the picture appears
            setMediaSource(TrailerMedia.source(streams, withAudio = true))
            prepare()
            playWhenReady = true
        }
    }

    // Measure letterbox bars before showing. Each look at the picture makes the TV's graphics chip stop and hand the
    // frame back (that pause was showing up as freezes), so: at most four looks, spaced out, and the answer is
    // remembered per trailer so it's never measured twice.
    LaunchedEffect(showing, youtubeKey) {
        if (!showing || measured) return@LaunchedEffect
        val key = youtubeKey ?: return@LaunchedEffect
        BarCache.get(key)?.let { (t, b) -> barTop = t; barBottom = b; measured = true; return@LaunchedEffect }
        var last: Pair<Float, Float>? = null
        val probe = android.graphics.Bitmap.createBitmap(32, 120, android.graphics.Bitmap.Config.ARGB_8888)
        fun pad(b: Float) = if (b > 0.02f) b + 0.012f else b // a hair past each soft bar edge
        for (attempt in 0 until 4) {
            delay(if (attempt == 0) 250L else 450L)
            val bmp = runCatching { texture?.getBitmap(probe) }.getOrNull() ?: continue
            val bars = letterbox(bmp) ?: continue
            val prev = last
            if ((prev != null && kotlin.math.abs(prev.first - bars.first) < 0.03f && kotlin.math.abs(prev.second - bars.second) < 0.03f) || attempt == 3) {
                val t = pad(if (prev != null) minOf(prev.first, bars.first) else bars.first)
                val bt = pad(if (prev != null) minOf(prev.second, bars.second) else bars.second)
                barTop = t; barBottom = bt; BarCache.put(key, t to bt)
                measured = true
                return@LaunchedEffect
            }
            last = bars
        }
        last?.let { (t, b) -> barTop = pad(t); barBottom = pad(b); BarCache.put(key, barTop to barBottom) }
        measured = true
    }

    // Fill the box like the artwork does (trim the edges), never stretch the picture.
    Box(Modifier.fillMaxSize().clipToBounds()) {
        AndroidView(
            factory = { c -> TextureView(c).also { player.attach(it); texture = it } },
            modifier = Modifier.coverFill(ratio, barTop, barBottom).alpha(alpha),
        )
    }
}

/**
 * Sizes a video view to cover its box at the video's own shape (centre-cropped), like ContentScale.Crop for images.
 * [barTop]/[barBottom] are black bars baked into the video (fractions of its height): the picture inside them is
 * what gets fitted, so the bars are pushed off the edges.
 */
fun Modifier.coverFill(ratio: Float, barTop: Float = 0f, barBottom: Float = 0f): Modifier = layout { measurable, c ->
    val w0 = c.maxWidth
    val h0 = c.maxHeight
    val keep = (1f - barTop - barBottom).coerceIn(0.5f, 1f)
    val inner = ratio / keep // shape of the actual picture
    var w = w0.toFloat()
    var ph = w / inner
    if (ph < h0) { ph = h0.toFloat(); w = ph * inner }
    val h = ph / keep
    val p = measurable.measure(Constraints.fixed(w.toInt(), h.toInt()))
    layout(w0, h0) { p.place(((w0 - w) / 2).toInt(), ((h0 - ph) / 2 - barTop * h).toInt()) }
}

/**
 * Black bars at the top and bottom of a small frame grab, as fractions of its height, or null if the frame is too
 * dark to tell (fades, night scenes).
 */
fun letterbox(b: android.graphics.Bitmap): Pair<Float, Float>? {
    val w = b.width; val hgt = b.height
    val px = IntArray(w * hgt); b.getPixels(px, 0, w, 0, 0, w, hgt)
    fun rowMax(y: Int): Int {
        var m = 0
        for (x in 0 until w) { val c = px[y * w + x]; val l = (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10; if (l > m) m = l }
        return m
    }
    val mid = rowMax(hgt / 2)
    if (mid < 60) return null
    val limit = (hgt * 0.2f).toInt()
    var t = 0; while (t < limit && rowMax(t) < 28) t++
    var bt = 0; while (bt < limit && rowMax(hgt - 1 - bt) < 28) bt++
    // Bars always come in pairs; a lone dark edge is part of the picture.
    if (t == 0 || bt == 0) return 0f to 0f
    return t.toFloat() / hgt to bt.toFloat() / hgt
}

/** Frosted "liquid glass" panel: soft white gradient, hairline border, top highlight. */
fun Modifier.glass(shape: androidx.compose.ui.graphics.Shape): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f), Color.White.copy(alpha = 0.06f))))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.08f))), shape)

/** Small polished pill for the hero (View Details, Watch, TV Guide): glass when idle, white when focused. */
@Composable
fun HeroButton(
    text: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val scale by animateFloatAsState(if (focused) 1.06f else 1f, label = "heroBtn")
    val fg = if (focused || primary) Color(0xFF111111) else Color.White
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .then(
                when {
                    focused -> Modifier.clip(shape).background(Color.White)
                    primary -> Modifier.clip(shape).background(Color.White.copy(alpha = 0.9f))
                    else -> Modifier.glass(shape)
                }
            )
            .dpadClickable(onClick)
            .height(28.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
        Text(text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = modifier)
}

private val okKeys = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

/**
 * Click for the remote's OK button, plus an optional long press (hold OK) — used for
 * "quick press = autoplay best link, hold = choose the source".
 */
/**
 * After a hold has done its one thing (e.g. opened the links list), the rest of that same hold — however long —
 * and its release are swallowed, so it can't go on to pick a link on the next screen.
 */
object OkHold {
    @Volatile var held = false
    /** OK is physically down right now. */
    @Volatile var down = false
    /** The screen is changing: if OK is still held, the rest of that hold belongs to the old screen. */
    fun screenChanged() { if (down) held = true }
}

fun Modifier.dpadClickable(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier = composed {
    var longFired by remember { mutableStateOf(false) }
    // A press only counts if OK went down on this item: the release of a hold that opened a menu (or of a press
    // on the screen before) lands here without its press, and is ignored. Applies everywhere, pop-ups included.
    var downHere by remember { mutableStateOf(false) }
    this
        .onPreviewKeyEvent { ev ->
            val k = ev.nativeKeyEvent
            if (k.keyCode !in okKeys) return@onPreviewKeyEvent false
            when (k.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (k.repeatCount == 0) {
                        longFired = false
                        downHere = !OkHold.held
                    } else if (downHere && onLongClick != null && !longFired && k.eventTime - k.downTime >= 450) {
                        longFired = true; OkHold.held = true; onLongClick()
                    }
                    true
                }
                KeyEvent.ACTION_UP -> {
                    val fire = downHere && !longFired && !OkHold.held
                    if (OkHold.held) OkHold.held = false
                    downHere = false
                    longFired = false
                    if (fire) onClick()
                    true
                }
                else -> false
            }
        }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
}

private fun vectorIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
        .build()

val BookmarkIcon: ImageVector by lazy {
    vectorIcon("Bookmark", "M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2z")
}
val BookmarkBorderIcon: ImageVector by lazy {
    vectorIcon("BookmarkBorder", "M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2zM17,18l-5,-2.18L7,18V5h10v13z")
}

val GridIcon: ImageVector by lazy {
    vectorIcon("Grid", "M3,3h8v8H3zM13,3h8v8h-8zM3,13h8v8H3zM13,13h8v8h-8z")
}
val ThumbIcon: ImageVector by lazy {
    vectorIcon("Thumb", "M1,21h4V9H1v12zM23,10c0,-1.1 -0.9,-2 -2,-2h-6.31l0.95,-4.57 0.03,-0.32c0,-0.41 -0.17,-0.79 -0.44,-1.06L14.17,1 7.59,7.59C7.22,7.95 7,8.45 7,9v10c0,1.1 0.9,2 2,2h9c0.83,0 1.54,-0.5 1.84,-1.22l3.02,-7.05c0.09,-0.23 0.14,-0.47 0.14,-0.73v-2z")
}
val TrailerIcon: ImageVector by lazy {
    vectorIcon("Trailer", "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z")
}

val PauseIcon: ImageVector by lazy { vectorIcon("Pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z") }
val SubtitlesIcon: ImageVector by lazy {
    vectorIcon("Subtitles", "M20,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM4,12h4v2H4v-2zM14,18H4v-2h10v2zM20,18h-4v-2h4v2zM20,14H10v-2h10v2z")
}
val MusicIcon: ImageVector by lazy {
    vectorIcon("Music", "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z")
}
val SkipForwardIcon: ImageVector by lazy {
    vectorIcon("Skip", "M4,18l8.5,-6L4,6v12zM13,6v12l8.5,-6L13,6z")
}
val EpisodesIcon: ImageVector by lazy {
    vectorIcon("Episodes", "M4,6H2v14c0,1.1 0.9,2 2,2h14v-2H4V6zM20,2H8c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM12,14.5v-9l6,4.5 -6,4.5z")
}
val LinkIcon: ImageVector by lazy {
    vectorIcon("Links", "M3.9,12c0,-1.71 1.39,-3.1 3.1,-3.1h4V7H7c-2.76,0 -5,2.24 -5,5s2.24,5 5,5h4v-1.9H7c-1.71,0 -3.1,-1.39 -3.1,-3.1zM8,13h8v-2H8v2zM17,7h-4v1.9h4c1.71,0 3.1,1.39 3.1,3.1s-1.39,3.1 -3.1,3.1h-4V17h4c2.76,0 5,-2.24 5,-5s-2.24,-5 -5,-5z")
}
/** A ring with a tick, and with a cross. */
val WatchedIcon: ImageVector by lazy {
    vectorIcon("Mark as watched", "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8zM16.59,7.58L10,14.17l-2.59,-2.58L6,13l4,4 8,-8z")
}
val UnwatchIcon: ImageVector by lazy {
    vectorIcon("Mark as unwatched", "M14.59,8L12,10.59 9.41,8 8,9.41 10.59,12 8,14.59 9.41,16 12,13.41 14.59,16 16,14.59 13.41,12 16,9.41 14.59,8zM12,2C6.47,2 2,6.47 2,12s4.47,10 10,10 10,-4.47 10,-10S17.53,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8z")
}
val HistoryIcon: ImageVector by lazy {
    vectorIcon("Previous channel", "M13,3c-4.97,0 -9,4.03 -9,9H1l3.89,3.89 0.07,0.14L9,12H6c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zM12,8v5l4.28,2.54 0.72,-1.21 -3.5,-2.08V8H12z")
}

/**
 * Text box for the TV: selecting it doesn't bring the keyboard up. Pressing OK on it starts typing (keyboard opens);
 * moving away or pressing Done/Search on the keyboard goes back to the resting box.
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
    idleBorder: Color = TextSecondary,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    onAction: (() -> Unit)? = null,
    startEditing: Boolean = false,
) {
    var editing by remember { mutableStateOf(startEditing) }
    var restFocused by remember { mutableStateOf(false) }
    val typing = remember { FocusRequester() }
    val colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
        focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary, disabledTextColor = TextPrimary,
        focusedBorderColor = Color.White, unfocusedBorderColor = idleBorder,
        disabledBorderColor = if (restFocused) Color.White else idleBorder,
        focusedLabelColor = Color.White, unfocusedLabelColor = TextSecondary,
        disabledLabelColor = if (restFocused) Color.White else TextSecondary,
        focusedPlaceholderColor = TextSecondary, unfocusedPlaceholderColor = TextSecondary, disabledPlaceholderColor = TextSecondary,
        cursorColor = Accent,
    )
    val ph: (@Composable () -> Unit)? = placeholder?.let { p -> { Text(p) } }
    val lb: (@Composable () -> Unit)? = label?.let { l -> { Text(l) } }
    if (!editing) {
        Box(
            modifier
                .onFocusChanged { restFocused = it.isFocused }
                .dpadClickable({ editing = true })
        ) {
            androidx.compose.material3.OutlinedTextField(
                value = value, onValueChange = {}, enabled = false, singleLine = singleLine, minLines = minLines,
                placeholder = ph, label = lb, shape = shape, colors = colors, modifier = Modifier.fillMaxWidth(),
            )
        }
    } else {
        var had by remember { mutableStateOf(false) }
        val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) { runCatching { typing.requestFocus() }; kotlinx.coroutines.delay(80); kb?.show() }
        androidx.compose.material3.OutlinedTextField(
            value = value, onValueChange = onValueChange, singleLine = singleLine, minLines = minLines,
            placeholder = ph, label = lb, shape = shape, colors = colors,
            keyboardOptions = keyboardOptions,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = { editing = false; onAction?.invoke() },
                onSearch = { editing = false; onAction?.invoke() },
                onGo = { editing = false; onAction?.invoke() },
            ),
            modifier = modifier.focusRequester(typing).onFocusChanged {
                if (it.isFocused) had = true else if (had) editing = false
            },
        )
    }
}


/** A trailer player that is only ever touched on the trailer thread (calls are queued there in order). */
class TrailerHandle internal constructor() {
    internal lateinit var p: ExoPlayer
    fun run(block: ExoPlayer.() -> Unit) { TrailerPlayers.handler.post { block(p) } }

    /**
     * Shows the picture on a SurfaceView (drawn by the TV's video hardware). The surface is handed over on the
     * trailer thread; when it goes away we wait (briefly) for the player to let go of it, as Android requires.
     */
    fun attach(view: android.view.SurfaceView) {
        com.reel.tv.Perf.mark("trailer attach")
        view.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                val sf = holder.surface
                this@TrailerHandle.run { setVideoSurface(sf) }
            }
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                val sf = holder.surface
                val done = java.util.concurrent.CountDownLatch(1)
                TrailerPlayers.handler.post { runCatching { if (::p.isInitialized) p.clearVideoSurface(sf) }; done.countDown() }
                runCatching { done.await(400, java.util.concurrent.TimeUnit.MILLISECONDS) }
            }
        })
    }

    /** Shows the picture on [view]; the surface is handed over and taken back on the trailer thread. */
    fun attach(view: TextureView) {
        com.reel.tv.Perf.mark("trailer attach")
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            var surface: android.view.Surface? = null
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                val sf = android.view.Surface(st).also { surface = it }
                this@TrailerHandle.run { setVideoSurface(sf) }
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                val sf = surface
                surface = null
                this@TrailerHandle.run { if (sf != null) clearVideoSurface(sf); sf?.release(); st.release() }
                return false // released on the trailer thread once the player has let go of it
            }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
    }
}

/** A few reusable trailer players on their own thread (creating, stopping and releasing them never blocks the screen). */
object TrailerPlayers {
    // Slightly below the screen, so trailer work never gets ahead of scrolling.
    private val thread = android.os.HandlerThread("trailers", android.os.Process.THREAD_PRIORITY_DEFAULT + 2).apply { start() }
    val handler = android.os.Handler(thread.looper)
    private val free = ArrayDeque<ExoPlayer>()
    /** While a film plays, no trailer downloads anything. */
    @Volatile var filmPlaying = false

    private fun build(ctx: android.content.Context): ExoPlayer =
        // Start as soon as half a second is buffered (ExoPlayer's default waits for 2.5s).
        ExoPlayer.Builder(ctx.applicationContext).setLooper(thread.looper).setLoadControl(
            // Small buffer (a few MB): less memory to fill and then throw away each time a trailer stops, which was
            // showing up as stutters just after a trailer ended.
            // The standard controller as it is: a wrapper around it lost the player library's newer settings and
            // crashed the first trailer. With a 6 MB cap, a paused trailer can only ever fetch a few seconds more.
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(2_500, 8_000, 500, 1_500)
                .setTargetBufferBytes(6 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        ).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            // Never show subtitles on trailers.
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true).build()
        }

    fun acquire(ctx: android.content.Context): TrailerHandle {
        val h = TrailerHandle()
        val app = ctx.applicationContext
        handler.post { h.p = free.removeFirstOrNull() ?: build(app) }
        return h
    }

    /**
     * A finished trailer's player is only paused and put back, not stopped: stopping makes the TV tear down its video
     * decoder, which was the "trailer stop" stutter mid-scroll. The next trailer reuses it (and its decoder). Paused
     * players are properly stopped later by [idle], when nothing is moving.
     */
    fun recycle(h: TrailerHandle, l: Player.Listener) {
        com.reel.tv.Perf.mark("trailer stop")
        h.run {
            removeListener(l)
            playWhenReady = false
            volume = 0f
            if (free.size < 3) free.addLast(this) else { stop(); release() }
        }
    }

    /** Stops spare players (freeing their decoders) — only called when the screen is still or Home is hidden. */
    fun idle() {
        handler.post { free.forEach { if (it.playbackState != Player.STATE_IDLE) { it.stop(); it.clearMediaItems() } } }
    }

    /** Makes two players ready in the background during start-up. */
    fun warm(ctx: android.content.Context) {
        val app = ctx.applicationContext
        handler.post { while (free.size < 2) free.addLast(build(app)) }
    }
}


/**
 * The first hero's backdrop and logo, saved to storage as ready-to-show pictures and read back the moment the app
 * starts, so the hero is complete on the very first frame (even straight after an update or a force close).
 */
object HeroPreload {
    @Volatile var key: String? = null; private set
    @Volatile private var backdrop: androidx.compose.ui.graphics.ImageBitmap? = null
    @Volatile private var logo: androidx.compose.ui.graphics.ImageBitmap? = null
    @Volatile var loaded = false; private set

    fun backdropFor(k: String?) = backdrop.takeIf { k != null && k == key }
    fun logoFor(k: String?) = logo.takeIf { k != null && k == key }

    /** Called at app start on a background thread. */
    fun load(ctx: android.content.Context) {
        runCatching {
            val dir = java.io.File(ctx.filesDir, "hero")
            val k = java.io.File(dir, "key").takeIf { it.exists() }?.readText()
            if (k != null) {
                val opts = android.graphics.BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }
                backdrop = android.graphics.BitmapFactory.decodeFile(java.io.File(dir, "bd.jpg").path, opts)?.asImageBitmap()
                logo = android.graphics.BitmapFactory.decodeFile(java.io.File(dir, "logo.png").path)?.asImageBitmap()
                key = k
            }
        }
        loaded = true
    }

    /** Saves [t]'s backdrop and logo for next launch (skipped if already saved). */
    suspend fun save(ctx: android.content.Context, t: Title, logoPath: String?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val dir = java.io.File(ctx.filesDir, "hero").apply { mkdirs() }
            val keyFile = java.io.File(dir, "key")
            if (keyFile.exists() && keyFile.readText() == t.key) return@runCatching
            val loader = coil.Coil.imageLoader(ctx)
            suspend fun fetch(url: String?): android.graphics.Bitmap? = url?.let {
                (loader.execute(coil.request.ImageRequest.Builder(ctx).data(it).allowHardware(false).build()).drawable
                    as? android.graphics.drawable.BitmapDrawable)?.bitmap
            }
            val bd = fetch(Tmdb.img(t.backdrop, "w1280")) ?: return@runCatching
            java.io.File(dir, "bd.jpg").outputStream().use { bd.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
            val lg = fetch(logoPath?.let { Tmdb.img(it, "w500") })
            val lf = java.io.File(dir, "logo.png")
            if (lg != null) lf.outputStream().use { lg.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } else lf.delete()
            keyFile.writeText(t.key)
        }
    }
}


/**
 * Some posters come with a white or cream frame printed into the artwork, which on a TV reads like a focus border.
 * This finds a plain light frame around the edge (up to 8% deep) and crops it off. Other posters are untouched.
 */
object TrimPosterFrame : coil.transform.Transformation {
    override val cacheKey = "trim-frame-1"

    override suspend fun transform(input: android.graphics.Bitmap, size: coil.size.Size): android.graphics.Bitmap {
        val w = input.width; val h = input.height
        if (w < 40 || h < 40) return input
        fun light(c: Int): Boolean {
            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            return mx > 190 && mx - mn < 45 // pale and unsaturated: white, cream, light grey
        }
        // How many rows/columns in from an edge are (almost all) light.
        fun depth(max: Int, lineLight: (Int) -> Float): Int {
            var d = 0
            while (d < max && lineLight(d) > 0.9f) d++
            return d
        }
        val maxX = (w * 0.08f).toInt(); val maxY = (h * 0.08f).toInt()
        val step = 4
        fun col(x: Int): Float { var n = 0; var t = 0; var y = 0; while (y < h) { t++; if (light(input.getPixel(x, y))) n++; y += step }; return n.toFloat() / t }
        fun row(y: Int): Float { var n = 0; var t = 0; var x = 0; while (x < w) { t++; if (light(input.getPixel(x, y))) n++; x += step }; return n.toFloat() / t }
        val l = depth(maxX) { col(it) }
        val r = depth(maxX) { col(w - 1 - it) }
        val t = depth(maxY) { row(it) }
        val b = depth(maxY) { row(h - 1 - it) }
        // Only a real frame: light on at least three sides.
        if (listOf(l, r, t, b).count { it >= 2 } < 3) return input
        val m = maxOf(l, r, t * w / h, b * w / h) + 2 // same proportion all round so the poster keeps its shape
        val mx = m.coerceAtMost(maxX); val my = (mx * h / w).coerceAtMost(maxY)
        return android.graphics.Bitmap.createBitmap(input, mx, my, w - 2 * mx, h - 2 * my)
    }
}
