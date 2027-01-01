package com.reel.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Trakt: device sign-in, trending lists, scrobbling, watchlist and playback-progress sync.
 * Uses your own Trakt API app (client id + secret from trakt.tv/oauth/applications), so nothing
 * depends on a third-party developer.
 */
object Trakt {
    private const val API = "https://api.trakt.tv"
    private const val OOB = "urn:ietf:wg:oauth:2.0:oob"

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUrl: String, val intervalSec: Int, val expiresSec: Int)
    data class PlaybackItem(val title: Title, val season: Int?, val episode: Int?, val episodeName: String?, val fraction: Float, val pausedAt: Long)
    /** A film or episode marked watched on Trakt (from any app or device). */
    data class Watched(val title: Title, val season: Int?, val episode: Int?, val at: Long)
    /** Where a show stands after something was watched elsewhere: the next aired episode, or null if up to date. */
    data class ShowState(val title: Title, val watchedAt: Long, val last: Pair<Int, Int>, val next: Triple<Int, Int, String?>?, val watched: Set<Pair<Int, Int>>)
    data class ShowProgress(val watched: Set<Pair<Int, Int>>, val next: Triple<Int, Int, String?>?)

    /** Bumped after a sync so screens refresh. */
    val synced = MutableStateFlow(0)

    val hasApp get() = Prefs.traktClientId.isNotBlank()

    private fun headers(auth: Boolean): Map<String, String> = buildMap {
        put("Content-Type", "application/json")
        put("trakt-api-version", "2")
        put("trakt-api-key", Prefs.traktClientId)
        if (auth && Prefs.traktAccess.isNotBlank()) put("Authorization", "Bearer ${Prefs.traktAccess}")
    }

    // ------------------------------------------------------------------ sign-in (device code)

    suspend fun startDeviceAuth(): DeviceCode {
        if (!hasApp) throw IllegalStateException("Add your Trakt client ID and secret first")
        val r = Http.send("POST", "$API/oauth/device/code", JSONObject().put("client_id", Prefs.traktClientId).toString(), headers(false))
        if (r.code !in 200..299) throw IllegalStateException("Trakt rejected the client ID (HTTP ${r.code})")
        val o = JSONObject(r.body)
        return DeviceCode(
            o.getString("device_code"), o.getString("user_code"),
            o.optString("verification_url", "https://trakt.tv/activate"),
            o.optInt("interval", 5), o.optInt("expires_in", 600),
        )
    }

    /** Waits for you to approve the code on trakt.tv/activate. Returns your Trakt username. */
    suspend fun pollForToken(dc: DeviceCode): String {
        val deadline = System.currentTimeMillis() + dc.expiresSec * 1000L
        var wait = dc.intervalSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(wait)
            val body = JSONObject()
                .put("code", dc.deviceCode)
                .put("client_id", Prefs.traktClientId)
                .put("client_secret", Prefs.traktClientSecret)
            val r = Http.send("POST", "$API/oauth/device/token", body.toString(), headers(false))
            when (r.code) {
                200 -> { saveTokens(JSONObject(r.body)); return fetchUser() }
                400 -> {} // still waiting for you
                429 -> wait += 1000
                404 -> throw IllegalStateException("Invalid code, try again")
                409 -> throw IllegalStateException("That code was already used")
                410 -> throw IllegalStateException("The code expired, try again")
                418 -> throw IllegalStateException("You denied access on Trakt")
                401 -> throw IllegalStateException("Check your Trakt client secret")
            }
        }
        throw IllegalStateException("The code expired, try again")
    }

    private fun saveTokens(o: JSONObject) {
        Prefs.traktAccess = o.getString("access_token")
        Prefs.traktRefresh = o.optString("refresh_token")
        val created = o.optLong("created_at", System.currentTimeMillis() / 1000)
        Prefs.traktExpiresAt = (created + o.optLong("expires_in", 7776000)) * 1000
    }

    private suspend fun ensureFresh() {
        if (Prefs.traktAccess.isBlank() || Prefs.traktRefresh.isBlank()) return
        if (System.currentTimeMillis() < Prefs.traktExpiresAt - 24 * 3600_000L) return
        val body = JSONObject()
            .put("refresh_token", Prefs.traktRefresh)
            .put("client_id", Prefs.traktClientId)
            .put("client_secret", Prefs.traktClientSecret)
            .put("redirect_uri", OOB)
            .put("grant_type", "refresh_token")
        val r = Http.send("POST", "$API/oauth/token", body.toString(), headers(false))
        if (r.code == 200) saveTokens(JSONObject(r.body))
    }

    suspend fun fetchUser(): String {
        val r = call("GET", "/users/settings")
        val name = runCatching { JSONObject(r.body).getJSONObject("user").optString("username") }.getOrDefault("")
        Prefs.traktUser = name
        return name
    }

    fun signOut() {
        Prefs.traktAccess = ""
        Prefs.traktRefresh = ""
        Prefs.traktUser = ""
    }

    private suspend fun call(method: String, path: String, body: JSONObject? = null): Http.Reply {
        ensureFresh()
        val r = Http.send(method, API + path, body?.toString(), headers(true))
        if (r.code == 401 && Prefs.traktAccess.isNotBlank()) signOut() // revoked: ask to sign in again
        return r
    }

    // ------------------------------------------------------------------ lists

    private suspend fun titlesFromTmdbIds(ids: List<Int>, type: MediaType): List<Title> = coroutineScope {
        ids.distinct().map { id -> async { runCatching { Tmdb.details(id, type) }.getOrNull() } }
            .awaitAll().filterNotNull().filterNot { it.isAnime || it.genres.any { g -> g == "Kids" || g == "Talk" || g == "News" } }.map { it.title }
    }

    /** Public: works with just a client ID. */
    suspend fun trending(type: MediaType, limit: Int = 15): List<Title> {
        val path = if (type == MediaType.MOVIE) "/movies/trending?limit=$limit" else "/shows/trending?limit=$limit"
        val r = Http.send("GET", API + path, null, headers(false))
        if (r.code !in 200..299) throw IllegalStateException("Trakt trending HTTP ${r.code}")
        val key = if (type == MediaType.MOVIE) "movie" else "show"
        val ids = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            JSONArray(r.body).objects().mapNotNull {
                it.optJSONObject(key)?.optJSONObject("ids")?.optInt("tmdb")?.takeIf { id -> id > 0 }
            }
        }
        return titlesFromTmdbIds(ids, type)
    }

    /**
     * Any public Trakt list: "trending", "popular", "anticipated", "watched/weekly"…
     * Handles both shapes Trakt uses ({movie: {...}} wrappers and bare objects).
     */
    suspend fun list(kind: String, type: MediaType, page: Int = 1, limit: Int = 20): List<Title> {
        val base = if (type == MediaType.MOVIE) "/movies" else "/shows"
        val r = Http.send("GET", "$API$base/$kind?page=$page&limit=$limit", null, headers(false))
        if (r.code !in 200..299) throw IllegalStateException("Trakt $kind HTTP ${r.code}")
        val key = if (type == MediaType.MOVIE) "movie" else "show"
        val ids = JSONArray(r.body).objects().mapNotNull {
            (it.optJSONObject(key) ?: it).optJSONObject("ids")?.optInt("tmdb")?.takeIf { id -> id > 0 }
        }
        return titlesFromTmdbIds(ids, type)
    }

    /** Throws if Trakt doesn't answer properly, so a bad moment never looks like an empty watchlist. */
    suspend fun watchlist(): List<Title> = coroutineScope {
        val movies = async { call("GET", "/sync/watchlist/movies?sort=added,desc") }
        val shows = async { call("GET", "/sync/watchlist/shows?sort=added,desc") }
        fun ids(r: Http.Reply, key: String) = if (r.code !in 200..299) throw IllegalStateException("Trakt watchlist HTTP ${r.code}")
        else JSONArray(r.body).objects().mapNotNull { it.optJSONObject(key)?.optJSONObject("ids")?.optInt("tmdb")?.takeIf { id -> id > 0 } }
        val m = async { titlesFromTmdbIds(ids(movies.await(), "movie"), MediaType.MOVIE) }
        val s = async { titlesFromTmdbIds(ids(shows.await(), "show"), MediaType.TV) }
        m.await() + s.await()
    }

    suspend fun playback(): List<PlaybackItem> {
        val r = call("GET", "/sync/playback?limit=40")
        if (r.code !in 200..299) return emptyList()
        return JSONArray(r.body).objects().mapNotNull { o ->
            val fraction = (o.optDouble("progress", 0.0) / 100.0).toFloat()
            val paused = runCatching { Instant.parse(o.optString("paused_at")).toEpochMilli() }.getOrDefault(0L)
            when (o.optString("type")) {
                "movie" -> {
                    val id = o.optJSONObject("movie")?.optJSONObject("ids")?.optInt("tmdb") ?: return@mapNotNull null
                    val t = runCatching { Tmdb.details(id, MediaType.MOVIE).title }.getOrNull() ?: return@mapNotNull null
                    PlaybackItem(t, null, null, null, fraction, paused)
                }
                "episode" -> {
                    val id = o.optJSONObject("show")?.optJSONObject("ids")?.optInt("tmdb") ?: return@mapNotNull null
                    val ep = o.optJSONObject("episode") ?: return@mapNotNull null
                    val t = runCatching { Tmdb.details(id, MediaType.TV).title }.getOrNull() ?: return@mapNotNull null
                    PlaybackItem(t, ep.optInt("season"), ep.optInt("number"), ep.str("title"), fraction, paused)
                }
                else -> null
            }
        }
    }

    /** Watched episodes + Trakt's "next episode" for a show (by IMDb id). */
    suspend fun showProgress(imdb: String): ShowProgress? {
        if (!Prefs.traktLinked) return null
        val r = call("GET", "/shows/$imdb/progress/watched?hidden=false&specials=false")
        if (r.code !in 200..299) return null
        val o = JSONObject(r.body)
        val watched = HashSet<Pair<Int, Int>>()
        o.optJSONArray("seasons")?.objects()?.forEach { s ->
            val sn = s.optInt("number")
            s.optJSONArray("episodes")?.objects()?.forEach { e -> if (e.optBoolean("completed")) watched += sn to e.optInt("number") }
        }
        val next = o.optJSONObject("next_episode")?.let { Triple(it.optInt("season"), it.optInt("number"), it.str("title")) }
        return ShowProgress(watched, next)
    }

    /** Recent watch history (films and episodes), newest first. */
    suspend fun history(): List<Watched> {
        val r = call("GET", "/sync/history?limit=40")
        if (r.code !in 200..299) return emptyList()
        return JSONArray(r.body).objects().mapNotNull { o ->
            val at = runCatching { Instant.parse(o.optString("watched_at")).toEpochMilli() }.getOrDefault(0L)
            when (o.optString("type")) {
                "movie" -> {
                    val id = o.optJSONObject("movie")?.optJSONObject("ids")?.optInt("tmdb")?.takeIf { it > 0 } ?: return@mapNotNull null
                    Watched(Title(id, MediaType.MOVIE, o.optJSONObject("movie")?.str("title") ?: "", null, null, "", "", 0.0), null, null, at)
                }
                "episode" -> {
                    val id = o.optJSONObject("show")?.optJSONObject("ids")?.optInt("tmdb")?.takeIf { it > 0 } ?: return@mapNotNull null
                    val ep = o.optJSONObject("episode") ?: return@mapNotNull null
                    Watched(Title(id, MediaType.TV, o.optJSONObject("show")?.str("title") ?: "", null, null, "", "", 0.0), ep.optInt("season"), ep.optInt("number"), at)
                }
                else -> null
            }
        }
    }

    // ------------------------------------------------------------------ writes

    private fun ids(t: Title) = JSONObject().put("ids", JSONObject().put("tmdb", t.tmdbId))

    private fun item(t: Title, s: Int?, e: Int?): JSONObject =
        if (t.type == MediaType.TV && s != null && e != null) {
            JSONObject().put("show", ids(t)).put("episode", JSONObject().put("season", s).put("number", e))
        } else JSONObject().put("movie", ids(t))

    /** action = start | pause | stop. Stop at ≥80% marks it watched on Trakt. */
    fun scrobble(action: String, t: Title, s: Int?, e: Int?, progressPercent: Double) {
        if (!Prefs.traktLinked) return
        scope.launch {
            runCatching {
                call("POST", "/scrobble/$action", item(t, s, e).put("progress", progressPercent.coerceIn(0.0, 100.0)).put("app_version", "1.0"))
            }
        }
    }

    fun setWatchlist(t: Title, add: Boolean) {
        if (!Prefs.traktLinked) return
        scope.launch {
            val key = if (t.type == MediaType.MOVIE) "movies" else "shows"
            val body = JSONObject().put(key, JSONArray().put(ids(t)))
            runCatching { call("POST", if (add) "/sync/watchlist" else "/sync/watchlist/remove", body) }
        }
    }

    /** Rates a film or show 1–10 on Trakt. */
    fun rate(t: Title, rating: Int) {
        if (!Prefs.traktLinked) return
        scope.launch {
            val key = if (t.type == MediaType.MOVIE) "movies" else "shows"
            val body = JSONObject().put(key, JSONArray().put(ids(t).put("rating", rating.coerceIn(1, 10))))
            runCatching { call("POST", "/sync/ratings", body) }
        }
    }

    /** Removes every play of a film or show (all its episodes) from Trakt's watch history. */
    fun removeHistory(t: Title) {
        if (!Prefs.traktLinked) return
        scope.launch {
            val key = if (t.type == MediaType.MOVIE) "movies" else "shows"
            runCatching { call("POST", "/sync/history/remove", JSONObject().put(key, JSONArray().put(ids(t)))) }
        }
    }

    /** Every film ever watched on the account, and when it last was. Null if Trakt doesn't answer properly. */
    suspend fun watchedFilms(): Map<Int, Long>? {
        val out = HashMap<Int, Long>()
        for (page in 1..40) {
            val r = call("GET", "/sync/watched/movies?page=$page&limit=250")
            if (r.code !in 200..299) return null
            val l = JSONArray(r.body).objects()
            val before = out.size
            l.forEach { o ->
                val id = o.optJSONObject("movie")?.optJSONObject("ids")?.optInt("tmdb")?.takeIf { it > 0 } ?: return@forEach
                out[id] = runCatching { Instant.parse(o.optString("last_watched_at")).toEpochMilli() }.getOrDefault(1L)
            }
            // A full page comes in round numbers; anything else was the lot (or the end of it).
            if (l.isEmpty() || l.size % 10 != 0 || out.size == before) break
        }
        return out
    }

    /** Marks a film watched (now) / takes every play of it off Trakt. */
    fun setFilmHistory(t: Title, watched: Boolean) {
        if (!watched) { removeHistory(t); return }
        if (!Prefs.traktLinked) return
        scope.launch { runCatching { call("POST", "/sync/history", JSONObject().put("movies", JSONArray().put(ids(t)))) } }
    }

    /** Marks one episode watched / not watched on Trakt. */
    fun setEpisodeHistory(t: Title, s: Int, e: Int, watched: Boolean) {
        if (!Prefs.traktLinked) return
        scope.launch {
            val show = ids(t).put("seasons", JSONArray().put(JSONObject().put("number", s).put("episodes", JSONArray().put(JSONObject().put("number", e)))))
            runCatching { call("POST", if (watched) "/sync/history" else "/sync/history/remove", JSONObject().put("shows", JSONArray().put(show))) }
        }
    }

    /** Removes a title from Trakt's continue-watching (playback) list. */
    fun removePlayback(t: Title) {
        if (!Prefs.traktLinked) return
        scope.launch {
            runCatching {
                val r = call("GET", "/sync/playback?limit=100")
                JSONArray(r.body).objects().filter { o ->
                    val id = (o.optJSONObject("movie") ?: o.optJSONObject("show"))?.optJSONObject("ids")?.optInt("tmdb")
                    id == t.tmdbId
                }.forEach { o -> call("DELETE", "/sync/playback/${o.optLong("id")}") }
            }
        }
    }

    // ------------------------------------------------------------------ sync into the local library

    /**
     * Episodes and films finished in other apps: Continue Watching moves the show on to its next aired episode (or
     * puts it in the waiting list if you're up to date), and a film finished elsewhere leaves the row.
     */
    private suspend fun watchedElsewhere(): Pair<List<Watched>, List<ShowState>> {
        val hist = history()
        if (hist.isEmpty()) return emptyList<Watched>() to emptyList()
        val films = hist.filter { it.title.type == MediaType.MOVIE }
        val shows = hist.filter { it.title.type == MediaType.TV && it.season != null }
            .groupBy { it.title.tmdbId }.mapValues { (_, l) -> l.maxBy { it.at } }.values
            .filter { w -> Library.mayMoveOn(w.title, w.at) }
        val states = shows.mapNotNull { w ->
            runCatching {
                val t = Tmdb.details(w.title.tmdbId, MediaType.TV)
                val imdb = t.imdbId ?: return@runCatching null
                val p = showProgress(imdb) ?: return@runCatching null
                val next = p.next?.takeIf { (s, e, _) -> Tmdb.aired(w.title.tmdbId, s, e, wait = false) }
                    // Out ahead of its listed date, which is all Trakt goes by.
                    ?: Tmdb.nextEpisode(w.title.tmdbId, w.season!!, w.episode!!, wait = false)?.takeIf { (it.season to it.number) !in p.watched }
                        ?.let { Triple(it.season, it.number, it.name) }
                ShowState(t.title, w.at, w.season!! to w.episode!!, next, p.watched)
            }.getOrNull()
        }
        return films to states
    }

    private var syncJob: kotlinx.coroutines.Job? = null

    fun syncNow() {
        syncJob?.cancel()
        if (!Prefs.traktLinked) return
        // Whose sync this is: if the profile changes while it's running, its answers must not land in the new one.
        val who = Profiles.currentId
        syncJob = scope.launch {
            suspend fun apply(what: () -> Unit) = kotlinx.coroutines.withContext(Dispatchers.Main) { if (Profiles.currentId == who) runCatching(what) }
            val list = runCatching { watchlist() }.getOrNull()
            if (list != null) apply { Library.replaceWatchlist(list) }
            // Everything is fetched first, then applied together: Continue Watching used to change twice, a few seconds
            // apart (an old place appearing, then being moved on).
            val paused = runCatching { playback() }.getOrNull()
            val (films, states) = runCatching { watchedElsewhere() }.getOrDefault(emptyList<Watched>() to emptyList())
            apply {
                if (paused != null) Library.mergeTraktPlayback(paused)
                // Checked again now the paused places are in: a newer one of those wins.
                Library.mergeWatchedElsewhere(films, states.filter { Library.isNewerThanLocal(it.title, it.watchedAt) })
                synced.value++
            }
            // Last, as nothing waits for it: which posters have a tick.
            val seen = runCatching { watchedFilms() }.getOrNull()
            if (seen != null) apply { Library.setTraktFilms(seen) }
        }
    }
}
