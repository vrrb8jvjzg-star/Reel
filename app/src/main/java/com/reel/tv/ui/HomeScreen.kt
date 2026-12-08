package com.reel.tv.ui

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

    Column(Modifier.fillMaxSize()) {
        // Framed hero card (DebridStream style): trailer / fanart / live channel inside rounded corners.
        Box(
            Modifier.padding(horizontal = 32.dp).fillMaxWidth().height(250.dp)
                .clip(RoundedCornerShape(18.dp)).background(Surface2)
        ) {
            when (val h = hero) {
                is Hero.ForChannel -> HeroLive(h.channel, clock, epgVersion)
                else -> {
                    HeroBackground(heroTitle, heroDetails, trailerDelayMs = 1500, playTrailer = h is Hero.ForTitle)
                    HeroInfo(
                        heroTitle, heroDetails,
                        Modifier.align(Alignment.BottomStart).fillMaxWidth(0.5f).padding(start = 28.dp, bottom = 20.dp),
                        label = if (h == Hero.Rotate && heroTitle != null) {
                            (if (Trakt.hasApp) "TRENDING ON TRAKT · " else "TRENDING · ") +
                                (if (heroTitle.type == MediaType.MOVIE) "MOVIE" else "SERIES")
                        } else null,
                        dots = if (h == Hero.Rotate) rotation.size to rotateIndex else null,
                    )
                }
            }
            // The hero's own button: focus here = rotating trending; OK opens the title's page.
            val heroFocus = rememberRestoringFocus(app, screen, "hero", isDefault = true)
            Row(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 18.dp)) {
                TvButton(
                    "More info", icon = Icons.Default.Info, focusRequester = heroFocus,
                    onFocus = { app.rememberFocus(screen, "hero"); hero = Hero.Rotate },
                ) { heroTitle?.let { app.openDetails(it) } }
            }
        }

        Column(Modifier.fillMaxSize().padding(start = 32.dp)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 14.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (cw.isNotEmpty()) item("cw") {
                    RowShell("Continue Watching") {
                        itemsIndexed(cw, key = { _, it -> "cw:" + it.title.key }) { _, item ->
                            val epLabel = if (item.season != null) "S${item.season}:E${item.episode}" else null
                            WideCard(
                                app, screen, focusKey = "cw:" + item.title.key,
                                image = Tmdb.img(item.title.backdrop, "w780"),
                                label = item.title.name,
                                sublabel = when {
                                    item.upNext && epLabel != null -> "Up next · $epLabel"
                                    epLabel != null -> epLabel + (item.episodeName?.let { " · $it" } ?: "")
                                    else -> "Movie"
                                },
                                progress = item.fraction,
                                width = 208.dp,
                                onFocus = { hero = Hero.ForTitle(item.title) },
                                onLongClick = { app.openDetails(item.title) },
                                onMenu = { app.openDetails(item.title) },
                                onClick = { app.playContinue(item) },
                            )
                        }
                    }
                }
                if (recentChannels.isNotEmpty()) item("live") {
                    RowShell("Live TV · Recently Watched") {
                        items(recentChannels, key = { "ch:" + it.key }) { ch ->
                            ChannelTile(app, screen, ch, clock, onFocus = { hero = Hero.ForChannel(ch) }) {
                                app.playLive(ch, LiveStore.GROUP_RECENT)
                            }
                        }
                    }
                }
                if (trendingMovies.isNotEmpty()) item("tm") {
                    RowShell("Trending Movies") {
                        items(trendingMovies, key = { "tm:" + it.key }) { t ->
                            PosterCard(app, screen, t, onFocus = { hero = Hero.ForTitle(t) })
                        }
                    }
                }
                if (trendingShows.isNotEmpty()) item("ts") {
                    RowShell("Trending TV Shows") {
                        items(trendingShows, key = { "ts:" + it.key }) { t ->
                            PosterCard(app, screen, t, onFocus = { hero = Hero.ForTitle(t) })
                        }
                    }
                }
                if (error != null && trendingMovies.isEmpty()) item("err") {
                    Text("Couldn't load trending: $error", color = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun RowShell(name: String, content: LazyListScope.() -> Unit) {
    Column {
        SectionTitle(name, Modifier.padding(bottom = 10.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(end = 48.dp, top = 6.dp, bottom = 6.dp, start = 4.dp),
            content = content,
        )
    }
}

/** Live channel in the hero: guide on the left, the channel playing in a box on the right. */
@Composable
private fun HeroLive(ch: Channel, clock: Long, epgVersion: Int) {
    val now = remember(ch.key, clock, epgVersion) { Epg.now(ch, clock) }
    val upcoming = remember(ch.key, clock, epgVersion) { Epg.between(ch, clock, clock + 6 * 3600_000L).filter { it.start > clock }.take(2) }
    Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ChannelLogo(ch, Modifier.size(64.dp, 40.dp))
                Column {
                    Text("${ch.number}  ${ch.name}", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(ch.group, color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(6.dp))
            if (now != null) {
                Text("ON NOW", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(now.title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(timeRange(now), color = TextSecondary, fontSize = 12.sp)
                ProgressLine(now.progress(clock), Modifier.fillMaxWidth(0.9f))
                if (now.desc.isNotBlank()) Text(now.desc, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                Text("No guide information", color = TextSecondary, fontSize = 13.sp)
            }
            upcoming.forEach {
                Text("${timeOf(it.start)}  ${it.title}", color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.width(372.dp).height(209.dp).clip(RoundedCornerShape(12.dp))) {
            LivePreview(ch, enabled = Prefs.livePreview, modifier = Modifier.fillMaxSize())
            Text(
                "OK to watch full screen",
                color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
fun HeroInfo(
    t: Title?,
    d: TitleDetails?,
    modifier: Modifier = Modifier,
    label: String? = null,
    dots: Pair<Int, Int>? = null,
) {
    Column(modifier) {
        if (t == null) return@Column
        if (label != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(Accent))
                Text("  $label", color = TextPrimary.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
        }
        val logo = d?.takeIf { it.title.key == t.key }?.logo
        Crossfade(targetState = t.key to logo, label = "heroTitle") { (_, l) ->
            if (l != null) {
                AsyncImage(
                    model = Tmdb.img(l, "w500"),
                    contentDescription = t.name,
                    modifier = Modifier.heightIn(max = 64.dp).width(280.dp),
                    alignment = Alignment.CenterStart,
                )
            } else {
                Text(t.name, color = TextPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(10.dp))
        MetaLine(t, d?.takeIf { it.title.key == t.key })
        Spacer(Modifier.height(8.dp))
        Text(t.overview, color = TextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (dots != null && dots.first > 1) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0 until dots.first) {
                    Box(
                        Modifier.size(18.dp, 4.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (i == dots.second % dots.first) Color.White else Color.White.copy(alpha = 0.3f))
                    )
                }
            }
        }
    }
}

@Composable
fun MetaLine(t: Title, d: TitleDetails?) {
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
    Text(text, color = TextPrimary, fontSize = 13.sp, maxLines = 1)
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
