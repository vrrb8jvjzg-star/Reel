package com.reel.tv.data.live

import android.util.Base64
import com.reel.tv.data.Http
import com.reel.tv.data.objects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * TV guide for your own channels only, asked of the provider one channel at a time (a few at once), instead of its
 * enormous all-channels guide file.
 */
object XtreamGuide {
    private val gate = Semaphore(2)

    suspend fun refresh(mine: List<MyChannel>, merge: Boolean = false) = withContext(Dispatchers.IO) {
        if (mine.isEmpty()) return@withContext
        val playlists = LiveStore.playlists.value.associateBy { it.id }
        val out = mine.map { m ->
            async {
                gate.withPermit {
                    // The guide for a channel comes from its first stream that has one.
                    val s = m.streams.firstOrNull { it.pid + ":" + it.sid == m.guide } ?: m.streams.firstOrNull { it.epg != null }
                        ?: m.streams.firstOrNull() ?: return@withPermit null
                    val p = playlists[s.pid] ?: return@withPermit null
                    // The provider's listed times ("2026-12-16 13:00:00") are in its own time zone; its timestamps are
                    // often worked out wrongly from them (an hour out for a server on European time), so the listed
                    // time is read in the server's zone when it's known, and the timestamp is only the fallback.
                    val fmt = LiveStore.serverTzFor(p.id)?.let { tz ->
                        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone(tz) }
                    }
                    fun at(text: String, stamp: String): Long? =
                        fmt?.let { f -> runCatching { f.parse(text)!!.time / 1000 }.getOrNull() } ?: stamp.toLongOrNull()
                    runCatching {
                        val o = JSONObject(Http.get("${p.server}/player_api.php?${PlaylistLoader.xtreamAuth(p)}&action=get_simple_data_table&stream_id=${s.sid}", PlaylistLoader.headers(p), 20_000))
                        // Only what the guide shows (6 hours back to 2 days ahead), descriptions trimmed: providers send
                        // weeks of listings per channel, which for a few hundred channels filled the TV's memory.
                        val now = System.currentTimeMillis() / 1000
                        m.key to o.optJSONArray("epg_listings")?.objects().orEmpty().mapNotNull { e ->
                            val shift = m.guideShift * 60L
                            val start = (at(e.optString("start"), e.optString("start_timestamp")) ?: return@mapNotNull null) + shift
                            val stop = (at(e.optString("end").ifBlank { e.optString("stop") }, e.optString("stop_timestamp")) ?: return@mapNotNull null) + shift
                            if (stop < now - 6 * 3600 || start > now + 48 * 3600) return@mapNotNull null
                            Programme(start * 1000, stop * 1000, b64(e.optString("title")).take(120), b64(e.optString("description")).take(400))
                        }
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull().filter { it.second.isNotEmpty() }.toMap()
        Epg.merge(out)
    }

    private fun b64(s: String): String = runCatching { String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(s).trim()
}
