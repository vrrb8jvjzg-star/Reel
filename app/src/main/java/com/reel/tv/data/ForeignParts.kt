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
    /** A line within this long of the last foreign one carries on the same conversation. */
    private const val CARRY_ON = 3_000L

    private fun words(text: String): String? = text.replace(anyTag, "").replace(speaker, "$1").lines()
        .map { it.replace(Regex("\\s+"), " ").trim() }.filter { l -> l.any { it.isLetterOrDigit() } }.let { l -> if (l.size == 1) listOf(l[0].removePrefix("-").trim()) else l }.joinToString("\n").ifBlank { null }

    /** Fed each subtitle as it comes up; answers with what to show, if anything. */
    class Reader {
        private var on = false
        private var until = 0L
        /** This set of subtitles does mark foreign speech. */
        var found = false
            private set

        fun line(text: String, startMs: Long, endMs: Long): String? {
            if (startMs < until - 10_000) on = false // gone back
            val follows = on && startMs - until <= CARRY_ON
            on = when {
                english.containsMatchIn(text) -> false
                isForeign(text) -> { found = true; true }
                else -> follows
            }
            if (!on) return null
            until = endMs
            return words(text)
        }

        /** The subtitle on screen went away at [ms]. */
        fun gone(ms: Long) { if (on) until = ms }
    }

    /** Another language is mentioned, but only as "[speaking Swedish]": what's said isn't given. */
    fun untranslated(cues: List<OpenSubs.Cue>): Boolean = cues.any { isForeign(it.text) } && from(cues).isEmpty()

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
        return cues.mapNotNull { c -> r.line(c.text, c.startMs, c.endMs)?.let { c.copy(text = it) } }
    }
}
