package com.reel.tv.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Link finders built into Reel (the same four that DebridStream's "LightningFast" list uses).
 * They live in the app, so they only change when Reel updates — you'll see it in the release notes.
 * Each returns torrents for an IMDb id; Reel then asks your debrid service which are cached.
 */
object Scrapers {
    data class Scraper(val id: String, val name: String, val about: String, val template: String)

    /** Used only if the bundled list is missing or broken. */
    private val fallback = listOf(
        Scraper(
            "torrentio", "Torrentio", "The biggest index · sorted by quality and size",
            "https://torrentio.strem.fun/sort=qualitysize/stream/%s.json",
        ),
        Scraper(
            "mediafusion", "MediaFusion", "Large index, good for TV packs",
            "https://mediafusionfortheweebs.midnightignite.me/D-JPpZFd2i8K8NFjTEDOFoYYZKfxv0RyIaBXdhVYa9m-ekkXhqkWB4WsahDS15AFA86fjwu7H2tB1wkkRpE-e17SJIhlmj_HX2-sPV0lC_2hg8XDANf_u4AHq1O-VS-C9ViZJWdm8dTGd4nsrFAVm0IjkAC2-M6YGZ2GPbG7nvklg/stream/%s.json",
        ),
        Scraper(
            "meteor", "Meteor", "Fast, English first, no 480p",
            "https://meteorfortheweebs.midnightignite.me/eyJjYWNoZWRPbmx5Ijp0cnVlLCJza2lwUmVsZWFzZUZpbHRlciI6dHJ1ZSwicmVtb3ZlVHJhc2giOmZhbHNlLCJyZW1vdmVTYW1wbGVzIjpmYWxzZSwiYWxsb3dBZHVsdCI6ZmFsc2UsImV4Y2x1ZGUzRCI6ZmFsc2UsImVuYWJsZVNlYURleCI6ZmFsc2UsInNob3dZb3VyTWVkaWEiOmZhbHNlLCJ5b3VyTWVkaWFMZWdhY3lNb2RlIjpmYWxzZSwibWluU2VlZGVycyI6MCwibWF4UmVzdWx0cyI6MCwibWF4UGVyUmVzb2x1dGlvbiI6MCwicmVzb2x1dGlvbnMiOltdLCJleGNsdWRlZFJlc29sdXRpb25zIjpbIjQ4MHAiXSwicHJlZmVycmVkTGFuZ3MiOlsiZW4iLCJtdWx0aSJdLCJsYW5ndWFnZXMiOltdLCJleGNsdWRlZExhbmdzIjpbInJ1Il0sInJlc3VsdEZvcm1hdCI6WyJ0aXRsZSIsInF1YWxpdHkiLCJzaXplIiwiYXVkaW8iXSwibGFuZ3VhZ2VGb3JtYXQiOiJmbGFncyIsInNvcnRPcmRlciI6WyJ5b3VybWVkaWEiLCJjYWNoZWQiLCJyZXNvbHV0aW9uIiwicXVhbGl0eSIsInNjb3JlIiwiaGRyIiwic2VhZGV4IiwibGFuZ3VhZ2UiLCJjb2RlYyIsInNpemUiLCJzZWVkZXJzIiwicGFjayJdLCJhbGxvd1AyUCI6dHJ1ZSwiZXhjbHVkZWRTb3VyY2VzIjpbXX0/stream/%s.json",
        ),
        Scraper(
            "stremthru", "StremThru", "Extra torrent sites (adult content filtered out)",
            "https://stremthru.13377001.xyz/stremio/torz/eyJpbmRleGVycyI6bnVsbCwic3RvcmVzIjpbeyJjIjoicDJwIiwidCI6IiJ9XSwiZmlsdGVyIjoiR3JvdXAgIT0gXCJYWFhcIiJ9/stream/%s.json",
        ),
    )

    private val about = mapOf(
        "torrentio" to "The biggest index · sorted by quality and size",
        "mediafusion" to "Large index, good for TV packs",
        "meteor" to "Fast, English first, no 480p",
        "stremthru" to "Extra torrent sites (adult content filtered out)",
    )

    /**
     * The finders Reel searches: a copy of DebridStream's LightningFast list bundled in the app (assets/lightningfast.json).
     * A daily GitHub job compares it with the original and, if it changed, builds a new Reel version, so you get an update prompt.
     */
    var builtIn: List<Scraper> = fallback
        private set

    fun init(ctx: android.content.Context) {
        builtIn = runCatching {
            val arr = org.json.JSONArray(ctx.assets.open("lightningfast.json").bufferedReader().use { it.readText() })
            arr.objects().mapNotNull { o ->
                val name = o.str("name") ?: return@mapNotNull null
                val url = o.str("url") ?: return@mapNotNull null
                if (!url.contains("%searchPattern")) return@mapNotNull null
                val id = name.lowercase().replace(Regex("[^a-z0-9]"), "")
                Scraper(id, name, about[id] ?: "From the LightningFast list", url.replace("%searchPattern", "%s"))
            }.distinctBy { it.id }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: fallback
    }

    fun enabled(id: String) = id !in Prefs.disabledScrapers

    fun setEnabled(id: String, on: Boolean) {
        Prefs.disabledScrapers = if (on) Prefs.disabledScrapers - id else Prefs.disabledScrapers + id
    }

    val active get() = builtIn.filter { enabled(it.id) }

    /** "movie/tt123" or "series/tt123:1:2", the part each scraper URL needs. */
    fun endpoint(sc: Scraper, type: String, id: String) = sc.template.replace("%s", "$type/$id")

    // ---- how each finder did last time, for Settings
    data class Health(val at: Long, val count: Int, val error: String?)
    val health = ConcurrentHashMap<String, Health>()

    fun report(name: String, count: Int, error: String?) { health[name] = Health(System.currentTimeMillis(), count, error) }
}
