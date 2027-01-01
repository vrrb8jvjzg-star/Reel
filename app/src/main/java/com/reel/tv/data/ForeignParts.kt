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
    private const val REACH_SAID = 30_000L
    private const val GAP_SAID = 8_000L
    private const val LONGEST = 600_000L
    private const val QUIET = 20_000L
    /** "[in Spanish]" on its own leads into what's said next. "[agrees in French]", "[Russian]" or "[chatter in Spanish]" don't: that was it. */
    private val leadsIn = Regex("""(?i)[\[(](?:[^\])]*[,:]\s*)?(?:(?:continues|continuing|resumes|still)\s+)?in\s+(?:$LANGS)[^\])]*[\])]""")
    /** A sentence that has come to its end. */
    private val ended = Regex("""[.!?…♪]["'”’)]*\s*$""")
    private val newSpeaker = Regex("""(?m)^-?\s*[A-Z][A-Z0-9 .'&#-]+:""")

    private fun words(text: String): String? = text.replace(anyTag, "").replace(speaker, "$1").lines()
        .map { it.replace(Regex("\\s+"), " ").trim() }.filter { l -> l.any { it.isLetterOrDigit() } }.let { l -> if (l.size == 1) listOf(l[0].removePrefix("-").trim()) else l }.joinToString("\n").ifBlank { null }

    /** A marked subtitle's words; none if they're someone else's ("-Nice to see you. / -[speaks in Spanish]"). */
    private fun marked(text: String): String? {
        val lines = text.lines()
        // What's said comes after the label. Before it ("Is this true? [speaking Russian]") is English.
        val at = lines.indexOfLast { isForeign(it) }
        if (at < 0) return words(text.substring(foreign.findAll(text).last().range.last + 1)) // the label itself is split over two lines
        val rest = lines[at].substring(foreign.findAll(lines[at]).last().range.last + 1)
        if (words(rest) == null && !leadsIn.containsMatchIn(lines[at])) {
            val next = lines.getOrNull(at + 1)
            if (next == null || next.trimStart().startsWith("-")) {
                val others = lines.filterIndexed { i, l -> i != at && isForeign(l) && words(l) != null }
                return if (others.isEmpty()) null else words(others.joinToString("\n"))
            }
        }
        return words(text)
    }

    /** Fed each subtitle as it comes up; answers with what to show, if anything. */
    class Reader(private val tellers: Set<String> = emptySet()) {
        private var on = false
        private var until = 0L      // when the last line shown ended
        private var markedAt = 0L     // when the last marked line ended
        private var extra = 0       // unmarked lines shown since
        private var slanted = false
        private var unfinished = false
        private var saysEnglish = false // these subtitles say when it goes back to English
        /** This set of subtitles does mark foreign speech. */
        var found = false
            private set

        fun line(text: String, startMs: Long, endMs: Long, italic: Boolean = false): String? =
            read(text, startMs, endMs, italic)?.takeUnless { italic && leftAsSaid(text) }

        private fun read(text: String, startMs: Long, endMs: Long, italic: Boolean): String? {
            if (startMs < until - 10_000) on = false // gone back
            if (english.containsMatchIn(text)) { on = false; saysEnglish = true; return null }
            if (isForeign(text)) {
                val said = marked(text)
                on = said != null || leadsIn.containsMatchIn(text)
                if (said != null) found = true
                unfinished = said != null && !ended.containsMatchIn(said)
                slanted = italic; extra = 0; markedAt = endMs; until = endMs
                return said
            }
            if (!on) return null
            if (text.lines().any { teller(it, tellers) }) { on = false; return null }
            // Mid-sentence: the rest of what's being said, however long it takes ("…of the Linden tree," / "where at last").
            if (unfinished && startMs - until <= 1_500 && startMs - markedAt <= REACH_ITALIC && !newSpeaker.containsMatchIn(text) && !text.trimStart().startsWith("-")) {
                val said = words(text)
                unfinished = said != null && !ended.containsMatchIn(said); until = endMs
                return said
            }
            // Subtitles that say when it's English again can be trusted for longer to say nothing until it is.
            if (saysEnglish && startMs - markedAt <= REACH_SAID && startMs - until <= GAP_SAID) { until = endMs; return words(text) }
            if (startMs - markedAt > (if (slanted) REACH_ITALIC else REACH)) { on = false; return null }
            // Among italics, an ordinary line is someone answering in English: not shown, but the italics may go on.
            if (slanted) { if (!italic) return null }
            else if (extra >= MOST || startMs - until > GAP || newSpeaker.containsMatchIn(text) || text.trimStart().startsWith("-")) { on = false; return null }
            extra++; unfinished = words(text)?.let { !ended.containsMatchIn(it) } == true
            until = endMs
            return words(text)
        }

        /** The subtitle on screen went away at [ms]. */
        fun gone(ms: Long) { if (on) { if (extra == 0 && markedAt == until) markedAt = ms; until = ms } }
    }

    /** Another language is mentioned, but only as "[speaking Swedish]": what's said isn't given. */
    fun untranslated(cues: List<OpenSubs.Cue>): Boolean = cues.any { isForeign(it.text) } && from(cues).isEmpty()

    /** Adds what [b] has and [a] doesn't. */
    fun merge(a: List<OpenSubs.Cue>, b: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return (a + b.filter { n -> a.none { o ->
            // The same moment, not just one straight after the other.
            (minOf(n.endMs, o.endMs) - maxOf(n.startMs, o.startMs)) * 10 >= minOf(n.endMs - n.startMs, o.endMs - o.startMs) * 3 ||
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

    private val advert = Regex("""(?i)www\.|https?:|\.(?:com|org|net)\b|opensubtitles|subtitles? by|synced|sync(?:hroni[sz]ed)? (?:and|&|by)|advertise|support us""")

    /** A file that holds nothing but the foreign lines: all of it, less labels and adverts. */
    fun whole(cues: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        // A file that writes out one of the film's own captions writes out the plain ones too ("ARRAKIS").
        val writesThemOut = cues.any { titleCard(it.text) }
        return cues.filterNot { c ->
            advert.containsMatchIn(c.text) || titleCard(c.text) || (writesThemOut && !punctuated.containsMatchIn(c.text) &&
                c.text.any { it.isLetter() } && c.text.none { it.isLowerCase() } && c.text.trim().split(' ', '\n').size <= 3)
        }.mapNotNull { c -> words(c.text)?.let { c.copy(text = it) } }
    }

    /** Far shorter than the full subtitles for the same video: foreign lines only, whatever it's called. */
    fun onlyForeign(cues: List<OpenSubs.Cue>, longest: Int): Boolean = longest >= 200 && cues.size in 1..(longest * 15 / 100)

    /** How far apart two sets for the same video are: the same lines, early on and later. Null when they share too few. */
    private fun apart(a: List<OpenSubs.Cue>, b: List<OpenSubs.Cue>): Long? {
        fun lines(l: List<OpenSubs.Cue>) = l.groupBy { c -> (words(c.text) ?: "").lowercase().filter { it.isLetterOrDigit() } }
            .filter { it.key.length >= 12 && it.value.size == 1 }.mapValues { it.value[0].startMs }
        val x = lines(a); val y = lines(b)
        val off = x.mapNotNull { (k, t) -> y[k]?.let { t to it - t } }.sortedBy { it.first }.map { it.second }
        if (off.size < 8) return null
        fun mid(l: List<Long>) = l.sorted()[l.size / 2]
        val third = maxOf(1, off.size / 3)
        val early = mid(off.take(third)); val late = mid(off.takeLast(third))
        return maxOf(kotlin.math.abs(early), kotlin.math.abs(late))
    }

    /** Full sets that say the same things at the same times: made for the same version of the same video. */
    fun inStep(a: List<OpenSubs.Cue>, b: List<OpenSubs.Cue>): Boolean = (apart(a, b) ?: Long.MAX_VALUE) <= 1_200

    /**
     * The largest group of sets that agree with each other (the earliest, if it's a tie). The rest are for another cut
     * or speed of the video, or another title altogether, and would put lines in at the wrong moments.
     */
    fun agreeing(sets: List<List<OpenSubs.Cue>>): List<List<OpenSubs.Cue>> {
        if (sets.size < 2) return sets
        val left = sets.indices.toMutableList()
        var best = emptyList<Int>()
        while (left.isNotEmpty()) {
            val i = left.removeAt(0)
            val group = listOf(i) + left.filter { inStep(sets[i], sets[it]) }
            left.removeAll(group)
            if (group.size > best.size) best = group
        }
        return best.map { sets[it] }
    }

    /** A foreign-parts file whose lines are also in [sets], at clearly different times. */
    fun outOfStep(short: List<OpenSubs.Cue>, sets: List<List<OpenSubs.Cue>>): Boolean {
        fun key(c: OpenSubs.Cue) = (words(c.text) ?: "").lowercase().filter { it.isLetterOrDigit() }
        fun once(l: List<OpenSubs.Cue>) = l.groupBy(::key).filter { it.key.length >= 10 && it.value.size == 1 }.mapValues { it.value[0].startMs }
        val mine = once(short)
        return sets.any { set ->
            val theirs = once(set)
            val off = mine.mapNotNull { (k, t) -> theirs[k]?.let { t to it - t } }.sortedBy { it.first }.map { it.second }
            // Really the same lines, moved: each is out by about as much as the one before. "Thank you very much." said
            // twice in a film is out by anything at all, and says nothing.
            val steady = off.zipWithNext().count { (a, b) -> kotlin.math.abs(a - b) <= 2_000 }
            off.size >= 4 && steady * 10 >= (off.size - 1) * 7 && kotlin.math.abs(off.sorted()[off.size / 2]) > 1_500
        }
    }

    private val punctuated = Regex("""[.!?…"”'’\])♪-]\s*$""")
    private val whenOrWhere = Regex("""(?i)\b(?:(?:years?|months?|weeks?|days?|hours?|minutes?)\s+(?:later|earlier|ago|before|after)|present day|(?:18|19|20)\d\d|chapter|part (?:one|two|three|\d)|january|february|march|april|june|july|august|september|october|november|december)\b""")
    private val nameThenWhat = Regex("""^(?:[A-Z][A-Z'’.-]+[,]?\s+)*[A-Z][A-Z'’-]{3,}[,]?\s+(?=[A-Z][a-z])""")
    private val small = setOf("of", "the", "in", "on", "at", "and", "to", "for", "de", "la", "del", "von", "van")

    /**
     * A caption written on the picture, in English already ("CALADAN / Homeworld of House Atreides", "TWO YEARS LATER"):
     * some foreign-only files write those out too, and it'd be there twice. A translated sign ("COLOMBIAN COFFEE") stays.
     */
    fun titleCard(text: String): Boolean {
        val t = text.replace('\n', ' ').trim()
        if (t.isEmpty() || t.startsWith("-") || punctuated.containsMatchIn(t)) return false
        val caps = t.any { it.isLetter() } && t.none { it.isLowerCase() }
        if (caps) return whenOrWhere.containsMatchIn(t) || Regex("""^[A-Z][A-Z' .-]{2,}, [A-Z][A-Z' .-]{2,}$""").matches(t)
        if (nameThenWhat.containsMatchIn(t)) return true
        val w = t.split(' ').filter { it.isNotEmpty() }
        // "Homeworld of House Atreides": every word with a capital but the little ones.
        return w.size >= 4 && w.any { it in small } && w.first()[0].isUpperCase() && w.last()[0].isUpperCase() &&
            ',' !in t && w.all { it in small || it[0].isUpperCase() || it[0].isDigit() }
    }

    /** Something is said here, not only described ("[door closes]"). */
    fun hasWords(text: String): Boolean = words(text) != null

    /** Says that another language is being spoken. */
    fun namesALanguage(text: String): Boolean = isForeign(text)

    /** When these subtitles say it's English again. */
    fun englishAt(cues: List<OpenSubs.Cue>): List<Long> = cues.filter { english.containsMatchIn(it.text) }.map { it.startMs }

    /**
     * [spoken]: moments any other set for the same video says are in English, which overrule a guess.
     * [guess]: also scenes nothing marks as foreign, going by the words around them (only once every set has been read).
     * [labelled]: the languages any set for this video names. One that's named when it's spoken is never guessed at.
     */
    fun from(cues: List<OpenSubs.Cue>, spoken: List<Long> = emptyList(), guess: Boolean = true, labelled: Set<String> = languages(cues)): List<OpenSubs.Cue> {
        val tellers = tellers(cues)
        val r = Reader(tellers)
        val got = cues.mapNotNull { c -> r.line(c.text, c.startMs, c.endMs, c.italic)?.let { c.copy(text = it) } }
        // All from the same set, so each line is simply itself: no guessing at which are the same.
        return (got + untilEnglish(cues) + (if (guess) between(cues, spoken, labelled) else emptyList()) + backToEnglish(cues) + onward(cues, tellers, spoken))
            .filterNot { (it.italic && leftAsSaid(it.text)) || grunt.matches(it.text) || '♪' in it.text }.distinctBy { it.startMs to it.text }.sortedBy { it.startMs }
    }

    private val named = Regex("""^\s*-?\s*\[([^\]]{2,30})]""")
    private fun nameIn(line: String): String? = named.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it[0].isLetter() && !foreign.containsMatchIn("[$it]") }?.lowercase()
    private fun teller(line: String, tellers: Set<String>) = nameIn(line)?.let { it in tellers || it.endsWith("narrator") } == true

    /**
     * Who tells the story in English over it ("[Steve] Pablo didn't waste any time."). When subtitles label the same
     * language again, it must have gone back to English in between, and it's the last voice named before that who did it.
     */
    private fun tellers(cues: List<OpenSubs.Cue>): Set<String> {
        val before = HashMap<String, Int>()
        var last: String? = null
        var foreignYet = false
        for (c in cues) for (line in c.text.lines()) {
            if (isForeign(line) && leadsIn.containsMatchIn(line)) { if (foreignYet) last?.let { before[it] = (before[it] ?: 0) + 1 }; last = null; foreignYet = true }
            else nameIn(line)?.let { if (words(line) != null || c.text.lines().size > 1) last = it }
        }
        return before.filter { it.value >= 4 }.keys
    }

    /** With someone telling the story in English, a scene in another language runs until they speak again, however long that is. */
    private fun onward(cues: List<OpenSubs.Cue>, tellers: Set<String>, spoken: List<Long>): List<OpenSubs.Cue> {
        if (tellers.isEmpty()) return emptyList()
        val out = ArrayList<OpenSubs.Cue>()
        var on = false
        var last = 0L
        for (c in cues) {
            if (english.containsMatchIn(c.text) || spoken.any { it in last..(c.startMs + 500) }) { on = false; last = c.endMs; if (english.containsMatchIn(c.text)) continue }
            if (on && c.startMs - last > QUIET) on = false
            last = c.endMs
            // Two voices in one subtitle can be one of each.
            val mine = ArrayList<String>()
            val lines = c.text.lines()
            for ((n, line) in lines.withIndex()) {
                if (teller(line, tellers)) on = false
                else if (isForeign(line) && (leadsIn.containsMatchIn(line) || words(line) != null || lines.getOrNull(n + 1)?.trimStart()?.startsWith("-") == false)) on = true
                if (on) mine += line
            }
            if (mine.isEmpty() || '♪' in c.text) continue
            words(mine.joinToString("\n"))?.let { out += c.copy(text = it) }
        }
        return out
    }

    /**
     * "[in Greek] …" and, later, "[in English] …": everything from one to the other is in Greek, however long it goes on and
     * whatever pauses there are in it (checked against the foreign-parts files of whole series: some run for eight minutes).
     * With no "[in English]" to end it there's no telling, and that's left to the [Reader].
     */
    private fun untilEnglish(cues: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        val out = ArrayList<OpenSubs.Cue>()
        var from = -1
        for (i in cues.indices) {
            val t = cues[i].text
            if (english.containsMatchIn(t)) {
                if (from >= 0 && cues[i].startMs - cues[from].startMs <= LONGEST)
                    for (k in from until i) words(cues[k].text)?.let { out += cues[k].copy(text = it) }
                from = -1
            } else if (isForeign(t)) from = if (marked(t) != null) i else -1 // said again: it had gone back to English in between
        }
        return out
    }

    /**
     * Nothing says it's foreign, but the conversation opens and closes with words left as they were, in italics
     * ("Bonsoir." … "Je vous en prie."): what's between them was said in that language too.
     */
    private fun between(cues: List<OpenSubs.Cue>, spoken: List<Long>, labelled: Set<String>): List<OpenSubs.Cue> {
        val out = ArrayList<OpenSubs.Cue>()
        // Subtitles that never say what's being spoken give nothing to go on: two people can say "Bonjour" and carry on in English.
        if (labelled.isEmpty()) return out
        val ends = ArrayList<Int>()
        var from = -1
        for (i in cues.indices) {
            val c = cues[i]
            if (english.containsMatchIn(c.text)) { from = -1; continue }
            if (!c.italic || !leftAsSaid(c.text)) continue
            // "Merci." ends a conversation and "Bonjour." starts one: what's between those two is something else altogether.
            if (from >= 0 && (tongue(c.text) ?: tongue(cues[from].text)).let { it != null && it !in labelled } && !closes(cues[from].text) && !opens(c.text) && c.startMs - cues[from].endMs <= 25_000 && spoken.none { it in (cues[from].startMs - 1_000)..c.startMs } &&
                (from until i).all { k -> cues[k + 1].startMs - cues[k].endMs <= 5_000 })
            {
                val was = out.size
                for (k in from + 1 until i) if (!leftAsSaid(cues[k].text)) words(cues[k].text)?.let { out += cues[k].copy(text = it) }
                if (out.size > was) ends += i
            }
            from = i
        }
        // These subtitles, or another set for the same video, say so when it goes back to English. After a scene found above, they haven't: it's still going
        // on in that language, past the last word left as it was ("Je vous en prie." … "I think someone likes you.").
        if (spoken.size >= 2 || cues.count { english.containsMatchIn(it.text) } >= 2) for (end in ends) {
            var last = cues[end].endMs
            var lines = 0
            for (k in end + 1 until cues.size) {
                val c = cues[k]
                if (english.containsMatchIn(c.text) || c.startMs - cues[end].endMs > 25_000 || lines == 5) break
                val said = words(c.text) ?: continue
                if (c.startMs - last > 10_000 || spoken.any { it in cues[end].endMs..(c.startMs + 500) }) break
                if (!leftAsSaid(c.text)) { out += c.copy(text = said); lines++ }
                last = c.endMs
            }
        }
        return out
    }

    /** The languages these subtitles name when they're spoken ("[in French]", "[man speaking Greek]"). */
    fun languages(cues: List<OpenSubs.Cue>): Set<String> = cues.filter { isForeign(it.text) }
        .flatMap { c -> foreign.findAll(c.text).filter { !notSpeech.containsMatchIn(it.value) }.flatMap { m -> langName.findAll(m.value) }.map { it.value.lowercase() } }.toSet()
    private val langName = Regex("""(?i)\b(?:$LANGS)\b""")

    /** Which of the commonest ones a few words left as they were said are in. */
    private fun tongue(text: String): String? {
        val w = wordRe.findAll(text.lowercase().replace('’', '\'')).map { it.value.trim('\'') }.toList()
        return tongues.maxByOrNull { (_, ws) -> w.count { it in ws } }?.takeIf { (_, ws) -> w.any { it in ws } }?.first
    }
    private val tongues = listOf(
        "french" to "bonjour bonsoir salut merci beaucoup je vous nous oui avec dans très bien s'il plaît prie monsieur madame mademoiselle mon dieu chérie revoir voilà c'est d'accord pardon excusez allez quoi alors est que pouvez suis êtes bonne soirée bienvenue installez",
        "spanish" to "hola gracias señor señora señorita buenos buenas días noches tardes sí el los las qué cómo está adiós amigo nada usted",
        "italian" to "ciao grazie prego buongiorno buonasera buonanotte signore signora signorina sì bene scusi scusa arrivederci salute sono",
        "german" to "hallo danke bitte guten tag morgen abend gute nacht herr frau fräulein ich sie wir ist nicht ja nein auf wiedersehen genau",
        "portuguese" to "obrigado obrigada bom boa dia noite senhor senhora não você tudo olá tchau",
        "russian" to "spasibo da nyet privet pozhaluysta dobry dobroe utro vecher dasvidaniya",
        "greek" to "efcharisto kalimera kalispera yamas yassas parakalo",
        "japanese" to "arigato arigatou gozaimasu konnichiwa konbanwa ohayo hai sumimasen sayonara kampai moshi",
        "korean" to "annyeong annyeonghaseyo kamsahamnida gamsahamnida",
        "turkish" to "merhaba teşekkürler teşekkür ederim evet hayır günaydın",
        "swedish" to "hej hejdå tack god kväll varsågod", "polish" to "dzień dobry dziękuję proszę cześć dobranoc",
    ).map { it.first to it.second.split(' ').toSet() }

    /**
     * "[in English]" where nothing had said it was anything else: the few words since somebody's "Bonjour." weren't
     * in English ("Bonjour." / "My name's Emily." / "[in English] I'll take it from here.").
     */
    private fun backToEnglish(cues: List<OpenSubs.Cue>): List<OpenSubs.Cue> {
        val out = ArrayList<OpenSubs.Cue>()
        for (i in cues.indices) {
            if (!english.containsMatchIn(cues[i].text)) continue
            // "- [in Spanish] Shut up. / - [in English] Enough!": that says what it was in itself.
            if (isForeign(cues[i].text)) continue
            val run = ArrayList<OpenSubs.Cue>()
            var next = cues[i].startMs
            for (k in i - 1 downTo maxOf(0, i - 4)) {
                val c = cues[k]
                if (next - c.endMs > 1_500 || english.containsMatchIn(c.text) || isForeign(c.text)) break
                if (c.italic && leftAsSaid(c.text)) { out += run; break }
                words(c.text)?.let { run += c.copy(text = it) }
                next = c.startMs
            }
            // Nothing at all to say why: no label since it was last English, and no words in another language just before. So what
            // they were saying until then wasn't in English, back to the last break.
            val talk = ArrayList<OpenSubs.Cue>()
            var j = i - 1
            var after = cues[i].startMs
            // The last thing said is in italics, or shares the label's own line ("- Merci. / - [in English] Shelf-stable caviar?"):
            // words left as they were, whether or not they're ones we know ("Exactement."). That's what it's answering.
            var why = (i - 1 downTo maxOf(0, i - 8)).firstOrNull { words(cues[it].text) != null }?.let { cues[it].italic } == true ||
                (cues[i].italic && words(cues[i].text.substring(0, english.find(cues[i].text)!!.range.first)) != null)
            while (!why && j >= 0 && cues[i].startMs - cues[j].startMs <= 60_000 && after - cues[j].endMs <= 5_000) {
                val c = cues[j]
                if (isForeign(c.text) || english.containsMatchIn(c.text) || (c.italic && c.text.lines().any { leftAsSaid(it) })) { why = true; break }
                words(c.text)?.let { talk += c.copy(text = it); after = c.startMs }
                j--
            }
            if (!why && talk.size >= 2) { out += talk; continue }
            // A whole conversation with words in that language at both ends ("Bonjour." or "Quoi?" … "Mon dieu."), with no break
            // in it, and the label straight after. Some subtitles leave such a scene unmarked at its start.
            val talking = (i - 1 downTo 0).asSequence().takeWhile { cues[i].startMs - cues[it].startMs <= 60_000 }.filter { words(cues[it].text) != null || isForeign(cues[it].text) || english.containsMatchIn(cues[it].text) }.toList()
            val last = talking.firstOrNull()?.let { cues[it] } ?: continue
            // (Not "Merci.": people say that in the middle of English.)
            if (!last.italic || !leftAsSaid(last.text) || closes(last.text) || cues[i].startMs - last.endMs > 5_000) continue
            var start = -1
            var later = cues[i].startMs
            for (k in talking) {
                val c = cues[k]
                if (later - c.endMs > 5_000) break
                if (english.containsMatchIn(c.text) || isForeign(c.text)) { start = -1; break } // marked after all: it says for itself
                if (c.italic && leftAsSaid(c.text) && !closes(c.text)) start = k
                later = c.startMs
            }
            if (start >= 0) for (n in start until i) { val c = cues[n]; if (!(c.italic && leftAsSaid(c.text))) words(c.text)?.let { out += c.copy(text = it) } }
        }
        return out
    }

    /** "Hmm." / "- Uh..." / "Mm-hmm.": the same in any language. */
    private val grunt = Regex("""(?i)(?:[\s\-–—.,!?…]*(?:m+h*m*|h+m+|u+h+|u+m+|e+r+m*|a+h+|o+h+|u+gh+|huh|ha+|he+h|eh+)\b)+[\s\-–—.,!?…]*""")
    private val hello = Regex("""(?i)^\W*(?:bonjour|bonsoir|salut|coucou|hola|buen[oa]s|buongiorno|buonasera|ciao|hallo|guten|grüß|servus|hej|god|olá|bom|boa|privet|dobr\p{L}*|zdravstvuy\p{L}*|konnichiwa|konbanwa|ohay\p{L}*|moshi|annyeong\p{L}*|nihao|ni hao|namaste|salaam|salam|marhaba|merhaba|kalimera|kalispera|yassas|shalom|jambo|allô|enchantée?)\b""")
    private val goodbye = Regex("""(?i)^\W*(?:(?:non|oui|ok|ah|oh|sí|si|ja)\W+)?(?:merci|au revoir|à bientôt|bonne (?:nuit|soirée|journée|chance)|gracias|adiós|hasta|grazie|arrivederci|buonanotte|danke|tschüss|auf wiedersehen|obrigad[oa]|tchau|adeus|spasibo|arigat\p{L}*|sayonara|xiexie|tack|tak|hejdå|farvel|santé|salute|prost|kampai)\b""")
    /** Said on meeting somebody. */
    private fun opens(text: String) = hello.containsMatchIn(words(text) ?: "")
    /** Thanks, or a goodbye, and nothing much else. */
    private fun closes(text: String) = (words(text) ?: "").let { goodbye.containsMatchIn(it) && it.split(' ', '\n').size <= 4 }

    private val wordRe = Regex("""[\p{L}']+""")
    private val plainEnglish = ("the a an and or but is are was were be been i i'm you you're he she it it's we they my your his her our their this that " +
        "what who where when why how not don't can't do did have has had will would can could to of in on for with at from okay ok oh yes yeah " +
        "hello hi hey thank thanks please sorry good so just get got go know like all right out up here there now well").split(" ").toSet()
    private val otherWords = ("bonjour bonsoir bonne nuit merci beaucoup je tu vous nous il elle est suis êtes oui non pas mais avec pour dans très bien " +
        "s'il plaît prie monsieur madame mademoiselle mon dieu ma chérie chéri salut revoir voilà c'est d'accord pardon excusez après allez quoi alors " +
        "enchanté enchantée santé et le la les un une des du qu'est où ça va " +
        "ce que qui pouvez voulez avez êtes sommes sont était c'était faire fait peut peux veux suis j'ai n'est n'ai qu'il qu'elle aux au sur chez sans cette ces votre notre leur ici là rien jamais toujours aussi encore bien-sûr comment pourquoi combien quand voici allons allô coucou bientôt soirée journée monde bienvenue installez non adore j'adore exactement voilà plaisir parfait désolé désolée attends viens regarde " +
        "hola gracias señor señora señorita buenos buenas días noches tardes por favor sí el los las una muy qué cómo está adiós amigo de nada mi perdón " +
        "ciao grazie prego buongiorno buonasera buonanotte signore signora signorina sì bene scusi scusa mio mia amore per favore arrivederci salute " +
        "hallo danke bitte guten tag morgen abend gute nacht herr frau fräulein ich sie wir ist nicht ja nein und der die das auf wiedersehen prost " +
        "obrigado obrigada bom dia boa noite senhor senhora não sim você tudo bem " +
        "grüß gott tschüss genau natürlich mein meine liebe schatz danke schön willkommen " +
        "olá tchau adeus claro meu minha querida querido com licença desculpe " +
        "hej hejdå tack god kväll varsågod morgon farväl takk tak goddag farvel dank dankjewel alstublieft goedemorgen goedenavond dag " +
        "efcharisto kalimera kalispera yamas yassas parakalo spasibo da nyet privet pozhaluysta dobry dobryy dobroe utro vecher den dasvidaniya " +
        "dzień dobry dziękuję proszę tak cześć dobranoc na zdrowie děkuji prosím hvala molim laku noć mulțumesc bună ziua köszönöm " +
        "arigato arigatou arigatō gozaimasu konnichiwa konbanwa ohayo ohayō hai sumimasen sayonara kampai moshi annyeong annyeonghaseyo " +
        "kamsahamnida gamsahamnida ni hao nihao xiexie xie zaijian ganbei namaste dhanyavaad shukriya shukran salaam salam alaikum habibi " +
        "inshallah yalla marhaba merhaba teşekkürler teşekkür ederim evet hayır günaydın toda shalom todah lechaim asante karibu jambo").split(" ").toSet()

    /** Words of another language written down as they were said, with no English among them. */
    private fun leftAsSaid(text: String): Boolean {
        val w = wordRe.findAll(words(text)?.lowercase()?.replace('’', '\'') ?: return false).map { it.value.trim('\'') }.filter { it.isNotEmpty() }.toList()
        if (w.isEmpty() || w.size > 10) return false
        if (w.any { it in plainEnglish && it !in otherWords }) return false
        return w.count { it in otherWords } * 2 >= w.size
    }
}
