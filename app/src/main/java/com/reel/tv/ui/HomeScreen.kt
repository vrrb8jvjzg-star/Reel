@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.reel.tv.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.DisposableEffect
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.animation.core.animateDpAsState
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.border
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import android.view.KeyEvent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.key
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.data.ConfigServer
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.MediaType
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import com.reel.tv.data.TitleDetails
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.Epg
import com.reel.tv.data.live.LiveStore
import kotlinx.coroutines.delay

/** What the big area at the top is showing. */
private sealed interface Hero {
    /** Nothing hovered (focus on the hero): cycle through Trakt trending. */
    data object Rotate : Hero
    /** A film/show is hovered: show it and play its trailer. */
    data class ForTitle(val title: Title) : Hero
    /** A live channel is hovered: play it in a box with its guide. */
    data class ForChannel(val channel: Channel) : Hero
}

private const val ROTATE_MS = 8000L

@Composable
fun HomeScreen(app: AppState) {
    val screen = Screen.Home.stateKey
    val prefsVersion by Prefs.version.collectAsState()
    val traktSynced by Trakt.synced.collectAsState()
    val cw by Library.continueWatching.collectAsState()
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(6000) // well after Home has settled
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Library.pruneUnaired() }
    }
    val liveChannels by LiveStore.channels.collectAsState()
    val liveRecents by LiveStore.recents.collectAsState()
    val epgVersion by Epg.version.collectAsState()
    val clock = rememberClock(60_000)

    // Last session's trending lists show instantly on a cold start (then refresh quietly), so the hero
    // doesn't wait for Trakt + TMDB before it can show anything.
    val appCtx = LocalContext.current.applicationContext
    val homeCache = LocalContext.current.getSharedPreferences("home_cache", android.content.Context.MODE_PRIVATE)
    fun loadCached(k: String) = runCatching {
        org.json.JSONArray(homeCache.getString(k, "[]")).let { a -> (0 until a.length()).map { Title.fromJson(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList())
    var trendingMovies by remember { mutableStateOf(loadCached("tm")) }
    var trendingShows by remember { mutableStateOf(loadCached("ts")) }
    // Back from playing something: it has moved to the front of Continue Watching, so that row goes back to its
    // first tile (the one you just watched).
    LaunchedEffect(cw.firstOrNull()?.let { "${it.title.key}:${it.season}:${it.episode}" }) {
        if (cw.isEmpty()) return@LaunchedEffect
        val rowsN = 1 + (if (trendingMovies.isNotEmpty()) 1 else 0) + (if (trendingShows.isNotEmpty()) 1 else 0) +
            Rows.cached(appCtx, Rows.anticipatedMovies.key).let { if (it.isEmpty()) 0 else 1 } +
            Rows.cached(appCtx, Rows.anticipatedShows.key).let { if (it.isEmpty()) 0 else 1 }
        HomeMemory.targets.keys.toList().forEach { j -> if (j >= 0 && j % rowsN == 0) HomeMemory.targets[j] = 0 }
    }
    var error by remember { mutableStateOf<String?>(null) }
    // Most Anticipated Movies / Shows: last session's lists at once, refreshed a little after Home settles.
    val homeCtx = LocalContext.current
    var anticipated by remember {
        mutableStateOf(listOf(Rows.anticipatedMovies, Rows.anticipatedShows).map { it.title to Rows.cached(homeCtx, it.key) })
    }
    LaunchedEffect(prefsVersion, traktSynced) {
        if (!Prefs.hasCatalogue) return@LaunchedEffect
        delay(8_000)
        val fresh = Rows.refresh(homeCtx, listOf(Rows.anticipatedMovies, Rows.anticipatedShows))
        anticipated = listOf(Rows.anticipatedMovies, Rows.anticipatedShows).map { s -> s.title to (fresh[s.key] ?: Rows.cached(homeCtx, s.key)) }
    }

    // Trakt trending when a Trakt app is set up, TMDB trending otherwise. Movies and shows load side by side.
    LaunchedEffect(prefsVersion, traktSynced) {
        if (!Prefs.hasCatalogue) return@LaunchedEffect
        error = null
        // With last session's lists already on screen, let the hero load first before refreshing them.
        if (trendingMovies.isNotEmpty()) delay(12_000)
        kotlinx.coroutines.coroutineScope {
            val m = async {
                runCatching {
                    if (Trakt.hasApp) Trakt.trending(MediaType.MOVIE, 30) else tmdb30("/trending/movie/week", MediaType.MOVIE)
                }.getOrElse { e -> error = e.message; runCatching { tmdb30("/trending/movie/week", MediaType.MOVIE) }.getOrDefault(emptyList()) }
            }
            val sh = async {
                runCatching {
                    if (Trakt.hasApp) Trakt.trending(MediaType.TV, 30) else tmdb30("/trending/tv/week", MediaType.TV)
                }.getOrElse { runCatching { tmdb30("/trending/tv/week", MediaType.TV) }.getOrDefault(emptyList()) }
            }
            val (mv, tv) = m.await() to sh.await()
            if (mv.isNotEmpty()) trendingMovies = mv
            if (tv.isNotEmpty()) trendingShows = tv
            homeCache.edit()
                .putString("tm", org.json.JSONArray(trendingMovies.map { it.toJson() }).toString())
                .putString("ts", org.json.JSONArray(trendingShows.map { it.toJson() }).toString())
                .apply()
            // Next launch's first hero (first trending film) gets its picture and logo saved ready to show.
            (trendingMovies.firstOrNull() ?: trendingShows.firstOrNull())?.let { first ->
                val d = runCatching { Tmdb.details(first.tmdbId, first.type) }.getOrNull()
                HeroPreload.save(appCtx, first, d?.logo)
            }
        }
    }

    val recentChannels = remember(liveChannels, liveRecents, epgVersion) {
        val byKey = liveChannels.associateBy { it.key }
        liveRecents.mapNotNull { byKey[it] }.take(5)
    }

    // Movies and shows alternate in the rotating hero.
    // Set once per visit, so a quiet refresh of the lists never swaps the title that's on screen.
    var rotation by remember { mutableStateOf<List<Title>>(emptyList()) }
    LaunchedEffect(trendingMovies, trendingShows) {
        if (rotation.isNotEmpty()) return@LaunchedEffect
        val m = trendingMovies.take(6)
        val s = trendingShows.take(6)
        rotation = (0 until maxOf(m.size, s.size)).flatMap { i -> listOfNotNull(m.getOrNull(i), s.getOrNull(i)) }
    }
    // Get the first couple of hero trailers ready (details + YouTube lookup) before they're needed.
    LaunchedEffect(rotation) {
        rotation.take(2).forEach { t ->
            launch {
                val d = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() ?: return@launch
                d.trailerKeys.firstOrNull()?.let { com.reel.tv.data.Trailers.resolve(it) }
            }
        }
    }

    var hero by remember { mutableStateOf<Hero>(Hero.Rotate) }
    var rotateIndex by remember { mutableIntStateOf(0) }
    var trailerShowing by remember { mutableStateOf(false) }

    val heroTitle: Title? = when (val h = hero) {
        is Hero.ForTitle -> h.title
        Hero.Rotate -> rotation.getOrNull(rotateIndex % maxOf(1, rotation.size))
        is Hero.ForChannel -> null
    }
    var heroDetails by remember { mutableStateOf<TitleDetails?>(null) }
    LaunchedEffect(heroTitle?.key) {
        val t = heroTitle ?: return@LaunchedEffect
        if (heroDetails?.title?.key != t.key) heroDetails = Tmdb.cachedDetails(t.tmdbId, t.type)
        if (heroDetails != null) return@LaunchedEffect
        delay(if (hero == Hero.Rotate) 0L else 400L) // don't hammer TMDB while scrolling quickly
        heroDetails = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
    }

    // Home is the view-based NativeHome (the old Compose layout below is no longer used).
    if (Prefs.hasCatalogue) {
        NativeHome(app, trendingMovies, trendingShows, cw, rotation, anticipated)
        return
    }
    if (!Prefs.hasCatalogue) {
        SetupPrompt(app)
        return
    }

    // One scrolling page, a screen at a time: hero alone, then Live TV, Continue Watching, Trending Movies, Trending TV Shows.
    // Which slot is at the top: -1 = the hero, 0.. = rows. Rows loop going down (the index just keeps counting),
    // and each slot slides up out of view under the top bar, like DebridStream.
    var slot by remember { mutableIntStateOf(HomeMemory.slot) }
    var keptSlot by remember { mutableIntStateOf(HomeMemory.slot) }
    val slotPos = remember { androidx.compose.animation.core.Animatable(HomeMemory.slot.toFloat()) }
    LaunchedEffect(slot) {
        HomeMemory.slot = slot
        withFrameNanos { } // let the frame that rebuilds the page for the new row finish before the slide starts
        // Even ease in and out: no fast jump followed by a slow creep at the end.
        slotPos.animateTo(slot.toFloat(), tween(300, easing = androidx.compose.animation.core.CubicBezierEasing(0.42f, 0f, 0.58f, 1f)))
        // Rows that have slid out of view are only taken down once everything is still, never on the slide's last frame.
        delay(250)
        keptSlot = slot
    }
    // Selected card in each visible row (by slot). Rows that leave the screen are put back to their first card.
    val targets = HomeMemory.targets
    var pageFocused by remember { mutableStateOf(false) }
    // Trending rotation: each title plays its trailer (with sound) and moves on when it ends;
    // titles without a trailer stay ~9 seconds.
    // Paused while the hero isn't selected (e.g. you've gone up to the top bar): it stays on the same title.
    val heroActive = slot == -1 && pageFocused
    LaunchedEffect(hero, rotation, rotateIndex, heroActive) {
        if (hero != Hero.Rotate || rotation.isEmpty() || !heroActive) return@LaunchedEffect
        delay(4_000)
        var waited = 0L
        while (!trailerShowing && waited < 10_000) { delay(250); waited += 250 }
        if (trailerShowing) {
            var played = 0L
            while (trailerShowing && played < 150_000) { delay(500); played += 500 }
        }
        rotateIndex = (rotateIndex + 1) % rotation.size
    }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    // The trailer keeps playing until the hero has completely slid away, so nothing on it changes mid-move.
    // The hero's trailer stops the moment you press down: that work lands in the frame before the slide starts,
    // instead of on the slide's last frame (which showed as a little jump at the end, worst after a trailer).
    val heroVisible = slot == -1
    val heroFocus = rememberRestoringFocus(app, screen, "hero", isDefault = false)
    // Opening Reel starts on the top bar (Home tab): trailers play, View Details stays hidden.
    LaunchedEffect(Unit) {
        if (!app.takeFreshStart(screen) || HomeMemory.started) return@LaunchedEffect
        HomeMemory.started = true
        // Start with the hero selected (Home shows grey on the top bar); Up or Back goes to the bar.
        // Re-asserted through start-up, since the system can hand focus elsewhere as the window opens.
        var tries = 0
        while (tries < 40 && !(app.homeReady && pageFocused && tries > 3)) {
            delay(100); tries++
            if (!pageFocused) runCatching { heroFocus.requestFocus() }
        }
    }
    val heroHasFocus = pageFocused && slot == -1
    // Live TV preview (option C): opened by pressing a tile once.
    var immersive by remember { mutableStateOf<Channel?>(null) }
    var immersiveOpen by remember { mutableStateOf(false) }
    val tileFocus = remember { mutableMapOf<String, FocusRequester>() }
    val tileBounds = remember { mutableMapOf<String, androidx.compose.ui.geometry.Rect>() }
    val rowEntry = remember { mutableMapOf<String, FocusRequester>() }
    BackHandler(enabled = immersiveOpen) { immersiveOpen = false }
    // Pressing ▼ on the top bar always lands on the hero.
    DisposableEffect(heroFocus) {
        app.contentEntry = heroFocus
        onDispose { if (app.contentEntry === heroFocus) app.contentEntry = null }
    }

    LaunchedEffect(Unit) { LogoCache.load(ctx); TrailerPlayers.warm(ctx) }
    // The first hero's picture and logo go into memory while the splash is up, so Home opens with them already there.
    LaunchedEffect(rotation.firstOrNull()?.key) {
        val t = rotation.firstOrNull() ?: return@LaunchedEffect
        if (HeroPreload.key == null) scope.launch {
            val d = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
            HeroPreload.save(ctx, t, d?.logo)
        }
        val loader = coil.Coil.imageLoader(ctx)
        val jobs = listOfNotNull(
            Tmdb.img(t.backdrop, "w1280"),
            LogoCache.get(t.key)?.let { Tmdb.img(it, "w500") },
        ).map { url -> scope.launch { runCatching { loader.execute(coil.request.ImageRequest.Builder(ctx).data(url).size(coil.size.Size.ORIGINAL).build()) } } }
        kotlinx.coroutines.withTimeoutOrNull(2_000) { jobs.forEach { it.join() } }
        app.homeReady = true
    }
    LaunchedEffect(Unit) { delay(2_500); app.homeReady = true }
    // Warm the image cache so artwork and logos are ready before you reach them.
    LaunchedEffect(trendingMovies, trendingShows, cw) {
        val loader = coil.Coil.imageLoader(ctx)
        // Only once the first hero is on screen, and one picture at a time: firing them all at once (as after a
        // crash, when nothing is in memory) briefly used a lot of memory and made the first scrolls crawl.
        while (!app.homeReady) delay(100)
        delay(600)
        suspend fun one(req: coil.request.ImageRequest) { runCatching { loader.execute(req) } }
        // Hero backdrops at screen size (the "original" files can be 4K, far too big to hold in memory).
        rotation.take(4).mapNotNull { Tmdb.img(it.backdrop, "original") }.forEach {
            one(coil.request.ImageRequest.Builder(ctx).data(it).build())
        }
        // The first few cards of each row decoded and ready in memory (same size the cards ask for)...
        val soon = (cw.take(4).flatMap { listOf(Tmdb.img(it.title.poster, "w500"), Tmdb.img(it.title.backdrop ?: it.title.poster, "w1280")) } +
            (trendingMovies.take(5) + trendingShows.take(5)).flatMap { listOf(Tmdb.img(it.poster, "w500"), Tmdb.img(it.backdrop, "w1280")) })
        soon.filterNotNull().distinct().forEach {
            one(coil.request.ImageRequest.Builder(ctx).data(it).size(if ("/w500/" in it) POSTER_PX else WIDE_PX).build())
        }
        // ...and the rest just downloaded to storage, so they open instantly without using up memory.
        // Held back a few seconds so they never compete with the hero's first picture and trailer.
        delay(15_000)
        val later = (trendingMovies.drop(5).take(5) + trendingShows.drop(5).take(5)).flatMap { listOf(Tmdb.img(it.poster, "w500"), Tmdb.img(it.backdrop, "w1280")) } +
            rotation.drop(4).mapNotNull { Tmdb.img(it.backdrop, "original") }
        later.filterNotNull().distinct().forEach {
            loader.enqueue(
                coil.request.ImageRequest.Builder(ctx).data(it)
                    .memoryCachePolicy(coil.request.CachePolicy.DISABLED).size(64, 64) // only to save the file to storage; a tiny decode costs almost nothing
                    .build()
            )
        }
    }
    // Fetch details (and title-logo images) up front so a card or the hero shows its logo straight away,
    // instead of the plain title swapping to the logo a moment later.
    LaunchedEffect(trendingMovies, trendingShows) {
        val loader = coil.Coil.imageLoader(ctx)
        delay(4_000)
        val titles = (rotation.take(2) + trendingMovies.take(4) + trendingShows.take(4) + rotation + trendingMovies.take(8) + trendingShows.take(8)).distinctBy { it.key }
        titles.chunked(2).forEach { batch ->
            batch.map { t ->
                scope.launch {
                    val d = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() ?: return@launch
                    d.logo?.let { loader.enqueue(coil.request.ImageRequest.Builder(ctx).data(Tmdb.img(it, "w500")).size(coil.size.Size.ORIGINAL).build()) }
                }
            }.forEach { it.join() }
        }
    }

    val rows = buildList {
        if (cw.isNotEmpty()) add("cw")
        if (trendingMovies.isNotEmpty()) add("tm")
        if (trendingShows.isNotEmpty()) add("ts")
    }

    val n = rows.size
    fun rowCount(j: Int): Int = when (rows.getOrNull(((j % maxOf(n, 1)) + maxOf(n, 1)) % maxOf(n, 1))) {
        "cw" -> cw.size
        "tm" -> trendingMovies.size.coerceAtMost(30)
        "ts" -> trendingShows.size.coerceAtMost(30)
        else -> 0
    }
    // Rows out of sight go back to their first card (never seen happening).
    LaunchedEffect(slot) {
        delay(400)
        targets.keys.filter { it < slot - 1 || it > slot + 2 }.forEach { targets.remove(it) }
        if (slot >= 0) targets.remove(slot - 1)
    }
    fun pressOk(long: Boolean) {
        if (slot < 0) { if (!long) heroTitle?.let { app.openDetails(it) }; return }
        val i = targets[slot] ?: 0
        when (rows.getOrNull(slot % n)) {
            "cw" -> cw.getOrNull(i)?.let { if (long) app.openDetails(it.title) else app.playContinue(it) }
            "tm" -> trendingMovies.getOrNull(i)?.let { app.openDetails(it) }
            "ts" -> trendingShows.getOrNull(i)?.let { app.openDetails(it) }
        }
    }
    // DebridStream-style backdrop: no picture, just a soft wash of the hero's own colour spreading across the whole
    // page behind it and fading out into the page colour. One gradient draw per frame.
    var washColor by remember { mutableStateOf(Color(0xFF6A5ACD)) }
    LaunchedEffect(heroTitle?.backdrop) {
        val path = heroTitle?.backdrop ?: return@LaunchedEffect
        val bmp = runCatching {
            val r = coil.Coil.imageLoader(ctx).execute(
                coil.request.ImageRequest.Builder(ctx).data(Tmdb.img(path, "w300")).size(24, 14).allowHardware(false).build()
            )
            (r.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }.getOrNull() ?: return@LaunchedEffect
        washColor = vividAverage(bmp)
    }
    val wash by androidx.compose.animation.animateColorAsState(washColor, tween(600), label = "heroWash")
    val ambient by animateFloatAsState(if (slot < 0) 1f else 0f, tween(if (slot < 0) 450 else 250), label = "ambient")
    if (ambient > 0.01f) {
        // Like DebridStream: the whole page takes on the hero's colour, brightest at the top, deepening towards the
        // bottom, with a gentle darker sweep from the left. Two gradient draws, no pictures.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = ambient
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
            }.drawBehind {
                // As in DebridStream's: full, bright colour across the top (behind the bar and logo), deepening to a dark
                // shade of the same colour at the bottom.
                val bright = androidx.compose.ui.graphics.lerp(wash, Color.White, 0.06f)
                val mid = androidx.compose.ui.graphics.lerp(wash, Color.Black, 0.3f)
                val deep = androidx.compose.ui.graphics.lerp(wash, Color.Black, 0.72f)
                drawRect(Brush.verticalGradient(0f to bright, 0.5f to mid, 1f to deep))
                drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.18f), 0.3f to Color.Transparent))
            }
        )
    }
    Box(
        Modifier.fillMaxSize()
            // The whole page is one focus target that moves the hero/rows itself, so focus can never get lost
            // between rows. Up from the hero goes to the top bar.
            .focusRequester(heroFocus)
            .onFocusChanged { pageFocused = it.isFocused; if (it.isFocused) app.rememberFocus(screen, "hero") }
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent
                val code = k.keyCode
                if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN &&
                    code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return@onPreviewKeyEvent false
                if (k.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent true
                com.reel.tv.Perf.mark(when (code) { KeyEvent.KEYCODE_DPAD_UP -> "UP"; KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"; KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"; else -> "RIGHT" })
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (k.repeatCount > 0) return@onPreviewKeyEvent true
                        when {
                            slot < 0 -> runCatching { app.navFocus?.requestFocus() }
                            n == 0 || slot % n == 0 -> scope.launch {
                                // Back to the top from the first row (from any lap of the loop) brings the hero back.
                                if (slot != 0) { slotPos.snapTo(0f) }
                                slot = -1
                            }
                            else -> slot -= 1
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (k.repeatCount == 0 && n > 0) { hero = Hero.Rotate; slot += 1 }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val step = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                        if (slot < 0) {
                            if (rotation.size > 1) {
                                hero = Hero.Rotate
                                rotateIndex = ((rotateIndex + step) % rotation.size + rotation.size) % rotation.size
                            }
                        } else {
                            val c = rowCount(slot)
                            if (c > 0) targets[slot] = ((targets[slot] ?: 0) + step).coerceIn(0, c - 1)
                        }
                    }
                }
                true
            }
            .dpadClickable({ pressOk(false) }, { pressOk(true) })
    ) {
        fun slotY(j: Float): Float = if (j <= 0f) (j + 1f) * HERO_SLOT else HERO_SLOT + j * ROW_SLOT
        // Only the set of slots is decided here (changes once per row); the sliding itself is applied while laying out,
        // so the page isn't rebuilt on every animation frame (that's what made moves jump then creep on the Fire TV).

        // Everything disappears as it slides up under the top bar. Slots move as GPU layers, so sliding doesn't
        // redraw their pictures every frame (the Fire TV was dropping frames, which looked like a jump then a creep).
        Box(Modifier.fillMaxSize().padding(top = PAGE_TOP.dp).clipToBounds()) {
        // Rows are built when you press (in the frame before the slide begins) and removed after it has settled, so
        // nothing is built or thrown away while the page is moving.
        // Pressing quickly: whatever is passing across the screen right now is built too (never a blank page).
        val posSlot by remember { derivedStateOf { kotlin.math.floor(slotPos.value).toInt() } }
        val slotsNow = (((slot - 1)..(slot + 2)) + ((keptSlot - 1)..(keptSlot + 2)) + ((posSlot - 1)..(posSlot + 2)))
            .distinct().sorted()
        for (j in slotsNow) {
            if (j < -1 || (j >= 0 && n == 0)) continue
            val h = if (j < 0) HERO_SLOT else ROW_SLOT
            fun yNow(): Float = PAGE_TOP + slotY(j.toFloat()) - slotY(slotPos.value)
            val onScreen by remember(j) { derivedStateOf { val y = yNow(); y + h > PAGE_TOP + 1 && y < 540f } }
            key(j) {
                Box(Modifier.graphicsLayer { translationY = (yNow() - PAGE_TOP).dp.toPx() }.fillMaxWidth().height(h.dp)) {
                    if (j < 0) {
            val shape = RoundedCornerShape(16.dp)
            Box(
                Modifier.padding(horizontal = 40.dp).fillMaxWidth().height(HERO_H.dp)
                    .clip(shape).background(Surface2)
                    .border(if (heroHasFocus) 1.25.dp else 0.5.dp, Color.White.copy(alpha = if (heroHasFocus) 0.9f else 0.08f), shape)
            ) {
                HeroBackground(
                    heroTitle, heroDetails, trailerDelayMs = 600,
                    // Keeps playing (and the hero stays on this title) while you're up on the top bar; it only
                    // stops when you move down into the rows or leave Home.
                    playTrailer = heroVisible,
                    onTrailerShowing = { trailerShowing = it },
                )
                HeroCopy(
                    heroTitle, heroDetails, compact = trailerShowing && slot == -1,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 36.dp, bottom = 34.dp),
                ) {
                    // Only shows once you move down onto the hero.
                    val a by animateFloatAsState(if (heroHasFocus) 1f else 0f, tween(200), label = "viewDetails")
                    // Not focusable itself: the page owns focus and OK opens the title.
                    Box(
                        Modifier.graphicsLayer { alpha = a }
                            .clip(RoundedCornerShape(50)).background(Color.White).height(30.dp).padding(horizontal = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("View Details", color = Color(0xFF111111), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                }
                if (rotation.size > 1) {
                    Row(
                        Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        for (i in rotation.indices) {
                            val on = i == rotateIndex % rotation.size
                            Box(Modifier.size(if (on) 11.dp else 3.5.dp, 3.5.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = if (on) 1f else 0.35f)))
                        }
                    }
                }
            }
                    } else {
                        val kind = rows[j % n]
                        val active = pageFocused && slot == j
                        val target = (targets[j] ?: 0).coerceIn(0, maxOf(0, rowCount(j) - 1))
                        when (kind) {
                            "cw" -> ShelfRow(
                                "Continue Watching", cw.size, allWide = false, target = target, active = active, visible = { onScreen },
                                info = { i -> cw.getOrNull(i)?.let { TrendingInfo(it.title) } },
                            ) { i, wide, near, settled ->
                                // Resting on a Continue Watching tile looks its link up ahead, so Play starts quicker.
                                if (settled) LaunchedEffect(cw[i].title.key, cw[i].season, cw[i].episode) {
                                    delay(500); Launcher.prefetch(cw[i].title, cw[i].season, cw[i].episode)
                                }
                                TrendingShelfCard(cw[i].title, wide, near, settled)
                                ContinueOverlay(cw[i], wide)
                            }
                            else -> {
                                val list = if (kind == "tm") trendingMovies else trendingShows
                                ShelfRow(
                                    if (kind == "tm") "Trending Movies" else "Trending TV Shows", list.size.coerceAtMost(30), allWide = false,
                                    target = target, active = active, visible = { onScreen },
                                    info = { i -> list.getOrNull(i)?.let { TrendingInfo(it) } },
                                ) { i, wide, near, settled -> TrendingShelfCard(list[i], wide, near, settled) }
                            }
                        }
                    }
                }
            }
        }
        }
        if (error != null && trendingMovies.isEmpty()) {
            Text("Couldn't Load Trending: $error", color = TextSecondary, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomStart).padding(start = 40.dp, bottom = 12.dp))
        }
    }
}

/** TMDB gives 20 a page: two pages, 30 titles. */
private suspend fun tmdb30(path: String, type: MediaType): List<Title> =
    (Tmdb.list(path, type) + runCatching { Tmdb.list(path, type, page = 2) }.getOrDefault(emptyList())).distinctBy { it.key }.take(30)

private const val PAGE_TOP = 50f
private const val HERO_H = 430f
private const val HERO_SLOT = 440f // hero + the 10dp gap that matches the one above it
private const val ROW_SLOT = 378f

/** Where Home was (hero or which row), so coming back from a details page lands in the same place. */
/** Where you were on a page of rows: which row, and which card in each row. */
internal open class RowMemory(var slot: Int) {
    /** Which hero title was showing (kept while the page is rebuilt behind a details page). */
    var heroIndex = 0
    /** Set after the app's first Home open (only then does focus start on the top bar). */
    var started = false
    val targets = androidx.compose.runtime.mutableStateMapOf<Int, Int>()
}
internal object HomeMemory : RowMemory(-1)
internal object WatchMemory : RowMemory(0)
internal object ShowsMemory : RowMemory(-1)
internal object MoviesMemory : RowMemory(-1)

/** Continue Watching: a still of the show with its title and episode on the picture (no trailer). */
@Composable
private fun ContinueTile(app: AppState, screen: String, item: com.reel.tv.data.ContinueItem, focusRequester: FocusRequester?, onFocus: () -> Unit) {
    val ep = if (item.season != null) "S${item.season}:E${item.episode}" else null
    Column(Modifier.width(224.dp)) {
        TvCard(
            app, screen, "cw:" + item.title.key, width = 224.dp, height = 126.dp, shape = RoundedCornerShape(11.dp),
            scaleOnFocus = false, focusRequester = focusRequester, onFocus = onFocus,
            onLongClick = { app.openDetails(item.title) }, onMenu = { app.openDetails(item.title) },
            onClick = { app.playContinue(item) },
        ) {
            AsyncImage(Tmdb.img(item.title.backdrop ?: item.title.poster, "w780"), item.title.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))))
            // Title and episode flag share the bottom line, so the title can never run into the flag.
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 10.dp, end = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    item.title.name.uppercase(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.2.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                if (ep != null) Text(
                    ep, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            if (item.fraction > 0.01f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(item.fraction).background(Accent))
                }
            }
        }
    }
}

@Composable
private fun RowTitle(name: String, sub: String? = null) {
    Row(Modifier.padding(start = 40.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text("   $sub", color = TextSecondary, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HomeRow(name: String, sub: String? = null, content: LazyListScope.() -> Unit) {
    Column {
        RowTitle(name, sub)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberPivotScrollSpec(40f)) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(start = 40.dp, end = 600.dp, top = 8.dp, bottom = 8.dp),
                content = content,
            )
        }
    }
}

/**
 * UHF / DebridStream-style row: posters, and the one you're on opens out into a wide picture that plays its
 * trailer (filled, never stretched), with its details underneath. Trending rows get big outline numbers.
 * The card you're on always sits at the left, so the row glides instead of jumping.
 */
@Composable
private fun FeatureRow(app: AppState, screen: String, name: String, titles: List<Title>, ranked: Boolean, entry: FocusRequester, onFocus: (Title) -> Unit) {
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var inside by remember { mutableStateOf(false) }
    var entering by remember { mutableStateOf(false) }
    var current by remember { mutableIntStateOf(0) }
    var glide by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val first = entry
    Column(
        Modifier.onFocusChanged {
            val was = inside
            inside = it.hasFocus
            if (!it.hasFocus) {
                // Leaving the row resets it, so coming back always starts at number 1.
                scope.launch { rowState.scrollToItem(0) }
            } else if (!was) {
                // Just arrived from the row above/below: whichever card the remote landed on, go to number 1,
                // with the row at its start so number 1 is fully on screen.
                entering = true
                scope.launch {
                    withFrameNanos { }
                    glide?.cancel()
                    rowState.scrollToItem(0)
                    if (current != 0) runCatching { first.requestFocus() }
                    withFrameNanos { }
                    entering = false
                }
            }
        }
    ) {
        Row(Modifier.padding(start = 24.dp, bottom = 4.dp)) {
            Text(name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyRow(
                state = rowState,
                // Rows you're not on are a tight poster wall: no numbers, no gaps.
                horizontalArrangement = Arrangement.spacedBy(if (inside) 6.dp else 0.dp),
                // Unfocused posters sit where the focused card's white ring sits, so the gap under the heading never changes.
                contentPadding = PaddingValues(start = if (inside) 14.dp else 24.dp, end = 700.dp, top = if (inside) 8.dp else 4.5.dp, bottom = 8.dp),
            ) {
                itemsIndexed(titles.take(if (ranked) 10 else 20), key = { _, t -> name + t.key }) { i, t ->
                    FeatureCard(app, screen, t, rank = if (ranked) i + 1 else null, rowFocused = inside, focusRequester = if (i == 0) first else null, onFocus = {
                        current = i
                        onFocus(t)
                        if (!inside || entering) return@FeatureCard // the row sends you to number 1 at the start (above)
                        glide?.cancel()
                        glide = scope.launch {
                            // Let the previous card settle, then glide to this card's exact start (index-anchored,
                            // so it always ends with the number and card fully on screen).
                            withFrameNanos { }
                            withFrameNanos { }
                            rowState.animateScrollToItem(i)
                        }
                    })
                }
            }
        }
    }
}

private const val CARD_H = 216
private const val FOCUS_H = 238
private const val POSTER_W = 144f
private const val WIDE_W = 423f

@Composable
private fun FeatureCard(app: AppState, screen: String, t: Title, rank: Int?, rowFocused: Boolean, focusRequester: FocusRequester?, onFocus: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // The card you land on grows smoothly; the one you leave snaps back (so the row never overshoots).
    val grow = remember { androidx.compose.animation.core.Animatable(POSTER_W) }
    LaunchedEffect(focused) {
        if (focused) grow.animateTo(WIDE_W, tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing)) else grow.snapTo(POSTER_W)
    }
    val f = (grow.value - POSTER_W) / (WIDE_W - POSTER_W)
    val w = grow.value.dp
    val h = (CARD_H + (FOCUS_H - CARD_H) * f).dp
    var details by remember(t.key) { mutableStateOf(Tmdb.cachedDetails(t.tmdbId, t.type)) }
    // Trailer only once you've settled on a card, so moving along the row stays smooth.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(focused, t.key) {
        armed = false
        if (focused) {
            if (details == null) details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
            delay(800)
            armed = true
        }
    }
    Row(verticalAlignment = Alignment.Top) {
        if (rank != null) {
            // Number tight against its card. On the card you're on it is fully visible; on the other cards in the
            // row you're on it peeks out clearly; on rows you're not on it tucks in so five posters fit.
            var glyphW by remember { mutableIntStateOf(0) }
            val density = androidx.compose.ui.platform.LocalDensity.current
            val glyph = with(density) { glyphW.toDp() }
            val target = when {
                !rowFocused -> 0.dp
                glyphW == 0 -> 30.dp
                focused -> glyph - 6.dp
                else -> glyph * 0.62f
            }
            // Changes instantly: an animating number width kept moving cards after the row had lined up,
            // which pushed the number (or the whole first card) off the left edge.
            val numW = target
            Box(Modifier.width(numW).height(if (rowFocused) FOCUS_H.dp else CARD_H.dp), contentAlignment = Alignment.BottomStart) {
                Text(
                    rank.toString(),
                    style = TextStyle(
                        fontSize = 118.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-4).sp,
                        color = Color.White.copy(alpha = if (!rowFocused) 0f else if (focused) 0.8f else 0.55f), drawStyle = Stroke(width = 4f),
                    ),
                    maxLines = 1, softWrap = false,
                    modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).offset(y = 16.dp)
                        .onSizeChanged { glyphW = it.width },
                )
            }
        }
        Column(Modifier.width(w).onFocusChanged { focused = it.hasFocus }) {
            // Every card sits on the same bottom line; the one you're on grows upwards and sideways.
            Box(Modifier.height(if (rowFocused) FOCUS_H.dp else CARD_H.dp), contentAlignment = Alignment.BottomStart) {
            TvCard(
                app, screen, focusKey = t.key, width = w, height = h,
                shape = RoundedCornerShape(if (rowFocused) 12.dp else 0.dp), scaleOnFocus = false, focusRequester = focusRequester,
                onFocus = onFocus, onClick = { app.openDetails(t) },
            ) { fc ->
                if (fc) {
                    AsyncImage(Tmdb.img(t.backdrop ?: t.poster, "w1280"), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (armed && Prefs.trailerAutoplay) TrailerLayer(details?.trailerKeys?.firstOrNull(), delayMs = 0)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
                    TitleArt(
                        t, details, Modifier.align(Alignment.BottomStart).padding(14.dp),
                        logoModifier = Modifier.width(200.dp).heightIn(max = 60.dp), fontSize = 24.sp,
                    )
                } else {
                    AsyncImage(Tmdb.img(t.poster, "w500"), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            }
            // Details under the card you're on (fixed height so the page never jumps).
            // Only the row you're on keeps room for details, so the gap to the next row stays even.
            Box(Modifier.height(if (rowFocused) 78.dp else 0.dp).padding(top = if (rowFocused) 8.dp else 0.dp)) {
                if (focused) Column {
                    MetaLine(t, details, fontSize = 11.5.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(shortText(t.overview), color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** UHF-style channel tile: the logo fits neatly inside a light card, with what's on now underneath. */
@Composable
private fun HomeChannelTile(app: AppState, screen: String, ch: Channel, clock: Long, focusRequester: FocusRequester?, modifier: Modifier = Modifier, onFocus: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) {
    val now = Epg.now(ch, clock)
    Column(Modifier.width(224.dp)) {
        TvCard(app, screen, "ch:" + ch.key, width = 224.dp, height = 126.dp, modifier = modifier, shape = RoundedCornerShape(11.dp), scaleOnFocus = false, focusRequester = focusRequester, onFocus = onFocus, onLongClick = onLongClick, onClick = onClick) {
            Box(Modifier.fillMaxSize().background(Color(0xFFF1F2F5)))
            SharpChannelLogo(ch, Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 26.dp))
            Text(
                "LIVE", color = Color.White, fontSize = 7.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFE50914))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
            if (now != null) {
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 7.dp)) { ProgressLine(now.progress(clock), dark = true) }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(now?.title ?: ch.name, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(1.dp))
        Text(ch.name, color = TextSecondary, fontSize = 9.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Channel logo at the best resolution we can find, always fitted inside its box (never cropped or overlapping). */
@Composable
private fun SharpChannelLogo(ch: Channel, modifier: Modifier) {
    var url by remember(ch.key) { mutableStateOf(ch.logo) }
    LaunchedEffect(ch.key, ch.logo) { url = runCatching { com.reel.tv.data.live.Logos.best(ch) }.getOrNull() ?: ch.logo }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (url != null) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(LocalContext.current).data(url).size(coil.size.Size.ORIGINAL).crossfade(true).build(),
                contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(ch.name.take(14), color = Color(0xFF333333), fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        }
    }
}

/** C1: while a Live TV tile is highlighted, the channel plays across the whole hero with what's on now. */
@Composable
private fun HeroLive(ch: Channel, clock: Long, epgVersion: Int, playing: Boolean) {
    val now = remember(ch.key, clock, epgVersion) { Epg.now(ch, clock) }
    val next = remember(ch.key, clock, epgVersion) { Epg.between(ch, clock, clock + 6 * 3600_000L).firstOrNull { it.start > clock } }
    Box(Modifier.fillMaxSize()) {
        LivePreview(if (playing) ch else null, enabled = Prefs.livePreview, modifier = Modifier.fillMaxSize(), showLogo = false)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.94f), 0.4f to Bg.copy(alpha = 0.7f), 0.72f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Bg.copy(alpha = 0.6f))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 34.dp, bottom = 30.dp).width(480.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(76.dp, 43.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFF1F2F5))) {
                    SharpChannelLogo(ch, Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 6.dp))
                }
                Spacer(Modifier.width(11.dp))
                Column {
                    Text(ch.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(ch.group, ch.number.toString()).filter { it.isNotBlank() && it != "0" }.joinToString(" · "), color = TextSecondary, fontSize = 9.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (now != null) {
                Text("●  LIVE NOW", color = Color(0xFFFF4D57), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
                Spacer(Modifier.height(3.dp))
                Text(now.title, color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(timeRange(now), color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    ProgressLine(now.progress(clock), Modifier.width(170.dp))
                    Spacer(Modifier.width(8.dp))
                    val left = ((now.stop - clock) / 60_000).coerceAtLeast(0)
                    Text(if (left >= 60) "${left / 60}h ${left % 60}m Left" else "${left}m Left", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
                if (now.desc.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    Text(now.desc, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text("No Guide Information", color = TextSecondary, fontSize = 10.sp)
            }
            next?.let {
                Spacer(Modifier.height(6.dp))
                Text("Next · ${timeOf(it.start)}  ${it.title}", color = TextPrimary.copy(alpha = 0.85f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(10.dp))
            Text("OK to watch  ·  Hold OK for the TV Guide", color = TextPrimary.copy(alpha = 0.6f), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * Option C: after you press a Live TV tile, the hero grows smoothly into a near full-screen preview
 * (the top bar slides away), with your recent channels along the bottom.
 * ◀ ▶ switches the preview, OK watches full screen, ▲/▼/Back go back to the page.
 */
@Composable
private fun LiveImmersive(
    app: AppState,
    channels: List<Channel>,
    start: Channel,
    clock: Long,
    epgVersion: Int,
    visible: Boolean,
    from: androidx.compose.ui.geometry.Rect?,
    onChannel: (Channel) -> Unit,
    onExit: (direction: Int) -> Unit,
) {
    val t by animateFloatAsState(if (visible) 1f else 0f, tween(460, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "immersive")
    LaunchedEffect(t) { app.navHidden = t }
    if (t <= 0.001f && !visible) return
    var current by remember { mutableStateOf(start) }
    val requesters = remember(channels) { channels.associate { it.key to FocusRequester() } }
    LaunchedEffect(visible) {
        if (visible) {
            current = start
            delay(60)
            runCatching { requesters[start.key]?.requestFocus() }
        }
    }
    val now = remember(current.key, clock, epgVersion) { Epg.now(current, clock) }
    val next = remember(current.key, clock, epgVersion) { Epg.between(current, clock, clock + 6 * 3600_000L).firstOrNull { it.start > clock } }

    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // The page behind fades out completely, so no rows show around the preview.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = t }.background(Bg))
        // Grow from the exact tile you pressed to almost the whole screen.
        fun lerp(a: androidx.compose.ui.unit.Dp, b: androidx.compose.ui.unit.Dp) = a + (b - a) * t
        val start = with(density) {
            from?.let { listOf(it.left.toDp(), it.top.toDp(), it.width.toDp(), it.height.toDp()) }
        } ?: listOf(40.dp, 42.dp, maxWidth - 80.dp, 404.dp)
        val left = lerp(start[0], 14.dp)
        val top = lerp(start[1], 12.dp)
        val width = lerp(start[2], maxWidth - 28.dp)
        val height = lerp(start[3], maxHeight - 24.dp)
        val shape = RoundedCornerShape(lerp(11.dp, 18.dp))
        Box(
            Modifier
                .offset(x = left, y = top)
                .size(width, height)
                .clip(shape)
                .background(Color.Black)
                .onPreviewKeyEvent { ev ->
                    if (ev.nativeKeyEvent.action != android.view.KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                    when (ev.nativeKeyEvent.keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_UP -> { onExit(-1); true }
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> { onExit(1); true }
                        android.view.KeyEvent.KEYCODE_BACK -> { onExit(0); true }
                        else -> false
                    }
                }
        ) {
            LivePreview(current, enabled = true, modifier = Modifier.fillMaxSize(), showLogo = true, delayMs = 250)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.88f), 0.32f to Bg.copy(alpha = 0.55f), 0.6f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Bg.copy(alpha = 0.75f))))

            // What's on
            Column(Modifier.padding(start = 64.dp, top = 40.dp).width(470.dp).graphicsLayer { alpha = t }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(80.dp, 45.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFF1F2F5))) {
                        SharpChannelLogo(current, Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 7.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(current.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(current.group, current.number.toString()).filter { it.isNotBlank() && it != "0" }.joinToString(" · "), color = TextSecondary, fontSize = 9.sp, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (now != null) {
                    Text("●  LIVE NOW · PREVIEW", color = Color(0xFFFF4D57), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
                    Spacer(Modifier.height(3.dp))
                    Text(now.title, color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(timeRange(now), color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        ProgressLine(now.progress(clock), Modifier.width(170.dp))
                        Spacer(Modifier.width(8.dp))
                        val leftMin = ((now.stop - clock) / 60_000).coerceAtLeast(0)
                        Text(if (leftMin >= 60) "${leftMin / 60}h ${leftMin % 60}m Left" else "${leftMin}m Left", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (now.desc.isNotBlank()) {
                        Spacer(Modifier.height(7.dp))
                        Text(now.desc, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text("No Guide Information", color = TextSecondary, fontSize = 10.sp)
                }
                next?.let {
                    Spacer(Modifier.height(6.dp))
                    Text("Next · ${timeOf(it.start)}  ${it.title}", color = TextPrimary.copy(alpha = 0.85f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.glass(RoundedCornerShape(50)).height(22.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(11.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Press OK again to watch full screen  ·  Hold OK for the TV Guide", color = Color.White, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // Your channels along the bottom (slides up as the preview opens).
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .graphicsLayer { alpha = t; translationY = (1f - t) * 60.dp.toPx() }
                    .padding(start = 18.dp, end = 18.dp, bottom = 16.dp)
            ) {
                Text("Live TV · Recently Watched", color = TextPrimary.copy(alpha = 0.9f), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 9.dp, bottom = 6.dp))
                Box(Modifier.fillMaxWidth().glass(RoundedCornerShape(12.dp)).padding(vertical = 2.dp)) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        items(channels, key = { "imm:" + it.key }) { ch ->
                            val p = Epg.now(ch, clock)
                            TvCard(
                                app, Screen.Home.stateKey, "imm:" + ch.key, width = 118.dp, height = 66.dp,
                                shape = RoundedCornerShape(8.dp), scaleOnFocus = false, focusRequester = requesters[ch.key],
                                onFocus = { current = ch; onChannel(ch) },
                                onLongClick = { app.push(Screen.Guide(ch.group)) },
                                onClick = { app.playLive(ch, LiveStore.GROUP_RECENT) },
                            ) {
                                Box(Modifier.fillMaxSize().background(Color(0xFFF1F2F5)))
                                SharpChannelLogo(ch, Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp))
                                Text(
                                    "LIVE", color = Color.White, fontSize = 5.5.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFE50914))
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                )
                                if (p != null) Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 5.dp)) { ProgressLine(p.progress(clock), dark = true) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Title logo, details and the View Details button. While a trailer plays, only the logo and button stay. */
@Composable
private fun HeroCopy(t: Title?, d: TitleDetails?, compact: Boolean, modifier: Modifier, button: @Composable () -> Unit) {
    Column(modifier.width(460.dp)) {
        if (t != null) {
            TitleArt(
                t, d?.takeIf { it.title.key == t.key }, Modifier,
                logoModifier = Modifier.heightIn(max = if (compact) 58.dp else 76.dp).width(if (compact) 250.dp else 320.dp),
                fontSize = if (compact) 24.sp else 32.sp, minHeight = if (compact) 58.dp else 76.dp,
            )
            androidx.compose.animation.AnimatedVisibility(visible = !compact) {
                Column {
                    Spacer(Modifier.height(9.dp))
                    MetaLine(t, d?.takeIf { it.title.key == t.key }, fontSize = 11.5.sp)
                    Spacer(Modifier.height(7.dp))
                    Text(shortText(t.overview), color = TextSecondary, fontSize = 11.sp, lineHeight = 15.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(13.dp))
        }
        button()
    }
}

@Composable
fun MetaLine(t: Title, d: TitleDetails?, fontSize: androidx.compose.ui.unit.TextUnit = 13.sp, full: Boolean = true) {
    // Rating · Year · Genres · age badge · Runtime (or seasons)
    // Long genre names (e.g. "Action & Adventure · Sci-Fi & Fantasy") get two, so the line never runs off the edge.
    val genres = d?.genres?.let { g -> g.take(3).joinToString(" · ").takeIf { it.length <= 30 } ?: g.take(2).joinToString(" · ") }
        ?.takeIf { it.isNotBlank() }
    val length = if (t.type == MediaType.MOVIE) d?.runtime?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" }
        else d?.seasons?.size?.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" }
    val gap = (fontSize.value * 0.75f).dp
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (t.rating > 0) {
            val pct = (t.rating * 10).toInt()
            // Thumb: red up to 40%, orange 41-59%, green 60% and over.
            val c = when { pct <= 40 -> Color(0xFFE5484D); pct < 60 -> Color(0xFFF5A623); else -> Color(0xFF3DDC84) }
            val iconSize = with(androidx.compose.ui.platform.LocalDensity.current) { (fontSize.toPx() * 1.05f).toDp() }
            Icon(Icons.Default.ThumbUp, contentDescription = null, tint = c, modifier = Modifier.size(iconSize))
            Spacer(Modifier.width(4.dp))
            Text("$pct%", color = c, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.width(gap))
        }
        listOfNotNull(t.year.takeIf { it.isNotBlank() }, genres).forEach {
            Text(it, color = TextPrimary, fontSize = fontSize, maxLines = 1)
            Spacer(Modifier.width(gap))
        }
        if (full) {
            d?.certification?.let { AgeBadge(it, fontSize); Spacer(Modifier.width(gap)) }
            length?.let { Text(it, color = TextPrimary, fontSize = fontSize, maxLines = 1) }
        }
    }
}

/** Age rating as its proper symbol: UK (BBFC) ratings as coloured discs, anything else (e.g. US) as an outlined tag. */
@Composable
fun AgeBadge(cert: String, fontSize: androidx.compose.ui.unit.TextUnit) {
    val c = cert.trim().uppercase()
    val bbfc = when (c) {
        "U" -> Color(0xFF00A651); "PG" -> Color(0xFFF2B705); "12", "12A" -> Color(0xFFF58025)
        "15" -> Color(0xFFE5007E); "18" -> Color(0xFFD6001C); "R18" -> Color(0xFF6A2C91)
        else -> null
    }
    val d = with(androidx.compose.ui.platform.LocalDensity.current) { (fontSize.toPx() * 1.55f).toDp() }
    if (bbfc != null) {
        Box(
            Modifier.size(d).clip(androidx.compose.foundation.shape.CircleShape).background(bbfc)
                .border(1.5.dp, Color.White.copy(alpha = 0.9f), androidx.compose.foundation.shape.CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(c, color = Color.White, fontSize = fontSize * (if (c.length > 2) 0.5f else 0.68f), fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    } else {
        Box(
            Modifier.border(1.5.dp, TextPrimary, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center,
        ) { Text(c, color = TextPrimary, fontSize = fontSize * 0.8f, fontWeight = FontWeight.ExtraBold, maxLines = 1) }
    }
}

@Composable
private fun SetupPrompt(app: AppState) {
    val url = remember { ConfigServer.url() }
    Column(Modifier.fillMaxSize().padding(start = 120.dp, top = 80.dp, end = 80.dp)) {
        Text("Welcome To Reel", color = TextPrimary, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Text("To Get Started, Add:", color = TextSecondary, fontSize = 16.sp)
        Spacer(Modifier.height(12.dp))
        Text("1.  A free TMDB API key (posters, trailers, episodes, cast)", color = TextPrimary, fontSize = 16.sp)
        Text("2.  Your Debrid Service: Premiumize, Real-Debrid Or TorBox", color = TextPrimary, fontSize = 16.sp)
        Text("3.  Optional: Trakt, and your IPTV provider for Live TV", color = TextPrimary, fontSize = 16.sp)
        Text("Link Finders (Torrentio, MediaFusion, Meteor, StremThru) Are Built In.", color = TextSecondary, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))
        if (url != null) {
            Text("Easiest: On Your Phone, Open", color = TextSecondary, fontSize = 15.sp)
            Text(url, color = Accent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("(Phone Must Be On The Same Wi-Fi)", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
        }
        val fr = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(100); if (!app.browsingNav) runCatching { fr.requestFocus() } }
        Row {
            TvButton("Open Settings", icon = Icons.Default.Settings, focusRequester = fr) { app.setRoot(Screen.Settings) }
        }
    }
}


/**
 * A title's logo, shown only once it's ready: nothing while the details or image are on their way (usually
 * already cached), and the plain name only if there's genuinely no logo, so the name never swaps to the logo.
 */
@Composable
private fun TitleArt(
    t: Title, d: TitleDetails?, modifier: Modifier, logoModifier: Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit, minHeight: androidx.compose.ui.unit.Dp = 0.dp,
) {
    var waitedOut by remember(t.key) { mutableStateOf(false) }
    var logoFailed by remember(t.key) { mutableStateOf(false) }
    var logoReady by remember(t.key) { mutableStateOf(false) }
    var instant by remember(t.key) { mutableStateOf(false) }
    LaunchedEffect(t.key) { delay(1_500); waitedOut = true }
    d?.logo?.let { LogoCache.put(t.key, it) }
    HeroPreload.logoFor(t.key)?.let { pre ->
        Box(modifier.heightIn(min = minHeight), contentAlignment = Alignment.BottomStart) {
            androidx.compose.foundation.Image(pre, t.name, modifier = logoModifier, alignment = Alignment.BottomStart, contentScale = ContentScale.Fit)
        }
        return
    }
    val logo = (d?.logo ?: LogoCache.get(t.key))?.takeIf { !logoFailed }
    Box(modifier.heightIn(min = minHeight), contentAlignment = Alignment.BottomStart) {
        when {
            logo != null -> {
                val fade by animateFloatAsState(if (logoReady) 1f else 0f, tween(180), label = "logo")
                AsyncImage(
                    model = fullImage(Tmdb.img(logo, "w500")), contentDescription = t.name,
                    modifier = logoModifier.graphicsLayer { alpha = if (instant) 1f else fade },
                    alignment = Alignment.BottomStart, contentScale = ContentScale.Fit,
                    onSuccess = { r -> instant = r.result.dataSource == coil.decode.DataSource.MEMORY_CACHE; logoReady = true },
                    onError = { logoFailed = true },
                )
            }
            d != null || waitedOut || logoFailed -> Text(
                t.name, color = Color.White, fontSize = fontSize, fontWeight = FontWeight.ExtraBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = fontSize * 1.1f,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// DebridStream-style shelves. Every card keeps a fixed height; the selected card is always the wide one at the left
// (already wide before you reach the row), and moving along just slides the row while the next poster opens out,
// so nothing changes shape when you enter or leave a row.
// ---------------------------------------------------------------------------------------------------------------

private const val SHELF_H = 250f
private const val SHELF_WIDE = 490f
private const val SHELF_POSTER = 167f
private const val SHELF_GAP = 6f

@Composable
private fun ShelfRow(
    name: String,
    count: Int,
    allWide: Boolean,
    target: Int,
    active: Boolean,
    visible: () -> Boolean,
    info: (@Composable (Int) -> Unit)? = null,
    card: @Composable BoxScope.(i: Int, wideness: () -> Float, near: Boolean, settled: Boolean) -> Unit,
) {
    if (count == 0) return
    val pos = remember { androidx.compose.animation.core.Animatable(target.toFloat()) }
    LaunchedEffect(target) {
        if (visible()) pos.animateTo(target.toFloat(), tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        else pos.snapTo(target.toFloat())
    }
    val ring by animateFloatAsState(if (active) 1f else 0f, tween(160), label = "shelfRing")
    val focusedRow = active

    fun xAt(i: Int, s: Int): Float = when {
        allWide -> (i - s) * (SHELF_WIDE + SHELF_GAP)
        i == s -> 0f
        i > s -> SHELF_WIDE + SHELF_GAP + (i - s - 1) * (SHELF_POSTER + SHELF_GAP)
        else -> -(s - i) * (SHELF_POSTER + SHELF_GAP)
    }
    fun wAt(i: Int, s: Int): Float = if (allWide || i == s) SHELF_WIDE else SHELF_POSTER

    Column {
        Text(name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 24.dp))
        Box(Modifier.fillMaxWidth().height((SHELF_H + 10).dp).padding(start = 24.dp, top = 5.dp, bottom = 5.dp)) {
            // Which cards exist changes once per step; their slide and widening happen while laying out/drawing.
            val base by remember(count) { derivedStateOf { kotlin.math.floor(pos.value).toInt().coerceIn(0, count - 1) } }
            val settled by remember(target) { derivedStateOf { pos.value == target.toFloat() } }
            fun geo(i: Int): Pair<Float, Float> {
                val p = pos.value
                val s0 = kotlin.math.floor(p).toInt().coerceIn(0, count - 1)
                val s1 = (s0 + 1).coerceAtMost(count - 1)
                val f = (p - s0).coerceIn(0f, 1f)
                return (xAt(i, s0) + (xAt(i, s1) - xAt(i, s0)) * f) to (wAt(i, s0) + (wAt(i, s1) - wAt(i, s0)) * f)
            }
            val first = (base - 1).coerceAtLeast(0)
            // Only the cards that can be on screen (about three posters past the wide one), so building a row is quick.
            val last = (base + if (allWide) 3 else 4).coerceAtMost(count - 1)
            for (i in first..last) {
                key(i) {
                    val wideness: () -> Float = {
                        if (allWide) 1f else ((geo(i).second - SHELF_POSTER) / (SHELF_WIDE - SHELF_POSTER)).coerceIn(0f, 1f)
                    }
                    val selected = i == target
                    val shape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier
                            // Width is set while laying out (only the two cards widening/narrowing change); the slide
                            // itself is a GPU move, so cards' positions never change in layout every frame (Compose
                            // was spending up to a quarter of a second per move re-tracking every card's position).
                            .layout { m, _ ->
                                val w = geo(i).second
                                val wpx = w.dp.roundToPx()
                                val hpx = SHELF_H.dp.roundToPx()
                                val pl = m.measure(androidx.compose.ui.unit.Constraints.fixed(wpx, hpx))
                                layout(wpx, hpx) { pl.place(0, 0) }
                            }
                            .graphicsLayer {
                                val x = geo(i).first
                                translationX = x.dp.toPx()
                                alpha = if (x < 0f) (1f + x / 70f).coerceIn(0f, 1f) else 1f
                            }
                            .drawBehind {
                                val a = if (selected) ring else 0f
                                if (a > 0f) {
                                    val gap = 3.5.dp.toPx()
                                    val r = 10.dp.toPx() + gap
                                    drawRoundRect(
                                        color = Color.White.copy(alpha = a),
                                        topLeft = androidx.compose.ui.geometry.Offset(-gap, -gap),
                                        size = androidx.compose.ui.geometry.Size(size.width + gap * 2, size.height + gap * 2),
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
                                        style = Stroke(2.dp.toPx()),
                                    )
                                }
                            }
                            .clip(shape)
                            .background(Surface2)
                    ) { card(i, wideness, selected || kotlin.math.abs(i - target) <= 1, settled && focusedRow && selected) }
                }
            }
        }
        // Details under the selected card, only on the row you're on.
        if (info != null) {
            // Always built (just hidden when the row isn't selected), so selecting a row doesn't have to build it mid-slide.
            Box(Modifier.height(72.dp).padding(start = 24.dp, top = 6.dp).width(SHELF_WIDE.dp).graphicsLayer { alpha = if (focusedRow) 1f else 0f }) {
                info(target)
            }
        }
    }
}

/** A trending card: the poster, opening out into the backdrop, title logo and (once you settle) the trailer. */
@Composable
private fun BoxScope.TrendingShelfCard(t: Title, wideness: () -> Float, near: Boolean, settled: Boolean) {
    val selected = settled
    AsyncImage(sizedImage(Tmdb.img(t.poster, "w500"), POSTER_PX), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    // The wide picture (backdrop + logo) is built, invisibly, for the cards either side as well, so it's already
    // loaded when the card opens out: no fade-in or swap once you land on it.
    if (near) {
        var details by remember(t.key) { mutableStateOf(Tmdb.cachedDetails(t.tmdbId, t.type)) }
        LaunchedEffect(t.key) { if (details == null) details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() }
        var armed by remember(t.key) { mutableStateOf(false) }
        LaunchedEffect(t.key, selected && settled) {
            armed = false
            if (selected && settled) { delay(450); armed = true }
        }
        // Look the trailer up in advance for the cards either side too, so it's ready to start when you land.
        LaunchedEffect(details?.trailerKeys?.firstOrNull()) {
            details?.trailerKeys?.firstOrNull()?.let { runCatching { com.reel.tv.data.Trailers.resolve(it) } }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = wideness() }) {
            AsyncImage(sizedImage(Tmdb.img(t.backdrop ?: t.poster, "w1280"), WIDE_PX), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (armed && Prefs.trailerAutoplay) TrailerLayer(details?.trailerKeys?.firstOrNull(), delayMs = 150)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
            TitleArt(
                t, details, Modifier.align(Alignment.BottomStart).padding(14.dp),
                logoModifier = Modifier.width(200.dp).heightIn(max = 60.dp), fontSize = 24.sp,
            )
        }
    }
}

@Composable
private fun TrendingInfo(t: Title) {
    val d = remember(t.key) { Tmdb.cachedDetails(t.tmdbId, t.type) }
    Column {
        MetaLine(t, d, fontSize = 11.5.sp)
        Spacer(Modifier.height(4.dp))
        Text(shortText(t.overview), color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** Continue Watching card: always wide, a still with the title, episode flag and progress. */
@Composable
private fun BoxScope.ContinueShelfCard(item: com.reel.tv.data.ContinueItem) {
    val ep = if (item.season != null) "S${item.season}:E${item.episode}" else null
    AsyncImage(fullImage(Tmdb.img(item.title.backdrop ?: item.title.poster, "w1280")), item.title.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))))
    Row(
        Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 14.dp, end = 12.dp, bottom = 14.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            item.title.name.uppercase(), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.4.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        if (ep != null) Text(
            ep, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
    if (item.fraction > 0.01f) {
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(item.fraction).background(Accent))
        }
    }
}

/** Progress bar (always) and episode flag (once the card opens out) over a Continue Watching card. */
@Composable
private fun BoxScope.ContinueOverlay(item: com.reel.tv.data.ContinueItem, wideness: () -> Float) {
    if (item.season != null) Text(
        "S${item.season}:E${item.episode}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).graphicsLayer { alpha = wideness() }
            .clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 3.dp),
    )
    if (item.fraction > 0.01f) {
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(item.fraction).background(Accent))
        }
    }
}


/** Card pictures at about the size they're shown (half the memory and graphics work of full-size files). */
private val POSTER_PX = coil.size.Size(360, 540)
private val WIDE_PX = coil.size.Size(1000, 563)

@Composable
private fun sizedImage(url: String?, size: coil.size.Size): coil.request.ImageRequest =
    coil.request.ImageRequest.Builder(LocalContext.current).data(url).size(size).crossfade(false).build()

/** Image request at the file's own size, matching the preloads, so the cached picture is reused at any card width. */
@Composable
private fun fullImage(url: String?): coil.request.ImageRequest =
    coil.request.ImageRequest.Builder(LocalContext.current).data(url).size(coil.size.Size.ORIGINAL).crossfade(false).build()


/** Moves focus to a row once it's on screen, retrying for a few frames while it's being laid out. */
private suspend fun focusWhenReady(fr: FocusRequester) {
    repeat(10) {
        withFrameNanos { }
        if (runCatching { fr.requestFocus() }.isSuccess) return
    }
}


/** Title-logo paths remembered between launches, so the hero's logo can show the moment Home opens. */
object LogoCache {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var sp: android.content.SharedPreferences? = null
    fun load(ctx: android.content.Context) {
        if (sp != null) return
        val p = ctx.getSharedPreferences("logo_cache", android.content.Context.MODE_PRIVATE)
        sp = p
        p.all.forEach { (k, v) -> (v as? String)?.let { map[k] = it } }
    }
    fun get(key: String): String? = map[key]?.let { if (it.endsWith(".svg")) it.removeSuffix(".svg") + ".png" else it }
    fun put(key: String, path: String) {
        if (map.put(key, path) != path) sp?.edit()?.putString(key, path)?.apply()
    }
}

/** Average colour of a small bitmap, pushed brighter and more saturated so it reads as a glow. */
internal fun vividAverage(b: android.graphics.Bitmap): Color {
    var r = 0L; var g = 0L; var bl = 0L; var n = 0L
    for (y in 0 until b.height) for (x in 0 until b.width) {
        val c = b.getPixel(x, y)
        r += (c shr 16) and 255; g += (c shr 8) and 255; bl += c and 255; n++
    }
    if (n == 0L) return Color(0xFF6A5ACD)
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
    hsv[1] = (hsv[1] * 1.6f).coerceIn(0.35f, 0.9f)
    hsv[2] = hsv[2].coerceIn(0.65f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}


private class GlowCache { var value: androidx.compose.ui.graphics.ImageBitmap? = null; var key: Any? = null }


/**
 * Only as much of a description as three lines can show. Measuring a whole long description just to cut it off
 * with "…" took up to a third of a second on this TV.
 */
internal fun shortText(s: String, max: Int = 240): String =
    if (s.length <= max) s else s.substring(0, s.lastIndexOf(' ', max).takeIf { it > max / 2 } ?: max).trimEnd(',', '.', ' ') + "…"
