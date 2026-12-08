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

    private fun norm(s: String) = s.lowercase().replace(Regex("""\b(hd|fhd|uhd|4k|sd|uk|tv)\b"""), " ")
        .replace(Regex("[^a-z0-9 ]"), " ").trim()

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
    suspend fun search(term: String, channels: List<Channel>): List<String> {
        val t = term.trim()
        if (t.startsWith("http://") || t.startsWith("https://")) return listOf(t)
        val words = norm(t).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()

        // Logos your playlists already use for channels with the same words in the name.
        val fromPlaylists = channels.asSequence()
            .filter { c -> c.logo != null && norm(c.providerName).let { n -> words.all { it in n } } }
            .mapNotNull { it.logo }.distinct().take(6).toList()

        val fromRepo = index().asSequence()
            .filter { p -> val name = norm(p.substringAfterLast('/').substringBeforeLast('.').replace('-', ' ')); words.all { it in name } }
            .sortedWith(compareBy({ !it.contains("united-kingdom") }, { it.length }))
            .take(18)
            .map { url(it) }
            .toList()
        return (fromPlaylists + fromRepo).distinct()
    }
}
