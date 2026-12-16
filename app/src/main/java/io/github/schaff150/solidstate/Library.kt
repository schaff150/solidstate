package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * One music server's albums as the deck page wants them: the shelf from the list kept on the TV
 * (refreshed from the server in the background), and each album cut into sides when it is opened.
 */
class Library(
    val source: MusicSource,
    private val store: CatalogueStore,
    private val cacheDir: File,
    identity: String,
    /** The vinyl smarts (real side breaks, first-release year, label colour, sleeve and facts). */
    private val smarts: Smarts,
    /** How much room converted songs may take (Settings > Storage can change it while the app runs). */
    private val convertedCap: () -> Long = { CONVERTED_CAP_BYTES },
    /** How trouble names the server ("Jellyfin", "Navidrome"): see Trouble.serverName. */
    val serverName: String = "Your music server",
) {
    /**
     * One album as the deck sees it: the record JSON, which song sits at each position (A1, B3...),
     * and the pressing's sleeve scans for the artwork slides.
     */
    class Record(val json: JSONObject, val songs: Map<String, Song>, val album: Album, val images: JSONArray)

    private val records = ConcurrentHashMap<String, Record>()
    private val syncLock = Any()
    private val convertLocks = ConcurrentHashMap<String, Any>()
    @Volatile private var lastTry = 0L
    @Volatile private var lastDone = 0L

    @Volatile var syncing = false
        private set
    /** What went wrong with the last refresh, in plain words (Trouble), and its kind; null once one works. */
    @Volatile var lastError: String? = null
        private set
    @Volatile var lastKind: String? = null
        private set

    init {
        // A list cached for another server or another user is never shown for this one.
        // Songs converted for another server go too: two servers may well use the same ids.
        if (store.meta("source") != identity) {
            store.clear(); smarts.clear(); File(cacheDir, "converted").deleteRecursively(); store.setMeta("source", identity)
        }
    }

    fun count(): Int = store.count()

    /**
     * One album as the list on the TV has it. An album opened before the shelf caught up with the
     * server (added since the last refresh) is known from its record instead. Null when neither has it.
     */
    fun album(id: String): Album? = store.get(id) ?: records[rid(id)]?.album

    /** Changes whenever the shelf does, so the page knows when to ask for it again. */
    fun version(): String = (store.meta("synced") ?: "0") + ":" + store.count() + ":" + smarts.known()

    /**
     * The shelf, from the list on the TV. The very first time it waits for the server, and when that
     * fails there is no shelf to show at all, so the failure goes to the page (see Trouble).
     */
    fun shelf(query: String? = null): JSONArray {
        if (store.meta("synced") == null) {
            sync()
        } else {
            refresh(force = false)
        }
        // A looked-up album sits on the shelf under the year it first came out, not its reissue's.
        val list = (if (query.isNullOrBlank()) store.all() else store.search(query))
            .map { a -> smarts.year(a.id)?.takeIf { it != a.year }?.let { a.copy(year = it) } ?: a }
            .map { it.sortKey to it }.sortedBy { it.first }.map { it.second }     // each key made once: it costs, in a list of thousands
        val out = JSONArray()
        for (a in list) {
            val rid = rid(a.id)
            out.put(
                JSONObject()
                    .put("id", rid).put("artist", a.artist).put("title", a.title)
                    .put("year", a.year ?: JSONObject.NULL)
                    .put("deck", Sides.deckFor(a.year))
                    .put("playable", true)
                    // every album has a picture: the in-app service draws a sleeve for one the server has none for
                    .put("cover", coverUrl(rid, a, 320))
            )
        }
        return out
    }

    /** Bring the list up to date in the background: at most every few minutes unless forced. */
    fun refresh(force: Boolean) {
        val now = System.currentTimeMillis()
        if (syncing || (!force && now - lastTry < REFRESH_EVERY_MS)) return
        lastTry = now
        thread(isDaemon = true, name = "solidstate-sync") {
            try { sync() } catch (e: Exception) { /* kept in lastError; the shelf still shows the saved list */ }
        }
    }

    /** Read the whole album list from the server, page by page, into the store. Returns the album count. */
    fun sync(): Int {
        val asked = System.currentTimeMillis()
        synchronized(syncLock) {
            if (lastDone >= asked) return store.count()        // another caller refreshed while this one waited
            syncing = true
            try {
                val stamp = System.currentTimeMillis()
                var offset = 0
                while (true) {
                    val page = source.albums(offset, PAGE)
                    store.put(page.albums, stamp)
                    offset += PAGE
                    if (!page.more) break
                }
                // Only after every page arrived: albums the server no longer lists leave the shelf.
                store.dropOlderThan(stamp)
                store.setMeta("synced", stamp.toString())
                lastError = null
                lastKind = null
                lastDone = System.currentTimeMillis()
                lastTry = lastDone
                return store.count()
            } catch (e: Exception) {
                val t = Trouble.of(e, serverName)
                lastError = t.detail
                lastKind = t.kind
                throw e
            } finally {
                syncing = false
            }
        }
    }

    fun rid(albumId: String) = source.prefix + "-" + albumId

    /**
     * The address the page fetches a record's cover from. It carries the server's cover version, so a
     * cover changed on the server gets a new address and the TV's cached copy of the old one is not used
     * (LocalServer keeps a versioned cover a long time and checks an unversioned one every time).
     */
    fun coverUrl(rid: String, album: Album, width: Int? = null): String {
        val q = listOfNotNull(width?.let { "w=$it" }, album.coverVersion?.let { "v=" + URLEncoder.encode(it, "UTF-8") })
        return "/api/records/$rid/cover" + (if (q.isEmpty()) "" else "?" + q.joinToString("&"))
    }

    /** The album id inside a shelf id, or null when the shelf id is not one of this source's. */
    fun albumId(rid: String): String? =
        rid.removePrefix(source.prefix + "-").takeIf { rid.startsWith(source.prefix + "-") && source.validId(it) }

    /**
     * The album as it stands on the music server now, cut into sides: what the page gets when a
     * record is opened. The first opening looks the album up online (a few seconds); after that the
     * answer comes from the TV.
     */
    fun open(rid: String): Record? {
        val id = albumId(rid) ?: return null
        val detail = source.album(id) ?: return null
        if (detail.songs.isEmpty()) return null
        return build(rid, detail).also { records[rid] = it }
    }

    /**
     * What is known of a record before it is opened, answered at once from the list on the TV: enough
     * for the page to put up the right deck and the cover while the record itself is fetched.
     * `known` is false for an album never looked up, whose first opening takes a few seconds.
     */
    fun brief(rid: String): JSONObject? {
        val a = store.get(albumId(rid) ?: return null) ?: return null
        val year = smarts.year(a.id) ?: a.year
        return JSONObject()
            .put("id", rid).put("artist", a.artist).put("title", Titles.album(a.title))
            .put("year", year ?: JSONObject.NULL).put("deck", Sides.deckFor(year))
            .put("cover", coverUrl(rid, a))
            .put("known", smarts.looked(a.id))
    }

    /**
     * The record as the page last opened it. Songs are asked for by position (A1, B3...), so while
     * a record plays its positions must stay as the page was told, whatever is learned meanwhile.
     */
    fun record(rid: String): Record? = records[rid] ?: open(rid)

    /** Sleeve pictures and fact cards for a record (see Smarts.extras). */
    fun extras(rid: String): JSONObject? {
        val rec = record(rid) ?: return null
        return smarts.extras(rid, rec.album.id, rec.json, rec.images, if (rec.album.hasCover) coverUrl(rid, rec.album) else null)
    }

    private fun build(rid: String, detail: AlbumDetail): Record {
        val album = detail.album
        val songs = detail.songs
        val known = smarts.lookup(album, songs)
        val byId = songs.associateBy { it.id }
        val tracks = JSONArray()
        val byPos = HashMap<String, Song>()
        fun secs(s: Song): Any = if (s.seconds > 0) Math.round(s.seconds).toInt() else JSONObject.NULL

        // The LP's own sides, where a pressing was found: its positions, titles and credits, our songs.
        val lpMissing = ArrayList<String>()
        val used = HashSet<String>()
        val lpSides = HashSet<String>()
        for (t in known?.list("tracks") ?: emptyList()) {
            val song = t.str("song")?.let { byId[it] }
            val pos = t.str("pos")
            if (song == null || pos == null || pos in byPos || !used.add(song.id)) { lpMissing.add(t.optString("title")); continue }
            tracks.put(
                JSONObject()
                    .put("pos", pos).put("side", t.optString("side"))
                    .put("title", t.optString("title"))
                    .put("dur", if (t.isNull("dur")) secs(song) else t.optInt("dur")).put("file_dur", secs(song))
                    .put("available", true)
                    .put("artists", JSONArray(t.optJSONArray("artists").strings().filter { it != album.artist })).put("artists_from", "MusicBrainz")
                    .put("credits", t.optJSONArray("credits") ?: JSONArray())
            )
            byPos[pos] = song
            lpSides.add(t.optString("side"))
        }
        val pressed = tracks.length() > 0
        if (!pressed) lpMissing.clear()

        // Every other song (all of them when no pressing was found) follows, cut by running time.
        val rest = songs.filter { it.id !in used }
        val firstExtra = lpSides.size
        val sideOf = Sides.split(rest.map { if (it.seconds > 0) it.seconds else 180.0 })
        val onSide = HashMap<String, Int>()
        val extraSides = LinkedHashSet<String>()
        for ((i, s) in rest.withIndex()) {
            val side = Sides.letter(sideOf[i] + firstExtra)
            val n = (onSide[side] ?: 0) + 1
            onSide[side] = n
            extraSides.add(side)
            tracks.put(
                JSONObject()
                    .put("pos", side + n).put("side", side)
                    .put("title", Titles.song(s.title))
                    .put("dur", secs(s)).put("file_dur", secs(s))
                    .put("available", true)
                    .put("artists", JSONArray(s.artists.filter { it != album.artist })).put("artists_from", "Your music server")
                    .put("credits", JSONArray())
            )
            byPos[side + n] = s
        }

        val year = known?.optInt("original_year", 0)?.takeIf { it > 0 } ?: album.year
        val pr = known?.optJSONObject("pressing")?.takeIf { pressed }
        // No vinyl pressing: the record company still goes on the label, from the album's first release.
        val label = pr?.str("label") ?: known?.str("label")
        val pressing = (pr?.let { JSONObject(it.toString()) } ?: JSONObject().put("catno", JSONObject.NULL))
            .put("label", label ?: JSONObject.NULL)
        val json = JSONObject()
            .put("id", rid)
            .put("artist", album.artist)
            .put("title", Titles.album(album.title))
            .put("original_year", year ?: JSONObject.NULL)
            .put("deck", Sides.deckFor(year))
            .put("pressing", pressing)
            .put("credits", (if (pressed) known?.optJSONArray("credits") else null) ?: JSONArray())
            .put("genres", (if (pressed) known?.optJSONArray("genres") else null) ?: JSONArray())
            .put("runout", JSONArray())
            .put("vinyl", JSONObject.NULL).put("discovered", true)
            .put("cover", coverUrl(rid, album))
            .put("labels", JSONObject())
            .put("label_colour", smarts.labelColour(album, label, source) ?: JSONObject.NULL)
            .put("sides_from", if (pressed) "musicbrainz" else "running time")
            .put("tracks", tracks)
        if (pressed) {
            json.put("pressing_match", JSONObject().put("matched", known!!.optInt("matched")).put("of", known.optInt("of")))
            json.put(
                "differences",
                JSONObject().put("lp_missing", JSONArray(lpMissing)).put("extra", rest.size).put("extra_sides", JSONArray(extraSides.toList()))
            )
        }
        return Record(json, byPos, album, (if (pressed) known?.optJSONArray("images") else null) ?: JSONArray())
    }

    /**
     * A song the page cannot play as it is, converted by the music server and kept as a file on the
     * TV so the page can seek in it. Waits while the server converts; later plays come from the file.
     * The file comes back with its type: FLAC where the server could make it, MP3 otherwise.
     */
    fun converted(song: Song): Pair<File, String> {
        val dir = File(cacheDir, "converted").apply { mkdirs() }
        // Letters, digits and dashes as they are; anything else spelled out, so two ids never share a file.
        val stem = song.id.map { if (it.isLetterOrDigit() || it == '-') it.toString() else "_" + it.code.toString(16) }.joinToString("")
        val flac = File(dir, "$stem.flac")
        val mp3 = File(dir, "$stem.mp3")
        synchronized(convertLocks.computeIfAbsent(song.id) { Any() }) {
            for ((f, type) in listOf(flac to FLAC, mp3 to MP3)) {
                if (f.length() > 0) { f.setLastModified(System.currentTimeMillis()); return f to type }
            }
            val part = File(dir, "$stem.part")
            val c = source.openConverted(song)
            var said = ""
            try {
                val code = c.responseCode
                if (code != 200) throw SourceException("The music server could not convert this song (it answered $code)", status = code)
                said = c.contentType.orEmpty()
                if (said.contains("json") || said.contains("xml")) throw SourceException("The music server could not convert this song")
                c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            } catch (e: SourceException) {
                part.delete(); throw e
            } catch (e: IOException) {
                part.delete(); throw SourceException("The music server stopped while converting this song", unreachable = true)
            } finally {
                c.disconnect()
            }
            // The answer's type says which it is; a FLAC also says so in its first four bytes.
            val isFlac = said.contains("flac", ignoreCase = true) || startsWithFlac(part)
            val file = if (isFlac) flac else mp3
            if (isFlac) Flac.writeLength(part, song.seconds)
            if (part.length() == 0L || !part.renameTo(file)) { part.delete(); throw SourceException("The music server could not convert this song") }
            trimConverted(dir, convertedCap(), keep = file)
            return file to (if (isFlac) FLAC else MP3)
        }
    }

    private fun startsWithFlac(f: File): Boolean = try {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b, Charsets.ISO_8859_1) == "fLaC" }
    } catch (e: IOException) { false }

    companion object {
        const val PAGE = 200
        const val REFRESH_EVERY_MS = 5 * 60_000L
        /** The usual cap; Settings > Storage halves or doubles it. */
        const val CONVERTED_CAP_BYTES = 500L * 1024 * 1024

        /** The finished converted songs in `dir` (a song still being converted is a .part and is left alone). */
        private fun convertedSongs(dir: File): List<File> =
            dir.listFiles { f -> f.name.endsWith(".flac") || f.name.endsWith(".mp3") }?.toList() ?: emptyList()

        fun convertedBytes(dir: File): Long = convertedSongs(dir).sumOf { it.length() }

        /** Keep the converted songs under the cap, letting the ones played longest ago go first. */
        fun trimConverted(dir: File, cap: Long, keep: File?) {
            var total = 0L
            for (f in convertedSongs(dir).sortedByDescending { it.lastModified() }) {
                total += f.length()
                if (total > cap && f != keep) f.delete()
            }
        }

        fun clearConverted(dir: File) { for (f in convertedSongs(dir)) f.delete() }
        const val FLAC = "audio/flac"
        const val MP3 = "audio/mpeg"
    }
}
