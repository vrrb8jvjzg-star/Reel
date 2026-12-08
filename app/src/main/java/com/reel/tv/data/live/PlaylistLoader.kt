package com.reel.tv.data.live

import com.reel.tv.data.Http
import com.reel.tv.data.Prefs
import com.reel.tv.data.objects
import com.reel.tv.data.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Loads live channels from an Xtream Codes login or an M3U playlist. */
object PlaylistLoader {
    data class Result(val channels: List<Channel>, val epgUrl: String?, val serverTz: String?, val vod: List<Vod.Item> = emptyList())

    suspend fun load(p: Playlist): Result = when (p.type) {
        PlaylistType.XTREAM -> xtream(p)
        PlaylistType.M3U -> m3u(p)
    }

    fun headers(p: Playlist): Map<String, String> =
        if (p.userAgent.isNotBlank()) mapOf("User-Agent" to p.userAgent) else emptyMap()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun xtreamAuth(p: Playlist) = "username=${enc(p.username)}&password=${enc(p.password)}"

    // ------------------------------------------------------------------ Xtream Codes

    private suspend fun xtream(p: Playlist): Result {
        val base = p.server
        val auth = xtreamAuth(p)
        val h = headers(p)
        val info = Http.getJson("$base/player_api.php?$auth", h, 30_000)
        val user = info.optJSONObject("user_info")
        if (user == null || user.optInt("auth", 1) == 0) throw IllegalStateException("${p.name}: login failed, check the username and password")
        val status = user.optString("status")
        if (status.isNotBlank() && !status.equals("Active", ignoreCase = true)) {
            throw IllegalStateException("${p.name}: account is $status")
        }
        val tz = info.optJSONObject("server_info")?.str("timezone")

        val cats = JSONArray(Http.get("$base/player_api.php?$auth&action=get_live_categories", h, 60_000)).objects()
            .associate { it.optString("category_id") to it.optString("category_name").trim() }
        val streams = JSONArray(Http.get("$base/player_api.php?$auth&action=get_live_streams", h, 180_000)).objects()
        val ext = if (Prefs.liveHls) "m3u8" else "ts"

        val channels = streams.mapIndexedNotNull { i, s ->
            val id = s.str("stream_id") ?: return@mapIndexedNotNull null
            Channel(
                key = "${p.id}:$id",
                playlistId = p.id,
                name = s.optString("name").trim(),
                group = cats[s.optString("category_id")]?.ifBlank { null } ?: "Other",
                logo = s.str("stream_icon"),
                url = "$base/live/${p.username}/${p.password}/$id.$ext",
                epgId = s.str("epg_channel_id"),
                number = s.optInt("num", i + 1),
                catchupDays = if (s.optInt("tv_archive") == 1) s.optInt("tv_archive_duration") else 0,
                streamId = id,
            )
        }
        return Result(channels, p.epgUrl.ifBlank { "$base/xmltv.php?$auth" }, tz, if (Prefs.vodOtherSources) xtreamVod(p) else emptyList())
    }

    /** The provider's films and series list (episodes are fetched only when you pick a show). */
    private suspend fun xtreamVod(p: Playlist): List<Vod.Item> {
        val base = p.server
        val auth = xtreamAuth(p)
        val h = headers(p)
        fun tmdbOf(o: org.json.JSONObject): Int? =
            (o.str("tmdb") ?: o.str("tmdb_id"))?.toIntOrNull()?.takeIf { it > 0 }
        val films = runCatching {
            JSONArray(Http.get("$base/player_api.php?$auth&action=get_vod_streams", h, 240_000)).objects().mapNotNull { o ->
                val name = o.str("name") ?: return@mapNotNull null
                val id = o.str("stream_id") ?: return@mapNotNull null
                Vod.Item(p.id, name, Vod.norm(name), o.str("year")?.toIntOrNull() ?: Vod.yearOf(name), tmdbOf(o), 'm', id, o.str("container_extension"))
            }
        }.getOrDefault(emptyList())
        val series = runCatching {
            JSONArray(Http.get("$base/player_api.php?$auth&action=get_series", h, 240_000)).objects().mapNotNull { o ->
                val name = o.str("name") ?: return@mapNotNull null
                val id = o.str("series_id") ?: return@mapNotNull null
                Vod.Item(p.id, name, Vod.norm(name), Vod.yearOf(o.optString("releaseDate")) ?: Vod.yearOf(name), tmdbOf(o), 's', id, null)
            }
        }.getOrDefault(emptyList())
        return films + series
    }

    // ------------------------------------------------------------------ M3U

    private val attrRe = Regex("""([\w-]+)="([^"]*)"""")
    private val vodRe = Regex("""/(movie|movies|series)/|\.(mkv|mp4|avi|mov)(\?|$)""", RegexOption.IGNORE_CASE)

    private class Pending(val attrs: Map<String, String>, val name: String) { var group: String? = null }

    private fun parseExtinf(line: String): Pending {
        // Name is everything after the first comma that isn't inside quotes.
        var inQuotes = false
        var comma = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuotes = !inQuotes
            else if (c == ',' && !inQuotes) { comma = i; break }
        }
        val head = if (comma >= 0) line.substring(0, comma) else line
        val name = if (comma >= 0) line.substring(comma + 1).trim() else ""
        val attrs = attrRe.findAll(head).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
        return Pending(attrs, name)
    }

    private suspend fun m3u(p: Playlist): Result = withContext(Dispatchers.IO) {
        val client = Http.client.newBuilder().readTimeout(120, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(p.url.trim())
            .header("User-Agent", p.userAgent.ifBlank { Http.UA })
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("${p.name}: HTTP ${r.code}")
            val reader = r.body?.charStream()?.buffered() ?: throw IOException("${p.name}: empty playlist")
            var epg: String? = null
            var pending: Pending? = null
            val out = ArrayList<Channel>()
            val vod = ArrayList<Vod.Item>()
            val usedKeys = HashSet<String>()
            reader.lineSequence().forEach { raw ->
                val l = raw.trim()
                when {
                    l.startsWith("#EXTM3U") -> {
                        val a = attrRe.findAll(l).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        epg = (a["url-tvg"] ?: a["x-tvg-url"])?.split(',')?.firstOrNull()?.trim()?.ifBlank { null }
                    }
                    l.startsWith("#EXTINF") -> pending = parseExtinf(l)
                    l.startsWith("#EXTGRP:") -> pending?.group = l.removePrefix("#EXTGRP:").trim()
                    l.isEmpty() || l.startsWith("#") -> {}
                    else -> {
                        val e = pending
                        pending = null
                        if (e != null && vodRe.containsMatchIn(l)) {
                            // Film / episode lines become "Other sources", not channels.
                            val name = e.name.ifBlank { e.attrs["tvg-name"] ?: "" }
                            val ep = Vod.episodeOf(name)
                            if (name.isNotBlank() && Prefs.vodOtherSources) {
                                vod += if (ep != null) Vod.Item(p.id, name, Vod.norm(name), null, null, 'e', l, null, ep.first, ep.second)
                                else Vod.Item(p.id, name, Vod.norm(name), Vod.yearOf(name), null, 'm', l, null)
                            }
                        } else if (e != null) {
                            val name = e.name.ifBlank { e.attrs["tvg-name"] ?: "Channel ${out.size + 1}" }
                            val group = (e.attrs["group-title"] ?: e.group)?.trim()?.ifBlank { null } ?: "Other"
                            var key = "${p.id}:${(group + "|" + name).hashCode()}"
                            var n = 2
                            while (!usedKeys.add(key)) key = "${p.id}:${(group + "|" + name).hashCode()}#${n++}"
                            out += Channel(
                                key = key,
                                playlistId = p.id,
                                name = name,
                                group = group,
                                logo = e.attrs["tvg-logo"]?.ifBlank { null },
                                url = l,
                                epgId = e.attrs["tvg-id"]?.ifBlank { null },
                                number = e.attrs["tvg-chno"]?.toIntOrNull() ?: (out.size + 1),
                                catchupDays = 0,
                                streamId = null,
                            )
                        }
                    }
                }
            }
            if (out.isEmpty() && vod.isEmpty()) throw IOException("${p.name}: no channels found in the playlist")
            Result(out, p.epgUrl.ifBlank { epg }, null, vod)
        }
    }
}
