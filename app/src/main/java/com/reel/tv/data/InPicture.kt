package com.reel.tv.data

/**
 * Some releases have the translation of the foreign parts drawn into the picture itself. Nothing in the file says so, so
 * the words seen in the picture while a line is due are compared with that line, and ours stays off if it's there already.
 */
class InPicture {
    enum class Verdict { UNSURE, YES, NO }
    var verdict = Verdict.UNSURE
        private set
    private var hits = 0
    private var misses = 0      // in a row
    private var clear = 0       // lines that weren't there, in all

    /** Lines are still being compared; after enough that weren't there, it isn't worth the TV's time. */
    val watching: Boolean get() = verdict == Verdict.YES || clear < ENOUGH

    /** One line has been and gone: [there] if it was in the picture too. */
    fun line(there: Boolean) {
        if (there) { hits++; misses = 0; if (hits >= 2) verdict = Verdict.YES }
        else {
            misses++
            if (verdict != Verdict.YES) clear++
            // Letters over a bright scene can be missed now and then; several running means it isn't there after all.
            else if (misses >= 4) { verdict = Verdict.UNSURE; hits = 0; clear = 0 }
            if (verdict == Verdict.UNSURE && clear >= 4) { verdict = Verdict.NO; hits = 0 }
        }
    }

    companion object {
        private const val ENOUGH = 20
        private val word = Regex("""[\p{L}\p{N}']+""")
        private fun words(s: String) = word.findAll(s.lowercase().replace('’', '\'')).map { it.value.filter(Char::isLetterOrDigit) }.filter { it.isNotEmpty() }.toList()

        /** As the same word, allowing for a letter or two misread. */
        private fun same(a: String, b: String): Boolean {
            if (a == b) return true
            val slip = when { minOf(a.length, b.length) < 4 -> 0; minOf(a.length, b.length) < 8 -> 1; else -> 2 }
            if (slip == 0 || kotlin.math.abs(a.length - b.length) > slip) return false
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val next = IntArray(b.length + 1); next[0] = i
                for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = next
            }
            return row[b.length] <= slip
        }

        /** Is [line] (or another wording of it) among what was [seen] in the picture? */
        fun says(seen: String, line: String): Boolean {
            val want = words(line)
            val got = words(seen).toMutableList()
            if (want.isEmpty() || got.isEmpty()) return false
            var found = 0; var letters = 0
            for (w in want) { val i = got.indexOfFirst { same(it, w) }; if (i >= 0) { got.removeAt(i); found++; letters += w.length } }
            // One short word could be a shop sign; the whole of a short line, or half of a longer one, couldn't.
            return if (want.size <= 2) found == want.size && letters >= 3 else found >= 2 && found * 2 >= want.size && letters >= 6
        }
    }
}
