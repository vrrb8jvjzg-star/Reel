package com.reel.tv.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.net.URI

/**
 * Stremio addon protocol: GET {base}/stream/{movie|series}/{imdb[:s:e]}.json
 * Works with any addon you've configured for Premiumize (the same URL DebridStream uses).
 */
object Addons {
    private const val SUBS_ADDON = "https://opensubtitles-v3.strem.io"

    private fun id(imdb: String, s: Int?, e: Int?) = if (s != null && e != null) "$imdb:$s:$e" else imdb

    /** Link finders carry on here after the search has been answered, so what the slow ones find isn't lost. */
    private val finders = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** [onLate] is given the full list if some finders were still looking when this returned. */
    suspend fun streams(type: MediaType, imdb: String, s: Int?, e: Int?, onLate: (suspend (List<Source>) -> Unit)? = null): List<Source> = coroutineScope {
        // Each line is either a Stremio addon or a DebridStream-style scraper list (a .json file of addon endpoints).
        val builtIn = Scrapers.active.map { it.name to Scrapers.endpoint(it, type.stremio, id(imdb, s, e)) }
        val endpoints = builtIn + Prefs.addonList.flatMap { line ->
            if (isScraperList(line)) runCatching { scraperEndpoints(line, imdb, s, e) }.getOrDefault(emptyList())
            else listOf(addonHost(line) to "$line/stream/${type.stremio}/${id(imdb, s, e)}.json")
        }
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        // Each finder's answer is judged once, as it comes in.
        val best = java.util.concurrent.atomic.AtomicBoolean(false)
        val some = java.util.concurrent.atomic.AtomicBoolean(false)
        val plenty = java.util.concurrent.atomic.AtomicInteger(0)
        val answers = java.util.concurrent.CopyOnWriteArrayList<List<Source>>()
        fun judge(l: List<Source>) {
            answers += l // in hand before anything below can end the search
            val fits = l.count { Ranker.visible(it) }
            if (fits > 0) some.set(true)
            if (l.any { Ranker.ideal(it) }) best.set(true)
            if (fits >= 8) plenty.incrementAndGet()
        }
        val jobs = endpoints.map { (name, url) ->
            finders.async {
                runCatching { fetch(url, name) }
                    .onSuccess { Scrapers.report(name, it.size, null); Debrid.precheck(it); judge(it) }
                    .onFailure { failed.set(true); Scrapers.report(name, 0, it.message ?: "failed") }
                    .getOrDefault(emptyList())
            }
        }
        // Every finder answered lately and none had one: there's nothing to hold on for.
        val bestKey = "nobest:$imdb:$s:$e"
        val noBest = (Prefs.lookup(bestKey)?.toLongOrNull() ?: 0L) > System.currentTimeMillis()
        fun remember(all: List<Source>) {
            if (failed.get() || all.none { Ranker.visible(it) }) return
            if (all.none { Ranker.ideal(it) }) Prefs.storeLookup(bestKey, (System.currentTimeMillis() + 12 * 3600_000L).toString())
        }
        // When to stop: at 1.2s if a link at your best allowed quality is in. If two finders with plenty of links have
        // both answered and neither has one, it almost certainly doesn't exist: stop at 2.2s. Otherwise at 3.2s with
        // whatever matches your filters; only if there's nothing at all does it go on waiting for a first link.
        val began = android.os.SystemClock.elapsedRealtime()
        while (jobs.any { !it.isCompleted }) {
            val t = android.os.SystemClock.elapsedRealtime() - began
            if (t >= 1_200 && best.get()) break
            if (t >= (if (noBest) 1_600 else 2_200) && plenty.get() >= 2) break
            if (t >= (if (noBest) 2_000 else 3_200) && some.get()) break
            if (t >= 9_000) break
            kotlinx.coroutines.delay(40)
        }
        fun tidy(l: List<Source>) = l.filterNot { looksLikeTrailer(it, type) }.distinctBy { it.url ?: "${it.infoHash?.lowercase()}:${it.fileIdx}" }
        val complete = jobs.all { it.isCompleted }
        val got = tidy(answers.flatten())
        if (complete) remember(got)
        if (!complete) {
            if (onLate == null) jobs.forEach { it.cancel() }
            else finders.launch { val all = tidy(jobs.awaitAll().flatten()); remember(all); if (all.size > got.size) runCatching { onLate(all) } }
        }
        got
    }

    /**
     * New releases often only have trailers (or fakes) posing as the film: YouTube links, files named trailer/
     * teaser/sample, or "films" far too small to be one. Those are never offered (Play used to start a trailer).
     */
    // "_" counts as a separator too (HungerGamesSOTR_TLR-1_...).
    private val trailerWords = Regex("""(?i)(?<![a-z0-9])(trailer|teaser|tlr|sample|promo|featurette)(?![a-z])""")
    private fun looksLikeTrailer(s: Source, type: MediaType): Boolean {
        val u = s.url?.lowercase() ?: ""
        if ("youtube.com" in u || "youtu.be" in u || "googlevideo.com" in u) return true
        if (trailerWords.containsMatchIn("${s.name}\n${s.title}\n${s.filename ?: ""}")) return true
        if (type == MediaType.MOVIE && s.sizeBytes in 1 until 300L * 1024 * 1024) return true
        // Far too small for its quality and the film's length (a "4K" film of 1.1 GB is a trailer or a fake).
        val mins = Ranker.runtimeMin
        if (type == MediaType.MOVIE && mins >= 60 && s.sizeBytes > 0) {
            val gbPerHour = s.sizeBytes / 1e9 / (mins / 60.0)
            val floor = when { s.resolution >= 2160 -> 1.5; s.resolution >= 1080 -> 0.5; s.resolution >= 720 -> 0.25; else -> 0.0 }
            if (gbPerHour < floor) return true
        }
        return false
    }

    private fun addonHost(base: String) = runCatching { URI(base).host ?: base }.getOrDefault(base)
        .removePrefix("www.").substringBefore('.')

    // ---- DebridStream scraper lists, e.g. .../codebutter-bit/scraper/.../LightningFast.json:
    // [{ "name": "Torrentio", "type": "json_imdb", "searchPattern": {"movie": "movie/%imdbId", "tv": "series/%imdbId:%season:%episode"},
    //    "url": "https://torrentio.strem.fun/sort=qualitysize/stream/%searchPattern.json" }, ...]

    fun isScraperList(line: String) = line.endsWith(".json", ignoreCase = true) && !line.endsWith("manifest.json", ignoreCase = true)

    private val listCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, org.json.JSONArray>>()

    private suspend fun scraperEndpoints(listUrl: String, imdb: String, s: Int?, e: Int?): List<Pair<String, String>> {
        val now = System.currentTimeMillis()
        val arr = listCache[listUrl]?.takeIf { now - it.first < 3600_000 }?.second
            ?: org.json.JSONArray(Http.get(listUrl, timeoutMs = 15_000)).also { listCache[listUrl] = now to it }
        val tv = s != null && e != null
        return arr.objects().mapNotNull { o ->
            val url = o.str("url") ?: return@mapNotNull null
            val type = o.optString("type")
            if (type.isNotBlank() && !type.startsWith("json")) return@mapNotNull null
            val pattern = o.optJSONObject("searchPattern")?.str(if (tv) "tv" else "movie")
                ?: if (tv) "series/%imdbId:%season:%episode" else "movie/%imdbId"
            val filled = url.replace("%searchPattern", pattern)
                .replace("%imdbId", imdb)
                .replace("%season", (s ?: 0).toString())
                .replace("%episode", (e ?: 0).toString())
            (o.str("name") ?: addonHost(url)) to filled
        }
    }

    private suspend fun fetch(url: String, addonName: String): List<Source> {
        val json = Http.getJson(url, timeoutMs = 25_000)
        return json.optJSONArray("streams")?.objects().orEmpty().mapNotNull { st ->
            val url = st.str("url")
            val hash = st.str("infoHash")
            if (url == null && hash == null) return@mapNotNull null
            val name = st.str("name") ?: addonName
            val title = st.str("title") ?: st.str("description") ?: ""
            val hints = st.optJSONObject("behaviorHints")
            val filename = hints?.str("filename")
            val text = "$name\n$title\n${filename ?: ""}"
            val parsed = SourceParser.parse(text)
            Source(
                addon = addonName,
                name = name,
                title = title,
                url = url,
                infoHash = hash,
                fileIdx = if (st.has("fileIdx") && !st.isNull("fileIdx")) st.optInt("fileIdx") else null,
                filename = filename,
                bingeGroup = hints?.str("bingeGroup"),
                sizeBytes = hints?.optLong("videoSize")?.takeIf { it > 0 } ?: parsed.size,
                resolution = parsed.resolution,
                tags = parsed.tags,
                cached = parsed.cached,
            )
        }
    }

    private val forcedName = Regex("""(?i)(?<!rein)(?<!en)forced|foreign[ ._-]*(?:parts?|only|lines?|dialog)|non[ ._-]*english[ ._-]*(?:parts?|only|lines?|dialog)""")
    private val episodeName = Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]?e(\d{1,3})(?!\d)|(?<![a-z0-9])(\d{1,2})x(\d{2,3})(?!\d)""")

    /** Its name says another episode: the list has files put under the wrong one. */
    internal fun otherEpisode(name: String, s: Int?, e: Int?): Boolean {
        if (s == null || e == null) return false
        val m = episodeName.find(name)?.groupValues ?: return false
        val season = (m[1].ifEmpty { m[3] }).toIntOrNull() ?: return false
        val episode = (m[2].ifEmpty { m[4] }).toIntOrNull() ?: return false
        return season != s || episode != e
    }
    internal fun saysForced(name: String) = forcedName.containsMatchIn(name)

    /** With a file fingerprint (OpenSubtitles hash + size), subtitles made for that exact copy come first. */
    suspend fun subtitles(type: MediaType, imdb: String, s: Int?, e: Int?, hash: String? = null, size: Long = 0): List<Sub> {
        val extra = if (hash != null && size > 0) "/videoHash=$hash&videoSize=$size" else ""
        val json = Http.getJson("$SUBS_ADDON/subtitles/${type.stremio}/${id(imdb, s, e)}$extra.json", timeoutMs = 8_000)
        val all = json.optJSONArray("subtitles")?.objects().orEmpty().mapNotNull { o ->
            val url = o.str("url") ?: return@mapNotNull null
            val file = o.optString("subtitleFileName"); val release = o.optString("movieReleaseName")
            if (otherEpisode(file, s, e)) return@mapNotNull null
            Sub(url, o.optString("lang"), forced = saysForced(file) || saysForced(release),
                name = "$file $release".trim(), exact = hash != null && o.optString("m").let { it.isNotEmpty() && it != "i" })
        }
        // "Forced" in most of the names is the film's own title, not what's in the files.
        return if (all.size >= 4 && all.count { it.forced } * 2 > all.size) all.map { it.copy(forced = false) } else all
    }
}

/** Pulls quality, size and cache status out of the free-text names addons return. */
object SourceParser {
    data class Parsed(val resolution: Int, val tags: List<String>, val size: Long, val cached: Boolean?)

    private val sizeRe = Regex("""(\d+(?:[.,]\d+)?)\s*(TB|GB|MB)""", RegexOption.IGNORE_CASE)

    /** Each pattern is made once: making all of these again for every link was wasted work on a slow TV. */
    private val made = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private fun rx(p: String): Regex = made[p] ?: Regex(p).also { made[p] = it }

    fun parse(raw: String): Parsed {
        val t = raw.uppercase()
        val res = when {
            rx("""2160P|\b4K\b|\bUHD\b""").containsMatchIn(t) -> 2160
            "1440P" in t -> 1440
            "1080P" in t || "FHD" in t -> 1080
            "720P" in t -> 720
            "480P" in t || "576P" in t || "SD" in t.split(rx("\\W+")) -> 480
            else -> 0
        }
        val tags = mutableListOf<String>()
        val words = t.split(rx("[^A-Z0-9+]+")).toSet()
        if ("REMUX" in t) tags += "REMUX"
        if (rx("""\bDV\b|DOLBY.?VISION|\bDOVI\b""").containsMatchIn(t)) tags += "DV"
        if ("HDR10+" in t || "HDR10PLUS" in t) tags += "HDR10+"
        else if ("HDR" in words || "HDR10" in words) tags += "HDR"
        if ("ATMOS" in t) tags += "ATMOS"
        if ("TRUEHD" in t) tags += "TRUEHD"
        if (rx("""DTS.?HD|DTS.?X\b""").containsMatchIn(t)) tags += "DTS-HD"
        if (rx("""\bDDP|DD\+|EAC3|E-AC-3""").containsMatchIn(t)) tags += "DD+"
        else if (rx("""\bDD5|\bAC3\b|\bDD\b|DOLBY DIGITAL""").containsMatchIn(t)) tags += "DD"
        if (rx("""\b7[ .]1\b""").containsMatchIn(t)) tags += "7.1"
        else if (rx("""\b5[ .]1\b""").containsMatchIn(t)) tags += "5.1"
        if (rx("""\b(2[ .]0|STEREO|AAC2)\b""").containsMatchIn(t)) tags += "STEREO"
        if ("BLURAY" in t || "BLU-RAY" in t || "BDRIP" in t) tags += "BLURAY"
        if (rx("""WEB.?DL|WEBRIP|\bWEB\b""").containsMatchIn(t)) tags += "WEB"
        if (rx("""\bCAM\b|HDCAM|\bTS\b|TELESYNC|\bSCR\b|SCREENER|HDTS|TELECINE|\bHDTC\b|\bTC\b|\bMD\b|LINE.?AUDIO|CAMRIP""").containsMatchIn(t)) tags += "CAM"
        if (rx("""\bHEVC\b|X265|H\.?265""").containsMatchIn(t)) tags += "HEVC"
        if (rx("""\bAV1\b""").containsMatchIn(t)) tags += "AV1"
        if (rx("""(DV|DOVI|DOLBY.?VISION).{0,6}P(ROFILE)?[ .]?5\b""").containsMatchIn(t)) tags += "DV-P5"
        if (rx("""(DV|DOVI|DOLBY.?VISION).{0,6}P(ROFILE)?[ .]?7\b""").containsMatchIn(t)) tags += "DV-P7"
        if (rx("""UPSCAL|\bAI\b""").containsMatchIn(t)) tags += "UPSCALE"
        if (rx("""\b3D\b|\bHSBS\b|\bHOU\b""").containsMatchIn(t)) tags += "3D"
        if (rx("""\bDTS\b""").containsMatchIn(t) && !rx("""DTS.?HD|DTS.?X\b""").containsMatchIn(t)) tags += "DTS"
        // Languages, from words and Torrentio-style flags.
        val langs = linkedSetOf<String>()
        if (rx("""\bMULTI\b|\bDUAL\b""").containsMatchIn(t)) langs += "multi"
        if (rx("""\bENG\b|ENGLISH""").containsMatchIn(t) || "🇬🇧" in raw || "🇺🇸" in raw) langs += "en"
        if (rx("""\bITA\b|ITALIAN""").containsMatchIn(t) || "🇮🇹" in raw) langs += "it"
        if (rx("""\bFRE\b|FRENCH|TRUEFRENCH|\bVFF\b|\bVF2?\b""").containsMatchIn(t) || "🇫🇷" in raw) langs += "fr"
        if (rx("""\bGER\b|GERMAN""").containsMatchIn(t) || "🇩🇪" in raw) langs += "de"
        if (rx("""\bSPA\b|SPANISH|LATINO|\bESP\b|CASTELLANO""").containsMatchIn(t) || "🇪🇸" in raw || "🇲🇽" in raw) langs += "es"
        if (rx("""\bRUS\b|RUSSIAN""").containsMatchIn(t) || "🇷🇺" in raw) langs += "ru"
        if (rx("""\bHIN\b|HINDI""").containsMatchIn(t) || "🇮🇳" in raw) langs += "hi"
        if (rx("""\bPOR\b|PORTUGUESE""").containsMatchIn(t) || "🇵🇹" in raw || "🇧🇷" in raw) langs += "pt"
        langs.forEach { tags += "L:$it" }

        val size = sizeRe.findAll(t).map { m ->
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
            when (m.groupValues[2]) { "TB" -> n * 1e12; "GB" -> n * 1e9; else -> n * 1e6 }.toLong()
        }.maxOrNull() ?: 0L

        // Torrentio-style: "[PM+]" = cached on Premiumize, "[PM download]" = not cached. Others use ⚡.
        // Torrentio-style: "[PM+]" / "[RD+]" / "[TB+]" = cached, "[RD download]" = not cached. Others use ⚡ / ⏳.
        val cached = when {
            rx("""\[(PM|RD|TB|AD|DL|ED|OC)\+]|\[(PM|RD|TB) ?⚡]|⚡""").containsMatchIn(raw) -> true
            rx("""\[(PM|RD|TB|AD|DL|ED|OC) DOWNLOAD]|DOWNLOAD]|⏳""").containsMatchIn(t) -> false
            else -> null
        }
        return Parsed(res, tags, size, cached)
    }
}
