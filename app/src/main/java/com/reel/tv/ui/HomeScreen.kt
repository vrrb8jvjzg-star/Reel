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

    // Movies and shows alternate in the rotating hero.
    // Set once per visit, so a quiet refresh of the lists never swaps the title that's on screen.
    var rotation by remember { mutableStateOf<List<Title>>(emptyList()) }
    LaunchedEffect(trendingMovies, trendingShows) {
        if (rotation.isNotEmpty()) return@LaunchedEffect
        val m = trendingMovies.take(6)
        val s = trendingShows.take(6)
        rotation = (0 until maxOf(m.size, s.size)).flatMap { i -> listOfNotNull(m.getOrNull(i), s.getOrNull(i)) }
    }

    // Home is the view-based NativeHome (it has its own hero, trailers and rows).
    if (Prefs.hasCatalogue) NativeHome(app, trendingMovies, trendingShows, cw, rotation, anticipated) else SetupPrompt(app)
}

/** TMDB gives 20 a page: two pages, 30 titles. */
private suspend fun tmdb30(path: String, type: MediaType): List<Title> =
    (Tmdb.list(path, type) + runCatching { Tmdb.list(path, type, page = 2) }.getOrDefault(emptyList())).distinctBy { it.key }.take(30)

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

/** Card pictures at about the size they're shown (half the memory and graphics work of full-size files). */
private val POSTER_PX = coil.size.Size(360, 540)
private val WIDE_PX = coil.size.Size(1000, 563)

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
