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

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("rows_cache", Context.MODE_PRIVATE)
    private val mem = HashMap<String, List<Title>>()

    fun cached(ctx: Context, key: String): List<Title> = mem[key] ?: runCatching {
        org.json.JSONArray(prefs(ctx).getString(key, "[]")).let { a -> (0 until a.length()).map { Title.fromJson(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) mem[key] = it }

    suspend fun refresh(ctx: Context, specs: List<Spec>): Map<String, List<Title>> = coroutineScope {
        specs.map { s -> async { s.key to runCatching { s.load() }.getOrDefault(emptyList()) } }.awaitAll()
            .filter { it.second.isNotEmpty() }
            .onEach { (k, v) ->
                mem[k] = v
                prefs(ctx).edit().putString(k, org.json.JSONArray(v.map { it.toJson() }).toString()).apply()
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
        val fresh = Rows.refresh(ctx, listOf(Rows.showsHero) + Rows.showsRows)
        fresh[Rows.showsHero.key]?.let { if (hero.isEmpty()) hero = it }
        rows = Rows.showsRows.map { s -> s.title to (fresh[s.key] ?: Rows.cached(ctx, s.key)) }
    }
    NativeRowsPage(app, ShowsMemory, rotation = remember(hero) { hero.take(12) }, rows = rows)
}
