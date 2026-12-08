@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.reel.tv.ui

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
    val liveChannels by LiveStore.channels.collectAsState()
    val liveRecents by LiveStore.recents.collectAsState()
    val epgVersion by Epg.version.collectAsState()
    val clock = rememberClock(60_000)

    var trendingMovies by remember { mutableStateOf<List<Title>>(emptyList()) }
    var trendingShows by remember { mutableStateOf<List<Title>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    // Trakt trending when a Trakt app is set up, TMDB trending otherwise.
    LaunchedEffect(prefsVersion, traktSynced) {
        if (!Prefs.hasCatalogue) return@LaunchedEffect
        error = null
        trendingMovies = runCatching {
            if (Trakt.hasApp) Trakt.trending(MediaType.MOVIE) else Tmdb.list("/trending/movie/week", MediaType.MOVIE)
        }.getOrElse { e -> error = e.message; runCatching { Tmdb.list("/trending/movie/week", MediaType.MOVIE) }.getOrDefault(emptyList()) }
        trendingShows = runCatching {
            if (Trakt.hasApp) Trakt.trending(MediaType.TV) else Tmdb.list("/trending/tv/week", MediaType.TV)
        }.getOrElse { runCatching { Tmdb.list("/trending/tv/week", MediaType.TV) }.getOrDefault(emptyList()) }
    }

    val recentChannels = remember(liveChannels, liveRecents, epgVersion) {
        val byKey = liveChannels.associateBy { it.key }
        liveRecents.mapNotNull { byKey[it] }.take(5)
    }

    // Movies and shows alternate in the rotating hero.
    val rotation = remember(trendingMovies, trendingShows) {
        val m = trendingMovies.take(6)
        val s = trendingShows.take(6)
        (0 until maxOf(m.size, s.size)).flatMap { i -> listOfNotNull(m.getOrNull(i), s.getOrNull(i)) }
    }

    var hero by remember { mutableStateOf<Hero>(Hero.Rotate) }
    var rotateIndex by remember { mutableIntStateOf(0) }
    var trailerShowing by remember { mutableStateOf(false) }
    // Trending rotation: each title plays its trailer (with sound) and moves on when it ends;
    // titles without a trailer stay ~9 seconds.
    LaunchedEffect(hero, rotation, rotateIndex) {
        if (hero != Hero.Rotate || rotation.isEmpty()) return@LaunchedEffect
        delay(4_000)
        var waited = 0L
        while (!trailerShowing && waited < 6_000) { delay(250); waited += 250 }
        if (trailerShowing) {
            var played = 0L
            while (trailerShowing && played < 150_000) { delay(500); played += 500 }
        }
        rotateIndex = (rotateIndex + 1) % rotation.size
    }

    val heroTitle: Title? = when (val h = hero) {
        is Hero.ForTitle -> h.title
        Hero.Rotate -> rotation.getOrNull(rotateIndex % maxOf(1, rotation.size))
        is Hero.ForChannel -> null
    }
    var heroDetails by remember { mutableStateOf<TitleDetails?>(null) }
    LaunchedEffect(heroTitle?.key) {
        val t = heroTitle ?: return@LaunchedEffect
        if (heroDetails?.title?.key != t.key) heroDetails = null
        delay(if (hero == Hero.Rotate) 0L else 400L) // don't hammer TMDB while scrolling quickly
        heroDetails = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
    }

    if (!Prefs.hasCatalogue && recentChannels.isEmpty()) {
        SetupPrompt(app)
        return
    }

    // One scrolling page: hero first, then the rows. Moving down past the first row slides the hero away.
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val heroVisible by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    val density = androidx.compose.ui.platform.LocalDensity.current
    /** Hero: back to the top. Continue Watching / Live TV: scroll just enough to show the whole row. Trending: row at the top. */
    fun focusRow(index: Int, minimal: Boolean) {
        scope.launch {
            if (index == 0) { listState.animateScrollToItem(0); return@launch }
            if (!minimal) { listState.animateScrollToItem(index); return@launch }
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == index }
            if (item == null) { listState.animateScrollToItem(index); return@launch }
            val margin = with(density) { 14.dp.toPx() }
            val over = item.offset + item.size - (info.viewportEndOffset - margin)
            val under = with(density) { 6.dp.toPx() } - item.offset - with(density) { 0.dp.toPx() }
            when {
                over > 0 -> listState.animateScrollBy(over, tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                item.offset < 0 -> listState.animateScrollBy(item.offset.toFloat(), tween(280))
                else -> Unit
            }
        }
    }
    val heroFocus = rememberRestoringFocus(app, screen, "hero", isDefault = true)
    // Live TV preview (option C): opened by pressing a tile once.
    var immersive by remember { mutableStateOf<Channel?>(null) }
    var immersiveOpen by remember { mutableStateOf(false) }
    val tileFocus = remember { mutableMapOf<String, FocusRequester>() }
    val rowEntry = remember { mutableMapOf<String, FocusRequester>() }
    BackHandler(enabled = immersiveOpen) { immersiveOpen = false }
    // Pressing ▼ on the top bar always lands on the hero.
    DisposableEffect(heroFocus) {
        app.contentEntry = heroFocus
        onDispose { if (app.contentEntry === heroFocus) app.contentEntry = null }
    }

    val rows = buildList {
        if (cw.isNotEmpty()) add("cw")
        if (recentChannels.isNotEmpty()) add("live")
        if (trendingMovies.isNotEmpty()) add("tm")
        if (trendingShows.isNotEmpty()) add("ts")
    }

    Box(Modifier.fillMaxSize()) {
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides NoAutoScroll) {
    LazyColumn(
        state = listState,
        // Leaving the page (e.g. up to the top bar) puts the hero back on trending.
        modifier = Modifier.fillMaxSize().onFocusChanged { if (!it.hasFocus) hero = Hero.Rotate },
        contentPadding = PaddingValues(top = 42.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("hero") {
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier.padding(horizontal = 40.dp).fillMaxWidth().height(404.dp)
                    .clip(shape).background(Surface2)
                    .border(0.5.dp, Color.White.copy(alpha = 0.08f), shape)
            ) {
                when (val h = hero) {
                    is Hero.ForChannel -> HeroLive(h.channel, clock, epgVersion, playing = heroVisible)
                    else -> {
                        HeroBackground(
                            heroTitle, heroDetails, trailerDelayMs = 1500,
                            playTrailer = heroVisible && !immersiveOpen,
                            onTrailerShowing = { trailerShowing = it },
                        )
                        HeroCopy(
                            heroTitle, heroDetails, compact = trailerShowing,
                            modifier = Modifier.align(Alignment.BottomStart).padding(start = 34.dp, bottom = 30.dp),
                        ) {
                            HeroButton(
                                "View Details", icon = Icons.Default.Info, focusRequester = heroFocus,
                                onFocus = { app.rememberFocus(screen, "hero"); hero = Hero.Rotate; focusRow(0, true) },
                            ) { heroTitle?.let { app.openDetails(it) } }
                        }
                        if (h == Hero.Rotate && rotation.size > 1) {
                            Row(
                                Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                for (i in rotation.indices) {
                                    val on = i == rotateIndex % rotation.size
                                    Box(Modifier.size(if (on) 11.dp else 3.5.dp, 3.5.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = if (on) 1f else 0.35f)))
                                }
                            }
                        }
                    }
                }
            }
        }
        rows.forEachIndexed { i, kind ->
            val rowIndex = i + 1
            when (kind) {
                "cw" -> item("cw") {
                    HomeRow("Continue Watching") {
                        items(cw, key = { "cw:" + it.title.key }) { item ->
                            val epLabel = if (item.season != null) "S${item.season}:E${item.episode}" else null
                            WideCard(
                                app, screen, focusKey = "cw:" + item.title.key,
                                image = Tmdb.img(item.title.backdrop, "w1280"),
                                label = item.title.name,
                                sublabel = when {
                                    item.upNext && epLabel != null -> "Up next · $epLabel"
                                    epLabel != null -> epLabel + (item.episodeName?.let { " · $it" } ?: "")
                                    else -> "Movie"
                                },
                                progress = item.fraction,
                                width = 224.dp,
                                onFocus = { hero = Hero.ForTitle(item.title); focusRow(0, minimal = true) },
                                onLongClick = { app.openDetails(item.title) },
                                onMenu = { app.openDetails(item.title) },
                                onClick = { app.playContinue(item) },
                            )
                        }
                    }
                }
                "live" -> item("live") {
                    HomeRow("Live TV", "Recently watched") {
                        items(recentChannels, key = { "ch:" + it.key }) { ch ->
                            HomeChannelTile(
                                app, screen, ch, clock,
                                focusRequester = tileFocus.getOrPut(ch.key) { FocusRequester() },
                                onFocus = { hero = Hero.Rotate; focusRow(0, minimal = true) },
                                onLongClick = { app.push(Screen.Guide(ch.group)) },
                            ) { immersive = ch; immersiveOpen = true }
                        }
                    }
                }
                "tm" -> item("tm") {
                    FeatureRow(app, screen, "Trending Movies", trendingMovies, ranked = true, entry = rowEntry.getOrPut("tm") { FocusRequester() }) { hero = Hero.Rotate; focusRow(rowIndex, minimal = false) }
                }
                "ts" -> item("ts") {
                    FeatureRow(app, screen, "Trending TV Shows", trendingShows, ranked = true, entry = rowEntry.getOrPut("ts") { FocusRequester() }) { hero = Hero.Rotate; focusRow(rowIndex, minimal = false) }
                }
            }
        }
        if (error != null && trendingMovies.isEmpty()) item("err") {
            Text("Couldn't load trending: $error", color = TextSecondary, fontSize = 9.sp, modifier = Modifier.padding(start = 40.dp))
        }
    }
    }
    immersive?.let { ch ->
        LiveImmersive(
            app, recentChannels, ch, clock, epgVersion, visible = immersiveOpen,
            onChannel = { immersive = it },
            onExit = { dir ->
                val last = immersive
                immersiveOpen = false
                scope.launch {
                    delay(120)
                    when {
                        dir < 0 -> { listState.animateScrollToItem(0); runCatching { heroFocus.requestFocus() } }
                        dir > 0 -> {
                            val nextKey = rows.getOrNull(rows.indexOf("live") + 1)
                            val fr = nextKey?.let { rowEntry[it] }
                            if (fr != null) { listState.animateScrollToItem(rows.indexOf(nextKey) + 1); runCatching { fr.requestFocus() } }
                            else last?.let { runCatching { tileFocus[it.key]?.requestFocus() } }
                        }
                        else -> last?.let { runCatching { tileFocus[it.key]?.requestFocus() } }
                    }
                }
            },
        )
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

private const val CARD_H = 216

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
    val first = entry
    Column(
        Modifier.onFocusChanged {
            inside = it.hasFocus
            // Leaving the row resets it, so coming back always starts at number 1.
            if (!it.hasFocus) scope.launch { rowState.scrollToItem(0) }
        }
    ) {
        RowTitle(name)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(if (ranked) 6.dp else 14.dp),
                contentPadding = PaddingValues(start = 40.dp, end = 700.dp, top = 8.dp, bottom = 8.dp),
            ) {
                itemsIndexed(titles.take(if (ranked) 10 else 20), key = { _, t -> name + t.key }) { i, t ->
                    FeatureCard(app, screen, t, rank = if (ranked) i + 1 else null, focusRequester = if (i == 0) first else null, onFocus = {
                        if (!inside && i != 0) {
                            // Arriving from the row above/below: jump to number 1.
                            scope.launch { rowState.scrollToItem(0); runCatching { first.requestFocus() } }
                            return@FeatureCard
                        }
                        onFocus(t)
                        scope.launch {
                            // Wait for the previous card to shrink, then glide this one to the left edge.
                            withFrameNanos { }
                            withFrameNanos { }
                            val item = rowState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }
                            if (item != null) {
                                if (item.offset != 0) rowState.animateScrollBy(item.offset.toFloat(), tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                            } else rowState.animateScrollToItem(i)
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun FeatureCard(app: AppState, screen: String, t: Title, rank: Int?, focusRequester: FocusRequester?, onFocus: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // The card you land on grows smoothly; the one you leave snaps back (so the row never overshoots).
    val grow = remember { androidx.compose.animation.core.Animatable(144f) }
    LaunchedEffect(focused) {
        if (focused) grow.animateTo(384f, tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing)) else grow.snapTo(144f)
    }
    val w = grow.value.dp
    var details by remember(t.key) { mutableStateOf<TitleDetails?>(null) }
    LaunchedEffect(focused, t.key) {
        if (focused && details == null) { delay(350); details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() }
    }
    Row(verticalAlignment = Alignment.Top) {
        if (rank != null) {
            // Fixed-width number column so the number is always fully on screen.
            Box(Modifier.width(if (rank >= 10) 128.dp else 76.dp).height(CARD_H.dp), contentAlignment = Alignment.BottomEnd) {
                Text(
                    rank.toString(),
                    style = TextStyle(
                        fontSize = 112.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-4).sp,
                        color = Color.White.copy(alpha = 0.55f), drawStyle = Stroke(width = 4f),
                    ),
                    maxLines = 1,
                    modifier = Modifier.offset(x = 14.dp, y = 14.dp),
                )
            }
        }
        Column(Modifier.width(w).onFocusChanged { focused = it.hasFocus }) {
            TvCard(
                app, screen, focusKey = t.key, width = w, height = CARD_H.dp,
                shape = RoundedCornerShape(12.dp), scaleOnFocus = false, focusRequester = focusRequester,
                onFocus = onFocus, onClick = { app.openDetails(t) },
            ) { f ->
                if (f) {
                    AsyncImage(Tmdb.img(t.backdrop ?: t.poster, "w1280"), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (Prefs.trailerAutoplay) TrailerLayer(details?.trailerKeys?.firstOrNull(), delayMs = 1200)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
                    val logo = details?.logo
                    if (logo != null) {
                        AsyncImage(
                            Tmdb.img(logo, "w780"), t.name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                            modifier = Modifier.align(Alignment.BottomStart).padding(14.dp).width(200.dp).heightIn(max = 60.dp),
                        )
                    } else {
                        Text(
                            t.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
                        )
                    }
                } else {
                    AsyncImage(Tmdb.img(t.poster, "w500"), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (t.rating > 0) Text(
                        String.format(java.util.Locale.UK, "%.1f", t.rating), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            // Details under the card you're on (fixed height so the page never jumps).
            Box(Modifier.height(78.dp).padding(top = 8.dp)) {
                if (focused) Column {
                    MetaLine(t, details, fontSize = 11.5.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(t.overview, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** UHF-style channel tile: the logo fits neatly inside a light card, with what's on now underneath. */
@Composable
private fun HomeChannelTile(app: AppState, screen: String, ch: Channel, clock: Long, focusRequester: FocusRequester?, onFocus: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) {
    val now = Epg.now(ch, clock)
    Column(Modifier.width(224.dp)) {
        TvCard(app, screen, "ch:" + ch.key, width = 224.dp, height = 126.dp, shape = RoundedCornerShape(11.dp), scaleOnFocus = false, focusRequester = focusRequester, onFocus = onFocus, onLongClick = onLongClick, onClick = onClick) {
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
                    Text(if (left >= 60) "${left / 60}h ${left % 60}m left" else "${left}m left", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
                if (now.desc.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    Text(now.desc, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text("No guide information", color = TextSecondary, fontSize = 10.sp)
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

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // Grow from the hero's exact position to almost the whole screen.
        fun lerp(a: androidx.compose.ui.unit.Dp, b: androidx.compose.ui.unit.Dp) = a + (b - a) * t
        val left = lerp(40.dp, 14.dp)
        val top = lerp(42.dp, 12.dp)
        val width = lerp(maxWidth - 80.dp, maxWidth - 28.dp)
        val height = lerp(404.dp, maxHeight - 24.dp)
        val shape = RoundedCornerShape(lerp(14.dp, 18.dp))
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
                        Text(if (leftMin >= 60) "${leftMin / 60}h ${leftMin % 60}m left" else "${leftMin}m left", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (now.desc.isNotBlank()) {
                        Spacer(Modifier.height(7.dp))
                        Text(now.desc, color = TextSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text("No guide information", color = TextSecondary, fontSize = 10.sp)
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
                Text("Live TV · Recently watched", color = TextPrimary.copy(alpha = 0.9f), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 9.dp, bottom = 6.dp))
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
            val logo = d?.takeIf { it.title.key == t.key }?.logo
            Crossfade(targetState = t.key to logo, label = "heroTitle") { (_, l) ->
                if (l != null) {
                    AsyncImage(
                        model = Tmdb.img(l, "w780"),
                        contentDescription = t.name,
                        modifier = Modifier.heightIn(max = if (compact) 58.dp else 76.dp).width(if (compact) 250.dp else 320.dp),
                        alignment = Alignment.CenterStart,
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(t.name, color = TextPrimary, fontSize = if (compact) 24.sp else 32.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 34.sp)
                }
            }
            androidx.compose.animation.AnimatedVisibility(visible = !compact) {
                Column {
                    Spacer(Modifier.height(9.dp))
                    MetaLine(t, d?.takeIf { it.title.key == t.key }, fontSize = 11.5.sp)
                    Spacer(Modifier.height(7.dp))
                    Text(t.overview, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(13.dp))
        }
        button()
    }
}

@Composable
fun MetaLine(t: Title, d: TitleDetails?, fontSize: androidx.compose.ui.unit.TextUnit = 13.sp) {
    val parts = buildList {
        if (t.year.isNotBlank()) add(t.year)
        d?.genres?.take(2)?.joinToString(", ")?.takeIf { it.isNotBlank() }?.let { add(it) }
        d?.certification?.let { add(it) }
        if (t.type == MediaType.MOVIE) d?.runtime?.let { add("${it / 60}h ${it % 60}m") }
        else d?.seasons?.size?.takeIf { it > 0 }?.let { add(if (it == 1) "1 Season" else "$it Seasons") }
    }
    val text = buildAnnotatedString {
        if (t.rating > 0) {
            val pct = (t.rating * 10).toInt()
            withStyle(SpanStyle(color = if (pct >= 60) Color(0xFF3DDC84) else Color(0xFFF5A623), fontWeight = FontWeight.Bold)) { append("▲ $pct%") }
            append("   ")
        }
        append(parts.joinToString("  ·  "))
    }
    Text(text, color = TextPrimary, fontSize = fontSize, maxLines = 1)
}

@Composable
private fun SetupPrompt(app: AppState) {
    val url = remember { ConfigServer.url() }
    Column(Modifier.fillMaxSize().padding(start = 120.dp, top = 80.dp, end = 80.dp)) {
        Text("Welcome to Reel", color = TextPrimary, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Text("To get started, add:", color = TextSecondary, fontSize = 16.sp)
        Spacer(Modifier.height(12.dp))
        Text("1.  A free TMDB API key (posters, trailers, episodes, cast)", color = TextPrimary, fontSize = 16.sp)
        Text("2.  Your debrid service: Premiumize, Real-Debrid or TorBox", color = TextPrimary, fontSize = 16.sp)
        Text("3.  Optional: Trakt, and your IPTV provider for Live TV", color = TextPrimary, fontSize = 16.sp)
        Text("Link finders (Torrentio, MediaFusion, Meteor, StremThru) are built in.", color = TextSecondary, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))
        if (url != null) {
            Text("Easiest: on your phone, open", color = TextSecondary, fontSize = 15.sp)
            Text(url, color = Accent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text("(phone must be on the same Wi-Fi)", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
        }
        val fr = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(100); runCatching { fr.requestFocus() } }
        Row {
            TvButton("Open Settings", icon = Icons.Default.Settings, focusRequester = fr) { app.setRoot(Screen.Settings) }
        }
    }
}
