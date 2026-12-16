package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject

/**
 * The cards beside the deck: what Wikipedia says about the album, its songs and the artist, and
 * the credits MusicBrainz holds. Built only from text we actually fetched; nothing is made up.
 * Ported from the Vinyl Player server (enrich.py).
 */
object Facts {
    /** Wikipedia's text is free to reuse with its name and licence shown, so every card of it says so. */
    const val WIKIPEDIA = "Wikipedia (CC BY-SA)"
    const val MUSICBRAINZ = "MusicBrainz"

    class Card(val head: String, val lines: List<String>, val src: String) {
        fun json(): JSONObject = JSONObject().put("head", head).put("lines", JSONArray(lines)).put("src", src)
    }

    private val I = RegexOption.IGNORE_CASE

    // no break after a title abbreviation: "Sgt. Pepper's", "Mr. Kite", "Dr. Hook", "St. Elsewhere", or inside "Op. 32"
    private val SENTENCE_END = Regex(
        "(?<!\\bSgt\\.)(?<!\\bMr\\.)(?<!\\bMrs\\.)(?<!\\bDr\\.)(?<!\\bSt\\.)(?<!\\bJr\\.)(?<!\\bMs\\.)(?<!\\bvs\\.)(?<!\\bNo\\.)(?<!\\b[Oo]p\\.)(?<!\\b[A-Z]\\.)" +
            "(?<=[.!?])\\s+(?=[A-Z0-9\"'“])"
    )

    fun sentences(text: String): List<String> = SENTENCE_END.split(text.trim()).filter { it.length > 25 }

    // Sections are read in article order and each gives its one or two most interesting sentences.
    private val SKIP_SECTION = Regex(
        "track ?list|personnel|^charts?$|weekly|year-end|certification|references|^notes|external|" +
            "see also|bibliography|credits|release history|further reading|sources|footnotes|citations|" +
            "formats?$|tour dates|box office", I
    )
    // first match wins, so "Recording and release" reads as the studio and "Reception and legacy" as reviews
    private val SECTION_HEADS = listOf(
        Regex("recording|production|sessions?|studio", I) to "In the studio",
        Regex("artwork|packaging|cover|sleeve|design|photograph|title", I) to "The cover story",
        Regex("commercial|chart|sales", I) to "On the charts",
        Regex("critical|reception|reviews?", I) to "What the critics said",
        Regex("legacy|influence|accolades|awards?|rankings?|retrospective|anniversary|reissue|grammy|honou?rs", I) to "Its legacy",
        Regex("release|promotion|singles?|marketing|tour", I) to "Out in the world",
        Regex("writing|composition|music|lyrics|songs?|themes?|style|concept|content", I) to "The songs",
        Regex("background|conception|origins?|history|development", I) to "How it came about",
    )
    // sentences that lean on the one before ("He said...", "This led to...") or sit in a first-person block quote
    private val LEANS = Regex(
        "^(He|She|It|They|This|These|Those|That|His|Her|Its|Their|Them|I|I'm|I've|We|My|Our|You|" +
            "However|Also|But|And|So|Instead|Despite|In addition|Both|The two|The latter|The former|" +
            "Additionally|Furthermore|Meanwhile|Nevertheless|Still|Then|Thus|Such|The song|The track|The single|" +
            "The same)\\b"
    )
    private val FIRST_PERSON = Regex("\\b(I|I'm|I've|I'd|I'll|me|my|My|we|We|our|Our|us)\\b")
    private val SAID = Regex("\\b(said|says|recalled|explained|called|described|wrote|told|remembered|admitted|joked|claimed|insisted|noted)\\b")
    private val STRIKING = Regex(
        "\\b(millions?|platinum|gold|number[- ]one|No\\. ?1|top (ten|five|three|40|forty|20|twenty)|Grammys?|" +
            "weeks?|days?|hours?|minutes|takes?|first|only|never|originally|actually|accident|nicknamed|" +
            "inspired|banned|famous|reportedly|overdub\\w*|demos?|ranked|greatest|best[- ]selling|sold|" +
            "rejected|scrapped|borrowed|named after|refused|improvis\\w+|secret|unusual|by chance)\\b", I
    )
    private val QUOTED = Regex("[\"“][^\"”]{12,}[\"”]")
    private val ANY_QUOTE = Regex("[\"“][^\"”]*[\"”]")
    private val CONNECTIVE = Regex("^(Additionally|However|Also|Meanwhile|Furthermore|In addition|Moreover|Similarly|Likewise),\\s+")
    private val HEADING = Regex("^(={2,5})\\s*(.+?)\\s*\\1\\s*$")
    private val SONG_HEADING = Regex("^[\"“].+[\"”]$")
    private val STARTS_WELL = Regex("^[\"“]?[A-Z0-9]")

    private fun interest(s: String): Int {
        var sc = 0
        if (QUOTED.containsMatchIn(s) && SAID.containsMatchIn(s)) sc += 3       // someone who was there, in their own words
        sc += 2 * minOf(2, STRIKING.findAll(s).count())
        if (s.any { it.isDigit() }) sc += 1
        return sc
    }

    private fun standalone(s: String): String {
        val t = CONNECTIVE.replaceFirst(s, "")
        return if (t != s) t.replaceFirstChar { it.uppercase() } else s
    }

    /** A sentence that stands on its own: quotes balanced, and nobody speaking in the first person outside quote marks. */
    private fun whole(s: String): Boolean {
        if (s.count { it == '"' } % 2 != 0 || s.count { it == '“' } != s.count { it == '”' } || !STARTS_WELL.containsMatchIn(s)) return false
        return !FIRST_PERSON.containsMatchIn(ANY_QUOTE.replace(s, ""))
    }

    private fun usable(s: String): Boolean =
        s.length in 60..260 && !LEANS.containsMatchIn(s) && !s.trimEnd().endsWith(":") && !s.trimEnd().endsWith(",") &&
            "[citation" !in s && whole(s)

    private fun seenKey(s: String) = Text.plain(s).take(80)

    /** (heading, sentences) in article order, from a plain-text article with == headings ==. The lead is left out. */
    fun sections(text: String): List<Pair<String, List<String>>> {
        val out = ArrayList<Pair<String, List<String>>>()
        var top = ""
        var sub = ""
        val buf = ArrayList<String>()

        fun flush() {
            if (buf.isNotEmpty() && !SKIP_SECTION.containsMatchIn(top) && !(sub.isNotEmpty() && SKIP_SECTION.containsMatchIn(sub))) {
                val name = sub.ifEmpty { top }
                // a subsection about one song is named for it
                var head: String? = if (sub.isNotEmpty() && SONG_HEADING.matches(sub)) sub.trim('"', '“', '”') else null
                if (head == null) head = SECTION_HEADS.firstOrNull { (pat, _) -> pat.containsMatchIn(name) || (sub.isNotEmpty() && pat.containsMatchIn(top)) }?.second
                if (top.isNotEmpty()) {
                    val ss = buf.flatMap { sentences(it) }.map { standalone(it) }
                    if (ss.isNotEmpty()) out.add((head ?: name) to ss)
                }
            }
            buf.clear()
        }

        for (line in text.split("\n")) {
            val m = HEADING.find(line)
            if (m != null) {
                flush()
                if (m.groupValues[1].length == 2) { top = m.groupValues[2]; sub = "" } else sub = m.groupValues[2]
                continue
            }
            if (line.isNotBlank()) buf.add(line.trim())
        }
        flush()
        return out
    }

    private fun bareSongTitle(t: String) = t.replace(Regex("\\s*[(\\[].*?[)\\]]\\s*$"), "").trim()

    /** Track position -> what the article says about that song, shown as the song starts. */
    fun songs(tracks: List<Pair<String, String>>, article: String?, skip: MutableSet<String>): Map<String, List<String>> {
        if (article.isNullOrEmpty()) return emptyMap()
        val all = sections(article).flatMap { it.second }
        val out = LinkedHashMap<String, List<String>>()
        for ((pos, raw) in tracks) {
            val title = bareSongTitle(raw)
            if (title.length < 3 || pos.isEmpty()) continue
            val pat = Regex("[\"“]" + Regex.escape(title) + "[,.!?]?[\"”]", I)
            val hits = all.withIndex().filter { (_, s) -> pat.containsMatchIn(s) && s.length in 50..300 && seenKey(s) !in skip && whole(s) }
            if (hits.isEmpty()) continue
            val best = hits.sortedWith(compareBy({ -interest(it.value) }, { it.index })).take(2).sortedBy { it.index }
            val lines = arrayListOf(best[0].value)
            if (best.size > 1 && best[0].value.length + best[1].value.length <= 300) lines.add(best[1].value)
            lines.forEach { skip.add(seenKey(it)) }
            out[pos] = lines
        }
        return out
    }

    /** Cards from the article's sections: background, the sessions, the cover, the charts, the critics, the legacy. */
    fun story(article: String?, skip: MutableSet<String>, limit: Int = 10): List<Card> {
        if (article.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Card>()
        val perHead = HashMap<String, Int>()
        for ((head, ss) in sections(article)) {
            val had = perHead[head] ?: 0
            if (had >= 2) continue
            val cand = ss.withIndex().filter { (_, s) -> usable(s) && seenKey(s) !in skip }
            var picked = cand.filter { interest(it.value) > 0 }.sortedWith(compareBy({ -interest(it.value) }, { it.index })).take(2)
            if (picked.isEmpty() && cand.isNotEmpty()) picked = cand.take(1)
            if (picked.isEmpty()) continue
            val lines = picked.sortedBy { it.index }.map { it.value }
            val cards = if (lines.size == 1 || lines.sumOf { it.length } <= 280) listOf(lines) else lines.map { listOf(it) }
            for (c in cards.take(2 - had)) {
                out.add(Card(head, c, WIKIPEDIA))
                perHead[head] = (perHead[head] ?: 0) + 1
                c.forEach { skip.add(seenKey(it)) }
            }
        }
        return out.take(limit)
    }

    fun artist(name: String, extract: String?): Card? {
        if (extract.isNullOrEmpty()) return null
        var ss = sentences(extract).filter { it.length <= 240 }.take(2)
        if (ss.isEmpty()) return null
        if (ss.sumOf { it.length } > 300) ss = ss.take(1)
        return Card("About $name", ss, WIKIPEDIA)
    }

    /** How the album on the music server differs from the LP whose sides it borrowed. */
    fun notQuiteTheLp(extra: Int, extraSides: List<String>, lpMissing: List<String>): Card? {
        val notes = ArrayList<String>()
        if (extra > 0) {
            val where = when {
                extraSides.isEmpty() -> "extra sides"
                extraSides.size == 1 -> "side ${extraSides[0]}"
                else -> "sides ${extraSides.dropLast(1).joinToString(", ")} and ${extraSides.last()}"
            }
            notes.add("Your copy has $extra ${if (extra == 1) "song" else "songs"} the LP didn't; ${if (extra == 1) "it plays" else "they play"} on $where, after the LP's own sides.")
        }
        if (lpMissing.isNotEmpty()) {
            val more = if (lpMissing.size > 4) " and ${lpMissing.size - 4} more" else ""
            notes.add("The LP also had ${lpMissing.take(4).joinToString(", ")}$more, not in your copy, so the record goes without.")
        }
        return if (notes.isEmpty()) null else Card("Not quite the LP", notes, MUSICBRAINZ)
    }

    /**
     * (cards that cycle, track position -> lines shown as each song starts). The lead cards (the
     * differences, the summary) come first, then the story from the rest of the article alternates
     * with the credits, so neither comes in a lump.
     */
    fun build(record: JSONObject, summary: String?, article: String?, artistExtract: String?): Pair<List<Card>, Map<String, List<String>>> {
        val lead = ArrayList<Card>()
        val rest = ArrayList<Card>()
        record.optJSONObject("differences")?.let { d ->
            notQuiteTheLp(d.optInt("extra"), d.optJSONArray("extra_sides").strings(), d.optJSONArray("lp_missing").strings())?.let { lead.add(it) }
        }
        val skip = HashSet<String>()
        if (!summary.isNullOrEmpty()) {
            val ss = sentences(summary)
            ss.forEach { skip.add(seenKey(it)) }
            var i = 0
            while (i < minOf(ss.size, 6)) {
                lead.add(Card(if (i == 0) record.optString("title") else "The story", ss.subList(i, minOf(i + 2, ss.size)), WIKIPEDIA))
                i += 2
            }
        }
        val tracks = record.list("tracks").map { (it.str("pos") ?: "") to (it.str("title") ?: "") }
        val songs = songs(tracks, article, skip)          // song sentences wait for their song, so the cards don't repeat them
        val story = story(article, skip)
        artist(record.optString("artist"), artistExtract)?.let { rest.add(it) }
        val credits = record.list("credits")
        val producers = credits.filter { (it.str("role") ?: "").startsWith("Producer") }.mapNotNull { it.str("name") }.distinct()
        val art = credits.filter { Regex("Design|Photograph|Artwork|Painting|Illustration|Cover").containsMatchIn(it.str("role") ?: "") }
            .map { "${it.str("role")}: ${it.str("name")}" }.distinct()
        if (producers.isNotEmpty()) rest.add(Card("Behind the glass", listOf("Produced by ${producers.joinToString(", ")}."), MUSICBRAINZ))
        if (art.isNotEmpty()) rest.add(Card("The sleeve", art.take(3), MUSICBRAINZ))
        val genres = record.optJSONArray("genres").strings()
        if (genres.isNotEmpty()) rest.add(Card("Filed under", listOf(genres.joinToString(" · ")), MUSICBRAINZ))
        val mixed = ArrayList<Card>()
        for (k in 0 until maxOf(story.size, rest.size)) {
            story.getOrNull(k)?.let { mixed.add(it) }
            rest.getOrNull(k)?.let { mixed.add(it) }
        }
        return (lead + mixed) to songs
    }
}
