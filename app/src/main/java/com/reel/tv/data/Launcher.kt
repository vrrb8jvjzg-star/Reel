package com.reel.tv.data

import android.content.Context
import android.content.Intent
import com.reel.tv.player.PlayerActivity
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope

/** Finds sources + subtitles for a title/episode and opens the player. */
/** Nothing that meets your link preferences was found. */
class NoStreamException : IllegalStateException("No Stream Available")

object Launcher {
    data class Found(val imdb: String, val sources: List<Source>, val subs: List<Sub>)

    suspend fun imdbFor(t: Title): String =
        Tmdb.details(t.tmdbId, t.type).imdbId ?: throw IllegalStateException("No IMDb id for ${t.name}, so addons can't find it")

    /** Debrid links, ranked by your preferences. (IPTV lives entirely in the Live TV tab.) */
    suspend fun find(t: Title, s: Int?, e: Int?): Found = coroutineScope {
        if (!Prefs.hasLinkSources) throw IllegalStateException("Turn on a link source in Settings")
        val d = Tmdb.cachedDetails(t.tmdbId, t.type) ?: Tmdb.details(t.tmdbId, t.type)
        com.reel.tv.Perf.step("info")
        val imdb = d.imdbId ?: throw IllegalStateException("No IMDb id for ${t.name}, so addons can't find it")
        Ranker.runtimeMin = d.runtime ?: if (s != null) 50 else 120
        Ranker.isEpisode = s != null
        val answered = kotlinx.coroutines.CompletableDeferred<Found?>()
        val streams = async {
            // Finders that answer after we've moved on still count: the list kept for this title is completed with them.
            Addons.streams(t.type, imdb, s, e) { all ->
                val first = answered.await()
                val full = Ranker.rank(Debrid.markCached(suitable(all, t, d, s, e)))
                if (full.isNotEmpty() && full.size > (first?.sources?.size ?: 0))
                    cache[key(t, s, e)] = System.currentTimeMillis() to Found(imdb, full, first?.subs ?: emptyList())
            }
        }
        val subs = async { runCatching { Addons.subtitles(t.type, imdb, s, e) }.getOrDefault(emptyList()) }
        var raw = streams.await()
        raw = suitable(raw, t, d, s, e)
        com.reel.tv.Perf.step("search")
        // The cache check never holds things up for long: unknown links just stay unknown.
        val checked = kotlinx.coroutines.withTimeoutOrNull(1_500) { Debrid.markCached(raw) } ?: raw
        val ranked = Ranker.rank(checked)
        if (ranked.isEmpty()) { answered.complete(null); throw NoStreamException() }
        // Turn the top link into a playable address straight away, while the rest finishes.
        Debrid.prewarm(ranked.firstOrNull(), s, e)
        // Subtitles never hold up playback: whatever has arrived within half a second goes with it.
        val subList = kotlinx.coroutines.withTimeoutOrNull(500) { subs.await() } ?: emptyList<Sub>().also { subs.cancel() }
        Found(imdb, ranked, subList).also { cache[key(t, s, e)] = System.currentTimeMillis() to it; answered.complete(it) }
    }

    /** Only links that are really for this film or episode. */
    private fun suitable(found: List<Source>, t: Title, d: TitleDetails, s: Int?, e: Int?): List<Source> {
        var raw = found
        // Still only in cinemas: anything that isn't a proper web or disc release is a recording or a fake.
        if (t.type == MediaType.MOVIE && d.cinemaOnly) raw = raw.filter { s ->
            ("WEB" in s.tags || "BLURAY" in s.tags || "REMUX" in s.tags) && "CAM" !in s.tags
        }
        // Not out yet, or only weeks into its cinema run: any "WEB" copy is fake (e.g. Dune: Part Three).
        if (t.type == MediaType.MOVIE && d.cinemaFresh) raw = emptyList()
        // A film's links must be for that film's year: stops The Beekeeper (2024) turning up for The Beekeeper 2.
        val year = (d.title.year.ifBlank { t.year }).take(4).toIntOrNull()
        if (t.type == MediaType.MOVIE && year != null) raw = raw.filter { s ->
            val years = Regex("(?<!\\d)(19[2-9]\\d|20[0-4]\\d)(?!\\d)").findAll(s.filename ?: s.title).map { it.value.toInt() }.toList()
            years.isEmpty() || years.any { kotlin.math.abs(it - year) <= 1 }
        }
        // ...and must name the film: most of its words have to be in the file name ("Avengers Infinity War" isn't
        // "Avengers: Doomsday"; "The Beekeeper" isn't "The Beekeeper 2").
        if (t.type == MediaType.MOVIE) {
            val names = listOf(t.name, d.title.name).map { titleWords(it) }.filter { it.isNotEmpty() }.distinct()
            if (names.isNotEmpty()) raw = raw.filter { s ->
                val have = titleWords(s.filename ?: s.title).toSet()
                names.any { w -> w.count { it in have } * 3 >= w.size * 2 }
            }
        }
        // An episode's links mustn't say they're a different episode. If every one of them does, the show is simply
        // numbered differently there, so they're kept.
        if (s != null && e != null) {
            val right = raw.filterNot { EpisodeMatch.isOther(it.filename, it.title, s, e) }
            if (right.isNotEmpty() || raw.size < 4) raw = right
        }
        raw = WrongLinks.filter(t, s, e, raw)
        return raw
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Found>>()
    private val inflight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Found>>()
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * Links for a title/episode: from the last 10 minutes if looked up already, or by joining a lookup that's
     * already running (e.g. the info page or a Continue Watching tile started it), so Play never searches twice.
     */
    suspend fun get(t: Title, s: Int?, e: Int?): Found {
        cached(t, s, e)?.let { return it }
        val k = key(t, s, e)
        val d = inflight.computeIfAbsent(k) {
            bg.async { find(t, s, e) }.also { job -> job.invokeOnCompletion { inflight.remove(k) } }
        }
        return d.await()
    }

    /** Starts looking up links in the background (and readies the best one) before Play is pressed. */
    fun prefetch(t: Title, s: Int?, e: Int?) {
        if (cached(t, s, e) != null) return
        bg.launch { runCatching { get(t, s, e) } }
    }
    fun cachedLinks(tvId: Int, s: Int, e: Int): List<Source>? =
        cache["tv:$tvId:$s:$e"]?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.second?.sources

    /** A search you're waiting on is running. */
    val busy: Boolean get() = inflight.isNotEmpty()

    private fun key(t: Title, s: Int?, e: Int?) = "${t.key}:$s:$e"

    /** Drops what was found, so the next look-up starts again. */
    fun forget(t: Title, s: Int?, e: Int?) { cache.remove(key(t, s, e)) }

    /** Sources found in the last 10 minutes (the info page looks them up in advance so Play is instant). */
    fun cached(t: Title, s: Int?, e: Int?): Found? =
        cache[key(t, s, e)]?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.second

    fun play(ctx: Context, t: Title, found: Found, index: Int, s: Int?, e: Int?, episodeName: String?) {
        val req = PlayRequest(
            title = t,
            imdbId = found.imdb,
            season = s,
            episode = e,
            episodeName = episodeName,
            sources = found.sources.take(60),
            startIndex = index,
            subs = found.subs,
            resumeMs = Library.resumePosition(t, s, e),
            resumeFraction = Library.resumeFraction(t, s, e),
        )
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_REQUEST, req.toJson()))
    }

    fun playTrailer(ctx: Context, key: String, name: String) {
        ctx.startActivity(
            Intent(ctx, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_TRAILER, key)
                .putExtra(PlayerActivity.EXTRA_TRAILER_NAME, name)
        )
    }
}

private val numberWords = mapOf("one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6",
    "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10", "ii" to "2", "iii" to "3", "iv" to "4", "v" to "5", "vi" to "6")
private val skipWords = setOf("the", "a", "an", "of", "and", "part", "chapter", "vol", "volume")

/** A name's words for matching links: lower case, accents and punctuation gone, numbers as digits. */
internal fun titleWords(s: String): List<String> =
    java.text.Normalizer.normalize(s.substringBefore('\n'), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        .lowercase().replace("&", " and ").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        .map { numberWords[it] ?: it }.filter { it !in skipWords }

