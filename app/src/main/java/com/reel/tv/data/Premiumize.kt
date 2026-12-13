package com.reel.tv.data

import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Direct calls to your Premiumize account (https://www.premiumize.me/api). */
object Premiumize {
    private const val API = "https://www.premiumize.me/api"

    private fun auth(): Map<String, String> {
        val key = Prefs.premiumizeKey
        if (key.isBlank()) throw IllegalStateException("Add your Premiumize API key in Settings")
        return mapOf("Authorization" to "Bearer $key")
    }

    private fun check(o: JSONObject): JSONObject {
        if (o.optString("status") != "success") throw IllegalStateException(o.str("message") ?: "Premiumize error")
        return o
    }

    /** Human-readable account status for the Settings screen. */
    suspend fun accountStatus(): String {
        val o = check(Http.getJson("$API/account/info?apikey=${java.net.URLEncoder.encode(Prefs.premiumizeKey, "UTF-8")}", auth()))
        val until = o.optLong("premium_until")
        return if (until > 0) {
            "Premium until " + SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(until * 1000))
        } else "Account connected (not premium)"
    }

    /** Which of these hashes are already cached on Premiumize (so they play instantly). */
    suspend fun cachedHashes(hashes: List<String>): Set<String> = kotlinx.coroutines.coroutineScope {
        // All chunks at once (one after another was too slow for the time the link search allows).
        hashes.chunked(100).map { chunk ->
            async {
                runCatching {
                    val q = chunk.joinToString("&") { "items[]=$it" }
                    val o = check(Http.getJson("$API/cache/check?apikey=${java.net.URLEncoder.encode(Prefs.premiumizeKey, "UTF-8")}&$q", auth()))
                    val r = o.optJSONArray("response") ?: return@runCatching emptyList<String>()
                    chunk.filterIndexed { i, _ -> r.optBoolean(i) }.map { it.lowercase() }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten().toSet()
    }

    suspend fun resolveHash(hash: String, filename: String?, season: Int?, episode: Int?): String {
        val o = check(JSONObject(Http.postForm("$API/transfer/directdl", mapOf("src" to "magnet:?xt=urn:btih:$hash", "apikey" to Prefs.premiumizeKey), auth())))
        val files = o.optJSONArray("content")?.objects().orEmpty().filter { it.str("link") != null }
        val file = Debrid.pickFile(files, { it.optString("path") }, { it.optLong("size") }, filename, season, episode)
            ?: throw IllegalStateException("Not cached on Premiumize")
        return file.getString("link")
    }
}
