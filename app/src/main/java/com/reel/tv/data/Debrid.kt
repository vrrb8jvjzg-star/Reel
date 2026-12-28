package com.reel.tv.data

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One front door for Premiumize, Real-Debrid and TorBox. */
object Debrid {
    private val videoExt = Regex("""\.(mkv|mp4|m4v|avi|ts|m2ts|webm|mov|wmv)$""", RegexOption.IGNORE_CASE)

    val provider get() = Prefs.debridProvider

    suspend fun accountStatus(): String = when (provider) {
        DebridProvider.PREMIUMIZE -> Premiumize.accountStatus()
        DebridProvider.REALDEBRID -> RealDebrid.accountStatus()
        DebridProvider.TORBOX -> TorBox.accountStatus()
    }

    /** A direct, seekable link for this source. Addon links are already resolved; bare hashes go to your debrid service. */
    private val resolved = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
    private val pending = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<String>>()
    private val warmScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private fun rkey(s: Source, season: Int?, episode: Int?) = "${s.infoHash}|${s.filename}|$season|$episode"

    /** Starts turning the best link into a playable address in the background, so Play doesn't wait for it. */
    fun prewarm(source: Source?, season: Int?, episode: Int?, file: Boolean = true) {
        if (source == null || source.url != null || source.infoHash == null || Prefs.debridKey.isBlank()) return
        val k = rkey(source, season, episode)
        if (resolved[k]?.let { System.currentTimeMillis() - it.first < 30 * 60_000 } == true) return
        pending.computeIfAbsent(k) {
            warmScope.async {
                resolveNow(source, season, episode).also { url ->
                    // Read the start and end of the file now (in the background, not holding up the address), so
                    // the player has what it needs to begin without fetching it then. See [FilePrefetch].
                    if (file) com.reel.tv.player.FilePrefetch.start(url)
                }
            }.also { d -> d.invokeOnCompletion { pending.remove(k) } }
        }
    }

    /** Forgets a link that has stopped working, so the next [resolve] asks for a new one. */
    fun forget(source: Source, season: Int?, episode: Int?) { resolved.remove(rkey(source, season, episode)) }

    suspend fun resolve(source: Source, season: Int?, episode: Int?): String {
        source.url?.let { return it }
        val k = rkey(source, season, episode)
        resolved[k]?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000 }?.let { return it.second }
        pending[k]?.let { d -> runCatching { return d.await() } }
        return resolveNow(source, season, episode)
    }

    private suspend fun resolveNow(source: Source, season: Int?, episode: Int?): String {
        val url = resolveHashed(source, season, episode)
        resolved[rkey(source, season, episode)] = System.currentTimeMillis() to url
        return url
    }

    private suspend fun resolveHashed(source: Source, season: Int?, episode: Int?): String {
        val hash = source.infoHash ?: throw IllegalStateException("Source has no link")
        if (Prefs.debridKey.isBlank()) throw IllegalStateException("Add your ${provider.label} API key in Settings")
        return when (provider) {
            DebridProvider.PREMIUMIZE -> Premiumize.resolveHash(hash, source.filename, season, episode)
            DebridProvider.REALDEBRID -> RealDebrid.resolveHash(hash, source.filename, season, episode)
            DebridProvider.TORBOX -> TorBox.resolveHash(hash, source.filename, season, episode)
        }
    }

    /**
     * Fills in "cached" for bare hashes whose addon didn't say (e.g. DebridStream scraper lists, which aren't set up for a debrid service).
     * Premiumize and TorBox can check in bulk; Real-Debrid no longer offers this, so those stay unknown.
     */
    private val hashInUrl = Regex("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])")

    private const val ASKED_FOR = 10 * 60_000L
    /** Hashes already asked about (or being asked about right now) and when. */
    private val asked = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, kotlinx.coroutines.Deferred<Set<String>?>>>()

    /** Which of these are ready to play; anything asked in the last few minutes isn't asked again. */
    private suspend fun readyOnes(hashes: List<String>): Set<String>? {
        if (provider == DebridProvider.REALDEBRID) return null
        val now = System.currentTimeMillis()
        val who = provider.name + ":"
        val new = hashes.filter { h -> asked[who + h]?.let { now - it.first < ASKED_FOR } != true }
        if (new.isNotEmpty()) {
            if (asked.size > 3_000) asked.clear()
            val which = provider
            val ask = warmScope.async {
                runCatching { if (which == DebridProvider.TORBOX) TorBox.cachedHashes(new) else Premiumize.cachedHashes(new) }.getOrNull()
                    .also { r -> if (r == null) new.forEach { asked.remove(who + it) } }
            }
            new.forEach { asked[who + it] = now to ask }
        }
        val answers = hashes.mapNotNull { asked[who + it]?.second }.distinct().map { it.await() }
        return if (answers.all { it == null }) null else answers.filterNotNull().flatten().toSet()
    }

    /** Asks about a link finder's results the moment they arrive, so the answer is in by the time the search is over. */
    fun precheck(list: List<Source>) { if (list.isNotEmpty()) warmScope.launch { runCatching { markCached(list) } } }

    suspend fun markCached(list: List<Source>): List<Source> {
        // Also re-checks links an addon called "not cached": Torrentio's own [PM download] label is often out of date,
        // so Premiumize itself is asked (its answer wins). The hash is in the link if the addon didn't give it.
        fun hashOf(s: Source) = (s.infoHash ?: s.url?.let { u -> hashInUrl.find(u)?.value })?.lowercase()
        val unknown = list.filter { it.cached != true && (it.url == null && it.infoHash != null || it.cached == false) }
            .mapNotNull { hashOf(it) }.distinct().take(300)
        if (unknown.isEmpty() || Prefs.debridKey.isBlank()) return list
        val hits = readyOnes(unknown) ?: return list
        return list.map { src ->
            val h = hashOf(src)
            when {
                h == null -> src
                src.cached == false && h in hits -> src.copy(cached = true)
                src.url == null && src.infoHash != null && src.cached == null -> src.copy(cached = h in hits)
                else -> src
            }
        }
    }

    /** Picks the right video file in a torrent: by filename hint, then the episode its name says, then (films only) the largest. */
    fun <T> pickFile(files: List<T>, name: (T) -> String, size: (T) -> Long, filename: String?, season: Int?, episode: Int?): T? {
        val videos = files.filter { videoExt.containsMatchIn(name(it)) }.ifEmpty { return null }
        filename?.let { fn -> videos.firstOrNull { name(it).endsWith(fn, ignoreCase = true) }?.let { return it } }
        if (season != null && episode != null) {
            // Can't be told which file it is: no answer, so the next link is used rather than a wrong episode played.
            return EpisodeMatch.pick(videos, name, size, season, episode)
        }
        return videos.maxByOrNull(size)
    }

    fun date(epochSeconds: Long): String = SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(epochSeconds * 1000))
}

// ------------------------------------------------------------------------------------------ Real-Debrid

object RealDebrid {
    private const val API = "https://api.real-debrid.com/rest/1.0"
    private fun auth() = mapOf("Authorization" to "Bearer ${Prefs.realDebridKey}")

    suspend fun accountStatus(): String {
        val o = Http.getJson("$API/user", auth())
        val type = o.optString("type")
        val exp = o.str("expiration")?.take(10)
        return if (type == "premium") "Premium until ${exp ?: "?"} (${o.optString("username")})" else "Connected (not premium)"
    }

    suspend fun resolveHash(hash: String, filename: String?, season: Int?, episode: Int?): String {
        val added = JSONObject(Http.postForm("$API/torrents/addMagnet", mapOf("magnet" to "magnet:?xt=urn:btih:$hash"), auth()))
        val id = added.str("id") ?: throw IllegalStateException(added.str("error") ?: "Real-Debrid refused the torrent")
        try {
            var info = Http.getJson("$API/torrents/info/$id", auth())
            val files = info.optJSONArray("files")?.objects().orEmpty()
            val file = Debrid.pickFile(files, { it.optString("path") }, { it.optLong("bytes") }, filename, season, episode)
                ?: throw IllegalStateException("No video file in this torrent")
            Http.postForm("$API/torrents/selectFiles/$id", mapOf("files" to file.optString("id")), auth())
            // Cached torrents flip to "downloaded" almost instantly.
            for (i in 0 until 6) {
                info = Http.getJson("$API/torrents/info/$id", auth())
                if (info.optString("status") == "downloaded") break
                delay(700)
            }
            if (info.optString("status") != "downloaded") throw IllegalStateException("Not cached on Real-Debrid")
            val link = info.optJSONArray("links")?.optString(0)?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Real-Debrid gave no link")
            val un = JSONObject(Http.postForm("$API/unrestrict/link", mapOf("link" to link), auth()))
            return un.str("download") ?: throw IllegalStateException(un.str("error") ?: "Couldn't unrestrict link")
        } catch (e: Exception) {
            if (e.message?.startsWith("Not cached") == true) runCatching { Http.send("DELETE", "$API/torrents/delete/$id", headers = auth()) }
            throw e
        }
    }
}

// ------------------------------------------------------------------------------------------ TorBox

object TorBox {
    private const val API = "https://api.torbox.app/v1/api"
    private fun auth() = mapOf("Authorization" to "Bearer ${Prefs.torboxKey}")

    private fun data(o: JSONObject): Any? {
        if (!o.optBoolean("success", true)) throw IllegalStateException(o.str("detail") ?: o.str("error") ?: "TorBox error")
        return o.opt("data")
    }

    suspend fun accountStatus(): String {
        val d = data(Http.getJson("$API/user/me", auth())) as? JSONObject ?: return "Connected"
        val plan = when (d.optInt("plan")) { 0 -> "Free"; 1 -> "Essential"; 2 -> "Pro"; 3 -> "Standard"; else -> "Plan ${d.optInt("plan")}" }
        val exp = d.str("premium_expires_at")?.take(10)
        return "$plan" + (exp?.let { " until $it" } ?: "") + (d.str("email")?.let { " ($it)" } ?: "")
    }

    suspend fun cachedHashes(hashes: List<String>): Set<String> {
        val out = HashSet<String>()
        for (chunk in hashes.chunked(80)) {
            val d = data(Http.getJson("$API/torrents/checkcached?hash=${chunk.joinToString(",")}&format=list", auth()))
            if (d is JSONArray) d.objects().forEach { o -> o.str("hash")?.let { out += it.lowercase() } }
            else if (d is JSONObject) d.keys().forEach { out += it.lowercase() }
        }
        return out
    }

    suspend fun resolveHash(hash: String, filename: String?, season: Int?, episode: Int?): String {
        val cached = data(Http.getJson("$API/torrents/checkcached?hash=$hash&format=list", auth()))
        if (cached == null || cached == JSONObject.NULL || (cached is JSONArray && cached.length() == 0)) {
            throw IllegalStateException("Not cached on TorBox")
        }
        val created = data(JSONObject(Http.postMultipart("$API/torrents/createtorrent", mapOf("magnet" to "magnet:?xt=urn:btih:$hash"), auth())))
        val torrentId = (created as? JSONObject)?.optString("torrent_id")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("TorBox didn't add the torrent")
        var files = emptyList<JSONObject>()
        for (i in 0 until 8) {
            val t = data(Http.getJson("$API/torrents/mylist?id=$torrentId&bypass_cache=true", auth())) as? JSONObject
            files = t?.optJSONArray("files")?.objects().orEmpty()
            if (files.isNotEmpty()) break
            delay(700)
        }
        val file = Debrid.pickFile(files, { it.optString("name") }, { it.optLong("size") }, filename, season, episode)
            ?: throw IllegalStateException("No video file in this torrent")
        val token = URLEncoder.encode(Prefs.torboxKey, "UTF-8")
        // Permanent link that redirects to the file; the player follows it.
        return "$API/torrents/requestdl?token=$token&torrent_id=$torrentId&file_id=${file.optString("id")}&redirect=true"
    }
}
