package com.reel.tv.data

import org.json.JSONArray
import org.json.JSONObject

enum class SegmentKind(val label: String) { INTRO("Skip Intro"), RECAP("Skip Recap"), CREDITS("Skip Credits") }

data class Segment(val kind: SegmentKind, val startMs: Long, val endMs: Long?)

/**
 * Intro / recap / credits timestamps from community databases:
 *  - TheIntroDB (theintrodb.org) — intros, recaps, credits for shows and movies, by TMDB id
 *  - IntroDB (introdb.app) — intros for shows, by IMDb id (fallback)
 * Parsing is deliberately tolerant so small API changes don't break the skip buttons.
 */
object Segments {
    suspend fun fetch(t: Title, imdb: String?, s: Int?, e: Int?): List<Segment> {
        val primary = runCatching { theIntroDb(t, s, e) }.getOrDefault(emptyList())
        if (primary.any { it.kind == SegmentKind.INTRO } || s == null || imdb == null) return primary
        val intro = runCatching { introDbApp(imdb, s, e) }.getOrNull()
        return primary + listOfNotNull(intro)
    }

    private suspend fun theIntroDb(t: Title, s: Int?, e: Int?): List<Segment> {
        val q = StringBuilder("https://api.theintrodb.org/v2/media?tmdb_id=${t.tmdbId}")
        if (s != null && e != null) q.append("&season=$s&episode=$e")
        val o = Http.getJson(q.toString(), timeoutMs = 6_000)
        val out = mutableListOf<Segment>()
        collect(o, out, depth = 0)
        return out.distinctBy { it.kind }
    }

    private suspend fun introDbApp(imdb: String, s: Int, e: Int?): Segment? {
        val o = Http.getJson("https://api.introdb.app/intro?imdb=$imdb&season=$s&episode=${e ?: 1}", timeoutMs = 6_000)
        return toSegment(SegmentKind.INTRO, o)
    }

    private fun kindFor(name: String): SegmentKind? {
        val n = name.lowercase()
        return when {
            "intro" in n || "opening" in n -> SegmentKind.INTRO
            "recap" in n -> SegmentKind.RECAP
            "credit" in n || "outro" in n || "ending" in n -> SegmentKind.CREDITS
            else -> null
        }
    }

    /** Walks the JSON looking for {intro|recap|credits: {start, end}} in any of the common shapes. */
    private fun collect(any: Any?, out: MutableList<Segment>, depth: Int, hint: SegmentKind? = null) {
        if (depth > 5) return
        when (any) {
            is JSONObject -> {
                val ownKind = any.str("type")?.let { kindFor(it) } ?: any.str("segment")?.let { kindFor(it) } ?: hint
                if (ownKind != null) toSegment(ownKind, any)?.let { out += it }
                any.keys().forEach { k -> collect(any.opt(k), out, depth + 1, kindFor(k) ?: if (k == "segments") null else hint) }
            }
            is JSONArray -> for (i in 0 until any.length()) collect(any.opt(i), out, depth + 1, hint)
        }
    }

    private fun toSegment(kind: SegmentKind, o: JSONObject): Segment? {
        fun ms(vararg keys: String): Long? {
            for (k in keys) {
                if (!o.has(k) || o.isNull(k)) continue
                val v = o.optDouble(k, Double.NaN)
                if (v.isNaN()) continue
                return if (k.endsWith("ms", ignoreCase = true)) v.toLong() else (v * 1000).toLong()
            }
            return null
        }
        val start = ms("start_ms", "startMs", "start", "start_sec", "start_time") ?: return null
        val end = ms("end_ms", "endMs", "end", "end_sec", "end_time")
        if (end != null && end <= start) return null
        return Segment(kind, start, end)
    }
}
