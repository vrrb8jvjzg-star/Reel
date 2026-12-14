package com.reel.tv.data.live

import com.reel.tv.data.Http
import com.reel.tv.data.objects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Channel logo search for the channel editor (like UHF's thumbnail search).
 * Uses the open tv-logo/tv-logos collection on GitHub (thousands of channels by country), cached for a week,
 * plus the logos your other playlists already use for similarly named channels.
 */
object Logos {
    private const val REPO = "tv-logo/tv-logos"
    private const val MAX_AGE = 7 * 24 * 3600_000L

    private var dir: File? = null
    @Volatile private var paths: List<String>? = null

    fun init(filesDir: File) { dir = filesDir }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("""\b(hd|fhd|uhd|4k|sd|uk|tv|hevc|h265|h264|50fps|60fps|raw|backup|vip|plus|hdr|\d{3,4}p)\b"""), " ")
        .replace(Regex("\\s+"), " ").trim()

    private val bestCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * A sharp logo for a channel: the matching one from the logo collection when the names match exactly
     * (e.g. "UK: SKY SPORTS RACING HD" → sky-sports-racing-uk.png), otherwise the provider's own.
     * Your own edited logo always wins.
     */
    suspend fun best(ch: Channel): String? {
        if (LiveStore.editFor(ch.key).logo != null) return ch.logo
        bestCache[ch.key]?.let { return it.ifEmpty { ch.logo } }
        val name = ch.providerName.substringAfterLast(':').substringAfterLast('|').trim()
        val words = norm(name).split(' ').filter { it.isNotBlank() }.toSet()
        if (words.isEmpty()) return ch.logo
        val all = runCatching { named() }.getOrDefault(emptyList())
        val hit = withContext(Dispatchers.Default) { all.asSequence()
            .filter { (_, file) -> file.split(' ').filter { it.isNotBlank() }.toSet() == words }
            .map { it.first }
            .sortedWith(compareBy({ !it.contains("united-kingdom") }, { it.length }))
            .firstOrNull() }
        val url = hit?.let { url(it) }
        bestCache[ch.key] = url ?: ""
        return url ?: ch.logo
    }

    private suspend fun index(): List<String> = withContext(Dispatchers.IO) {
        paths?.let { return@withContext it }
        val f = dir?.let { File(it, "logos.txt") }
        if (f != null && f.exists() && System.currentTimeMillis() - f.lastModified() < MAX_AGE) {
            return@withContext f.readLines().also { paths = it }
        }
        val list = runCatching {
            val body = listOf("main", "master").firstNotNullOfOrNull { branch ->
                runCatching { Http.get("https://api.github.com/repos/$REPO/git/trees/$branch?recursive=1") }.getOrNull()
            } ?: error("no index")
            JSONObject(body).getJSONArray("tree").objects()
                .map { it.optString("path") }
                .filter { it.endsWith(".png", true) || it.endsWith(".svg", true) || it.endsWith(".jpg", true) }
                .filterNot { it.endsWith(".svg", true) } // Coil needs an extra decoder for SVG
        }.getOrElse { f?.takeIf { it.exists() }?.readLines() ?: emptyList() }
        if (list.isNotEmpty()) runCatching { f?.writeText(list.joinToString("\n")) }
        paths = list
        list
    }

    private fun url(path: String) =
        "https://raw.githubusercontent.com/$REPO/main/" + path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    /**
     * Results for a name or search term. A pasted http(s) link is returned as-is.
     * UK logos come first, then the rest.
     */
    /** File names already tidied for matching (worked out once, not on every search). */
    @Volatile private var names: List<Pair<String, String>>? = null

    private suspend fun named(): List<Pair<String, String>> {
        names?.let { return it }
        return index().map { p -> p to norm(p.substringAfterLast('/').substringBeforeLast('.').replace('-', ' ')) }.also { names = it }
    }

    // All of the matching runs off the main thread: done on it, a search over the whole collection froze the TV
    // (the app closed while Edit Channel was open).
    suspend fun search(term: String, channels: List<Channel>): List<String> = withContext(Dispatchers.Default) { searchNow(term, channels) }

    private suspend fun searchNow(term: String, channels: List<Channel>): List<String> {
        val t = term.trim()
        if (t.startsWith("http://") || t.startsWith("https://")) return listOf(t)
        val words = norm(t).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()

        // Logos your playlists already use for channels with the same words in the name.
        val fromPlaylists = channels.asSequence()
            .filter { c -> c.logo != null && norm(c.providerName).let { n -> words.all { it in n } } }
            .mapNotNull { it.logo }.distinct().take(6).toList()

        val fromRepo = named().asSequence()
            .filter { (_, name) -> words.all { it in name } }
            .map { it.first }
            .sortedWith(compareBy({ !it.contains("united-kingdom") }, { it.length }))
            .take(18)
            .map { url(it) }
            .toList()
        return (fromPlaylists + fromRepo).distinct()
    }
}
