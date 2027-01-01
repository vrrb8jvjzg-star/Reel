package com.reel.tv.data

import org.json.JSONObject

/**
 * OpenSubtitles.com "foreign parts only" English subtitles: only the lines for non-English speech.
 * Used when the playing file has no forced track of its own. Looked up after playback has started, so it never
 * slows down Play.
 */
object OpenSubs {
    private const val API = "https://api.opensubtitles.com/api/v1"
    private const val UA = "DebridReel v1.0"
    @Volatile private var token: String? = null

    data class Cue(val startMs: Long, val endMs: Long, val text: String, val italic: Boolean = false)

    val enabled: Boolean get() = Prefs.osApiKey.isNotBlank()

    private fun headers(): Map<String, String> = buildMap {
        put("Api-Key", Prefs.osApiKey.trim())
        put("User-Agent", UA)
        put("Accept", "application/json")
        token?.let { put("Authorization", "Bearer $it") }
    }

    /** Signing in is optional (it raises the daily download allowance). */
    private suspend fun login() {
        if (token != null || Prefs.osUser.isBlank() || Prefs.osPass.isBlank()) return
        runCatching {
            val body = JSONObject().put("username", Prefs.osUser.trim()).put("password", Prefs.osPass).toString()
            val r = Http.send("POST", "$API/login", body, headers() + ("Content-Type" to "application/json"))
            if (r.code in 200..299) token = JSONObject(r.body).str("token")
        }
    }

    /**
     * When another language is spoken, going by the foreign-parts subtitles made for viewers in other countries: they
     * cover the same moments, and are made far more often than English ones.
     */
    suspend fun foreignTimes(imdb: String, season: Int?, episode: Int?): List<Cue> {
        if (!enabled) return emptyList()
        login()
        val id = imdb.removePrefix("tt").trimStart('0')
        val q = if (season != null && episode != null) "episode_number=$episode&parent_imdb_id=$id&season_number=$season" else "imdb_id=$id"
        val search = Http.send("GET", "$API/subtitles?foreign_parts_only=only&order_by=download_count&$q", null, headers())
        if (search.code !in 200..299) return emptyList()
        val fileId = JSONObject(search.body).optJSONArray("data")?.objects().orEmpty().mapNotNull { it.optJSONObject("attributes") }
            .filter { it.optBoolean("foreign_parts_only") && !it.optString("language").startsWith("en", true) }
            .firstNotNullOfOrNull { it.optJSONArray("files")?.optJSONObject(0)?.optLong("file_id")?.takeIf { f -> f > 0 } } ?: return emptyList()
        val dl = Http.send("POST", "$API/download", JSONObject().put("file_id", fileId).toString(), headers() + ("Content-Type" to "application/json"))
        if (dl.code !in 200..299) return emptyList()
        return parseSrt(Http.getText(JSONObject(dl.body).str("link") ?: return emptyList()))
    }

    /** Finds and downloads the best foreign-parts-only English subtitle, already split into timed lines. */
    suspend fun foreignParts(imdb: String, season: Int?, episode: Int?): List<Cue>? {
        if (!enabled) return null
        login()
        val id = imdb.removePrefix("tt").trimStart('0')
        val q = if (season != null && episode != null)
            "parent_imdb_id=$id&season_number=$season&episode_number=$episode"
        else "imdb_id=$id"
        suspend fun look(only: String): List<JSONObject>? {
            val r = Http.send("GET", "$API/subtitles?$q&languages=en$only&order_by=download_count", null, headers())
            if (r.code !in 200..299) return null
            return JSONObject(r.body).optJSONArray("data")?.objects().orEmpty().mapNotNull { it.optJSONObject("attributes") }
        }
        fun named(a: JSONObject) = Addons.saysForced(a.optString("release") + " " + (a.optJSONArray("files")?.optJSONObject(0)?.optString("file_name") ?: ""))
        // Plenty are only called "forced" by whoever sent them in, without the site's own tick for it: those come second.
        val files = (look("&foreign_parts_only=only")?.filter { it.optBoolean("foreign_parts_only") }?.ifEmpty { null }
            ?: look("").orEmpty().let { all -> if (all.size >= 4 && all.count { named(it) } * 2 > all.size) emptyList() else all.filter { named(it) } })
            .mapNotNull { it.optJSONArray("files")?.optJSONObject(0)?.optLong("file_id")?.takeIf { f -> f > 0 } }
        val fileId = files.firstOrNull() ?: return null
        val dl = Http.send("POST", "$API/download", JSONObject().put("file_id", fileId).toString(), headers() + ("Content-Type" to "application/json"))
        if (dl.code !in 200..299) return null
        val link = JSONObject(dl.body).str("link") ?: return null
        return parseSrt(Http.getText(link))
    }

    /**
     * Which episode a file really is, going by its contents and not its name: subtitles are filed under a fingerprint
     * of the exact file. Only an answer when at least two agree and none says otherwise.
     */
    suspend fun trueEpisode(hash: String, imdb: String): Pair<Int, Int>? {
        if (!enabled) return null
        val r = Http.send("GET", "$API/subtitles?moviehash=$hash", null, headers())
        if (r.code !in 200..299) return null
        val show = imdb.removePrefix("tt").toLongOrNull() ?: return null
        val said = JSONObject(r.body).optJSONArray("data")?.objects().orEmpty().mapNotNull { it.optJSONObject("attributes") }
            .filter { it.optBoolean("moviehash_match") }.mapNotNull { it.optJSONObject("feature_details") }
            .filter { it.optLong("parent_imdb_id") == show && it.optInt("episode_number") > 0 }
            .map { it.optInt("season_number") to it.optInt("episode_number") }
        return said.firstOrNull()?.takeIf { said.size >= 2 && said.distinct().size == 1 }
    }

    private val timeRe = Regex("""(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)""")

    // Android insists on the closing brace being escaped too; without that every subtitle file failed to be read.
    private val styling = Regex("""<[^>]+>|\{[^}]+\}""")

    fun parseSrt(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        val blocks = TextFix.fix(text).replace("\r", "").split(Regex("\n\\s*\n"))
        for (b in blocks) {
            val lines = b.trim().lines()
            val ti = lines.indexOfFirst { timeRe.containsMatchIn(it) }
            if (ti < 0) continue
            val m = timeRe.find(lines[ti]) ?: continue
            val g = m.groupValues.drop(1).map { it.toLong() }
            val start = ((g[0] * 60 + g[1]) * 60 + g[2]) * 1000 + g[3]
            val end = ((g[4] * 60 + g[5]) * 60 + g[6]) * 1000 + g[7]
            val raw = lines.drop(ti + 1).joinToString("\n")
            val body = TextFix.tidy(raw.replace(styling, "")).trim()
            if (body.isNotEmpty()) out += Cue(start, end, body, raw.contains("<i>", ignoreCase = true) || raw.contains("\\i1"))
        }
        return out.sortedBy { it.startMs }
    }
}
