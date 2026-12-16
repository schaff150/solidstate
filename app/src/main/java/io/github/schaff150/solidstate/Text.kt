package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** Comparing names and titles loosely. Ported from the Vinyl Player server (catalog.py, enrich.py). */
object Text {
    private val BRACKETS = Regex("\\(.*?\\)|\\[.*?\\]")
    private val EDITION_WORDS = Regex("\\b(remaster(ed)?|live|version|mono|stereo|edit)\\b")

    /** A title boiled down for matching: no accents, no bracketed notes, no edition words, letters and digits only. */
    fun norm(s: String?): String {
        var t = Normalizer.normalize(s ?: "", Normalizer.Form.NFKD).replace(Regex("[^\\x00-\\x7F]"), "").lowercase()
        t = BRACKETS.replace(t, " ")
        t = EDITION_WORDS.replace(t, " ")
        return t.replace(Regex("[^a-z0-9]+"), "")
    }

    /** Letters and digits only, lower case. */
    fun plain(s: String?): String = (s ?: "").lowercase().replace(Regex("[^a-z0-9]"), "")

    /**
     * How alike two strings are, 0 to 1: twice the matching characters over the total, where the
     * matches are the longest shared run, then the longest runs either side of it, and so on.
     * (The same measure as Python's difflib, which the original matcher's thresholds were tuned on.)
     */
    fun ratio(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        return 2.0 * shared(a, 0, a.length, b, 0, b.length) / (a.length + b.length)
    }

    private fun shared(a: String, alo: Int, ahi: Int, b: String, blo: Int, bhi: Int): Int {
        if (alo >= ahi || blo >= bhi) return 0
        var best = 0
        var bestA = alo
        var bestB = blo
        var prev = IntArray(bhi - blo + 1)
        for (i in alo until ahi) {
            val cur = IntArray(bhi - blo + 1)
            for (j in blo until bhi) {
                if (a[i] == b[j]) {
                    val k = prev[j - blo] + 1
                    cur[j - blo + 1] = k
                    if (k > best) { best = k; bestA = i - k + 1; bestB = j - k + 1 }
                }
            }
            prev = cur
        }
        if (best == 0) return 0
        return best + shared(a, alo, bestA, b, blo, bestB) + shared(a, bestA + best, ahi, b, bestB + best, bhi)
    }
}

/** Titles as the sleeve printed them, without what a download's tags add. */
object Titles {
    private val I = RegexOption.IGNORE_CASE
    private val ALBUM_NOTE = Regex("\\s*[(\\[][^)\\]]*(remaster|deluxe|edition|expanded|anniversary|bonus)[^)\\]]*[)\\]]", I)
    private val SEARCH_NOTE = Regex("\\s*[(\\[][^)\\]]*(remaster|deluxe|edition|expanded|version|anniversary|bonus|mono|stereo|mix)[^)\\]]*[)\\]]", I)
    private val SEARCH_TAIL = Regex("\\s+-\\s+.*(remaster|deluxe|edition).*$", I)
    private val SONG_NOTES = listOf(
        Regex("\\s*[(\\[][^)\\]]*remaster[^)\\]]*[)\\]]", I),                                                       // (Remastered 2017), [2009 Remaster]
        Regex("\\s*[(\\[](?:\\d{4}\\s+)?(?:original\\s+)?(?:album|lp|stereo|mono|explicit|clean)(?:\\s+(?:version|mix))?[)\\]]", I),   // (Album Version), (Mono)
        Regex("\\s+-\\s+(?:\\d{4}\\s+)?(?:digital\\s+)?remaster.*$", I),                                           // - 2011 Remaster
        Regex("\\s+-\\s+(?:original\\s+)?(?:album|lp)\\s+version$", I),                                            // - Album Version
        Regex("\\s+-\\s+(?:\\d{4}\\s+)?(?:stereo|mono)(?:\\s+(?:version|mix))?$", I),                              // - Mono
    )

    /** "Rumours (Super Deluxe)" -> "Rumours": the LP never had the suffix. */
    fun album(t: String): String = ALBUM_NOTE.replace(t, "").trim().ifEmpty { t.trim() }

    /** The album's name as MusicBrainz files it, for the search. */
    fun forSearch(t: String): String = SEARCH_TAIL.replace(SEARCH_NOTE.replace(t, ""), "").trim()

    /** "Walk This Way (Remastered 2017)" -> "Walk This Way". Notes that say which take it is ("Live", "Demo") stay. */
    fun song(t: String): String {
        var out = t
        for (r in SONG_NOTES) out = r.replace(out, "")
        return out.trim().ifEmpty { t.trim() }
    }
}

// ---------- org.json, the same on the TV and in the tests ----------
/** The text at a key, or null when it is missing, empty or JSON null (Android's optString answers "null" there). */
internal fun JSONObject.str(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

internal fun JSONObject.list(key: String): List<JSONObject> = optJSONArray(key).objects()

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).filter { !isNull(it) }.map { optString(it) }.filter { it.isNotEmpty() }
