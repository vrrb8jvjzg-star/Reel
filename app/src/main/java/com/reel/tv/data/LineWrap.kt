package com.reel.tv.data

/**
 * Subtitle files break their lines early, at about 40 letters, wherever their maker liked. This does it the same way
 * for all of them: one line if it fits in [MAX] letters, otherwise as few lines as it takes, of about equal length and
 * broken after a comma or full stop where there's one handy.
 */
object LineWrap {
    /** About half the width of the screen at Small and Medium. */
    const val MAX = 52

    /** Another person speaking, or a song: always on a line of its own. */
    private val ownLine = Regex("""^\s*(?:[-–♪♫#]|[A-Z][A-Z0-9 .'&#-]+:|[\[(])""")

    /** Only ever swaps a space for a line break or the other way round, so anything styled stays where it is. */
    fun wrap(text: String): String {
        val out = StringBuilder(text)
        var start = 0
        while (start < text.length) {
            // A block: this line and those that just carry it on.
            var end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            while (end < text.length) {
                val next = text.indexOf('\n', end + 1).let { if (it < 0) text.length else it }
                if (ownLine.containsMatchIn(text.substring(end + 1, next))) break
                out.setCharAt(end, ' ')
                end = next
            }
            split(out, start, end)
            start = end + 1
        }
        return out.toString()
    }

    private fun split(out: StringBuilder, start: Int, end: Int) {
        val n = end - start
        if (n <= MAX) return
        val rows = (n + MAX - 1) / MAX
        // The best place near the end of the first of the equal parts; then the rest likewise.
        val aim = start + n / rows
        var best = -1
        var bestCost = Int.MAX_VALUE
        for (i in start + 1 until end - 1) {
            if (out[i] != ' ') continue
            var cost = kotlin.math.abs(i - aim)
            if (out[i - 1] in ",.?!;:…") cost -= 6
            if (cost < bestCost) { bestCost = cost; best = i }
        }
        if (best < 0) return
        out.setCharAt(best, '\n')
        if (rows > 1) split(out, best + 1, end)
    }
}
