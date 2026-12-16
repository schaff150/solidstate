package io.github.schaff150.solidstate

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Online lookups for the facts: what Wikipedia says about the album and the artist. Each answer, "nothing found" included, is kept on the TV,
 * so an album is looked up once. Network trouble keeps nothing and is tried again next time.
 * Ported from the Vinyl Player server (enrich.py).
 */
class Enricher(private val web: Web, private val dir: File) {
    private val I = RegexOption.IGNORE_CASE

    private fun cached(key: String, name: String, look: () -> JSONObject): JSONObject? {
        val f = File(dir, "$key.$name.json")
        if (f.length() > 0) try { return JSONObject(f.readText()) } catch (e: JSONException) { f.delete() }
        val got = try { look() } catch (e: IOException) { return null }
        dir.mkdirs()
        f.writeText(got.toString())
        return got
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** A Wikipedia page's summary, or null when there is no such page. A busy Wikipedia throws, so "no page" is never kept for it. */
    private fun summary(title: String): JSONObject? {
        val r = web.get("https://en.wikipedia.org/api/rest_v1/page/summary/" + enc(title.replace(' ', '_')))
        if (r.code == 429 || r.code >= 500) throw IOException("Wikipedia answered ${r.code}")
        return if (r.ok) r.json() else null
    }

    /**
     * The album's own Wikipedia page: {title, extract, url}, or null. Same-named pages trip this up
     * (the film of the album, the title song), so pages named after the album itself win, the artist
     * must be named in the lead, and the year breaks ties.
     */
    fun wikipedia(key: String, artist: String, title: String, year: Int?): JSONObject? = cached(key, "wiki") {
        val want = Text.plain(title)
        val y = year?.toString() ?: ""
        var best: JSONObject? = null
        var bestScore = -1
        val seen = HashSet<String>()
        // the album's own page by its likely names first: search ranks side articles above it at times
        val direct = listOf("$title ($artist album)", "$title (album)", title)
        for (q in listOf("", "$title ($artist album)", "$title $artist album")) {
            val hits = if (q.isEmpty()) direct else {
                val r = web.get("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" + enc(q) + "&srlimit=5&format=json")
                if (!r.ok) throw IOException("Wikipedia answered ${r.code}")
                r.json().optJSONObject("query")?.list("search")?.mapNotNull { it.str("title") } ?: emptyList()
            }
            for (hit in hits) {
                if (hit in seen || !Text.plain(hit).contains(want.take(10)) || Regex("\\((soundtrack|film|song)\\)", I).containsMatchIn(hit)) continue
                seen.add(hit)
                val named = Text.plain(hit.replace(Regex("\\s*\\([^)]*album\\)$"), "")) == want
                if (bestScore >= 2 && !named) continue              // already have the album's own page
                val s = summary(hit) ?: continue                     // a guessed name with no page
                val text = s.str("extract") ?: ""
                val lead = Facts.sentences(text).take(2).joinToString(" ").ifEmpty { text.take(300) }
                // the artist is named in the lead (Ben E. King's album isn't the Drifters')
                if (s.str("type") == "disambiguation" || !Text.plain(lead).contains(Text.plain(artist.trim().split(" ").last()))) continue
                // the title track's page ("Against the Wind" is a song...)
                if (Regex("\\bis an? (\\w+ )?(song|single|instrumental)\\b", I).containsMatchIn(text.take(250))) continue
                val score = (if (named) 2 else 0) + (if (y.isEmpty() || text.contains(y)) 1 else 0)
                if (score > bestScore) {
                    bestScore = score
                    best = JSONObject().put("title", s.str("title") ?: hit).put("extract", text)
                        .put("url", s.optJSONObject("content_urls")?.optJSONObject("desktop")?.str("page") ?: JSONObject.NULL)
                }
                if (score == 3) return@cached best!!
            }
        }
        best ?: JSONObject().put("title", JSONObject.NULL)
    }?.takeIf { it.str("title") != null }

    /** The whole article as plain text with == headings ==, for the story cards and the song notes. */
    fun article(key: String, wikiTitle: String): String? = cached(key, "wikimore") {
        val r = web.get(
            "https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exsectionformat=wiki&titles=" +
                enc(wikiTitle) + "&redirects=1&format=json&formatversion=2", maxBytes = 8 shl 20
        )
        if (!r.ok) throw IOException("Wikipedia answered ${r.code}")
        val page = r.json().optJSONObject("query")?.list("pages")?.firstOrNull()
        JSONObject().put("title", wikiTitle).put("text", page?.str("extract") ?: "")
    }?.takeIf { it.str("title") == wikiTitle }?.str("text")

    /** A line or two about the artist: their own Wikipedia page, only when it plainly describes musicians. */
    fun artist(key: String, name: String): String? {
        val n = name.trim()
        if (n.isEmpty() || Regex("various|various artists|soundtrack|unknown artist", I).matches(n)) return null
        return cached(key, "artist") {
            val names = listOf(n, n.split(Regex("\\s+(?:&|and|with)\\s+"))[0]).distinct()       // "Bob Seger & The Silver Bullet Band"
            // the plain name usually lands on the artist; a qualifier only when it's a city, a country or a word
            val tries = names.flatMap { listOf(it, "$it (band)", "$it (musician)", "$it (singer)") }
            val wanted = names.map { Text.plain(it) }.toSet()
            for ((k, title) in tries.withIndex()) {
                if (k > 0) Thread.sleep(300)                          // Wikipedia answers bursts with 429
                val s = summary(title) ?: continue
                val text = s.str("extract") ?: ""
                val first = text.split(". ")[0]                       // "Chicago is a city..." must not pass for the band
                if (s.str("type") == "disambiguation" || !MUSICIANS.containsMatchIn(first)) continue
                // a redirect to "List of Billy Joel band members" and the like
                if (Text.plain((s.str("title") ?: "").replace(Regex("\\s*\\([^)]*\\)$"), "")) !in wanted) continue
                return@cached JSONObject().put("title", s.str("title")).put("extract", text)
            }
            JSONObject().put("title", JSONObject.NULL)
        }?.takeIf { it.str("title") != null }?.str("extract")
    }

    private companion object {
        val MUSICIANS = Regex(
            "\\b(band|singer|musician|songwriter|rapper|group|duo|trio|composer|guitarist|pianist|" +
                "orchestra|ensemble|vocalist|record producer|DJ)\\b", RegexOption.IGNORE_CASE
        )
    }
}

/**
 * Pictures from outside (Cover Art Archive sleeve scans), fetched once and kept on the TV
 * up to a size cap; the ones looked at longest ago go first. Only the few sites the lookups use
 * are ever fetched, so the page cannot be made to fetch anything else through here.
 * The cap can change while the app runs (Settings > Storage, see Storage).
 */
class ImageCache(private val dir: File, private val web: Web, capBytes: Long = CAP_BYTES) {
    @Volatile var capBytes = capBytes
        private set

    /** A new cap, kept to at once: the pictures looked at longest ago go until the rest fit. */
    fun resize(cap: Long) = synchronized(this) { capBytes = cap; trim(keep = null) }

    fun usedBytes(): Long = pictures().sumOf { it.length() }

    /** Every picture gone; each is fetched again the next time a record wants it. */
    fun clear() = synchronized(this) { for (f in pictures()) { f.delete(); File(dir, f.name + ".type").delete() } }

    private fun pictures(): List<File> = dir.listFiles { f -> !f.name.contains('.') }?.toList() ?: emptyList()

    fun allowed(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return false }
        val host = u.host?.lowercase() ?: return false
        return u.scheme == "https" && (host in HOSTS || host.endsWith(".archive.org"))
    }

    /** The picture's file and its type, or null when it is not one of ours to fetch or is not a picture. */
    fun get(url: String): Pair<File, String>? {
        if (!allowed(url)) return null
        val name = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, name)
        val type = File(dir, "$name.type")
        synchronized(this) {
            if (file.length() > 0) {
                file.setLastModified(System.currentTimeMillis())
                return file to (if (type.exists()) type.readText() else "image/jpeg")
            }
        }
        val r = try { web.get(url, maxBytes = 12 shl 20) } catch (e: IOException) { return null }
        if (!r.ok || !r.type.startsWith("image/") || r.body.isEmpty()) return null
        synchronized(this) {
            dir.mkdirs()
            val part = File(dir, "$name.part")
            part.writeBytes(r.body)
            type.writeText(r.type)
            if (!part.renameTo(file)) { part.delete(); return null }
            trim(keep = file)
        }
        return file to r.type
    }

    private fun trim(keep: File?) {
        var total = 0L
        for (f in pictures().sortedByDescending { it.lastModified() }) {
            total += f.length()
            if (total > capBytes && f != keep) { f.delete(); File(dir, f.name + ".type").delete() }
        }
    }

    companion object {
        /** The usual cap; Settings > Storage halves or doubles it. */
        const val CAP_BYTES = 200L * 1024 * 1024
        private val HOSTS = setOf("coverartarchive.org", "archive.org", "upload.wikimedia.org")
    }
}
