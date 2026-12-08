@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.reel.tv.ui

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
    LaunchedEffect(hero, rotation) {
        if (hero != Hero.Rotate || rotation.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(ROTATE_MS)
            rotateIndex = (rotateIndex + 1) % rotation.size
        }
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
    // The hero is tall while you're on it, and shrinks a little when you're on Continue Watching / Live TV
    // so the hero and that row both fit on screen. Lower rows scroll the hero away.
    var heroFocused by remember { mutableStateOf(true) }
    val heroH by animateDpAsState(if (heroFocused) 404.dp else 308.dp, tween(320), label = "heroH")
    fun focusRow(index: Int, keepHero: Boolean) {
        scope.launch { listState.animateScrollToItem(if (keepHero) 0 else index) }
    }
    var trailerShowing by remember { mutableStateOf(false) }
    val heroFocus = rememberRestoringFocus(app, screen, "hero", isDefault = true)

    val rows = buildList {
        if (cw.isNotEmpty()) add("cw")
        if (recentChannels.isNotEmpty()) add("live")
        if (trendingMovies.isNotEmpty()) add("tm")
        if (trendingShows.isNotEmpty()) add("ts")
    }

    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides NoAutoScroll) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 42.dp, bottom = 200.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("hero") {
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier.padding(horizontal = 40.dp).fillMaxWidth().height(heroH)
                    .onFocusChanged { if (it.hasFocus) heroFocused = true }
                    .clip(shape).background(Surface2)
                    .border(0.5.dp, Color.White.copy(alpha = 0.08f), shape)
            ) {
                when (val h = hero) {
                    is Hero.ForChannel -> HeroLive(app, h.channel, clock, epgVersion, heroFocus, playing = heroVisible)
                    else -> {
                        HeroBackground(
                            heroTitle, heroDetails, trailerDelayMs = 1500,
                            playTrailer = h is Hero.ForTitle && heroVisible,
                            onTrailerShowing = { trailerShowing = it },
                        )
                        HeroCopy(
                            heroTitle, heroDetails, compact = trailerShowing && h is Hero.ForTitle,
                            modifier = Modifier.align(Alignment.BottomStart).padding(start = 34.dp, bottom = 30.dp),
                        ) {
                            HeroButton(
                                "View Details", icon = Icons.Default.Info, focusRequester = heroFocus,
                                onFocus = { app.rememberFocus(screen, "hero"); focusRow(0, true) },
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
                                onFocus = { heroFocused = false; hero = Hero.ForTitle(item.title); focusRow(rowIndex, keepHero = rowIndex == 1) },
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
                            HomeChannelTile(app, screen, ch, clock, onFocus = { heroFocused = false; hero = Hero.ForChannel(ch); focusRow(rowIndex, keepHero = rowIndex <= 2) }) {
                                app.playLive(ch, LiveStore.GROUP_RECENT)
                            }
                        }
                    }
                }
                "tm" -> item("tm") {
                    FeatureRow(app, screen, "Trending Movies", trendingMovies, ranked = true) { heroFocused = false; focusRow(rowIndex, keepHero = false) }
                }
                "ts" -> item("ts") {
                    FeatureRow(app, screen, "Trending TV Shows", trendingShows, ranked = true) { heroFocused = false; focusRow(rowIndex, keepHero = false) }
                }
            }
        }
        if (error != null && trendingMovies.isEmpty()) item("err") {
            Text("Couldn't load trending: $error", color = TextSecondary, fontSize = 9.sp, modifier = Modifier.padding(start = 40.dp))
        }
    }
    }
}

@Composable
private fun RowTitle(name: String, sub: String? = null) {
    Row(Modifier.padding(start = 40.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(name, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text("   $sub", color = TextSecondary, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HomeRow(name: String, sub: String? = null, content: LazyListScope.() -> Unit) {
    Column {
        RowTitle(name, sub)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberPivotScrollSpec(40f)) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(start = 40.dp, end = 600.dp, top = 4.dp, bottom = 4.dp),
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
private fun FeatureRow(app: AppState, screen: String, name: String, titles: List<Title>, ranked: Boolean, onFocus: (Title) -> Unit) {
    Column {
        RowTitle(name)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberPivotScrollSpec(40f)) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(if (ranked) 4.dp else 12.dp),
                contentPadding = PaddingValues(start = 40.dp, end = 700.dp, top = 4.dp, bottom = 4.dp),
            ) {
                itemsIndexed(titles.take(20), key = { _, t -> name + t.key }) { i, t ->
                    FeatureCard(app, screen, t, rank = if (ranked) i + 1 else null, onFocus = { onFocus(t) })
                }
            }
        }
    }
}

@Composable
private fun FeatureCard(app: AppState, screen: String, t: Title, rank: Int?, onFocus: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val w by animateDpAsState(if (focused) 384.dp else 144.dp, tween(260), label = "featureW")
    var details by remember(t.key) { mutableStateOf<TitleDetails?>(null) }
    LaunchedEffect(focused, t.key) {
        if (focused && details == null) { delay(350); details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() }
    }
    Row(verticalAlignment = Alignment.Top) {
        if (rank != null) {
            Text(
                rank.toString(),
                style = TextStyle(
                    fontSize = 120.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-5).sp,
                    color = Color.White.copy(alpha = 0.55f), drawStyle = Stroke(width = 4f),
                ),
                modifier = Modifier.padding(top = (CARD_H - 112).dp).offset(x = 10.dp),
            )
        }
        Column(Modifier.width(w).onFocusChanged { focused = it.hasFocus }) {
            TvCard(
                app, screen, focusKey = t.key, width = w, height = CARD_H.dp,
                shape = RoundedCornerShape(12.dp), scaleOnFocus = false,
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
                            modifier = Modifier.align(Alignment.BottomStart).padding(14.dp).width(190.dp).heightIn(max = 56.dp),
                        )
                    } else {
                        Text(
                            t.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
                        )
                    }
                } else {
                    AsyncImage(Tmdb.img(t.poster, "w500"), t.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (t.rating > 0) Text(
                        String.format(java.util.Locale.UK, "%.1f", t.rating), color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            // Details under the card you're on (fixed height so the page never jumps).
            Box(Modifier.height(66.dp).padding(top = 8.dp)) {
                if (focused) Column {
                    MetaLine(t, details, fontSize = 10.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(t.overview, color = TextSecondary, fontSize = 9.sp, lineHeight = 12.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** UHF-style channel tile: the logo fits neatly inside a light card, with what's on now underneath. */
@Composable
private fun HomeChannelTile(app: AppState, screen: String, ch: Channel, clock: Long, onFocus: () -> Unit, onClick: () -> Unit) {
    val now = Epg.now(ch, clock)
    Column(Modifier.width(224.dp)) {
        TvCard(app, screen, "ch:" + ch.key, width = 224.dp, height = 126.dp, shape = RoundedCornerShape(11.dp), scaleOnFocus = false, onFocus = onFocus, onClick = onClick) {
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
        Text(now?.title ?: ch.name, color = TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(1.dp))
        Text(ch.name, color = TextSecondary, fontSize = 8.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** C1: the channel plays across the whole hero, like a trailer, with what's on now on the left. */
@Composable
private fun HeroLive(app: AppState, ch: Channel, clock: Long, epgVersion: Int, focus: FocusRequester, playing: Boolean) {
    val now = remember(ch.key, clock, epgVersion) { Epg.now(ch, clock) }
    val next = remember(ch.key, clock, epgVersion) { Epg.between(ch, clock, clock + 6 * 3600_000L).firstOrNull { it.start > clock } }
    Box(Modifier.fillMaxSize()) {
        LivePreview(if (playing) ch else null, enabled = Prefs.livePreview, modifier = Modifier.fillMaxSize(), showLogo = false)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.94f), 0.38f to Bg.copy(alpha = 0.7f), 0.7f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Bg.copy(alpha = 0.6f))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 30.dp, bottom = 26.dp).width(380.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(60.dp, 34.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFF1F2F5))) {
                    SharpChannelLogo(ch, Modifier.fillMaxSize().padding(horizontal = 7.dp, vertical = 5.dp))
                }
                Spacer(Modifier.width(9.dp))
                Column {
                    Text(ch.name, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(ch.group, ch.number.toString()).filter { it.isNotBlank() && it != "0" }.joinToString(" · "), color = TextSecondary, fontSize = 7.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(12.dp))
            if (now != null) {
                Text("●  LIVE NOW", color = Color(0xFFFF4D57), fontSize = 6.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
                Spacer(Modifier.height(2.dp))
                Text(now.title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(timeRange(now), color = TextSecondary, fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(7.dp))
                    ProgressLine(now.progress(clock), Modifier.width(150.dp))
                    Spacer(Modifier.width(7.dp))
                    val left = ((now.stop - clock) / 60_000).coerceAtLeast(0)
                    Text(if (left >= 60) "${left / 60}h ${left % 60}m left" else "${left}m left", color = TextSecondary, fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (now.desc.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(now.desc, color = TextSecondary, fontSize = 7.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text("No guide information", color = TextSecondary, fontSize = 8.sp)
            }
            next?.let {
                Spacer(Modifier.height(5.dp))
                Text("Next · ${timeOf(it.start)}  ${it.title}", color = TextPrimary.copy(alpha = 0.8f), fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(11.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HeroButton("Watch", icon = Icons.Default.PlayArrow, focusRequester = focus, onFocus = { app.rememberFocus(Screen.Home.stateKey, "hero") }) {
                    app.playLive(ch, LiveStore.GROUP_RECENT)
                }
                HeroButton("TV Guide", icon = Icons.Default.DateRange, primary = false) { app.push(Screen.Guide(ch.group)) }
            }
        }
    }
}

/** Title logo, details and the View Details button. While a trailer plays, only the logo and button stay. */
@Composable
private fun HeroCopy(t: Title?, d: TitleDetails?, compact: Boolean, modifier: Modifier, button: @Composable () -> Unit) {
    Column(modifier.width(400.dp)) {
        if (t != null) {
            val logo = d?.takeIf { it.title.key == t.key }?.logo
            Crossfade(targetState = t.key to logo, label = "heroTitle") { (_, l) ->
                if (l != null) {
                    AsyncImage(
                        model = Tmdb.img(l, "w780"),
                        contentDescription = t.name,
                        modifier = Modifier.heightIn(max = if (compact) 46.dp else 62.dp).width(if (compact) 210.dp else 270.dp),
                        alignment = Alignment.CenterStart,
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(t.name, color = TextPrimary, fontSize = if (compact) 20.sp else 26.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 28.sp)
                }
            }
            androidx.compose.animation.AnimatedVisibility(visible = !compact) {
                Column {
                    Spacer(Modifier.height(9.dp))
                    MetaLine(t, d?.takeIf { it.title.key == t.key }, fontSize = 9.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(t.overview, color = TextSecondary, fontSize = 9.sp, lineHeight = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(11.dp))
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
