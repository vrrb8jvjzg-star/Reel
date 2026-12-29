package com.reel.tv.data

/**
 * Which downloaded subtitles were made for the copy that's playing. A Blu-ray, a web release and a TV recording of the
 * same episode start at different moments, so a file made for another one is early or late all the way through.
 */
object SubRank {
    private val split = Regex("[^a-z0-9]+")
    private fun tokens(s: String) = s.lowercase().removeSuffix(".srt").split(split).filter { it.isNotEmpty() }.toSet()

    /** Where a copy came from: web, disc or TV. */
    private fun kind(t: Set<String>, s: String): String? {
        val l = s.lowercase()
        return when {
            Regex("""web[-. ]?(dl|rip)?\b""").containsMatchIn(l) || t.any { it in services } -> "web"
            Regex("""blu[-. ]?ray|\bb[dr][-. ]?(rip|remux)|\bremux\b|\buhd\b""").containsMatchIn(l) -> "disc"
            "dvdrip" in t || "dvd" in t -> "dvd"
            Regex("""\ba?hdtv(rip)?\b|\bpdtv\b""").containsMatchIn(l) -> "tv"
            else -> null
        }
    }
    private val services = setOf("amzn", "nf", "dsnp", "hmax", "atvp", "pcok", "pmtp", "hulu", "stan", "itunes", "mgmp", "sho", "starz", "max", "now", "ip", "crav")
        .minus(setOf("max", "now", "ip")) // everyday words
    private val editions = listOf("extended", "unrated", "theatrical", "directors", "remastered", "imax", "uncut", "final")

    /** The team that made the copy: what comes after the last hyphen. */
    private fun team(s: String): String? {
        val base = s.substringAfterLast('/').replace(Regex("""(?i)\.(mkv|mp4|avi|srt|ts|m4v)$"""), "").trim()
        return Regex("""^\s?([A-Za-z0-9]{2,})""").find(base.substringAfterLast('-', ""))?.groupValues?.get(1)?.lowercase()
            ?.takeIf { it !in setOf("dl", "rip", "ray", "hd", "hi", "sdh", "eng", "en", "atmos", "264", "265") }
    }

    fun score(sub: Sub, playing: String): Int {
        if (sub.exact) return 1_000
        val name = sub.name
        if (name.isBlank() || playing.isBlank()) return 0
        val st = tokens(name); val pt = tokens(playing)
        var n = 0
        team(playing)?.let { if (it in st) n += 60 }
        val a = kind(st, name); val b = kind(pt, playing)
        if (a != null && b != null) n += if (a == b) 100 else -60
        val sa = st.intersect(services); val sb = pt.intersect(services)
        if (sa.isNotEmpty() && sb.isNotEmpty()) n += if (sa.intersect(sb).isNotEmpty()) 40 else -10
        for (e in editions) if ((e in st) != (e in pt)) n -= if (e in pt || e != "final") 40 else 0
        // Half of an episode released in two parts.
        val part = Regex("""(?i)\bpart[. _-]?(\d)\b""")
        if (part.containsMatchIn(name) && !part.containsMatchIn(playing)) n -= 400
        return n
    }

    /** Best match first; otherwise in the order they came. */
    fun order(subs: List<Sub>, playing: String): List<Sub> = subs.sortedByDescending { score(it, playing) }
}
