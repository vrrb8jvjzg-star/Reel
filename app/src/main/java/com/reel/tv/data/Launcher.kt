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
                if (full.isNotEmpty() && full.size > (first?.sources?.size ?: 0)) {
                    cache[key(t, s, e)] = System.currentTimeMillis() to Found(imdb, full, first?.subs ?: emptyList())
                    SavedLinks.save(t, s, e, imdb, full)
                }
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
        Debrid.prewarm(LastLink.get(t, s, e)?.source ?: ranked.firstOrNull(), s, e)
        // ...and just the address of the next one, so if the first turns out to be no good there's no second wait.
        Debrid.prewarm(ranked.getOrNull(1), s, e, file = false)
        // Subtitles never hold up playback: they've had the whole search to arrive, and the player looks for ones that
        // match the exact file anyway.
        val subList = kotlinx.coroutines.withTimeoutOrNull(50) { subs.await() } ?: emptyList<Sub>().also { subs.cancel() }
        Found(imdb, ranked, subList).also { cache[key(t, s, e)] = System.currentTimeMillis() to it; answered.complete(it); SavedLinks.save(t, s, e, imdb, ranked) }
    }

    private val yearRe = Regex("(?<!\\d)(19[2-9]\\d|20[0-4]\\d)(?!\\d)")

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
            val years = yearRe.findAll(s.filename ?: s.title).map { it.value.toInt() }.toList()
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
     * Links for a title/episode: from the last 45 minutes if looked up already, or by joining a lookup that's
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

    /** Makes the link Play would open with ready, if one is known: no search. */
    fun ready(t: Title, s: Int?, e: Int?) {
        if (cached(t, s, e) != null && LastLink.get(t, s, e) == null) return
        Debrid.prewarm(LastLink.get(t, s, e)?.source ?: SavedLinks.get(t, s, e)?.sources?.firstOrNull(), s, e)
    }

    /** Starts looking up links in the background (and readies the best one) before Play is pressed. */
    fun prefetch(t: Title, s: Int?, e: Int?) {
        // Part-way through: the link you were on is made ready without waiting for the search.
        ready(t, s, e)
        cached(t, s, e)?.let { f -> if (LastLink.get(t, s, e) == null) Debrid.prewarm(f.sources.firstOrNull(), s, e); return }
        bg.launch { runCatching { get(t, s, e) } }
    }
    fun cachedLinks(tvId: Int, s: Int, e: Int): List<Source>? =
        cache["tv:$tvId:$s:$e"]?.takeIf { System.currentTimeMillis() - it.first < KEEP_FOR }?.second?.sources

    /** A search you're waiting on is running. */
    val busy: Boolean get() = inflight.isNotEmpty()

    private fun key(t: Title, s: Int?, e: Int?) = "${t.key}:$s:$e"

    /** Drops what was found, so the next look-up starts again. */
    fun forget(t: Title, s: Int?, e: Int?) { cache.remove(key(t, s, e)); SavedLinks.forget(t, s, e) }

    /** Links stay good for a long time; new ones for something just out are picked up within the hour. */
    private const val KEEP_FOR = 45 * 60_000L

    /** Sources found lately (the info page looks them up in advance so Play is instant). */
    fun cached(t: Title, s: Int?, e: Int?): Found? =
        cache[key(t, s, e)]?.takeIf { System.currentTimeMillis() - it.first < KEEP_FOR }?.second

    /** Play or Resume: opens at once with whatever is already known, and the player finds the rest. */
    fun playBest(ctx: Context, t: Title, s: Int?, e: Int?, episodeName: String?) {
        PlayFirst.begin()
        val found = cached(t, s, e)
        val last = LastLink.get(t, s, e)
        when {
            // The copy you were watching, unless something of a higher resolution has turned up since.
            found != null && last != null && (found.sources.firstOrNull()?.resolution ?: 0) <= last.source.resolution ->
                play(ctx, t, found.copy(sources = withFirst(last.source, found.sources)), 0, s, e, episodeName)
            found != null -> play(ctx, t, found, 0, s, e, episodeName)
            last != null && Ranker.ideal(last.source) -> play(ctx, t, Found(last.imdb, listOf(last.source), emptyList()), 0, s, e, episodeName, fill = true)
            // Looked up before the app was last closed.
            else -> SavedLinks.get(t, s, e)?.let { play(ctx, t, it, 0, s, e, episodeName, fill = true) }
                ?: play(ctx, t, Found("", emptyList(), emptyList()), 0, s, e, episodeName)
        }
    }

    fun withFirst(first: Source, all: List<Source>): List<Source> =
        listOf(first) + all.filterNot { it.infoHash.equals(first.infoHash, true) && it.filename == first.filename }

    fun play(ctx: Context, t: Title, found: Found, index: Int, s: Int?, e: Int?, episodeName: String?, fill: Boolean = false) {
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
            fill = fill,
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
private val marks = Regex("\\p{M}")
private val notWord = Regex("[^a-z0-9]+")
private val skipWords = setOf("the", "a", "an", "of", "and", "part", "chapter", "vol", "volume")

/** A name's words for matching links: lower case, accents and punctuation gone, numbers as digits. */
internal fun titleWords(s: String): List<String> =
    java.text.Normalizer.normalize(s.substringBefore('\n'), java.text.Normalizer.Form.NFD).replace(marks, "")
        .lowercase().replace("&", " and ").split(notWord).filter { it.isNotEmpty() }
        .map { numberWords[it] ?: it }.filter { it !in skipWords }

