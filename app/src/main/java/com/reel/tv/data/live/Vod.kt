package com.reel.tv.data.live

import com.reel.tv.data.Http
import com.reel.tv.data.MediaType
import com.reel.tv.data.Source
import com.reel.tv.data.Title
import com.reel.tv.data.objects
import com.reel.tv.data.str
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Your IPTV provider's films and series (VOD), kept out of the Movies / TV Shows tabs and offered as
 * "Other sources" after the debrid links (like UHF). Matched by TMDB id when the provider gives one,
 * otherwise by cleaned-up title (+ year for films).
 */
object Vod {
    /** kind: 'm' film, 's' Xtream series (episodes looked up on demand), 'e' M3U episode line. */
    data class Item(
        val playlistId: String,
        val name: String,
        val norm: String,
        val year: Int?,
        val tmdb: Int?,
        val kind: Char,
        val id: String,
        val ext: String?,
        val season: Int? = null,
        val episode: Int? = null,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("p", playlistId).put("n", name).put("y", year ?: JSONObject.NULL).put("t", tmdb ?: JSONObject.NULL)
            .put("k", kind.toString()).put("i", id).put("x", ext ?: JSONObject.NULL)
            .put("s", season ?: JSONObject.NULL).put("e", episode ?: JSONObject.NULL)

        companion object {
            fun fromJson(o: JSONObject): Item {
                val name = o.optString("n")
                return Item(
                    playlistId = o.optString("p"), name = name, norm = norm(name),
                    year = if (o.isNull("y")) null else o.optInt("y"),
                    tmdb = if (o.isNull("t")) null else o.optInt("t"),
                    kind = o.optString("k", "m").first(), id = o.optString("i"), ext = o.str("x"),
                    season = if (o.isNull("s")) null else o.optInt("s"),
                    episode = if (o.isNull("e")) null else o.optInt("e"),
                )
            }
        }
    }

    @Volatile private var items: List<Item> = emptyList()
    private var file: File? = null

    fun init(dir: File) {
        file = File(dir, "vod.json")
        ensureLoaded()
    }

    private var loaded = false

    /** Loads just the film/series list (not channels or the TV guide), once. */
    @Synchronized
    fun ensureLoaded(dir: File? = null) {
        if (loaded) return
        if (file == null && dir != null) file = File(dir, "vod.json")
        val f = file ?: return
        runCatching { items = JSONArray(f.readText()).objects().map { Item.fromJson(it) } }
        loaded = true
    }

    fun hasCatalogue() = items.isNotEmpty()
    val count get() = items.size

    fun replace(all: List<Item>) {
        items = all
        runCatching {
            val f = file ?: return
            val tmp = File(f.path + ".tmp")
            tmp.writeText(JSONArray(all.map { it.toJson() }).toString())
            tmp.renameTo(f)
        }
    }

    fun removePlaylist(id: String) = replace(items.filterNot { it.playlistId == id })

    // ------------------------------------------------------------------ title matching

    private val prefixRe = Regex("""^\s*(\[[^\]]*]\s*|\|[^|]*\|\s*|[a-z]{2,3}\s*[-:|]\s+)+""")
    private val yearRe = Regex("""[(\[]?\b((19|20)\d{2})\b[)\]]?""")
    private val qualityRe = Regex("""\b(4k|uhd|fhd|hd|sd|hevc|multi|subs?|dub(bed)?|vostfr)\b""")
    private val episodeRe = Regex("""(?i)\bS(\d{1,2})\s*[ ._-]?\s*E(\d{1,3})\b""")

    fun norm(raw: String): String {
        var s = raw.lowercase()
        s = prefixRe.replace(s, "")
        s = episodeRe.replace(s, " ")
        s = yearRe.replace(s, " ")
        s = qualityRe.replace(s, " ")
        return s.replace("&", "and").replace(Regex("[^a-z0-9]+"), "")
    }

    fun yearOf(raw: String): Int? = yearRe.findAll(raw).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    fun episodeOf(raw: String): Pair<Int, Int>? =
        episodeRe.find(raw)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    private fun matches(i: Item, t: Title): Boolean {
        if (i.tmdb != null && i.tmdb > 0) return i.tmdb == t.tmdbId
        if (i.norm.isEmpty() || i.norm != norm(t.name)) return false
        val ty = t.year.toIntOrNull()
        return i.year == null || ty == null || kotlin.math.abs(i.year - ty) <= 1
    }

    private fun resolutionOf(name: String): Int {
        val u = name.uppercase()
        return when {
            "4K" in u || "UHD" in u || "2160" in u -> 2160
            "FHD" in u || "1080" in u -> 1080
            Regex("""\bHD\b|720""").containsMatchIn(u) -> 720
            else -> 0
        }
    }

    private fun source(p: Playlist?, i: Item, url: String, label: String) = Source(
        addon = "IPTV · ${p?.name ?: "VOD"}",
        name = "VOD",
        title = label,
        url = url,
        infoHash = null,
        fileIdx = null,
        filename = null,
        bingeGroup = "vod:${i.playlistId}",
        sizeBytes = 0,
        resolution = resolutionOf(i.name),
        tags = listOf("VOD"),
        cached = null,
    )

    /** VOD links for a film, or for one episode of a show. */
    suspend fun find(t: Title, season: Int?, episode: Int?): List<Source> {
        val playlists = LiveStore.playlists.value.associateBy { it.id }
        val out = mutableListOf<Source>()
        if (t.type == MediaType.MOVIE) {
            items.filter { it.kind == 'm' && matches(it, t) }.take(4).forEach { i ->
                val p = playlists[i.playlistId]
                val url = if (p?.type == PlaylistType.XTREAM) "${p.server}/movie/${p.username}/${p.password}/${i.id}.${i.ext ?: "mp4"}" else i.id
                out += source(p, i, url, i.name)
            }
            return out
        }
        if (season == null || episode == null) return out
        // M3U episode lines
        items.filter { it.kind == 'e' && it.season == season && it.episode == episode && matches(it, t) }.take(3).forEach { i ->
            out += source(playlists[i.playlistId], i, i.id, i.name)
        }
        // Xtream series: look up the episode list for each matching series
        items.filter { it.kind == 's' && matches(it, t) }.take(2).forEach { i ->
            val p = playlists[i.playlistId] ?: return@forEach
            runCatching {
                val o = Http.getJson("${p.server}/player_api.php?${PlaylistLoader.xtreamAuth(p)}&action=get_series_info&series_id=${i.id}", PlaylistLoader.headers(p), 30_000)
                val eps = o.optJSONObject("episodes")?.optJSONArray(season.toString())?.objects().orEmpty()
                eps.firstOrNull { it.optInt("episode_num") == episode }?.let { ep ->
                    val id = ep.optString("id")
                    val ext = ep.str("container_extension") ?: "mkv"
                    val label = "${i.name} S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}" +
                        (ep.str("title")?.let { " · $it" } ?: "")
                    out += source(p, i, "${p.server}/series/${p.username}/${p.password}/$id.$ext", label)
                }
            }
        }
        return out
    }
}
