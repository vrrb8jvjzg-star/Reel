package com.reel.tv.data

/** Works out which episode a file is from its name, so a link for a different episode is never played. */
object EpisodeMatch {
    // S01E05, s1 e5, S01E05E06, S01E05-E06, S01E05-06
    private val se = Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]*e(\d{1,3})(?!\d)((?:[ ._-]*e\d{1,3}(?!\d)|-\d{1,2}(?![0-9a-z]))*)""")
    // 1x05
    private val x = Regex("""(?i)(?<![a-z0-9])(\d{1,2})x(?!26[45])(\d{2,3})(?!\d)""")
    private val between = Regex("""(?i)[ ._]*(?:-|–|~|to)[ ._]*""")
    private val num = Regex("""\d+""")
    private val seasonFolder = Regex("""(?i)(?<![a-z0-9])(?:season|series|s)[ ._-]*0*(\d{1,2})(?!\d)""")
    private val sample = Regex("""(?i)(?<![a-z])(sample|trailer|extras?|featurettes?|bonus|deleted|behind the scenes)(?![a-z])""")

    /** Every (season, episode) a name mentions; a double episode or a range counts as all of them. */
    fun named(text: String): Set<Pair<Int, Int>> {
        val out = HashSet<Pair<Int, Int>>()
        // "S02E01-S02E06": everything in between as well.
        se.findAll(text).toList().zipWithNext().forEach { (a, b) ->
            val s = a.groupValues[1].toInt(); val from = a.groupValues[2].toInt(); val to = b.groupValues[2].toInt()
            if (s == b.groupValues[1].toInt() && to in from..(from + 60) && between.matches(text.substring(a.range.last + 1, b.range.first)))
                (from..to).forEach { out += s to it }
        }
        se.findAll(text).forEach { m ->
            val s = m.groupValues[1].toInt()
            val first = m.groupValues[2].toInt()
            val last = num.findAll(m.groupValues[3]).lastOrNull()?.value?.toInt() ?: first
            if (last in first..(first + 60)) (first..last).forEach { out += s to it } else out += s to first
        }
        if (out.isEmpty()) x.findAll(text).forEach { m -> out += m.groupValues[1].toInt() to m.groupValues[2].toInt() }
        return out
    }

    /** True when the link's own name says it's some other episode. The file's name counts before the pack's. */
    fun isOther(filename: String?, title: String, season: Int, episode: Int): Boolean {
        val said = filename?.let { named(it.substringAfterLast('/')) }.orEmpty().ifEmpty { named(title) }
        return said.isNotEmpty() && (season to episode) !in said
    }

    /** The one file in a pack that is this episode, or null if that can't be told: never a guess. */
    fun <T> pick(videos: List<T>, name: (T) -> String, size: (T) -> Long, season: Int, episode: Int): T? {
        fun base(t: T) = name(t).substringAfterLast('/')
        val main = videos.filterNot { sample.containsMatchIn(base(it)) || sample.containsMatchIn(name(it).substringBeforeLast('/', "").substringAfterLast('/')) }.ifEmpty { videos }
        main.filter { (season to episode) in named(base(it)) }.maxByOrNull(size)?.let { return it }
        // Files that name some other episode are out; the rest may be numbered more simply ("05 - Title", "Episode 5").
        val rest = main.filter { named(base(it)).isEmpty() }
        if (main.size == 1) return rest.firstOrNull()
        val simple = Regex("""(?i)(?:^|(?<![a-z0-9])(?:e|ep|episode)[ ._-]*|[ ._]-[ ._])0*$episode(?=[ ._-]|$)""")
        val hits = rest.filter { f ->
            val folder = seasonFolder.findAll(name(f).substringBeforeLast('/', "")).lastOrNull()?.groupValues?.get(1)?.toInt()
            (folder == null || folder == season) && simple.containsMatchIn(base(f).substringBeforeLast('.'))
        }
        return hits.singleOrNull()
    }
}

/** Links you've marked as the wrong episode (or film): never offered for it again. */
object WrongLinks {
    private fun key(t: Title, s: Int?, e: Int?) = "wrong:${t.key}:$s:$e"
    private fun id(s: Source) = "${(s.infoHash ?: s.url ?: "").lowercase()}|${s.filename ?: s.release}"
    fun mark(t: Title, s: Int?, e: Int?, src: Source) {
        val k = key(t, s, e)
        Prefs.storeLookup(k, (Prefs.lookup(k).orEmpty().split('\n').filter { it.isNotBlank() } + id(src)).distinct().takeLast(30).joinToString("\n"))
    }
    fun filter(t: Title, s: Int?, e: Int?, l: List<Source>): List<Source> {
        val bad = Prefs.lookup(key(t, s, e))?.split('\n')?.toSet() ?: return l
        return l.filterNot { id(it) in bad }
    }
}
