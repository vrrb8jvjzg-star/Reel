package com.reel.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The best links of the last titles looked up, kept on storage, so after closing the app (or turning the TV off) Play
 * still opens at once. The full search runs again once it's playing.
 */
object SavedLinks {
    private const val KEEP = 80
    private const val EACH = 6
    private const val HOUR = 3_600_000L
    private class Entry(val at: Long, val imdb: String, val sources: List<Source>)

    @Volatile private var file: File? = null
    private val map = ConcurrentHashMap<String, Entry>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var writing: Job? = null

    private fun key(t: Title, s: Int?, e: Int?) = "${t.key}:$s:$e"

    fun init(dir: File) {
        val f = File(dir, "links.json")
        scope.launch {
            runCatching {
                val o = JSONObject(f.readText())
                for (k in o.keys()) {
                    val v = o.getJSONObject(k)
                    map.putIfAbsent(k, Entry(v.getLong("at"), v.getString("imdb"), v.getJSONArray("s").objects().map { Source.fromJson(it) }))
                }
            }
            file = f // only written to once what was there has been read
        }
    }

    /** Only lists whose best link is ready to play on your debrid service. */
    fun save(t: Title, s: Int?, e: Int?, imdb: String, ranked: List<Source>) {
        val keep = ranked.filter { it.url == null && it.infoHash != null && it.cached == true }.take(EACH)
        if (keep.isEmpty() || keep.first() != ranked.first()) return
        map[key(t, s, e)] = Entry(System.currentTimeMillis(), imdb, keep)
        write()
    }

    fun forget(t: Title, s: Int?, e: Int?) { if (map.remove(key(t, s, e)) != null) write() }

    @Synchronized private fun write() {
        writing?.cancel()
        writing = scope.launch {
            delay(3_000)
            PlayFirst.wait()
            val f = file ?: return@launch
            map.entries.sortedByDescending { it.value.at }.drop(KEEP).forEach { map.remove(it.key) }
            val o = JSONObject()
            map.forEach { (k, v) -> o.put(k, JSONObject().put("at", v.at).put("imdb", v.imdb).put("s", JSONArray(v.sources.map { it.toJson() }))) }
            runCatching {
                val tmp = File(f.parentFile, "links.tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(f)
            }
        }
    }

    /**
     * Good enough to open with: at your best quality, for up to 3 days. One that wasn't (nothing better was about
     * then) counts for half a day only, so a 4K copy that turns up since isn't missed.
     */
    fun get(t: Title, s: Int?, e: Int?): Launcher.Found? {
        val v = map[key(t, s, e)] ?: return null
        Ranker.isEpisode = s != null
        Ranker.runtimeMin = Tmdb.cachedDetails(t.tmdbId, t.type)?.runtime ?: if (s != null) 50 else 120
        val l = WrongLinks.filter(t, s, e, v.sources).filter { Ranker.visible(it) }
        val best = l.firstOrNull() ?: return null
        val age = System.currentTimeMillis() - v.at
        if (age > if (Ranker.ideal(best)) 72 * HOUR else 12 * HOUR) return null
        return Launcher.Found(v.imdb, l, emptyList())
    }
}
