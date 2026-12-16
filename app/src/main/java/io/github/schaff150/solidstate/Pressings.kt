package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds a real vinyl pressing of an album on MusicBrainz, so its sides turn over where the LP did.
 * MusicBrainz holds vinyl releases with their side positions (A1, A2 ... B4), labels, catalogue
 * numbers, performers and writers, and the year the album first came out; the Cover Art Archive
 * holds their sleeve scans. Ported from the Vinyl Player server (musicbrainz.py).
 *
 * Good manners: one request a second, and the app says who it is in every request (see RealWeb).
 */
class Pressings(private val web: Web) {
    /** One of the music server's songs, as the matcher sees it. */
    class Have(val id: String, val title: String, val seconds: Double)

    private val gate = Any()
    private var last = 0L

    /** One MusicBrainz request, kept a second apart from the one before. Null when MusicBrainz has no such thing. */
    private fun mb(path: String): JSONObject? {
        var code = 0
        for (attempt in 0 until 4) {
            val r = synchronized(gate) {
                val wait = last + GAP_MS - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                last = System.currentTimeMillis()
                web.get("$MB/$path${if ('?' in path) '&' else '?'}fmt=json")
            }
            code = r.code
            if (r.ok) return r.json()
            if (code == 404 || code == 400) return null
            if (code == 503 || code == 429) { Thread.sleep(1500L * (attempt + 1)); continue }
            break
        }
        throw IOException("MusicBrainz answered $code")
    }

    /**
     * What MusicBrainz knows of this album. `sets` are the song lists to try against a pressing, in
     * order (disc 1 alone, then every song). The answer always carries what was found of the album
     * itself ("original_year", "label"); "tracks" and "pressing" are there only when a vinyl
     * pressing's songs matched. Null when MusicBrainz does not know the album. Throws on network trouble.
     */
    fun find(title: String, artist: String, mbRelease: String?, mbGroup: String?, sets: List<List<Have>>): JSONObject? {
        var group = mbGroup?.takeIf { MBID.matches(it) }
        val release = mbRelease?.takeIf { MBID.matches(it) }
        if (group == null && release != null)
            group = mb("release/$release?inc=release-groups")?.optJSONObject("release-group")?.str("id")
        if (group != null) fromGroup(group, release, sets)?.let { return it }
        var fallback: JSONObject? = null
        for (g in search(title, artist)) {
            if (g == group) continue
            val got = fromGroup(g, release, sets) ?: continue
            if (got.has("tracks")) return got
            if (fallback == null) fallback = got
        }
        return fallback
    }

    /** Albums of this name by this artist, best first: at most two are worth a look. */
    private fun search(title: String, artist: String): List<String> {
        val t = Titles.forSearch(title)
        if (t.isEmpty() || artist.isBlank() || NOBODY.matches(artist.trim())) return emptyList()
        val q = "releasegroup:\"${esc(t)}\" AND artist:\"${esc(artist)}\""
        val groups = mb("release-group?query=" + enc(q) + "&limit=8")?.list("release-groups") ?: return emptyList()
        val wantT = Text.norm(t)
        val wantA = Text.norm(artist)
        return groups.filter { g ->
            val type = g.str("primary-type")
            val by = Text.norm(g.list("artist-credit").joinToString("") { (it.str("name") ?: "") + (it.str("joinphrase") ?: "") })
            g.optInt("score") >= 85 && (type == null || type == "Album" || type == "EP") &&
                Text.ratio(Text.norm(g.str("title")), wantT) >= 0.85 &&
                (by.contains(wantA.take(10)) || wantA.contains(by.take(10))) &&
                "Compilation" !in g.optJSONArray("secondary-types").strings()
        }.take(2).mapNotNull { it.str("id") }
    }

    private fun fromGroup(group: String, tagged: String?, sets: List<List<Have>>): JSONObject? {
        val rels = mb("release?release-group=$group&inc=media+labels+release-groups&limit=100")?.list("releases") ?: return null
        if (rels.isEmpty()) return null
        fun year(r: JSONObject) = r.str("date")?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        // Earliest first; then official, the countries most pressings came from, and the most sleeve scans.
        val ranked = rels.sortedWith(
            compareBy<JSONObject> { year(it) ?: "9999" }
                .thenBy { it.str("status") != "Official" }
                .thenBy { COUNTRIES.indexOf(it.str("country") ?: "ZZ").let { i -> if (i < 0) 99 else i } }
                .thenBy { -(it.optJSONObject("cover-art-archive")?.optInt("count") ?: 0) }
        )
        val first = rels.firstNotNullOfOrNull { it.optJSONObject("release-group")?.str("first-release-date") }?.take(4)?.toIntOrNull()
            ?: ranked.firstNotNullOfOrNull { year(it)?.toIntOrNull() }
        val base = JSONObject().put("group", group)
        if (first != null) base.put("original_year", first)
        ranked.firstNotNullOfOrNull { labelOf(it) }?.let { base.put("label", it) }

        val vinyl = ranked.filter { r -> r.list("media").let { m -> m.isNotEmpty() && m.all { (it.str("format") ?: "").contains("Vinyl") } } }
        // A download tagged as one particular vinyl pressing gets that pressing; otherwise the three likeliest.
        val tries = (vinyl.filter { it.str("id") == tagged } + vinyl.filter { it.str("id") != tagged }.take(3)).take(3)
        for (r in tries) {
            val got = fromRelease(r.str("id") ?: continue, sets) ?: continue
            for (k in got.keys()) base.put(k, got.get(k))
            if (!base.has("original_year")) got.optJSONObject("pressing")?.str("year")?.toIntOrNull()?.let { base.put("original_year", it) }
            return base
        }
        return base
    }

    private fun labelOf(r: JSONObject): String? = r.list("label-info").firstNotNullOfOrNull { it.optJSONObject("label")?.str("name") }

    private fun fromRelease(rid: String, sets: List<List<Have>>): JSONObject? {
        val d = mb("release/$rid?inc=recordings+artist-credits+labels+recording-level-rels+artist-rels+work-rels+work-level-rels+genres+release-groups")
            ?: return null
        val vt = ArrayList<JSONObject>()
        for (m in d.list("media")) for (t in m.list("tracks")) {
            val num = (t.str("number") ?: "").trim()
            val pm = POS.matchEntire(num) ?: return null          // numbered 1, 2, 3...: no side breaks to borrow
            val rec = t.optJSONObject("recording") ?: JSONObject()
            val credits = JSONArray()
            val seen = HashSet<String>()
            fun credit(rel: JSONObject) {
                val role = role(rel) ?: return
                val who = rel.optJSONObject("artist")?.str("name") ?: return
                if (seen.add("$role|$who")) credits.put(JSONObject().put("role", role).put("name", who))
            }
            for (rel in rec.list("relations")) {
                credit(rel)
                if (rel.str("type") == "performance") rel.optJSONObject("work")?.list("relations")?.forEach { credit(it) }
            }
            val by = (t.optJSONArray("artist-credit") ?: rec.optJSONArray("artist-credit")).objects().mapNotNull { it.str("name") }
            val ms = t.optLong("length", 0L).takeIf { it > 0 } ?: rec.optLong("length", 0L)
            vt.add(
                JSONObject()
                    .put("pos", if (num.last().isDigit() || num.length > 1) num else num + "1")
                    .put("side", pm.groupValues[1])
                    .put("title", t.str("title") ?: rec.str("title") ?: "Untitled")
                    .put("dur", if (ms > 0) (ms / 1000.0).roundToInt() else JSONObject.NULL)
                    .put("artists", JSONArray(by)).put("credits", credits)
            )
        }
        if (vt.size < 2 || vt.map { it.getString("pos") }.toSet().size != vt.size) return null
        val lp = vt.map { Have("", it.getString("title"), it.optDouble("dur", 0.0)) }
        // The first song list that fits wins: most of the LP's songs must be there, or it is another album.
        val (songs, m) = sets.firstNotNullOfOrNull { s -> match(lp, s).takeIf { it.size >= maxOf(2.0, 0.6 * vt.size) }?.let { s to it } } ?: return null
        val albumBy = d.list("artist-credit").mapNotNull { it.str("name") }
        for ((i, t) in vt.withIndex()) {
            t.put("song", m[i]?.let { songs[it].id } ?: JSONObject.NULL)
            if (t.optJSONArray("artists").strings() == albumBy) t.put("artists", JSONArray())
        }
        val credits = JSONArray()
        for (rel in d.list("relations")) {
            val role = role(rel) ?: continue
            val who = rel.optJSONObject("artist")?.str("name") ?: continue
            credits.put(JSONObject().put("role", role).put("name", who).put("tracks", ""))
        }
        val li = d.list("label-info").firstOrNull()
        val formats = d.list("media").map { it.str("format") ?: "Vinyl" }
        val genres = (d.list("genres").ifEmpty { d.optJSONObject("release-group")?.list("genres") ?: emptyList() })
            .sortedByDescending { it.optInt("count") }.take(3).mapNotNull { it.str("name") }.map { titleCase(it) }
        val out = JSONObject()
            .put(
                "pressing",
                JSONObject()
                    .put("label", li?.optJSONObject("label")?.str("name") ?: JSONObject.NULL)
                    .put("catno", li?.str("catalog-number") ?: JSONObject.NULL)
                    .put("country", d.str("country") ?: JSONObject.NULL)
                    .put("year", d.str("date")?.take(4) ?: JSONObject.NULL)
                    .put("format", (if (formats.size > 1) "${formats.size}×" else "") + formats.first() + ", LP")
                    .put("mb_release", rid).put("mb_url", "https://musicbrainz.org/release/$rid")
            )
            .put("tracks", JSONArray(vt)).put("credits", credits).put("genres", JSONArray(genres))
            .put("images", art(rid)).put("matched", m.size).put("of", vt.size)
        d.optJSONObject("release-group")?.str("first-release-date")?.take(4)?.toIntOrNull()?.let { out.put("original_year", it) }
        return out
    }

    /** The pressing's sleeve scans. None is a fine answer; so is the archive being away. */
    private fun art(rid: String): JSONArray {
        val out = JSONArray()
        try {
            val r = web.get("https://coverartarchive.org/release/$rid")
            if (!r.ok) return out
            for (im in r.json().list("images")) {
                val th = im.optJSONObject("thumbnails")
                val uri = th?.str("1200") ?: th?.str("large") ?: im.str("image") ?: continue
                val cap = im.optJSONArray("types").strings().joinToString(", ")
                out.put(
                    JSONObject().put("type", if (im.optBoolean("front")) "primary" else "secondary")
                        .put("uri", uri.replaceFirst(Regex("^http://"), "https://")).put("cap", cap.ifEmpty { JSONObject.NULL })
                )
                if (out.length() >= 12) break
            }
        } catch (e: IOException) {
        }
        return out
    }

    companion object {
        private const val MB = "https://musicbrainz.org/ws/2"
        private const val GAP_MS = 1100L
        private val MBID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val COUNTRIES = listOf("US", "GB", "XE", "XW", "CA", "DE", "NL", "FR", "JP")
        private val POS = Regex("([A-Z]{1,2})(\\d{0,2}[a-z]?)")
        private val NOBODY = Regex("various( artists)?|unknown artist|soundtrack", RegexOption.IGNORE_CASE)
        private val ROLES = mapOf(
            "producer" to "Producer", "engineer" to "Engineer", "mix" to "Mixed By", "mastering" to "Mastered By",
            "recording" to "Recorded By", "design" to "Design", "art direction" to "Art Direction",
            "photography" to "Photography By", "illustration" to "Illustration", "design/illustration" to "Design",
            "composer" to "Music By", "lyricist" to "Lyrics By", "writer" to "Written-By", "arranger" to "Arranged By",
            "conductor" to "Conductor", "orchestrator" to "Arranged By", "performer" to "Performer",
            "instrument arranger" to "Arranged By", "vocal arranger" to "Arranged By",
        )

        private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
        private fun titleCase(s: String) = s.split(' ').joinToString(" ") { cap(it) }
        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        private fun esc(s: String) = s.replace(Regex("([+\\-&|!(){}\\[\\]^\"~*?:\\\\/])"), "\\\\$1")

        /** A MusicBrainz relationship as the role words the deck page already reads ("Lead Guitar", "Producer"). */
        fun role(rel: JSONObject): String? {
            val type = rel.str("type") ?: return null
            val attrs = rel.optJSONArray("attributes").strings().filter { it != "additional" && it != "guest" && it != "solo" }
            return when (type) {
                "instrument" -> attrs.joinToString(", ") { cap(it.replace(Regex("\\s*\\(.*?\\)"), "")) }.ifEmpty { "Instruments" }
                "vocal" ->
                    if (attrs.isEmpty()) "Vocals"
                    else attrs.joinToString(", ") { if ("background" in it || "backing" in it || "choir" in it) "Backing Vocals" else cap(it) }
                else -> ROLES[type]
            }
        }

        /**
         * Which of the server's songs is each of the LP's: LP index -> song index. By title first
         * (one title inside the other counts; a close running time breaks ties), then by running
         * time alone, then by order when what is left over lines up.
         */
        fun match(lp: List<Have>, songs: List<Have>): Map<Int, Int> {
            class Cand(val r: Double, val i: Int, val j: Int)
            val pairs = ArrayList<Cand>()
            for ((i, v) in lp.withIndex()) {
                val nv = Text.norm(v.title)
                for ((j, s) in songs.withIndex()) {
                    val ns = Text.norm(s.title)
                    if (nv.isEmpty() || ns.isEmpty()) continue
                    var r = Text.ratio(nv, ns)
                    if (minOf(nv.length, ns.length) >= 4 && (nv in ns || ns in nv)) r = maxOf(r, 0.9)
                    if (v.seconds > 0 && s.seconds > 0 && abs(v.seconds - s.seconds) < 15) r += 0.05
                    pairs.add(Cand(r, i, j))
                }
            }
            val out = HashMap<Int, Int>()
            val used = HashSet<Int>()
            for (p in pairs.sortedWith(compareByDescending<Cand> { it.r }.thenByDescending { it.i }.thenByDescending { it.j })) {
                if (p.r >= 0.75 && p.i !in out && p.j !in used) { out[p.i] = p.j; used.add(p.j) }
            }
            if (out.size < maxOf(2.0, 0.6 * lp.size)) return out      // not this album: leave the rest alone
            // A song retitled in the tags ("Pt. 2", a translation): the one song left of the same length,
            // when it could be no other. Kept tight, or a bonus song would stand in for one the server lacks.
            fun near(i: Int, j: Int) = lp[i].seconds > 0 && songs[j].seconds > 0 && abs(lp[i].seconds - songs[j].seconds) < 3
            val openLp = lp.indices.filter { it !in out }
            val openSongs = songs.indices.filter { it !in used }
            for (i in openLp) {
                val j = openSongs.singleOrNull { it !in used && near(i, it) } ?: continue
                if (openLp.count { it !in out && near(it, j) } == 1) { out[i] = j; used.add(j) }
            }
            // What is left on both sides, when the counts agree and no running time argues: in order.
            val restLp = lp.indices.filter { it !in out }
            val restSongs = songs.indices.filter { it !in used }
            if (restLp.isNotEmpty() && restLp.size == restSongs.size &&
                restLp.zip(restSongs).all { (i, j) -> lp[i].seconds <= 0 || songs[j].seconds <= 0 || abs(lp[i].seconds - songs[j].seconds) < 6 }
            ) for ((i, j) in restLp.zip(restSongs)) out[i] = j
            return out
        }
    }
}
