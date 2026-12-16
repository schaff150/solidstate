package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

/**
 * The vinyl smarts: what turns an album on a music server into a record. Where the LP's sides
 * broke, the year it first came out, who played on it, its label's colour, its sleeve and its story.
 *
 * An album is looked up the first time it is opened and the answer is kept on the TV for good
 * (`dir`); only pictures live in the cache the system may empty. Nothing here ever stops a record
 * from playing: with no internet the sides are cut by running time and the lookup waits for next time.
 */
class Smarts(
    private val web: Web,
    private val dir: File,
    cacheDir: File,
    /** A picture's pixels as 0xRRGGBB, a few hundred of them: enough to tell its main colour. Null when it cannot be read. */
    private val pixels: (ByteArray) -> IntArray?,
) {
    val images = ImageCache(File(cacheDir, "img"), web)
    private val pressings = Pressings(web)
    private val lookups = File(dir, "lookups")
    private val enricher = Enricher(web, File(dir, "facts"))
    private val yearsFile = File(dir, "years.json")
    private val years = ConcurrentHashMap<String, Int>()
    private val coverColours = ConcurrentHashMap<String, String>()
    private val locks = ConcurrentHashMap<String, Any>()
    @Volatile private var quietUntil = 0L

    init {
        try {
            val j = JSONObject(yearsFile.readText())
            for (k in j.keys()) years[k] = j.getInt(k)
        } catch (e: IOException) {
        } catch (e: JSONException) {
        }
    }

    /** The year the album first came out, once it has been looked up. The shelf shows it in place of a reissue's year. */
    fun year(albumId: String): Int? = years[albumId]

    /** True once the album has been looked up, whatever was found: opening it again is quick. */
    fun looked(albumId: String): Boolean =
        years.containsKey(albumId) || lookups.listFiles { f -> f.name.startsWith(safe(albumId) + "-") }?.isNotEmpty() == true

    /** Changes when another album's year is learned, so the shelf knows to redraw. */
    fun known(): Int = years.size

    /** A different music server or user: the album ids mean nothing any more. */
    fun clear() {
        dir.deleteRecursively()
        years.clear()
        coverColours.clear()
    }

    /**
     * What MusicBrainz knows of this album (see Pressings.find), from the TV's own copy when it was
     * looked up before. Null when it knows nothing, or cannot be asked right now.
     */
    fun lookup(album: Album, songs: List<Song>): JSONObject? {
        val key = safe(album.id)
        val file = File(lookups, key + "-" + sha1(album.id + "|" + songs.map { it.id }.sorted().joinToString("|")).take(12) + ".json")
        synchronized(locks.computeIfAbsent(album.id) { Any() }) {
            val now = System.currentTimeMillis()
            try {
                val kept = JSONObject(file.readText())
                if (!kept.optBoolean("none")) return kept
                if (now - kept.optLong("at") < ASK_AGAIN_MS) return null     // not on MusicBrainz; it may be one day
            } catch (e: IOException) {
            } catch (e: JSONException) {
            }
            if (now < quietUntil) return null
            val have = songs.map { Pressings.Have(it.id, Titles.song(it.title), it.seconds) }
            val discs = songs.map { it.disc }.distinct().sorted()
            // a deluxe set's first disc is usually the LP itself; then every song
            val sets = (if (discs.size > 1) listOf(have.filterIndexed { i, _ -> songs[i].disc == discs[0] }) else emptyList()) + listOf(have)
            val got = try {
                pressings.find(album.title, album.artist, album.mbAlbum, album.mbGroup, sets)
            } catch (e: IOException) {
                quietUntil = now + QUIET_MS       // no internet, or MusicBrainz is away: don't make every album wait for it
                return null
            }
            val keep = (got ?: JSONObject().put("none", true)).put("at", now)
            lookups.mkdirs()
            lookups.listFiles { f -> f.name.startsWith("$key-") }?.forEach { it.delete() }
            file.writeText(keep.toString())
            got?.optInt("original_year", 0)?.takeIf { it > 0 }?.let { y ->
                if (years.put(album.id, y) != y) saveYears()
            }
            return got
        }
    }

    @Synchronized private fun saveYears() {
        dir.mkdirs()
        val part = File(dir, "years.json.part")
        part.writeText(JSONObject(years as Map<*, *>).toString())
        if (!part.renameTo(yearsFile)) { yearsFile.delete(); part.renameTo(yearsFile) }
    }

    /** The label's paper and ink: the record company's own colour when it is a well-known one, the cover's otherwise. */
    fun labelColour(album: Album, label: String?, source: MusicSource): JSONObject? {
        LabelColours.forLabel(label)?.let { return it }
        val colourKey = album.id + "|" + (album.coverVersion ?: "")
        coverColours[colourKey]?.let { return LabelColours.colour(it) }
        if (!album.hasCover) return null
        val bg = try {
            val c = source.openCover(album, 64)
            try {
                if (c.responseCode != 200) return null
                val bytes = c.inputStream.use { it.readBytes() }
                LabelColours.fromPixels(pixels(bytes) ?: return null) ?: return null
            } finally {
                c.disconnect()
            }
        } catch (e: IOException) {
            return null
        } catch (e: RuntimeException) {       // a picture the TV cannot read
            return null
        }
        coverColours[colourKey] = bg
        return LabelColours.colour(bg)
    }

    /**
     * The sleeve pictures and the fact cards for one record. The first call goes online (Wikipedia);
     * the answers are kept, so later calls come from the TV.
     */
    fun extras(rid: String, albumId: String, record: JSONObject, images: JSONArray, cover: String?): JSONObject {
        val key = safe(albumId)
        val artist = record.optString("artist")
        val title = record.optString("title")
        val year = record.optInt("original_year", 0).takeIf { it > 0 }
        // iTunes covers are gone (Apple's terms allow them only beside a link to its store): an older version's kept answer is dropped.
        File(dir, "facts/$key.itunes.json").delete()
        val about = later { enricher.artist(key, artist) }
        val wiki = later { enricher.wikipedia(key, artist, title, year) }.get()
        val article = wiki?.str("title")?.let { t -> later { enricher.article(key, t) }.get() }

        // The front: the music server's own cover; else the Cover Art Archive's front scan (the gallery's
        // "primary", which then leads); else the sleeve the in-app service draws.
        val slides = JSONArray()
        if (cover != null) slides.put(JSONObject().put("src", cover).put("cap", "Front cover"))
        val gallery = images.objects().filter { !(it.str("type") == "primary" && slides.length() > 0) && this.images.allowed(it.str("uri") ?: "") }
            .sortedBy { if (it.str("type") == "primary") 0 else 1 }
        for ((i, im) in gallery.withIndex()) {
            val cap = when {
                im.str("type") == "primary" -> "Front cover"
                im.str("cap") != null -> "Cover Art Archive · ${im.str("cap")}"
                else -> "Cover Art Archive · ${i + 1} of ${gallery.size}"
            }
            slides.put(JSONObject().put("src", img(im.getString("uri"))).put("cap", cap))
        }
        // No cover anywhere: the sleeve the in-app service draws (LocalServer answers the cover address with it).
        if (slides.length() == 0) slides.put(JSONObject().put("src", "/api/records/$rid/cover").put("cap", "Front cover"))
        val (cards, songs) = Facts.build(record, wiki?.str("extract"), article, about.get())
        val songJson = JSONObject()
        for ((pos, lines) in songs) songJson.put(pos, JSONArray(lines))
        return JSONObject()
            .put("slides", slides)
            .put("facts", JSONArray(cards.map { it.json() }))
            .put("songs", songJson)
            .put("wiki", if (wiki == null) JSONObject.NULL else JSONObject().put("title", wiki.str("title")).put("url", wiki.str("url") ?: JSONObject.NULL))
    }

    private fun img(url: String) = "/api/img?u=" + URLEncoder.encode(url, "UTF-8")

    /** Run a lookup beside the others; a failure of any kind is "nothing found this time". */
    private fun <T> later(work: () -> T?): FutureTask<T?> {
        val task = FutureTask(Callable { try { work() } catch (e: Exception) { null } })
        thread(isDaemon = true, name = "solidstate-lookup") { task.run() }
        return task
    }

    companion object {
        const val ASK_AGAIN_MS = 30L * 24 * 3600 * 1000
        const val QUIET_MS = 2 * 60_000L

        private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' }
        private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
