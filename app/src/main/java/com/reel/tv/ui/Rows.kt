package com.reel.tv.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.reel.tv.data.MediaType
import com.reel.tv.data.Title
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * The extra rows: Most Anticipated (Home) and the TV Shows tab's rows. Each list is kept from last time, so the
 * rows are on screen at once, and refreshed quietly in the background (no anime in any of them).
 */
internal object Rows {
    data class Spec(val key: String, val title: String, val load: suspend () -> List<Title>)

    private fun today() = java.time.LocalDate.now().toString()

    private suspend fun two(path: String, type: MediaType, params: Map<String, String> = emptyMap()) =
        (Tmdb.list(path, type, params) + runCatching { Tmdb.list(path, type, params, page = 2) }.getOrDefault(emptyList()))
            .distinctBy { it.key }.take(30)

    private suspend fun traktOr(kind: String, type: MediaType, fallback: suspend () -> List<Title>): List<Title> =
        if (Trakt.hasApp) runCatching { Trakt.list(kind, type, 1, 40).take(30) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: fallback()
        else fallback()

    /** A service's own shows, newest first (only ones already out). */
    private fun originals(key: String, title: String, networks: String) = Spec(key, title) {
        two("/discover/tv", MediaType.TV, mapOf(
            "with_networks" to networks, "sort_by" to "first_air_date.desc",
            "first_air_date.lte" to today(), "with_original_language" to "en",
            "without_genres" to "10762|10763|10767", // no kids, news or talk shows
        ))
    }

    val anticipatedMovies = Spec("am", "Most Anticipated Movies") {
        traktOr("anticipated", MediaType.MOVIE) { two("/movie/upcoming", MediaType.MOVIE) }
    }
    val anticipatedShows = Spec("as", "Most Anticipated Shows") {
        traktOr("anticipated", MediaType.TV) {
            two("/discover/tv", MediaType.TV, mapOf("first_air_date.gte" to today(), "sort_by" to "popularity.desc"))
        }
    }

    val showsHero = Spec("tvhero", "Trending Shows") {
        traktOr("trending", MediaType.TV) { two("/trending/tv/week", MediaType.TV) }
    }
    val showsRows = listOf(
        Spec("tvpop", "Popular Shows") { traktOr("popular", MediaType.TV) { two("/tv/popular", MediaType.TV) } },
        // Highest rated English-language shows with plenty of votes; no animation, kids, news, reality or talk shows.
        Spec("tvtop2", "Top Rated Shows") {
            two("/discover/tv", MediaType.TV, mapOf(
                "sort_by" to "vote_average.desc", "vote_count.gte" to "800",
                "with_original_language" to "en", "without_genres" to "16|10762|10763|10764|10767",
            ))
        },
        originals("apple2", "Apple TV+ Originals", "2552"),
        originals("netflix2", "Netflix Originals", "213"),
        originals("prime2", "Amazon Prime Originals", "1024"),
        originals("disney2", "Disney+ Originals", "2739"),
        originals("hbo2", "HBO Max Originals", "49|3186"),
    )

    // ---- Movies tab: English-language only (no anime or Asian titles), already out ----
    private val enFilms get() = mapOf("with_original_language" to "en", "primary_release_date.lte" to today())

    /** A studio's films, newest first. */
    private fun studio(key: String, title: String, vararg companies: String) = Spec(key, title) {
        two("/discover/movie", MediaType.MOVIE, enFilms + mapOf(
            "with_companies" to Tmdb.companies(*companies), "sort_by" to "primary_release_date.desc", "vote_count.gte" to "20",
        ))
    }

    val moviesHero = Spec("mvhero", "Trending Movies") {
        traktOr("trending", MediaType.MOVIE) { two("/trending/movie/week", MediaType.MOVIE) }
    }
    val moviesRows = listOf(
        Spec("mvpop", "Popular Movies") {
            two("/discover/movie", MediaType.MOVIE, enFilms + mapOf("sort_by" to "popularity.desc", "vote_count.gte" to "100"))
        },
        Spec("mvtop", "Top Rated Movies") {
            two("/discover/movie", MediaType.MOVIE, enFilms + mapOf("sort_by" to "vote_average.desc", "vote_count.gte" to "3000"))
        },
        // Out to stream or buy (digital or disc release) in the last three months, newest first.
        Spec("mvlatest", "Latest Releases") {
            two("/discover/movie", MediaType.MOVIE, mapOf(
                "with_original_language" to "en", "with_release_type" to "4|5",
                "release_date.lte" to today(), "release_date.gte" to java.time.LocalDate.now().minusDays(90).toString(),
                "sort_by" to "primary_release_date.desc", "vote_count.gte" to "30",
            ))
        },
        studio("mvapple", "Apple TV+ Originals", "Apple Original Films", "Apple Studios"),
        studio("mvnetflix", "Netflix Originals", "Netflix"),
        studio("mvprime", "Amazon Prime Originals", "Amazon MGM Studios", "Amazon Studios"),
        studio("mvdisney", "The Walt Disney Studios", "Walt Disney Pictures", "Walt Disney Animation Studios", "Pixar", "Marvel Studios", "Lucasfilm Ltd."),
        studio("mvwb", "Warner Bros.", "Warner Bros. Pictures"),
        studio("mvuni", "Universal Studios", "Universal Pictures"),
        studio("mvpara", "Paramount Pictures", "Paramount Pictures"),
        studio("mvsony", "Sony Pictures", "Columbia Pictures", "Sony Pictures", "Sony Pictures Animation"),
        studio("mvsky", "Skydance", "Skydance Media", "Skydance"),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("rows_cache", Context.MODE_PRIVATE)
    private val mem = HashMap<String, List<Title>>()

    fun cached(ctx: Context, key: String): List<Title> = mem[key] ?: runCatching {
        org.json.JSONArray(prefs(ctx).getString(key, "[]")).let { a -> (0 until a.length()).map { Title.fromJson(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) mem[key] = it }

    /** Refreshes the lists last fetched more than [maxAgeMs] ago; returns only the ones that were. */
    suspend fun refresh(ctx: Context, specs: List<Spec>, maxAgeMs: Long = 3 * 3_600_000L): Map<String, List<Title>> = coroutineScope {
        val now = System.currentTimeMillis()
        specs.filter { cached(ctx, it.key).isEmpty() || now - prefs(ctx).getLong("at:${it.key}", 0L) !in 0L..maxAgeMs }.map { s -> async { s.key to runCatching { s.load() }.getOrDefault(emptyList()) } }.awaitAll()
            .filter { it.second.isNotEmpty() }
            .onEach { (k, v) ->
                mem[k] = v
                prefs(ctx).edit().putString(k, org.json.JSONArray(v.map { it.toJson() }).toString()).putLong("at:$k", now).apply()
            }.toMap()
    }
}

/** The TV Shows tab: a hero cycling through trending shows, then Popular and each service's originals. */
@Composable
fun ShowsHome(app: AppState) {
    val ctx = LocalContext.current
    var hero by remember { mutableStateOf(Rows.cached(ctx, Rows.showsHero.key)) }
    var rows by remember { mutableStateOf(Rows.showsRows.map { it.title to Rows.cached(ctx, it.key) }) }
    LaunchedEffect(Unit) {
        if (rows.all { it.second.isNotEmpty() }) kotlinx.coroutines.delay(2_500) // the page itself comes first
        val fresh = Rows.refresh(ctx, listOf(Rows.showsHero) + Rows.showsRows)
        if (fresh.isEmpty()) return@LaunchedEffect
        fresh[Rows.showsHero.key]?.let { if (hero.isEmpty()) hero = it }
        rows = Rows.showsRows.map { s -> s.title to (fresh[s.key] ?: Rows.cached(ctx, s.key)) }
    }
    NativeRowsPage(app, ShowsMemory, rotation = remember(hero) { hero.take(12) }, rows = rows)
}

/** The Movies tab: a hero cycling through trending films, then Popular, Top Rated, Latest Releases and the studios. */
@Composable
fun MoviesHome(app: AppState) {
    val ctx = LocalContext.current
    var hero by remember { mutableStateOf(Rows.cached(ctx, Rows.moviesHero.key)) }
    var rows by remember { mutableStateOf(Rows.moviesRows.map { it.title to Rows.cached(ctx, it.key) }) }
    LaunchedEffect(Unit) {
        if (rows.all { it.second.isNotEmpty() }) kotlinx.coroutines.delay(2_500) // the page itself comes first
        val fresh = Rows.refresh(ctx, listOf(Rows.moviesHero) + Rows.moviesRows)
        if (fresh.isEmpty()) return@LaunchedEffect
        fresh[Rows.moviesHero.key]?.let { if (hero.isEmpty()) hero = it }
        rows = Rows.moviesRows.map { s -> s.title to (fresh[s.key] ?: Rows.cached(ctx, s.key)) }
    }
    NativeRowsPage(app, MoviesMemory, rotation = remember(hero) { hero.take(12) }, rows = rows)
}
