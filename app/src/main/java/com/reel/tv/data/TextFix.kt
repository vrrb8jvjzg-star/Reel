package com.reel.tv.data

/**
 * Subtitle files that were saved in one alphabet and read back in another show "…" as "â€¦" and "é" as "Ã©". This finds
 * exactly those runs (they only make sense as the original character) and puts the character back.
 */
object TextFix {
    /** What Windows' old alphabet has at 0x80 to 0x9F; the five gaps are left as they are. */
    private const val HIGH = "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F" +
        "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"

    private fun byteOf(c: Char): Int = when {
        c.code in 0xA0..0xFF -> c.code
        c.code in 0x80..0x9F -> c.code
        else -> HIGH.indexOf(c).let { if (it < 0) -1 else 0x80 + it }
    }

    /** Where a mangled character is and what it was. */
    class Slip(val start: Int, val end: Int, val was: String)

    fun slips(s: CharSequence): List<Slip> {
        val out = ArrayList<Slip>()
        var i = 0
        while (i < s.length) {
            val first = byteOf(s[i])
            val more = when (first) { in 0xC2..0xDF -> 1; in 0xE0..0xEF -> 2; in 0xF0..0xF4 -> 3; else -> 0 }
            if (more == 0 || i + more > s.length - 1) { i++; continue }
            var code = first and (0x3F shr more)
            var good = true
            for (k in 1..more) {
                val b = byteOf(s[i + k])
                if (b !in 0x80..0xBF) { good = false; break }
                code = (code shl 6) or (b and 0x3F)
            }
            val least = when (more) { 1 -> 0x80; 2 -> 0x800; else -> 0x10000 }
            if (!good || code < least || code in 0xD800..0xDFFF || code > 0x10FFFF) { i++; continue }
            out += Slip(i, i + more + 1, String(Character.toChars(code)))
            i += more + 1
        }
        return out
    }

    fun fix(s: String): String {
        var t = s
        // Now and then a file has been through it twice.
        repeat(2) {
            val l = slips(t)
            if (l.isEmpty()) return t
            val b = StringBuilder(t)
            l.asReversed().forEach { b.replace(it.start, it.end, it.was) }
            t = b.toString()
        }
        return t
    }

    /** Leftovers that should never be seen: invisible direction marks, web codes, the subtitle format's own spaces. */
    fun tidy(s: String): String = fix(s).filterNot { it in '\u200B'..'\u200F' || it in '\u202A'..'\u202E' || it == '\uFEFF' }
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")

    /** A file's bytes as text: today's standard alphabet if it really is that, otherwise Windows' old one. */
    fun read(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        String(bytes, java.nio.charset.Charset.forName("windows-1252"))
    }
}
