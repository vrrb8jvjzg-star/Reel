package com.reel.tv.data

import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** Catalogue, artwork, trailers and episode lists from The Movie Database. */
object Tmdb {
    private const val BASE = "https://api.themoviedb.org/3"
    private const val CACHE_MS = 15 * 60 * 1000L
    private val cache = ConcurrentHashMap<String, Pair<Long, JSONObject>>()

    fun img(path: String?, size: String): String? = path?.let { "https://image.tmdb.org/t/p/$size$it" }

    private val gate = kotlinx.coroutines.sync.Semaphore(8)

    private suspend fun call(path: String, params: Map<String, String> = emptyMap(), keep: Boolean = true): JSONObject {
        val key = Prefs.tmdbKey
        if (key.isBlank()) throw IllegalStateException("Add your TMDB API key in Settings")
        val bearer = key.length > 40 // v4 read access tokens are long JWTs
        val sb = StringBuilder(BASE).append(path).append("?language=en-GB")
        params.forEach { (k, v) -> sb.append('&').append(k).append('=').append(URLEncoder.encode(v, "UTF-8")) }
        val cacheKey = sb.toString()
        cache[cacheKey]?.let { (t, o) -> if (System.currentTimeMillis() - t < CACHE_MS) return o }
        if (!bearer) sb.append("&api_key=").append(key)
        val headers = if (bearer) mapOf("Authorization" to "Bearer $key") else emptyMap()
        // Many lists load at once now: a few calls at a time, and a failed one (often TMDB's "too many requests")
        // tried again rather than leaving a card without its logo.
        var o: JSONObject? = null
        for (attempt in 0..2) {
            val r = gate.withPermit { runCatching { Http.getJson(sb.toString(), headers, via = Http.catalogue) } }
            o = r.getOrNull()
            if (o != null) break
            if (attempt == 2) throw r.exceptionOrNull() ?: IllegalStateException("TMDB failed")
            kotlinx.coroutines.delay(400L * (attempt + 1))
        }
        // A full details answer (cast, pictures, videos) is big; only the parsed result is kept, or the new rows'
        // hundred-odd titles filled memory and the TV paused for seconds at a time to clear it.
        if (keep) { if (cache.size > 120) cache.clear(); cache[cacheKey] = System.currentTimeMillis() to o!! }
        return o!!
    }

    /**
     * TMDB company ids for studio names (exact name matches, all of them), looked up once and remembered:
     * safer than hard-coding ids, which TMDB has several of for the same studio.
     */
    suspend fun companies(vararg names: String): String {
        val key = "company:" + names.joinToString("+")
        Prefs.lookup(key)?.let { return it }
        val ids = names.flatMap { n ->
            runCatching {
                call("/search/company", mapOf("query" to n)).optJSONArray("results")?.objects().orEmpty()
                    .filter { it.optString("name").equals(n, ignoreCase = true) }.map { it.optInt("id") }
            }.getOrDefault(emptyList())
        }.filter { it > 0 }.distinct()
        if (ids.isEmpty()) throw IllegalStateException("No TMDB company for $key")
        return ids.joinToString("|").also { Prefs.storeLookup(key, it) }
    }

    /** Japanese animation: never in the app's lists (search still finds it). */
    fun isAnime(o: JSONObject): Boolean {
        val ja = o.optString("original_language") == "ja" || o.optJSONArray("origin_country")?.let { a -> (0 until a.length()).any { a.optString(it) == "JP" } } == true
        val ids = o.optJSONArray("genre_ids")?.let { a -> (0 until a.length()).map { a.optInt(it) } }
            ?: o.optJSONArray("genres")?.objects()?.map { it.optInt("id") }.orEmpty()
        return ja && 16 in ids
    }

    fun parseTitle(o: JSONObject, forced: MediaType? = null): Title? {
        val type = forced ?: when (o.optString("media_type")) {
            "movie" -> MediaType.MOVIE
            "tv" -> MediaType.TV
            else -> return null
        }
        val isMovie = type == MediaType.MOVIE
        val name = o.str(if (isMovie) "title" else "name") ?: return null
        val date = o.str(if (isMovie) "release_date" else "first_air_date") ?: ""
        return Title(
            tmdbId = o.optInt("id"),
            type = type,
            name = name,
            poster = o.str("poster_path"),
            backdrop = o.str("backdrop_path"),
            overview = o.optString("overview"),
            year = date.take(4),
            rating = o.optDouble("vote_average", 0.0),
        )
    }

    /** e.g. list("/trending/movie/week", MediaType.MOVIE) */
    suspend fun list(path: String, type: MediaType?, params: Map<String, String> = emptyMap(), page: Int = 1): List<Title> =
        call(path, params + ("page" to page.toString())).optJSONArray("results")?.objects()
            ?.filterNot { isAnime(it) }
            ?.mapNotNull { parseTitle(it, type) }
            ?.filter { it.poster != null }
            ?: emptyList()

    suspend fun search(query: String): List<Title> =
        call("/search/multi", mapOf("query" to query, "include_adult" to "false"))
            .optJSONArray("results")?.objects()
            ?.mapNotNull { parseTitle(it) }
            ?.filter { it.poster != null }
            ?: emptyList()

    /** Parsed details, most recently used kept (a few hundred is plenty and stays small). */
    private val detailsCache: MutableMap<String, TitleDetails> = java.util.Collections.synchronizedMap(
        object : java.util.LinkedHashMap<String, TitleDetails>(256, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, TitleDetails>?) = size > 300
        })

    /** Details already fetched this session (no network), so title logos can be drawn on the first frame. */
    fun cachedDetails(id: Int, type: MediaType): TitleDetails? = detailsCache["${type.tmdb}:$id"]

    suspend fun details(id: Int, type: MediaType): TitleDetails =
        cachedDetails(id, type) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            fetchDetails(id, type)
        }.also { detailsCache["${type.tmdb}:$id"] = it }

    private suspend fun fetchDetails(id: Int, type: MediaType): TitleDetails {
        val o = call(
            "/${type.tmdb}/$id",
            mapOf(
                "append_to_response" to "videos,external_ids,images,release_dates,content_ratings," +
                    if (type == MediaType.MOVIE) "credits" else "aggregate_credits",
                "include_image_language" to "en,null",
                "include_video_language" to "en,null",
            ),
            keep = false,
        )
        val title = parseTitle(o, type) ?: throw IllegalStateException("Title not found")
        val imdb = o.str("imdb_id") ?: o.optJSONObject("external_ids")?.str("imdb_id")

        val logos = o.optJSONObject("images")?.optJSONArray("logos")?.objects().orEmpty()
        // Many logos (Stranger Things, most Netflix shows) are SVG files, which the picture loader can't draw, so
        // the name showed instead. A PNG logo is preferred; otherwise TMDB serves the SVG as a PNG with the
        // extension swapped.
        val en = logos.filter { it.str("iso_639_1") == "en" }
        val logo = (en.firstOrNull { it.str("file_path")?.endsWith(".png") == true } ?: en.firstOrNull()
            ?: logos.firstOrNull { it.str("file_path")?.endsWith(".png") == true } ?: logos.firstOrNull())
            ?.str("file_path")?.let { if (it.endsWith(".svg")) it.removeSuffix(".svg") + ".png" else it }

        val videos = o.optJSONObject("videos")?.optJSONArray("results")?.objects().orEmpty()
            .filter { it.optString("site") == "YouTube" && it.optString("type") in setOf("Trailer", "Teaser") }
            .sortedWith(
                // English-language official trailers first: "no language" trailers are often foreign cuts with subtitles burned in.
                compareByDescending<JSONObject> { it.optString("iso_639_1") == "en" }
                    .thenByDescending { it.optString("type") == "Trailer" }
                    .thenByDescending { !it.optString("name").contains("subtit", ignoreCase = true) && !it.optString("name").contains("international", ignoreCase = true) }
                    .thenByDescending { it.optBoolean("official") }
                    .thenByDescending { it.optInt("size") }
            )
            .mapNotNull { it.str("key") }
            .also { Trailers.registerAlternates(it) }

        val seasons = o.optJSONArray("seasons")?.objects().orEmpty()
            // Only seasons with a confirmed date (announced-but-undated ones stay hidden).
            .filter { it.optInt("season_number") > 0 && it.optInt("episode_count") > 0 && it.str("air_date") != null }
            .map { SeasonInfo(it.optInt("season_number"), it.optString("name"), it.optInt("episode_count")) }

        val runtime = if (type == MediaType.MOVIE) o.optInt("runtime").takeIf { it > 0 }
        else o.optJSONArray("episode_run_time")?.optInt(0)?.takeIf { it > 0 }

        return TitleDetails(
            title = title,
            imdbId = imdb,
            logo = logo,
            genres = o.optJSONArray("genres")?.objects().orEmpty().map { it.optString("name") },
            runtime = runtime,
            certification = certification(o, type),
            seasons = seasons,
            trailerKeys = videos,
            cast = people(o, type),
            cinemaOnly = type == MediaType.MOVIE && cinemaOnly(o),
            isAnime = isAnime(o),
            cinemaFresh = type == MediaType.MOVIE && cinemaOnly(o) && cinemaFresh(o),
            firstAir = o.optString(if (type == MediaType.MOVIE) "release_date" else "first_air_date").take(10).ifBlank { null },
            notOut = type == MediaType.TV && o.optString("first_air_date").take(10).let { d ->
                if (d.isBlank()) o.optString("status") in setOf("Planned", "In Production", "Pilot", "Rumored")
                else d > java.time.LocalDate.now().toString()
            },
        )
    }

    /** All the cast, then the key crew (director/creator/writers). */
    private fun people(o: JSONObject, type: MediaType): List<Person> {
        val credits = o.optJSONObject(if (type == MediaType.MOVIE) "credits" else "aggregate_credits") ?: return emptyList()
        val cast = credits.optJSONArray("cast")?.objects().orEmpty().mapNotNull { c ->
            val name = c.str("name") ?: return@mapNotNull null
            val role = c.str("character")
                ?: c.optJSONArray("roles")?.optJSONObject(0)?.str("character")
                ?: ""
            Person(name, role, c.str("profile_path"))
        }
        val creators = o.optJSONArray("created_by")?.objects().orEmpty().mapNotNull { c ->
            c.str("name")?.let { Person(it, "Creator", c.str("profile_path")) }
        }
        val wanted = setOf("Director", "Screenplay", "Writer", "Novel", "Original Music Composer")
        val crew = credits.optJSONArray("crew")?.objects().orEmpty().mapNotNull { c ->
            val name = c.str("name") ?: return@mapNotNull null
            val job = c.str("job") ?: c.optJSONArray("jobs")?.optJSONObject(0)?.str("job") ?: return@mapNotNull null
            if (job !in wanted) null else Person(name, job, c.str("profile_path"))
        }
        return (cast.take(20) + creators + crew).distinctBy { it.name + "|" + it.role }
    }

    /**
     * Released in cinemas (anywhere) but with no digital, disc or TV release dated today or earlier (anywhere).
     * Streaming-service films have a digital release, so they never count.
     */
    /** First cinema release less than 60 days ago (or still to come). */
    private fun cinemaFresh(o: JSONObject): Boolean {
        val first = o.optJSONObject("release_dates")?.optJSONArray("results")?.objects().orEmpty()
            .flatMap { it.optJSONArray("release_dates")?.objects().orEmpty() }
            .filter { it.optInt("type") in 1..3 }.mapNotNull { it.optString("release_date").take(10).ifBlank { null } }.minOrNull()
            ?: return false
        return first > java.time.LocalDate.now().minusDays(60).toString()
    }

    private fun cinemaOnly(o: JSONObject): Boolean {
        val today = java.time.LocalDate.now().toString()
        val all = o.optJSONObject("release_dates")?.optJSONArray("results")?.objects().orEmpty()
            .flatMap { it.optJSONArray("release_dates")?.objects().orEmpty() }
        if (all.isEmpty()) return false
        val theatrical = all.any { it.optInt("type") in 2..3 }
        val home = all.any { it.optInt("type") in 4..6 && it.optString("release_date").take(10).let { d -> d.isNotEmpty() && d <= today } }
        return theatrical && !home
    }

    private fun certification(o: JSONObject, type: MediaType): String? {
        fun pick(country: String): String? = if (type == MediaType.MOVIE) {
            o.optJSONObject("release_dates")?.optJSONArray("results")?.objects()
                ?.firstOrNull { it.optString("iso_3166_1") == country }
                ?.optJSONArray("release_dates")?.objects()
                ?.mapNotNull { it.str("certification") }?.firstOrNull()
        } else {
            o.optJSONObject("content_ratings")?.optJSONArray("results")?.objects()
                ?.firstOrNull { it.optString("iso_3166_1") == country }?.str("rating")
        }
        return pick("GB") ?: pick("US")
    }

    /** A season's episodes, leaving out any without a confirmed air date. */
    suspend fun season(id: Int, season: Int): List<Episode> =
        call("/tv/$id/season/$season").optJSONArray("episodes")?.objects().orEmpty().filter { it.str("air_date") != null }.map {
            Episode(
                season = season,
                number = it.optInt("episode_number"),
                name = it.optString("name"),
                overview = it.optString("overview"),
                still = it.str("still_path"),
                runtime = it.optInt("runtime").takeIf { r -> r > 0 },
                airDate = it.str("air_date"),
            )
        }

    /** Out: its date has come, or (with [early]) it was released ahead of it. See [EarlyRelease]. */
    private suspend fun isOut(id: Int, eps: List<Episode>, e: Episode, early: Boolean, wait: Boolean = true): Boolean {
        val date = e.airDate ?: return false
        return date <= java.time.LocalDate.now().toString() || (early && if (wait) EarlyRelease.isOut(id, eps, e) else EarlyRelease.peek(id, eps, e))
    }

    /** True once (season, episode) is actually out. */
    suspend fun aired(id: Int, season: Int, episode: Int, wait: Boolean = true): Boolean {
        val eps = runCatching { season(id, season) }.getOrNull() ?: return false
        return isOut(id, eps, eps.firstOrNull { it.number == episode } ?: return false, true, wait)
    }

    /** The episode after (season, episode), or null if this was the last one out. */
    suspend fun nextEpisode(id: Int, season: Int, episode: Int, early: Boolean = true, wait: Boolean = true): Episode? {
        val eps = runCatching { season(id, season) }.getOrNull()
        eps?.firstOrNull { it.number == episode + 1 }?.let { return if (isOut(id, eps, it, early, wait)) it else null }
        val after = runCatching { season(id, season + 1) }.getOrNull() ?: return null
        return after.firstOrNull { it.number == 1 }?.takeIf { isOut(id, after, it, early, wait) }
    }
}
