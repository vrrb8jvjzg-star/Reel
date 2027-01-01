package com.reel.tv.ui

import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clipToBounds
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.data.Episode
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.MediaType
import com.reel.tv.data.Person
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import com.reel.tv.data.TitleDetails
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import kotlinx.coroutines.delay

internal data class EpTarget(val season: Int, val episode: Int, val name: String?)

/**
 * Where a show is up to (Trakt's next aired episode, and whether the Continue Watching episode is out), worked out
 * while you're still browsing Home, so the details page opens with the right Resume button straight away.
 */
internal object ShowWarm {
    class State(val at: Long, val next: EpTarget?, val cwAired: Map<Pair<Int, Int>, Boolean>)
    private val cache = java.util.concurrent.ConcurrentHashMap<String, State>()
    private val running = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<State?>>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    fun cached(t: Title): State? = cache[t.key]?.takeIf { System.currentTimeMillis() - it.at < 5 * 60_000 }

    fun warm(t: Title) { if (cached(t) == null) scope.launch { runCatching { get(t) } } }

    suspend fun get(t: Title): State? {
        cached(t)?.let { return it }
        return running.computeIfAbsent(t.key) {
            scope.async {
                val d = Tmdb.cachedDetails(t.tmdbId, t.type) ?: Tmdb.details(t.tmdbId, t.type)
                var next: EpTarget? = null
                if (Prefs.traktLinked) d.imdbId?.let { imdb ->
                    Trakt.showProgress(imdb)?.let { p ->
                        Library.setTraktWatched(t, p.watched)
                        next = p.next?.takeIf { Tmdb.aired(t.tmdbId, it.first, it.second, wait = false) }?.let { EpTarget(it.first, it.second, it.third) }
                            // Trakt goes by the listed date too, so an episode released ahead of it is looked for here.
                            ?: p.watched.maxWithOrNull(compareBy({ it.first }, { it.second }))?.let { (s, e) -> Tmdb.nextEpisode(t.tmdbId, s, e, wait = false) }
                                ?.takeIf { (it.season to it.number) !in p.watched && !Library.isWatched(t, it.season, it.number) }?.let { EpTarget(it.season, it.number, it.name) }
                    }
                }
                val cw = Library.continueFor(t)
                val aired = if (cw?.season != null && cw.episode != null)
                    mapOf((cw.season to cw.episode) to Tmdb.aired(t.tmdbId, cw.season, cw.episode, wait = false)) else emptyMap()
                State(System.currentTimeMillis(), next, aired).also { cache[t.key] = it }
            }.also { job -> job.invokeOnCompletion { running.remove(t.key) } }
        }.await()
    }
}

@Composable
fun DetailsScreen(app: AppState, title: Title) {
    val screen = "details:${title.key}"
    var details by remember { mutableStateOf<TitleDetails?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val watchlist by Library.watchlist.collectAsState()
    val cwList by Library.continueWatching.collectAsState()
    val traktWatched by Library.traktWatched.collectAsState()
    val cw = cwList.firstOrNull { it.title.key == title.key }
    val inList = watchlist.any { it.key == title.key }
    val isTv = title.type == MediaType.TV

    // Trakt's next episode (from any device) and whether the saved "up next" is out yet. Usually worked out
    // already while browsing Home ([ShowWarm]); the page's text only appears once it's known, so the Resume button
    // never changes in front of you.
    val warmNow = remember(title.key) { if (isTv) ShowWarm.cached(title) else null }
    var traktNext by remember { mutableStateOf(warmNow?.next) }
    var airedMap by remember { mutableStateOf(warmNow?.cwAired ?: emptyMap()) }
    LaunchedEffect(title.key) {
        val d = runCatching { Tmdb.details(title.tmdbId, title.type) }.onFailure { error = it.message }.getOrNull() ?: return@LaunchedEffect
        if (isTv && warmNow == null) {
            kotlinx.coroutines.withTimeoutOrNull(500) { ShowWarm.get(title) }?.let { traktNext = it.next; airedMap = it.cwAired }
        }
        details = d
    }
    // An "up next" saved earlier may be an episode that isn't out yet: drop it until it airs.
    var cwUnaired by remember(cw?.season, cw?.episode) {
        mutableStateOf(cw?.let { c -> isTv && c.upNext && c.season != null && c.episode != null && airedMap[c.season to c.episode] == false } ?: false)
    }
    LaunchedEffect(cw?.season, cw?.episode) {
        val c = cw ?: return@LaunchedEffect
        if (isTv && c.upNext && c.season != null && c.episode != null) cwUnaired = !Tmdb.aired(title.tmdbId, c.season, c.episode)
    }

    // Where "Resume / Play" goes when no episode is highlighted.
    val resumeTarget: EpTarget? = when {
        !isTv -> null
        cw?.season != null && cw.episode != null && !cwUnaired -> EpTarget(cw.season, cw.episode, cw.episodeName)
        traktNext != null -> traktNext
        else -> EpTarget(details?.seasons?.firstOrNull()?.number ?: 1, 1, null)
    }
    val isResume = cw != null && !cw.upNext && (cw.durationMs > 0 || cw.traktFraction > 0f)

    var season by rememberSaveable(title.key) { mutableIntStateOf(-1) }
    LaunchedEffect(details, resumeTarget?.season) {
        val d = details ?: return@LaunchedEffect
        if (season == -1) season = resumeTarget?.season ?: d.seasons.firstOrNull()?.number ?: 1
    }
    var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
    // Every season's episodes, once fetched, so moving along the seasons changes the row in the same frame.
    val seasonsGot = remember(title.key) { java.util.concurrent.ConcurrentHashMap<Int, List<Episode>>() }
    LaunchedEffect(season) {
        if (!isTv || season < 0) return@LaunchedEffect
        val got = seasonsGot[season] ?: runCatching { Tmdb.season(title.tmdbId, season) }.getOrDefault(emptyList())
        if (got.isNotEmpty()) seasonsGot[season] = got
        if (episodes != got) episodes = got
    }

    // The highlighted episode drives the big button ("Play S2:E5" vs "Resume S2:E4").
    var hovered by remember { mutableStateOf<EpTarget?>(null) }
    val target = hovered ?: resumeTarget
    val atResumePoint = target != null && resumeTarget != null &&
        target.season == resumeTarget.season && target.episode == resumeTarget.episode
    val playLabel = when {
        !isTv -> if (Library.resumePosition(title, null, null) > 0 || Library.resumeFraction(title, null, null) > 0f) "Resume" else "Play"
        target == null -> "Play"
        atResumePoint && isResume -> "Resume S${target.season}:E${target.episode}"
        else -> "Play S${target.season}:E${target.episode}"
    }
    fun play(choose: Boolean) {
        val t = target
        if (isTv && t != null) app.play(title, t.season, t.episode, t.name, choose) else app.play(title, null, null, null, choose)
    }

    var best by remember { mutableStateOf<com.reel.tv.data.Source?>(null) }
    // Films: the link search runs as soon as the page opens; if it finds nothing at all, say so quietly.
    var noStreams by remember(title.key) { mutableStateOf(false) }
    LaunchedEffect(target?.season, target?.episode, details?.imdbId) {
        if (details?.imdbId == null) return@LaunchedEffect
        if (isTv) delay(600) // only once you've settled on an episode; films start straight away
        best = null
        val s = if (isTv) target?.season else null
        val e = if (isTv) target?.episode else null
        val r = runCatching { Launcher.get(title, s, e) }
        best = r.getOrNull()?.sources?.firstOrNull()
        if (!isTv) noStreams = r.exceptionOrNull() is com.reel.tv.data.NoStreamException
    }

    val playFocus = remember { FocusRequesterHolder() }.requester
    LaunchedEffect(Unit) { delay(120); runCatching { playFocus.requestFocus() } }

    if (!isTv) {
        val seen by Library.watchedFilms.collectAsState()
        val frac = Library.resumeFraction(title, null, null).takeIf { it > 0f }
            ?: cw?.fraction?.takeIf { it > 0.01f && !cw.upNext }
        val minsLeft = frac?.let { f -> details?.runtime?.let { r -> ((1f - f) * r).toInt().coerceAtLeast(1) } }
        TitlePage(
            app, title, details, inList, playFocus, playLabel = if (frac != null) "Resume" else "Play",
            extra = minsLeft?.let { "${it}m left" }, progress = frac, onPlay = { play(it) },
            note = if (noStreams) filmNote(details) else null,
            watched = title.tmdbId in seen,
        )
        return
    }
    // Shows: the same page first; "More Episodes" opens the season/episode view.
    var showEpisodes by rememberSaveable(title.key) { mutableStateOf(false) }
    // The other seasons' episodes and pictures, nearest first, fetched before you get to them. On the show's page:
    // this season's in memory, those either side saved to storage. On the episodes page: those either side in memory too.
    LaunchedEffect(details, season, showEpisodes) {
        val all = details?.seasons?.map { it.number } ?: return@LaunchedEffect
        val at = all.indexOf(season)
        if (at < 0) return@LaunchedEffect
        if (!showEpisodes) delay(700) // the page itself, and its links, first
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val near = all.indices.sortedBy { kotlin.math.abs(it - at) }.filter { kotlin.math.abs(it - at) <= if (showEpisodes) 10 else 3 }
            suspend fun eps(n: Int): List<Episode> = seasonsGot[n]
                ?: runCatching { Tmdb.season(title.tmdbId, n) }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) seasonsGot[n] = it }
            // The four on screen when that season opens, starting from the episode you're up to if it's in there.
            fun first(l: List<Episode>): List<String> {
                val i = l.indexOfFirst { it.season == resumeTarget?.season && it.number == resumeTarget.episode }.coerceAtLeast(0)
                return l.drop(i.coerceAtMost((l.size - 4).coerceAtLeast(0))).take(4).mapNotNull { stillUrl(title, it) }
            }
            near.map { async { eps(all[it]) } }.forEach { it.await() }
            for (i in near) {
                val l = eps(all[i])
                val far = kotlin.math.abs(i - at)
                PicWarm.stills(app.ctx, first(l), memory = far == 0 || (showEpisodes && far <= 2))
                // Then the rest of this season, once its neighbours are ready.
                if (showEpisodes && i == near.last { kotlin.math.abs(it - at) <= 2 })
                    PicWarm.stills(app.ctx, eps(season).take(24).mapNotNull { stillUrl(title, it) }, memory = true)
            }
        }
    }
    // Back from the episodes list: Resume / Play is selected again.
    var wasEpisodes by remember { mutableStateOf(false) }
    LaunchedEffect(showEpisodes) {
        if (showEpisodes) wasEpisodes = true
        else if (wasEpisodes) { wasEpisodes = false; delay(60); runCatching { playFocus.requestFocus() } }
    }
    if (!showEpisodes) {
        val r = resumeTarget
        // "Resume" only when there's a real, released episode to go to; otherwise start from the beginning.
        val hasHistory = (cw != null && !cwUnaired) || traktNext != null
        val inProgress = cw != null && !cw.upNext && cw.durationMs > 0 && cw.positionMs > 0 &&
            r != null && cw.season == r.season && cw.episode == r.episode
        val label = if (hasHistory && r != null) "Resume S${r.season}:E${r.episode}" else "Play S${r?.season ?: 1}:E${r?.episode ?: 1}"
        val left = if (inProgress) ((cw!!.durationMs - cw.positionMs) / 60_000L).toInt().coerceAtLeast(1) else null
        val notOut = details?.notOut == true
        TitlePage(
            app, title, details, inList, playFocus, playLabel = label,
            extra = left?.let { "${it}m left" }, progress = if (inProgress) cw!!.fraction else null,
            onPlay = { hovered = null; play(it) },
            onMoreEpisodes = { showEpisodes = true },
            premiere = if (notOut) premiereLine(details?.firstAir) else null,
        )
        return
    }
    BackHandler { showEpisodes = false }
    EpisodesView(
        title, details, season, onSeason = { s -> season = s; seasonsGot[s]?.let { episodes = it } }, episodes = episodes, resumeTarget = resumeTarget,
        watched = { ep -> Library.isWatched(title, ep.season, ep.number) || traktWatched[title.key]?.contains(ep.season to ep.number) == true },
        onSetWatched = { ep, w -> Library.setEpisodeWatched(title, ep.season, ep.number, w); app.showToast(if (w) "Marked As Watched" else "Marked As Unwatched") },
        onFocusEp = { ep -> hovered = EpTarget(ep.season, ep.number, ep.name) },
        onPlay = { ep, choose -> app.play(title, ep.season, ep.number, ep.name, chooseSource = choose) },
    )
}

/**
 * Seasons and episodes (design F): the show's own picture fills the screen and stays put; seasons in a row along the
 * top; the selected episode's name and plot in large text; the episodes in one row of big stills underneath.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EpisodesView(
    title: Title, details: TitleDetails?, season: Int, onSeason: (Int) -> Unit, episodes: List<Episode>,
    resumeTarget: EpTarget?, watched: (Episode) -> Boolean, onFocusEp: (Episode) -> Unit, onPlay: (Episode, Boolean) -> Unit,
    onSetWatched: (Episode, Boolean) -> Unit,
) {
    // Long-press menu on an episode: Select Source / Mark As Watched or Unwatched / Close.
    var menuEp by remember { mutableStateOf<Episode?>(null) }
    var bump by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val seasons = details?.seasons.orEmpty()
    val seasonFr = remember(seasons) { seasons.associate { it.number to androidx.compose.ui.focus.FocusRequester() } }
    val seasonList = remember(seasons) {
        androidx.compose.foundation.lazy.LazyListState((seasons.indexOfFirst { it.number == season } - 3).coerceAtLeast(0))
    }
    // Everything about the row belongs to the episodes in it, so a new season arrives already in its place.
    val epFr = remember(episodes) { episodes.associate { it.number to androidx.compose.ui.focus.FocusRequester() } }
    val startIdx = remember(episodes) {
        episodes.indexOfFirst { resumeTarget != null && it.season == resumeTarget.season && it.number == resumeTarget.episode }.coerceAtLeast(0)
    }
    val epList = remember(episodes) { androidx.compose.foundation.lazy.LazyListState(startIdx) }
    var selEp by remember(episodes) { mutableIntStateOf(episodes.getOrNull(startIdx)?.number ?: -1) }
    val shown = episodes.firstOrNull { it.number == selEp }
    // Until focus lands, the episode it's going to already has its outline (drawn without it for a frame: a flash).
    var anyFocused by remember { mutableStateOf(false) }
    // First time in: straight to the resume episode (or the first). Also when Down was pressed on a season whose
    // episodes were still on their way.
    var wantIn by remember { mutableStateOf(true) }
    suspend fun focusSelected() {
        val i = episodes.indexOfFirst { it.number == selEp }
        if (i < 0) return
        if (epList.layoutInfo.visibleItemsInfo.none { it.index == i }) { runCatching { epList.scrollToItem(i) }; delay(40) }
        runCatching { epFr[selEp]?.requestFocus() }
    }
    LaunchedEffect(episodes) {
        if (episodes.isEmpty() || !wantIn) return@LaunchedEffect
        wantIn = false
        delay(60)
        focusSelected()
    }
    fun enterList() {
        if (episodes.firstOrNull()?.season != season) wantIn = true
        else scope.launch { focusSelected() }
    }
    fun toSeasons() = scope.launch {
        val i = seasons.indexOfFirst { it.number == season }
        if (i < 0) return@launch
        if (seasonList.layoutInfo.visibleItemsInfo.none { it.index == i }) { runCatching { seasonList.scrollToItem(i) }; delay(40) }
        runCatching { seasonFr[season]?.requestFocus() }
    }
    val dateFmt = remember { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK) }
    val today = remember { java.time.LocalDate.now().toString() }
    fun early(ep: Episode) = com.reel.tv.data.EarlyRelease.known(title.tmdbId, ep.season, ep.number)
    fun date(ep: Episode): String? = if (early(ep) && (ep.airDate ?: "") > today) "Out Now"
        else ep.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d).format(dateFmt) }.getOrDefault(d) }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0D14))) {
        // The same two pictures as the show's page, so it's already in memory and nothing changes on the way in.
        val ctx = androidx.compose.ui.platform.LocalContext.current
        AsyncImage(
            model = remember(title.key) {
                coil.request.ImageRequest.Builder(ctx).data(Tmdb.img(title.backdrop ?: title.poster, "w1280")).size(coil.size.Size.ORIGINAL).build()
            },
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        AsyncImage(
            model = Tmdb.img(title.backdrop ?: title.poster, "original"), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(remember {
            Brush.horizontalGradient(0f to Color(0xEB080A10), 0.45f to Color(0xB8080A10), 0.85f to Color(0x1F080A10))
        }))
        Box(Modifier.fillMaxSize().background(remember {
            Brush.verticalGradient(0.42f to Color(0x00080A10), 0.77f to Color(0xF2080A10))
        }))

        Text(
            title.name, color = TextPrimary, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 56.dp, top = 32.dp).width(640.dp),
        )
        LazyRow(
            state = seasonList, modifier = Modifier.padding(top = 68.dp).fillMaxWidth().height(32.dp),
            contentPadding = PaddingValues(start = 44.dp, end = 56.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(seasons, key = { _, s -> s.number }) { i, s ->
                SeasonPill(
                    if (s.number == 0) "Specials" else "Season ${s.number}", on = s.number == season, fr = seasonFr[s.number],
                    first = i == 0, last = i == seasons.lastIndex,
                    onFocus = { if (s.number != season) { wantIn = false; onSeason(s.number) } }, onEnter = { enterList() },
                )
            }
        }
        if (shown != null) Column(Modifier.padding(start = 56.dp, top = 132.dp).width(500.dp)) {
            Text(shown.name, color = TextPrimary, fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(5.dp))
            Text(
                listOfNotNull("Episode ${shown.number}", shown.runtime?.let { "${it}m" }, date(shown)).joinToString("  ·  "),
                color = Color(0xFFD5D9E4), fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1,
            )
            Spacer(Modifier.height(9.dp))
            Text(shown.overview, color = Color(0xFFECEEF3), fontSize = 14.sp, lineHeight = 20.5.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberPivotScrollSpec(56f),
        ) {
            LazyRow(
                state = epList, modifier = Modifier.padding(top = 313.dp).fillMaxWidth(),
                contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                itemsIndexed(episodes, key = { _, e -> "${e.season}:${e.number}" }) { i, ep ->
                    EpisodeTile(
                        ep, ringed = !anyFocused && ep.number == selEp, watched = bump.let { watched(ep) },
                        progress = Library.fraction(title, ep.season, ep.number),
                        still = stillUrl(title, ep),
                        // Not out yet: when it is, rather than how long.
                        line = (if ((ep.airDate ?: "") > today) date(ep) else ep.runtime?.let { "${it}m" }).orEmpty(),
                        fr = epFr[ep.number], first = i == 0, last = i == episodes.lastIndex,
                        onFocus = { anyFocused = true; selEp = ep.number; onFocusEp(ep) },
                        onUp = { toSeasons() },
                        onPlay = { choose -> if (choose) menuEp = ep else onPlay(ep, false) },
                    )
                }
            }
        }
        menuEp?.let { ep ->
            val isW = bump.let { watched(ep) }
            BackHandler { menuEp = null; runCatching { epFr[ep.number]?.requestFocus() } }
            val first = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(ep) { delay(30); runCatching { first.requestFocus() } }
            fun close() { menuEp = null; scope.launch { delay(30); runCatching { epFr[ep.number]?.requestFocus() } } }
            Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.width(300.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xF2262B40))
                        .border(1.5.dp, Color(0x40FFFFFF), RoundedCornerShape(14.dp)).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("S${ep.season}:E${ep.number}  ${ep.name}", color = TextSecondary, fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp, top = 4.dp, bottom = 6.dp))
                    MenuItem("Select Source", first) { close(); onPlay(ep, true) }
                    MenuItem(if (isW) "Mark As Unwatched" else "Mark As Watched", null) { onSetWatched(ep, !isW); bump++; close() }
                    MenuItem("Close", null, last = true) { close() }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(label: String, fr: androidx.compose.ui.focus.FocusRequester?, last: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().height(44.dp)
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(9.dp))
            .background(if (focused) Color.White else Color.Transparent)
            // The menu keeps the remote to itself: no wandering onto the episodes behind it.
            .onPreviewKeyEvent { e ->
                e.pressed(android.view.KeyEvent.KEYCODE_DPAD_LEFT) || e.pressed(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) ||
                    (fr != null && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_UP)) || (last && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            }
            .dpadClickable({ onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (focused) Color(0xFF0D0D10) else TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** An episode's picture, or the show's where it has none. */
private fun stillUrl(title: Title, ep: Episode): String? = Tmdb.img(ep.still, "w500") ?: Tmdb.img(title.backdrop, "w500")

/** True (and [act] run) when this is a press of [code]; for keys that must go one exact place, or nowhere. */
private fun androidx.compose.ui.input.key.KeyEvent.pressed(code: Int, act: () -> Unit = {}): Boolean {
    if (nativeKeyEvent.keyCode != code || nativeKeyEvent.action != android.view.KeyEvent.ACTION_DOWN) return false
    act(); return true
}

@Composable
private fun SeasonPill(
    name: String, on: Boolean, fr: androidx.compose.ui.focus.FocusRequester?, first: Boolean, last: Boolean,
    onFocus: () -> Unit, onEnter: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxHeight()
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .onPreviewKeyEvent { e ->
                e.pressed(android.view.KeyEvent.KEYCODE_DPAD_DOWN, onEnter) || e.pressed(android.view.KeyEvent.KEYCODE_DPAD_UP) ||
                    (first && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_LEFT)) || (last && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
            }
            .clip(RoundedCornerShape(16.dp))
            .background(if (focused) Color.White else if (on) Color(0x3DFFFFFF) else Color.Transparent)
            .dpadClickable({ onEnter() })
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(name, color = if (focused) Color(0xFF0D0D10) else if (on) TextPrimary else Color(0xFFD5D9E4), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun EpisodeTile(
    ep: Episode, ringed: Boolean, watched: Boolean, progress: Float, still: String?, line: String,
    fr: androidx.compose.ui.focus.FocusRequester?, first: Boolean, last: Boolean,
    onFocus: () -> Unit, onUp: () -> Unit, onPlay: (Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val lit = focused || ringed
    Column(
        Modifier.width(240.dp)
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .onPreviewKeyEvent { e ->
                e.pressed(android.view.KeyEvent.KEYCODE_DPAD_UP, onUp) || e.pressed(android.view.KeyEvent.KEYCODE_DPAD_DOWN) ||
                    (first && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_LEFT)) || (last && e.pressed(android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
            }
            .dpadClickable({ onPlay(false) }, { onPlay(true) }),
    ) {
        Box(
            Modifier.fillMaxWidth().height(135.dp).drawBehind {
                if (!lit) return@drawBehind
                // Outside the picture with a small gap, so the picture never changes size.
                val out = 3.5.dp.toPx()
                drawRoundRect(
                    Color.White, androidx.compose.ui.geometry.Offset(-out, -out),
                    androidx.compose.ui.geometry.Size(size.width + 2 * out, size.height + 2 * out),
                    androidx.compose.ui.geometry.CornerRadius(12.dp.toPx() + out),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                )
            }.clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C2030)),
        ) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            if (still != null) {
                // A picture that fails, or gets nowhere, is asked for again (it used to stay blank until the tile was
                // next rebuilt, by moving away and back).
                var attempt by remember(still) { mutableIntStateOf(0) }
                var state by remember(still) { mutableIntStateOf(0) } // 0 on its way, 1 up, 2 failed
                AsyncImage(
                    remember(still, attempt) { PicWarm.stillRequest(ctx, still, attempt) }, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onSuccess = { state = 1 }, onError = { state = 2 },
                )
                LaunchedEffect(still, attempt, state) {
                    if (state == 1 || attempt >= 6) return@LaunchedEffect
                    delay(if (state == 2) 400L * (attempt + 1) else 4_000L)
                    state = 0; attempt++
                }
            }
            if (progress > 0.01f && progress < 0.97f) Box(Modifier.align(Alignment.BottomStart).padding(8.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Color(0xFFE5484D)))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("${ep.number}  ${ep.name}", color = if (lit) TextPrimary else Color(0xFFC9CEDB), fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (line.isNotEmpty()) { Text(line, color = Color(0xFFC3C7D3), fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 1); Spacer(Modifier.width(8.dp)) }
            if (watched) Box(Modifier.size(13.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFF58C878)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(9.dp))
            }
        }
    }
}

/** Keeps a FocusRequester stable across recompositions without an extra import at call sites. */
private val crewRoles = setOf("Creator", "Director", "Screenplay", "Writer", "Novel", "Original Music Composer")

private class FocusRequesterHolder { val requester = androidx.compose.ui.focus.FocusRequester() }

@Composable
private fun PersonCard(app: AppState, screen: String, p: Person, key: String, onFocus: () -> Unit) {
    Column(Modifier.width(110.dp), horizontalAlignment = Alignment.Start) {
        TvCard(
            app, screen, key, width = 104.dp, height = 104.dp,
            shape = RoundedCornerShape(14.dp), onFocus = onFocus, onClick = {},
        ) {
            if (p.photo != null) {
                AsyncImage(model = Tmdb.img(p.photo, "w185"), contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    p.name.split(" ").mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString(""),
                    color = TextSecondary, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(p.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (p.role.isNotBlank()) Text(p.role, color = TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}


/**
 * Film page: full-screen fanart (darkened from the left and bottom so text always reads, no boxes), logo top left,
 * rating · year · genres · age badge · runtime, the full description, then a clean list of actions where only the
 * selected one is lit.
 */
@Composable
private fun TitlePage(
    app: AppState, title: Title, details: TitleDetails?, inList: Boolean,
    playFocus: androidx.compose.ui.focus.FocusRequester, playLabel: String, extra: String?, progress: Float?,
    onPlay: (Boolean) -> Unit, onMoreEpisodes: (() -> Unit)? = null, note: String? = null,
    /** Set for a show that isn't out yet: no Play or episodes, and the "Not Out Yet" note with this line. */
    premiere: String? = null,
    /** Films only: whether this profile has watched it. */
    watched: Boolean? = null,
) {
    var showInfo by remember(title.key) { mutableStateOf(false) }
    val descFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The w1280 picture is usually already in memory from Home, so it shows instantly; full size fades over it.
        val ctx = androidx.compose.ui.platform.LocalContext.current
        AsyncImage(
            model = coil.request.ImageRequest.Builder(ctx).data(Tmdb.img(title.backdrop ?: title.poster, "w1280"))
                .size(coil.size.Size.ORIGINAL).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        AsyncImage(
            model = Tmdb.img(title.backdrop ?: title.poster, "original"), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0f to Color(0xEB060609), 0.28f to Color(0xC7060609), 0.5f to Color(0x59060609), 0.66f to Color.Transparent,
        )))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.62f to Color.Transparent, 1f to Color(0xBF060609))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x73060609), 0.18f to Color.Transparent)))
        // The words and buttons wait (up to ~1 s) for the title's details, then fade in once, already in place.
        // Every block has a fixed height, so nothing jumps when the logo or details arrive.
        var waited by remember(title.key) { mutableStateOf(false) }
        LaunchedEffect(title.key) { kotlinx.coroutines.delay(1000); waited = true }
        val copyAlpha by androidx.compose.animation.core.animateFloatAsState(
            if (details != null || waited) 1f else 0f, androidx.compose.animation.core.tween(220), label = "copy",
        )
        // A film with the "No Streams Yet" note has one line more than fits: everything slides up a little to make room.
        val lift by androidx.compose.animation.core.animateFloatAsState(if (watched != null && note != null) 40f else 0f, androidx.compose.animation.core.tween(220), label = "lift")
        Column(Modifier.padding(start = 60.dp, top = 56.dp).width(440.dp).wrapContentHeight(Alignment.Top, unbounded = true)
            .graphicsLayer { alpha = copyAlpha; translationY = -lift.dp.toPx() }) {
            val logo = details?.logo ?: LogoCache.get(title.key)
            Box(Modifier.height(96.dp).width(360.dp), contentAlignment = Alignment.BottomStart) {
                if (logo != null) {
                    AsyncImage(
                        model = Tmdb.img(logo, "w500"), contentDescription = title.name,
                        modifier = Modifier.fillMaxHeight().width(320.dp),
                        alignment = Alignment.BottomStart, contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(title.name, color = TextPrimary, fontSize = 38.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, lineHeight = 40.sp)
                }
            }
            Spacer(Modifier.height(18.dp))
            // Shows: rating · year · genres only (no runtime or age badge).
            Box(Modifier.height(24.dp).wrapContentWidth(Alignment.Start, unbounded = true), contentAlignment = Alignment.CenterStart) {
                MetaLine(title, details, fontSize = 15.sp, full = onMoreEpisodes == null, watched = watched == true)
            }
            Spacer(Modifier.height(14.dp))
            // Three lines at most; select it and press OK for the full story, cast and crew in a side panel.
            var descFocused by remember { mutableStateOf(false) }
            Text(
                shortText(overviewOf(title, details), 300),
                color = Color(0xFFD9D9DE), fontSize = 14.5.sp, lineHeight = 22.sp, maxLines = 3, minLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                // No blurred text shadow: on this TV it cost up to 0.4 s to draw. The dark fade behind the text does the job.
                modifier = Modifier
                    .focusRequester(descFocus)
                    .onFocusChanged { descFocused = it.isFocused }
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (descFocused) Color(0x2EFFFFFF) else Color.Transparent)
                    .border(1.dp, if (descFocused) Color(0x99FFFFFF) else Color.Transparent, RoundedCornerShape(8.dp))
                    .dpadClickable({ showInfo = true })
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
            Spacer(Modifier.height(22.dp))
            Column(Modifier.width(280.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val trailerKey = details?.trailerKeys?.firstOrNull()
                if (premiere == null) MovieAction(
                    playLabel, Icons.Default.PlayArrow, focusRequester = playFocus,
                    extra = extra, progress = progress,
                    onLongClick = { onPlay(true) },
                ) { onPlay(false) }
                else LaunchedEffect(Unit) { delay(30); runCatching { playFocus.requestFocus() } }
                trailerKey?.let { key ->
                    MovieAction("Trailer", TrailerIcon, focusRequester = if (premiere != null) playFocus else null, onRest = { com.reel.tv.data.Trailers.getReady(key) }) {
                        Launcher.playTrailer(app.ctx, key, title.name)
                    }
                }
                if (onMoreEpisodes != null && premiere == null) MovieAction("More Episodes", EpisodesIcon) { onMoreEpisodes() }
                MovieAction(
                    if (inList) "In Watchlist" else "Add To Watchlist", if (inList) BookmarkIcon else BookmarkBorderIcon,
                    focusRequester = if (premiere != null && trailerKey == null) playFocus else null,
                ) {
                    Library.toggleWatchlist(title)
                    app.showToast(if (inList) "Removed From Your Watchlist" else "Added To Your Watchlist")
                }
                if (watched != null) MovieAction(if (watched) "Mark As Unwatched" else "Mark As Watched", if (watched) UnwatchIcon else WatchedIcon) {
                    Library.setFilmWatched(title, !watched)
                    app.showToast(if (watched) "Marked As Unwatched" else "Marked As Watched")
                }
                MovieAction("More Like This", GridIcon) { app.push(Screen.Similar(title)) }
                if (note != null) {
                    val (head, line) = note.split("|").let { it[0] to it.getOrElse(1) { "" } }
                    NoStreamsNote(head, line, calendar = head == "NOT OUT YET")
                }
                if (premiere != null) NoStreamsNote("NOT OUT YET", premiere, calendar = true)
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showInfo,
            enter = androidx.compose.animation.slideInHorizontally(tween(260)) { it } + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.slideOutHorizontally(tween(200)) { it } + androidx.compose.animation.fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            MoreInfoPanel(title, details) {
                // Straight to Play as the panel closes (focus moves first, so nothing else lights up on the way).
                runCatching { playFocus.requestFocus() }
                showInfo = false
            }
        }
        if (showInfo) BackHandler { runCatching { playFocus.requestFocus() }; showInfo = false }

    }
}

private fun overviewOf(title: Title, details: TitleDetails?): String =
    details?.title?.overview?.takeIf { it.isNotBlank() } ?: title.overview

/** Side panel with the full description, cast and crew. Up/down scrolls it; Back (or left) closes it. */
@Composable
private fun MoreInfoPanel(title: Title, details: TitleDetails?, onClose: () -> Unit) {
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    val people = details?.cast.orEmpty()
    val crewRoles = setOf("Director", "Creator", "Screenplay", "Writer", "Novel", "Original Music Composer")
    val cast = people.filter { it.role !in crewRoles }.take(15)
    val crew = people.filter { it.role in crewRoles }.take(6)
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxHeight().width(420.dp)
            .background(Color(0xF20D1013))
            .border(0.5.dp, Color(0x33FFFFFF))
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent
                when (k.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { if (k.action == android.view.KeyEvent.ACTION_UP) onClose(); true }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    else -> false
                }
            },
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            InfoBlock(Modifier.focusRequester(first)) {
                Text(title.name, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(8.dp))
                Text(overviewOf(title, details), color = Color(0xFFD9D9DE), fontSize = 13.5.sp, lineHeight = 20.sp)
                val facts = listOfNotNull(
                    details?.genres?.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    title.year.takeIf { it.isNotBlank() },
                    details?.runtime?.takeIf { it > 0 }?.let { "${it / 60}h ${it % 60}m" }?.takeIf { details.seasons.isEmpty() },
                    details?.seasons?.size?.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" },
                )
                if (facts.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(facts.joinToString("  ·  "), color = TextSecondary, fontSize = 12.sp)
                }
            }
        }
        if (cast.isNotEmpty()) {
            item { Text("Cast", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, top = 10.dp)) }
            items(cast.size) { i -> PersonRow(cast[i]) }
        }
        if (crew.isNotEmpty()) {
            item { Text("Crew", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, top = 10.dp)) }
            items(crew.size) { i -> PersonRow(crew[i]) }
        }
    }
}

@Composable
private fun InfoBlock(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable()
            .padding(8.dp),
    ) { content() }
}

@Composable
private fun PersonRow(p: com.reel.tv.data.Person) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(44.dp).onFocusChanged { focused = it.isFocused }.focusable()
            .clip(RoundedCornerShape(22.dp))
            .background(if (focused) Color.White else Color.Transparent)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x33FFFFFF))) {
            if (p.photo != null) AsyncImage(
                Tmdb.img(p.photo, "w185"), p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(p.name, color = if (focused) Color(0xFF111111) else TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (p.role.isNotBlank()) Text(p.role, color = if (focused) Color(0xFF555555) else TextSecondary, fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
private fun MovieAction(
    label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    extra: String? = null, progress: Float? = null, note: String? = null,
    /* stayed on for a moment, not just passed over */ onRest: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    if (onRest != null) LaunchedEffect(focused) { if (focused) { delay(300); onRest() } }
    // DebridStream-style: roomier rows, lighter (Medium) text; "25m left" and the bar only on the focused button.
    val fg = if (focused) Color(0xFF0D0D10) else Color(0xFFE8E8EC)
    Row(
        Modifier.fillMaxWidth().height(38.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(7.dp))
            .background(if (focused) Color.White else Color.Transparent)
            .dpadClickable(onClick, onLongClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(13.dp))
        Text(label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        if (extra != null && focused) {
            Spacer(Modifier.width(6.dp))
            Text(extra, color = if (focused) Color(0xFF555555) else TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        if (note != null) {
            // A quiet flag, shown focused or not: a small amber dot and the note.
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFFE0A84A)))
            Spacer(Modifier.width(6.dp))
            Text(note, color = if (focused) Color(0xFF6B5A3A) else Color(0xFFCFB07A), fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        if (progress != null && focused) {
            Spacer(Modifier.width(14.dp)) // always a clear gap between "25m left" and the bar
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(60.dp).height(2.5.dp).clip(RoundedCornerShape(2.dp)).background(if (focused) Color(0x26000000) else Color(0x40FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(Color(0xFFE5484D)))
            }
        }
    }
}



/** Under the buttons when the link search found nothing: amber bar, clock, "NO STREAMS YET", why. */
@Composable
private fun NoStreamsNote(head: String = "NO STREAMS YET", line: String = "Likely Still In Cinemas", calendar: Boolean = false) {
    val amber = Color(0xFFE2AA4E)
    Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(46.dp).clip(RoundedCornerShape(7.dp)).background(Color(0x0EFFFFFF))) {
        Box(Modifier.fillMaxHeight().width(2.dp).background(amber))
        Row(Modifier.fillMaxSize().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Canvas(Modifier.size(15.dp)) {
                val r = size.minDimension / 2f
                val w = 1.6.dp.toPx()
                if (calendar) {
                    val st = androidx.compose.ui.graphics.drawscope.Stroke(w)
                    val top = size.height * 0.16f
                    drawRoundRect(amber, androidx.compose.ui.geometry.Offset(w / 2, top), androidx.compose.ui.geometry.Size(size.width - w, size.height - top - w / 2),
                        androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()), style = st)
                    val bar = top + size.height * 0.24f
                    drawLine(amber, androidx.compose.ui.geometry.Offset(0f, bar), androidx.compose.ui.geometry.Offset(size.width, bar), w)
                    for (x in listOf(size.width * 0.3f, size.width * 0.7f))
                        drawLine(amber, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, top + 2.dp.toPx()), w, androidx.compose.ui.graphics.StrokeCap.Round)
                    drawRect(amber, androidx.compose.ui.geometry.Offset(size.width * 0.55f, bar + size.height * 0.14f), androidx.compose.ui.geometry.Size(size.width * 0.22f, size.height * 0.2f))
                    return@Canvas
                }
                drawCircle(amber, radius = r - w / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                drawLine(amber, center, androidx.compose.ui.geometry.Offset(center.x, center.y - r * 0.55f), w, androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(amber, center, androidx.compose.ui.geometry.Offset(center.x + r * 0.45f, center.y), w, androidx.compose.ui.graphics.StrokeCap.Round)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(head, color = amber, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp, maxLines = 1)
                Text(line, color = Color(0xFFF4DE96), fontSize = 12.5.sp, maxLines = 1)
            }
        }
    }
}

/** "Premieres Friday 5 March 2027", or "Date To Be Announced". */
private fun premiereLine(date: String?): String = runCatching {
    val d = java.time.LocalDate.parse(date!!)
    "Premieres " + d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", java.util.Locale.UK))
}.getOrDefault("Date To Be Announced")

/**
 * Why a film has no links, as "HEADING|line":
 * not out yet → its cinema date; in its first three months → In Cinemas Now; later → Awaiting Digital Release.
 */
private fun filmNote(d: TitleDetails?): String {
    val today = java.time.LocalDate.now()
    val date = runCatching { java.time.LocalDate.parse(d?.firstAir) }.getOrNull()
    return when {
        date == null && d?.cinemaOnly != true -> "NO STREAMS YET|Release Date To Be Announced"
        date != null && date.isAfter(today) ->
            "NOT OUT YET|In Cinemas " + date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.UK))
        d?.cinemaOnly == true && date != null && date.isAfter(today.minusDays(90)) -> "NO STREAMS YET|In Cinemas Now"
        d?.cinemaOnly == true -> "NO STREAMS YET|Awaiting Digital Release"
        else -> "NO STREAMS YET|None Found Right Now"
    }
}
