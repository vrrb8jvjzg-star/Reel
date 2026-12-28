package com.reel.tv.data

/**
 * Picks the foreign-language lines out of ordinary full English subtitles. Those made for the hard of hearing say when
 * another language is being spoken ("[in Swedish] Where is he?"), so only those lines, and any that follow straight
 * on, are shown.
 */
object ForeignParts {
    private const val LANGS = "afrikaans|albanian|amharic|arabic|armenian|asl|sign language|azerbaijani|basque|belarusian|bengali|bosnian|" +
        "bulgarian|burmese|cantonese|catalan|cherokee|chinese|croatian|czech|danish|dari|dothraki|dutch|elvish|estonian|farsi|filipino|" +
        "finnish|flemish|french|gaelic|georgian|german|greek|gujarati|hausa|hawaiian|hebrew|high valyrian|hindi|hungarian|icelandic|igbo|" +
        "indonesian|irish|italian|japanese|kazakh|khmer|klingon|korean|kurdish|lakota|latin|latvian|lithuanian|macedonian|malay|mandarin|" +
        "maori|mongolian|navajo|nepali|norwegian|pashto|persian|polish|portuguese|punjabi|quechua|romani|romanian|russian|scottish gaelic|" +
        "serbian|serbo-croatian|sicilian|slovak|slovenian|somali|spanish|swahili|swedish|tagalog|tamil|telugu|thai|tibetan|turkish|" +
        "ukrainian|urdu|uzbek|valyrian|vietnamese|welsh|xhosa|yiddish|yoruba|zulu|foreign language|foreign tongue|native language|" +
        "other language|alien language"
    private val foreign = Regex("""(?i)[\[(][^\])]*\b(?:$LANGS)\b[^\])]*[\])]""")
    /** "[French music playing]", "[German accent]": a language is named but nobody's speaking it. */
    private val notSpeech = Regex("""(?i)\b(accent|music|song|singing|sings|radio|anthem|opera|playing)\b""")
    private fun isForeign(text: String) = foreign.findAll(text).any { !notSpeech.containsMatchIn(it.value) }
    private val english = Regex("""(?i)[\[(][^\])]*\b(?:in|speaking|speaks|continues in|resumes)\s+english\b[^\])]*[\])]""")
    private val anyTag = Regex("""[\[(][^\])]*[\])]""")
    private val speaker = Regex("""(?m)^(-?\s*)[A-Z][A-Z0-9 .'&#-]*:\s*""")
    /**
     * An unmarked line can be the rest of what a marked one began, but only just after it. Always counted from the
     * marked line itself: counted from the last line shown, ordinary English kept itself going for minutes.
     */
    private const val GAP = 3_000L
    private const val REACH = 14_000L
    private const val MOST = 5
    /** In italics, which set a translation apart by themselves, the marked line reaches further. */
    private const val REACH_ITALIC = 45_000L
    /** "[speaking Swedish]" on its own: the words aren't given (or are already in the picture), so nothing follows it. */
    private val onlySays = Regex("""(?i)\b(speaking|speaks|speak|spoken|talking|talks|conversing|chatting|shouting|shouts|yelling|whispering|murmuring|praying|chanting)\b""")
    private val newSpeaker = Regex("""(?m)^-?\s*[A-Z][A-Z0-9 .'&#-]+:""")

    private fun words(text: String): String? = text.replace(anyTag, "").replace(speaker, "$1").lines()
        .map { it.replace(Regex("\\s+"), " ").trim() }.filter { l -> l.any { it.isLetterOrDigit() } }.let { l -> if (l.size == 1) listOf(l[0].removePrefix("-").trim()) else l }.joinToString("\n").ifBlank { null }

    /** Fed each subtitle as it comes up; answers with what to show, if anything. */
    class Reader {
        private var on = false
        private var until = 0L      // when the last line shown ended
        private var marked = 0L     // when the last marked line ended
        private var extra = 0       // unmarked lines shown since
        private var slanted = false
        /** This set of subtitles does mark foreign speech. */
        var found = false
            private set

        fun line(text: String, startMs: Long, endMs: Long, italic: Boolean = false): String? {
            if (startMs < until - 10_000) on = false // gone back
            if (english.containsMatchIn(text)) { on = false; return null }
            if (isForeign(text)) {
                val said = words(text)
                on = said != null || !onlySays.containsMatchIn(text)
                if (said != null) found = true
                slanted = italic; extra = 0; marked = endMs; until = endMs
                return said
            }
            if (!on) return null
            if (startMs - marked > (if (slanted) REACH_ITALIC else REACH)) { on = false; return null }
            // Among italics, an ordinary line is someone answering in English: not shown, but the italics may go on.
            if (slanted) { if (!italic) return null }
            else if (extra >= MOST || startMs - until > GAP || newSpeaker.containsMatchIn(text) || text.trimStart().startsWith("-")) { on = false; return null }
            extra++
            until = endMs
            return words(text)
        }

        /** The subtitle on screen went away at [ms]. */
        fun gone(ms: Long) { if (on) { if (extra == 0 && marked == until) marked = ms; until = ms } }
    }

    /** Another language is mentioned, but only as "[speaking Swedish]": what's said isn't given. */
    fun untranslated(cues: List<OpenSubs.Cue>): Boolean = cues.any { isForeign(it.text) } && from(cues).isEmpty()

    /** Adds what [b] has and [a] doesn't. */
    fun merge(a: List<OpenSubs.Cue>, b: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return (a + b.filter { n -> a.none { o ->
            (n.startMs < o.endMs + 200 && o.startMs < n.endMs + 200) ||
                (kotlin.math.abs(n.startMs - o.startMs) < 15_000 && plain(n.text) == plain(o.text))
        } }).sortedBy { it.startMs }
    }

    /** The English for moments known from another country's foreign-parts subtitles: lines that fit one closely. */
    fun at(times: List<OpenSubs.Cue>, sets: List<List<OpenSubs.Cue>>): List<OpenSubs.Cue> = sets.map { set ->
        set.filter { c -> times.any { w ->
            val shared = minOf(w.endMs, c.endMs) - maxOf(w.startMs, c.startMs)
            shared * 10 >= (c.endMs - c.startMs) * 6 && shared * 10 >= (w.endMs - w.startMs) * 5
        } }.mapNotNull { c -> words(c.text)?.let { c.copy(text = it) } }
    }.maxByOrNull { it.size }.orEmpty()

    /**
     * One set says only "[speaking Swedish]", another gives the words with nothing to say they're foreign: the first
     * says when, the second says what.
     */
    fun across(sets: List<List<OpenSubs.Cue>>): List<OpenSubs.Cue> {
        val whens = sets.flatMap { set -> set.filter { isForeign(it.text) && words(it.text) == null } }.map { it.startMs - 300 to it.endMs + 300 }
        if (whens.isEmpty()) return emptyList()
        return sets.map { set ->
            set.filter { c -> whens.any { (a, b) -> minOf(b, c.endMs) - maxOf(a, c.startMs) >= minOf(800, (c.endMs - c.startMs) / 2) } }
                .mapNotNull { c -> words(c.text)?.let { c.copy(text = it) } }
        }.maxBy { it.size }
    }

    fun from(cues: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        val r = Reader()
        return cues.mapNotNull { c -> r.line(c.text, c.startMs, c.endMs, c.italic)?.let { c.copy(text = it) } }
    }
}
