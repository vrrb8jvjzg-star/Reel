package com.reel.tv.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A row in Continue Watching. For shows it points at the episode to play next. */
data class ContinueItem(
    val title: Title,
    val season: Int?,
    val episode: Int?,
    val episodeName: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updated: Long,
    val upNext: Boolean,
    /** Progress from Trakt when we don't know the runtime yet (0..1), else -1. */
    val traktFraction: Float = -1f,
) {
    val fraction: Float
        get() = when {
            durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            traktFraction >= 0f -> traktFraction
            else -> 0f
        }

    fun toJson(): JSONObject = JSONObject()
        .put("title", title.toJson())
        .put("season", season ?: JSONObject.NULL).put("episode", episode ?: JSONObject.NULL)
        .put("episodeName", episodeName ?: JSONObject.NULL)
        .put("pos", positionMs).put("dur", durationMs).put("updated", updated).put("upNext", upNext)
        .put("tf", traktFraction.toDouble())

    companion object {
        fun fromJson(o: JSONObject) = ContinueItem(
            title = Title.fromJson(o.getJSONObject("title")),
            season = if (o.isNull("season")) null else o.getInt("season"),
            episode = if (o.isNull("episode")) null else o.getInt("episode"),
            episodeName = o.str("episodeName"),
            positionMs = o.optLong("pos"),
            durationMs = o.optLong("dur"),
            updated = o.optLong("updated"),
            upNext = o.optBoolean("upNext"),
            traktFraction = o.optDouble("tf", -1.0).toFloat(),
        )
    }
}

/** Watchlist, Continue Watching and per-episode progress, stored on the device. */
object Library {
    private lateinit var sp: SharedPreferences
    private const val WATCHED_AT = 0.90

    val watchlist = MutableStateFlow<List<Title>>(emptyList())
    val continueWatching = MutableStateFlow<List<ContinueItem>>(emptyList())

    /** "tv:123:1:4" -> [positionMs, durationMs] */
    /** Resume points, oldest first; only the latest [MAX_PROGRESS] are kept. */
    private val progress = LinkedHashMap<String, LongArray>()
    private const val MAX_PROGRESS = 500

    private fun putProgress(k: String, v: LongArray) {
        progress.remove(k)
        progress[k] = v
        while (progress.size > MAX_PROGRESS) progress.remove(progress.keys.first())
    }

    /**
     * Shows you're up to date with, waiting for the next episode to come out (season/episode = the last one
     * watched). When it airs, the show comes back into Continue Watching.
     */
    private val waiting = ArrayList<ContinueItem>()

    private fun wait(t: Title, s: Int, e: Int) {
        waiting.removeAll { it.title.key == t.key }
        waiting += ContinueItem(t, s, e, null, 0, 0, System.currentTimeMillis(), upNext = true)
    }

    // ---- Films watched, for this profile: finished here (or marked by hand), and those on its Trakt account.
    /** TMDB numbers of every film watched: the ticks on posters. */
    val watchedFilms = MutableStateFlow<Set<Int>>(emptySet())
    private val filmsHere = HashSet<Int>()
    private val filmsTrakt = HashSet<Int>()
    /** Marked as unwatched, and when: an answer from Trakt that was already on its way doesn't bring the tick back. */
    private val filmsUn = HashMap<Int, Long>()

    private fun filmsChanged() {
        val all = filmsHere + filmsTrakt
        if (all != watchedFilms.value) watchedFilms.value = all
        sp.edit().putString("films_here", filmsHere.joinToString(",")).putString("films_trakt", filmsTrakt.joinToString(","))
            .putString("films_un", filmsUn.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()
    }

    private fun loadFilms() {
        fun ids(k: String) = sp.getString(k, "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
        filmsHere.clear(); filmsTrakt.clear(); filmsUn.clear()
        filmsHere += ids("films_here"); filmsTrakt += ids("films_trakt")
        sp.getString("films_un", "").orEmpty().split(',').forEach { e -> e.split(':').takeIf { it.size == 2 }?.let { (a, t) -> filmsUn[a.toIntOrNull() ?: return@let] = t.toLongOrNull() ?: 0L } }
        // Films finished before there were ticks.
        if (!sp.contains("films_here")) progress.forEach { (k, v) ->
            if (v[1] > 0 && v[0].toDouble() / v[1] >= WATCHED_AT && k.startsWith("${MediaType.MOVIE.tmdb}:") && k.count { it == ':' } == 1) k.substringAfter(':').toIntOrNull()?.let { filmsHere += it }
        }
        watchedFilms.value = filmsHere + filmsTrakt
    }

    private fun filmDone(t: Title) {
        if (t.type != MediaType.MOVIE) return
        val new = filmsHere.add(t.tmdbId)
        if (filmsUn.remove(t.tmdbId) != null || new) filmsChanged()
    }

    private fun filmUndone(t: Title) {
        if (t.type != MediaType.MOVIE) return
        filmsHere -= t.tmdbId; filmsTrakt -= t.tmdbId
        if (Prefs.traktLinked) filmsUn[t.tmdbId] = System.currentTimeMillis()
        filmsChanged()
    }

    /** Every film on the profile's Trakt account, and when each was last watched. */
    fun setTraktFilms(films: Map<Int, Long>) {
        filmsTrakt.clear()
        films.forEach { (id, at) -> if (at > (filmsUn[id] ?: 0L)) { filmsTrakt += id; filmsUn -= id } }
        filmsUn.keys.retainAll { it in films.keys } // gone from Trakt as well: nothing left to guard against
        filmsChanged()
    }

    /** Mark As Watched / Unwatched on a film's page (here and on this profile's Trakt). */
    fun setFilmWatched(t: Title, watched: Boolean) {
        // Either way it's no longer part-way through.
        synchronized(this) { progress.remove(t.key) }
        traktResume.remove(t.key)
        val wasPaused = continueFor(t) != null
        if (watched) {
            continueWatching.value = continueWatching.value.filterNot { it.title.key == t.key }
            filmDone(t)
        } else filmUndone(t)
        persist()
        if (watched && wasPaused) Trakt.removePlayback(t)
        Trakt.setFilmHistory(t, watched)
    }

    fun init(ctx: Context) = load(ctx, Profiles.libraryName(Profiles.currentId))

    /** Loads one profile's library (replacing whatever was loaded). */
    @Synchronized
    fun load(ctx: Context, name: String) {
        // Anything still waiting to be saved belongs to the profile being left: save it there first.
        if (saveQueued && ::sp.isInitialized) writeNow()
        sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        progress.clear(); waiting.clear(); traktResume.clear()
        watchlist.value = runCatching {
            JSONArray(sp.getString("watchlist", "[]")).objects().map { Title.fromJson(it) }
        }.getOrDefault(emptyList())
        continueWatching.value = runCatching {
            JSONArray(sp.getString("continue", "[]")).objects().map { ContinueItem.fromJson(it) }
        }.getOrDefault(emptyList())
        waiting.addAll(runCatching {
            JSONArray(sp.getString("waiting", "[]")).objects().map { ContinueItem.fromJson(it) }
        }.getOrDefault(emptyList()))
        runCatching {
            val o = JSONObject(sp.getString("progress", "{}") ?: "{}")
            o.keys().forEach { k ->
                val a = o.getJSONArray(k)
                progress[k] = longArrayOf(a.getLong(0), a.getLong(1))
            }
        }
        loadFilms()
    }

    /**
     * Saving happens off the screen's thread and a moment later, so a burst of changes (the player saving every
     * few seconds, a Trakt sync) is written once, and the picture never waits for it.
     */
    private val saver = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "library-save").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var saveQueued = false

    @Synchronized
    private fun persist() {
        if (saveQueued) return
        saveQueued = true
        saver.schedule({ writeNow() }, 400, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Writes anything waiting now (the app or player is closing). */
    fun flush() { if (saveQueued) writeNow() }

    private fun writeNow() {
        val (target, wl, cw, pr, wt) = synchronized(this) {
            saveQueued = false
            Snap(sp, watchlist.value, continueWatching.value, progress.entries.map { it.key to it.value.copyOf() }, waiting.toList())
        }
        runCatching {
            val p = JSONObject()
            pr.forEach { (k, v) -> p.put(k, JSONArray().put(v[0]).put(v[1])) }
            target.edit()
                .putString("watchlist", JSONArray(wl.map { it.toJson() }).toString())
                .putString("continue", JSONArray(cw.map { it.toJson() }).toString())
                .putString("progress", p.toString())
                .putString("waiting", JSONArray(wt.map { it.toJson() }).toString())
                .apply()
        }
    }

    private data class Snap(
        val sp: android.content.SharedPreferences, val wl: List<Title>, val cw: List<ContinueItem>,
        val pr: List<Pair<String, LongArray>>, val wt: List<ContinueItem>,
    )

    // ---- Watchlist ----
    fun inWatchlist(t: Title) = watchlist.value.any { it.key == t.key }

    fun toggleWatchlist(t: Title) {
        val adding = !inWatchlist(t)
        watchlist.value = if (!adding) watchlist.value.filterNot { it.key == t.key } else listOf(t) + watchlist.value
        persist()
        Trakt.setWatchlist(t, adding)
    }

    /** Trakt is the source of truth for the watchlist once you've linked it. */
    fun replaceWatchlist(list: List<Title>) {
        watchlist.value = list
        persist()
    }

    /** Adds Trakt's paused items (from any device) to Continue Watching when they're newer than ours. */
    fun mergeTraktPlayback(items: List<Trakt.PlaybackItem>) {
        val byKey = continueWatching.value.associateBy { it.title.key }.toMutableMap()
        items.forEach { pb ->
            val local = byKey[pb.title.key]
            // A paused point on an episode you've since gone past (watched a later one, or finished the season) is
            // stale: ignore it, and clear it from Trakt so it stops coming back.
            if (pb.season != null && pb.episode != null && isBehind(pb.title, pb.season, pb.episode, pb.pausedAt)) {
                Trakt.removePlayback(pb.title); return@forEach
            }
            if (local == null || pb.pausedAt > local.updated) {
                byKey[pb.title.key] = ContinueItem(
                    pb.title, pb.season, pb.episode, pb.episodeName,
                    positionMs = 0, durationMs = 0, updated = pb.pausedAt, upNext = false, traktFraction = pb.fraction,
                )
                traktResume[pKey(pb.title, pb.season, pb.episode)] = pb.fraction
            }
        }
        // Also drop any saved place already behind what you've watched (e.g. S3:E5 after finishing the season).
        byKey.values.filter { c -> !c.upNext && c.season != null && c.episode != null && isBehind(c.title, c.season, c.episode, c.updated, useWatchedSet = c.durationMs == 0L) }
            .forEach { byKey.remove(it.title.key) }
        continueWatching.value = byKey.values.sortedByDescending { it.updated }.take(40)
        persist()
    }

    /** An episode earlier than (or the same as) one already watched later, or the show's finished-up-to point. */
    private fun isBehind(t: Title, s: Int, e: Int, at: Long, useWatchedSet: Boolean = true): Boolean {
        fun after(a: Pair<Int, Int>) = a.first > s || (a.first == s && a.second > e)
        val w = waiting.firstOrNull { it.title.key == t.key }
        // Finished up to (or past) this episode after it was paused.
        if (w?.season != null && w.episode != null && w.updated >= at && (w.season > s || (w.season == s && w.episode >= e))) return true
        return useWatchedSet && traktWatched.value[t.key]?.any { after(it) } == true
    }

    /** True if this Trakt watch is newer than anything we know about the title (so it should move things on). */
    fun isNewerThanLocal(t: Title, at: Long): Boolean {
        val local = continueWatching.value.firstOrNull { it.title.key == t.key }?.updated
            ?: waiting.firstOrNull { it.title.key == t.key }?.updated ?: 0L
        return at > local + 60_000
    }

    /** Whether a watch on Trakt could change this title here: it's newer, or what we have saved is already behind. */
    fun mayMoveOn(t: Title, at: Long): Boolean = isNewerThanLocal(t, at) || continueFor(t)?.let { c ->
        !c.upNext && c.season != null && c.episode != null && isBehind(c.title, c.season, c.episode, c.updated, useWatchedSet = c.durationMs == 0L)
    } == true

    /** See Trakt.watchedElsewhere. */
    fun mergeWatchedElsewhere(films: List<Trakt.Watched>, shows: List<Trakt.ShowState>) {
        var list = continueWatching.value
        films.forEach { f ->
            list = list.filterNot { it.title.key == f.title.key && it.updated < f.at - 60_000 }
        }
        shows.forEach { st ->
            setTraktWatched(st.title, st.watched)
            list = list.filterNot { it.title.key == st.title.key }
            val n = st.next
            if (n != null) {
                waiting.removeAll { it.title.key == st.title.key }
                list = list + ContinueItem(st.title, n.first, n.second, n.third, 0, 0, st.watchedAt, upNext = true)
            } else {
                wait(st.title, st.last.first, st.last.second)
            }
        }
        continueWatching.value = list.sortedByDescending { it.updated }.take(40)
        persist()
    }

    /** Resume points that came from Trakt (fraction of runtime), used when we have no local position. */
    private val traktResume = HashMap<String, Float>()

    fun resumeFraction(t: Title, s: Int?, e: Int?): Float =
        if (resumePosition(t, s, e) > 0) 0f
        else (traktResume[pKey(t, s, e)]
            ?: continueFor(t)?.takeIf { it.season == s && it.episode == e && it.durationMs == 0L }?.traktFraction)
            ?.takeIf { it in 0.01f..0.92f } ?: 0f

    /** Watched episodes from Trakt for the show currently open, keyed by show. */
    val traktWatched = MutableStateFlow<Map<String, Set<Pair<Int, Int>>>>(emptyMap())

    fun setTraktWatched(t: Title, eps: Set<Pair<Int, Int>>) {
        traktWatched.value = traktWatched.value + (t.key to eps)
    }

    // ---- Progress ----
    private fun pKey(t: Title, s: Int?, e: Int?) = if (s != null && e != null) "${t.key}:$s:$e" else t.key

    fun resumePosition(t: Title, s: Int?, e: Int?): Long {
        val p = progress[pKey(t, s, e)] ?: return 0
        return if (p[1] > 0 && p[0].toDouble() / p[1] < WATCHED_AT) p[0] else 0
    }

    fun fraction(t: Title, s: Int?, e: Int?): Float {
        val p = progress[pKey(t, s, e)] ?: return 0f
        return if (p[1] > 0) (p[0].toFloat() / p[1]).coerceIn(0f, 1f) else 0f
    }

    fun isWatched(t: Title, s: Int?, e: Int?): Boolean =
        fraction(t, s, e) >= WATCHED_AT || (s != null && e != null && traktWatched.value[t.key]?.contains(s to e) == true)

    /** Mark as Watched / Unwatched from the episodes list (here and on Trakt). */
    fun setEpisodeWatched(t: Title, s: Int, e: Int, watched: Boolean) {
        val k = pKey(t, s, e)
        val set = traktWatched.value[t.key].orEmpty()
        if (watched) {
            synchronized(this) { putProgress(k, longArrayOf(1, 1)) }
            traktWatched.value = traktWatched.value + (t.key to (set + (s to e)))
        } else {
            progress.remove(k)
            traktResume.remove(k)
            traktWatched.value = traktWatched.value + (t.key to (set - (s to e)))
        }
        persist()
        Trakt.setEpisodeHistory(t, s, e, watched)
    }

    fun continueFor(t: Title): ContinueItem? = continueWatching.value.firstOrNull { it.title.key == t.key }

    /**
     * Called by the player every few seconds and on exit.
     * [next] is the following episode (season, episode, name) if there is one.
     */
    fun saveProgress(
        t: Title, s: Int?, e: Int?, episodeName: String?,
        positionMs: Long, durationMs: Long,
        next: Triple<Int, Int, String?>?,
    ) {
        if (durationMs <= 0 || positionMs < 0) return
        synchronized(this) { putProgress(pKey(t, s, e), longArrayOf(positionMs, durationMs)) }
        val finished = positionMs.toDouble() / durationMs >= WATCHED_AT
        if (finished) filmDone(t)
        val others = continueWatching.value.filterNot { it.title.key == t.key }
        val now = System.currentTimeMillis()
        val item: ContinueItem? = when {
            // Something new joins Continue Watching after 2 minutes of watching (so a quick look doesn't count).
            !finished && positionMs > 120_000 ->
                ContinueItem(t, s, e, episodeName, positionMs, durationMs, now, upNext = false)
            !finished -> continueFor(t) // barely started: keep whatever was there
            next != null -> ContinueItem(t, next.first, next.second, next.third, 0, 0, now, upNext = true)
            else -> { if (s != null && e != null) wait(t, s, e); null } // movie finished, or up to date with the show
        }
        if (!finished || next != null) waiting.removeAll { it.title.key == t.key }
        continueWatching.value = (listOfNotNull(item) + others).sortedByDescending { it.updated }.take(40)
        persist()
    }

    /** Drops "up next" entries for episodes that haven't aired yet (e.g. a new season announced without a date). */
    suspend fun pruneUnaired() {
        val bad = continueWatching.value.filter { c ->
            c.upNext && c.season != null && c.episode != null &&
                runCatching { !Tmdb.aired(c.title.tmdbId, c.season, c.episode) }.getOrDefault(false)
        }.map { Triple(it.title.key, it.season, it.episode) }.toSet()
        // Looking can take a while: only entries that are still as they were are dropped.
        fun isBad(c: ContinueItem) = c.upNext && Triple(c.title.key, c.season, c.episode) in bad
        if (continueWatching.value.any(::isBad)) {
            continueWatching.value.filter(::isBad).forEach { c -> wait(c.title, c.season!!, c.episode!! - 1) }
            continueWatching.value = continueWatching.value.filterNot(::isBad)
            persist()
        }
        checkWaiting()
    }

    /** Puts shows back into Continue Watching (at the front) once their next episode has come out. */
    suspend fun checkWaiting() {
        val ready = waiting.toList().mapNotNull { w ->
            val n = runCatching { Tmdb.nextEpisode(w.title.tmdbId, w.season!!, w.episode!!) }.getOrNull() ?: return@mapNotNull null
            ContinueItem(w.title, n.season, n.number, n.name, 0, 0, System.currentTimeMillis(), upNext = true) to w
        }.filter { (_, w) -> waiting.any { it === w || (it.title.key == w.title.key && it.season == w.season && it.episode == w.episode) } }.map { it.first }
        if (ready.isEmpty()) return
        val keys = ready.map { it.title.key }.toSet()
        waiting.removeAll { it.title.key in keys }
        continueWatching.value = (ready + continueWatching.value.filterNot { it.title.key in keys }).take(40)
        persist()
    }

    /** Removes a title from Continue Watching and wipes all of its watch history, here and on Trakt. */
    fun forget(t: Title) {
        continueWatching.value = continueWatching.value.filterNot { it.title.key == t.key }
        progress.keys.removeAll { it == t.key || it.startsWith(t.key + ":") }
        traktResume.keys.removeAll { it == t.key || it.startsWith(t.key + ":") }
        traktWatched.value = traktWatched.value - t.key
        waiting.removeAll { it.title.key == t.key }
        filmUndone(t)
        persist()
        Trakt.removePlayback(t)
        Trakt.removeHistory(t)
    }

    fun removeContinue(t: Title) {
        continueWatching.value = continueWatching.value.filterNot { it.title.key == t.key }
        persist()
        Trakt.removePlayback(t)
    }
}
