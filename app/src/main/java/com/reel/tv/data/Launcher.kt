package com.reel.tv.data

import android.content.Context
import android.content.Intent
import com.reel.tv.player.PlayerActivity
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope

/** Finds sources + subtitles for a title/episode and opens the player. */
object Launcher {
    data class Found(val imdb: String, val sources: List<Source>, val subs: List<Sub>)

    suspend fun imdbFor(t: Title): String =
        Tmdb.details(t.tmdbId, t.type).imdbId ?: throw IllegalStateException("No IMDb id for ${t.name}, so addons can't find it")

    /** Debrid links first (ranked by your preferences), then IPTV VOD matches as "other sources". */
    suspend fun find(t: Title, s: Int?, e: Int?): Found = coroutineScope {
        // Only the IPTV film/series list is needed here, not channels or the TV guide (those are huge).
        if (Prefs.vodOtherSources) withContext(Dispatchers.IO) { com.reel.tv.data.live.Vod.ensureLoaded(com.reel.tv.data.live.LiveStore.filesDirOrNull()) }
        val vodOn = Prefs.vodOtherSources && com.reel.tv.data.live.Vod.hasCatalogue()
        if (!Prefs.hasLinkSources && !vodOn) throw IllegalStateException("Turn on a link source in Settings")
        val imdb = imdbFor(t)
        val streams = async { if (!Prefs.hasLinkSources) emptyList() else Addons.streams(t.type, imdb, s, e) }
        val vod = async { if (vodOn) runCatching { com.reel.tv.data.live.Vod.find(t, s, e) }.getOrDefault(emptyList()) else emptyList() }
        val subs = async { runCatching { Addons.subtitles(t.type, imdb, s, e) }.getOrDefault(emptyList()) }
        val ranked = Ranker.rank(Debrid.markCached(streams.await())) + vod.await()
        if (ranked.isEmpty()) throw IllegalStateException("No sources found")
        Found(imdb, ranked, subs.await()).also { cache[key(t, s, e)] = System.currentTimeMillis() to it }
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Found>>()
    private fun key(t: Title, s: Int?, e: Int?) = "${t.key}:$s:$e"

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
