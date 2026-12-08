package com.reel.tv.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Link finders built into Reel (the same four that DebridStream's "LightningFast" list uses).
 * They live in the app, so they only change when Reel updates — you'll see it in the release notes.
 * Each returns torrents for an IMDb id; Reel then asks your debrid service which are cached.
 */
object Scrapers {
    data class Scraper(val id: String, val name: String, val about: String, val template: String)

    val builtIn = listOf(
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
