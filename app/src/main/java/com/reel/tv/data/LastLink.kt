package com.reel.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The very link each part-watched film or episode was playing from, so carrying on opens it straight away instead of
 * searching for links again (and it's the same copy, so your place, sound and subtitles are the same too).
 */
object LastLink {
    private const val KEEP = 30
    private const val MAX_AGE = 14L * 24 * 3600_000
    class Entry(val imdb: String, val source: Source)

    private fun key(t: Title, s: Int?, e: Int?) = "${t.key}:$s:$e"
    @Volatile private var lastSaved = ""

    private fun all(): List<JSONObject> = runCatching { JSONArray(Prefs.lookup("lastlinks") ?: "[]").objects() }.getOrDefault(emptyList())

    fun save(t: Title, s: Int?, e: Int?, imdb: String, src: Source) {
        val h = src.infoHash ?: return
        if (src.url != null || imdb.isBlank()) return // an add-on's own address can go out of date
        val k = key(t, s, e)
        val sig = "$k|$h|${src.filename}"
        if (sig == lastSaved) return
        lastSaved = sig
        val o = JSONObject().put("k", k).put("at", System.currentTimeMillis()).put("imdb", imdb).put("src", src.toJson())
        Prefs.storeLookup("lastlinks", JSONArray(listOf(o) + all().filter { it.optString("k") != k }.take(KEEP - 1)).toString())
    }

    /** Only while you're part-way through it, and only if it still fits your link preferences. */
    fun get(t: Title, s: Int?, e: Int?): Entry? = runCatching {
        if (Library.resumePosition(t, s, e) <= 0) return null
        val k = key(t, s, e)
        val o = all().firstOrNull { it.optString("k") == k && System.currentTimeMillis() - it.optLong("at") < MAX_AGE } ?: return null
        val src = Source.fromJson(o.getJSONObject("src"))
        if (WrongLinks.filter(t, s, e, listOf(src)).isEmpty()) return null
        Ranker.isEpisode = s != null
        Ranker.runtimeMin = Tmdb.cachedDetails(t.tmdbId, t.type)?.runtime ?: if (s != null) 50 else 120
        if (!Ranker.visible(src)) return null
        Entry(o.getString("imdb"), src)
    }.getOrNull()
}
