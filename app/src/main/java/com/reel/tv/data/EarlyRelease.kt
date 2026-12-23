package com.reel.tv.data

import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Episodes that are out before their listed date. Some shows are released all at once but listed by their weekly TV
 * showing (Sky does this: Sweetpea), so the dates alone say "not yet". If the season has started and proper copies of
 * the episode already exist, it's out.
 */
object EarlyRelease {
    private val one = Mutex() // one look-up at a time: never a burst of searches at start
    private const val HOUR = 3_600_000L
    private fun key(id: Int, s: Int, e: Int) = "early:$id:$s:$e"

    /** Already known to be out, whatever its date says (no look-up). */
    fun known(id: Int, s: Int, e: Int): Boolean = Prefs.lookup(key(id, s, e)) == "out"

    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** What's known now, with no waiting; if it isn't known, it's looked into quietly and Continue Watching catches up. */
    fun peek(id: Int, eps: List<Episode>, ep: Episode): Boolean {
        if (known(id, ep.season, ep.number)) return true
        if (!recentlyNo(id, ep)) bg.launch { runCatching { if (isOut(id, eps, ep)) Library.checkWaiting() } }
        return false
    }

    /** [eps] is the whole season; [ep] is dated in the future. */
    suspend fun isOut(id: Int, eps: List<Episode>, ep: Episode): Boolean {
        if (known(id, ep.season, ep.number)) return true
        val today = java.time.LocalDate.now().toString()
        // Nothing of the season has been shown yet: any copy about is a fake.
        if (eps.minByOrNull { it.number }?.airDate?.let { it <= today } != true) return false
        if (!Prefs.hasLinkSources || recentlyNo(id, ep)) return false
        return one.withLock {
            if (known(id, ep.season, ep.number)) return true
            if (recentlyNo(id, ep)) return false
            if (!look(id, ep)) return false
            Prefs.storeLookup(key(id, ep.season, ep.number), "out")
            // The last one as well means the whole season came out together, so the rest needn't be looked up.
            val last = eps.maxBy { it.number }
            if (last.number > ep.number && look(id, last))
                eps.filter { it.number > ep.number }.forEach { Prefs.storeLookup(key(id, it.season, it.number), "out") }
            true
        }
    }

    private fun recentlyNo(id: Int, ep: Episode): Boolean =
        (Prefs.lookup(key(id, ep.season, ep.number))?.toLongOrNull() ?: 0L) > System.currentTimeMillis()

    private suspend fun look(id: Int, ep: Episode): Boolean {
        val imdb = runCatching { (Tmdb.cachedDetails(id, MediaType.TV) ?: Tmdb.details(id, MediaType.TV)).imdbId }.getOrNull() ?: return false
        // Never alongside a search you're waiting on (it slowed that one down and cost it the 4K links), and spaced
        // out so the finders aren't asked for a lot at once.
        kotlinx.coroutines.delay(4_000)
        while (Launcher.busy) kotlinx.coroutines.delay(1_000)
        val found = Launcher.cachedLinks(id, ep.season, ep.number) ?: try { Addons.streams(MediaType.TV, imdb, ep.season, ep.number) }
            catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { return false }
        // Only copies that name this very episode and are big enough to be one.
        val named = found.filter {
            "CAM" !in it.tags && (it.sizeBytes <= 0 || it.sizeBytes > 100L * 1024 * 1024) &&
                (ep.season to ep.number) in EpisodeMatch.named("${it.filename.orEmpty()}\n${it.title}") &&
                !EpisodeMatch.isOther(it.filename, it.title, ep.season, ep.number)
        }.distinctBy { it.infoHash?.lowercase() ?: it.release }
        val checked = if (named.isEmpty()) named else Debrid.markCached(named)
        // A single upload could be a fake: two that are ready to play, or several in all.
        val out = checked.count { it.cached == true } >= 2 || checked.count { it.cached != false } >= 5
        if (!out) Prefs.storeLookup(key(id, ep.season, ep.number), (System.currentTimeMillis() + (if (found.isEmpty()) 2 else 6) * HOUR).toString())
        return out
    }
}
