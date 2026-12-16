package io.github.schaff150.solidstate

/**
 * A plain card sleeve for an album the music server has no cover for: the title and the artist set
 * in type on a paper colour. The colour comes from the album's id, so a shelf of them is not all
 * one colour, and the same album always looks the same. Drawn as SVG, which every part of the page
 * shows like any picture. The type is the TV's own (an SVG shown as a picture cannot load fonts).
 */
object Sleeve {
    /** Card and paper colours, muted enough that the deck's own colours stay in front. */
    private val PAPER = listOf(
        "#e9e1cf", "#d8cdb4", "#c9b48f", "#b9c4b0", "#9fb0a6", "#a9b8c6", "#c7b7c9", "#d6b4a2",
        "#c98f6b", "#7d8f7a", "#6f7f93", "#8a6f6a", "#3f4a52", "#2f3a33", "#4a3b3a", "#d9c56f",
    )
    private const val SIZE = 600
    private const val WIDTH = 500           // the room the type may take, inside the margins

    fun paper(albumId: String): String = PAPER[Math.floorMod(albumId.hashCode(), PAPER.size)]

    fun svg(albumId: String, title: String, artist: String): String {
        val bg = paper(albumId)
        val ink = LabelColours.ink(bg)
        val t = clean(title).ifEmpty { "Untitled" }
        val a = clean(artist).ifEmpty { "Unknown artist" }
        // The largest size at which the title fits in three lines; at the smallest, what does not fit is cut.
        // Capitals are wider than small letters: a title in capitals gets fewer letters to a line.
        val letters = t.count { it.isLetter() }.coerceAtLeast(1)
        val em = 0.52 + 0.22 * t.count { it.isUpperCase() } / letters
        var size = 0
        var lines: List<String> = emptyList()
        for (s in intArrayOf(68, 60, 52, 46, 40, 34)) {
            size = s
            lines = wrap(t, perLine(s, em))
            if (lines.size <= 3) break
        }
        lines = cut(lines, 3, perLine(size, em))
        // the artist in spaced capitals: about 0.8 of the type size a letter
        val artistLines = cut(wrap(a.uppercase(), perLine(26, 0.8)), 2, perLine(26, 0.8))

        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $SIZE $SIZE\" width=\"$SIZE\" height=\"$SIZE\">")
        sb.append("<rect width=\"$SIZE\" height=\"$SIZE\" fill=\"$bg\"/>")
        sb.append("<rect x=\"22\" y=\"22\" width=\"${SIZE - 44}\" height=\"${SIZE - 44}\" fill=\"none\" stroke=\"$ink\" stroke-opacity=\".28\" stroke-width=\"2\"/>")
        sb.append("<g fill=\"$ink\" font-family=\"Georgia,'Noto Serif','Times New Roman',serif\" font-size=\"$size\" font-weight=\"700\">")
        val lead = (size * 1.12).toInt()
        for ((i, line) in lines.withIndex()) sb.append("<text x=\"50\" y=\"${70 + size + i * lead}\">").append(esc(line)).append("</text>")
        sb.append("</g>")
        // The artist sits straight under the title, not at the foot: on the deck the lower third of the
        // sleeve is under the story cards (seen on the onn, 2026-12-12).
        val under = 70 + size + (lines.size - 1) * lead
        sb.append("<rect x=\"50\" y=\"${under + 36}\" width=\"80\" height=\"4\" fill=\"$ink\" fill-opacity=\".6\"/>")
        sb.append("<g fill=\"$ink\" fill-opacity=\".85\" font-family=\"'Helvetica Neue',Roboto,Arial,sans-serif\" font-size=\"26\" letter-spacing=\"3\">")
        for ((i, line) in artistLines.withIndex()) sb.append("<text x=\"50\" y=\"${under + 84 + i * 34}\">").append(esc(line)).append("</text>")
        sb.append("</g></svg>")
        return sb.toString()
    }

    /** About how many letters of this size fit across, for type whose letters average `em` of its size. */
    private fun perLine(size: Int, em: Double) = (WIDTH / (size * em)).toInt().coerceAtLeast(4)

    /** Words to lines no longer than `max` letters; a word longer than a line is broken. */
    internal fun wrap(text: String, max: Int): List<String> {
        val out = ArrayList<String>()
        var line = StringBuilder()
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            var w = word
            while (w.length > max) {                              // a very long word: break it, never between a surrogate pair
                val room = if (line.isEmpty()) max else 0
                if (room == 0) { out.add(line.toString()); line = StringBuilder(); continue }
                var at = room
                if (Character.isHighSurrogate(w[at - 1])) at--
                out.add(w.substring(0, at)); w = w.substring(at)
            }
            if (line.isEmpty()) line.append(w)
            else if (line.length + 1 + w.length <= max) line.append(' ').append(w)
            else { out.add(line.toString()); line = StringBuilder(w) }
        }
        if (line.isNotEmpty()) out.add(line.toString())
        return out
    }

    /** At most `n` lines; when there were more, the last one ends in an ellipsis. */
    internal fun cut(lines: List<String>, n: Int, max: Int): List<String> {
        if (lines.size <= n) return lines
        val keep = lines.take(n).toMutableList()
        var last = keep[n - 1]
        if (last.length > max - 1) last = last.substring(0, max - 1).let { if (it.isNotEmpty() && Character.isHighSurrogate(it.last())) it.dropLast(1) else it }
        keep[n - 1] = last.trimEnd() + "…"
        return keep
    }

    /** One line of text, with nothing XML cannot carry: control characters and stray surrogates go. */
    internal fun clean(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) || c == '￾' || c == '￿' -> {}
                c < ' ' || c == '\u007F' -> sb.append(' ')
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    internal fun esc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(c)
        }
        return sb.toString()
    }
}
