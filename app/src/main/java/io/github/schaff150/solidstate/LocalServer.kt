package io.github.schaff150.solidstate

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection

/**
 * The in-app service. It takes the place of the Vinyl Player's Python server: the deck page asks
 * it for the same /api/ routes, and it answers from the music source. It listens on 127.0.0.1
 * only, so nothing outside the TV can reach it. (Setup from a phone goes through PhoneDoor.)
 */
class LocalServer private constructor(private val core: Core, port: Int) : NanoHTTPD("127.0.0.1", port) {

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri ?: "/"
        return try {
            if (path.startsWith("/api/")) api(path, session) else asset(path, session)
        } catch (e: Exception) {
            Log.w(TAG, "$path failed", e)
            // The page shows the trouble itself (a notice on the deck, a line on the shelf): it gets a kind
            // to act on and a sentence to show, never the raw message.
            trouble(Trouble.of(e, server(), if (path.startsWith("/api/audio/")) "song" else "album"))
        }
    }

    private fun server() = core.library?.serverName ?: "Your music server"
    private fun trouble(t: Trouble.Said) = Http.json(t.code, JSONObject().put("detail", t.detail).put("kind", t.kind))

    // ---------- the page's own files, straight from the app ----------
    private fun asset(path: String, session: IHTTPSession): Response {
        val rel = path.trimStart('/').ifEmpty { "index.html" }
        if (rel.contains("..")) return notFound()
        // No music server yet: the deck has nothing to play, so the setup screen comes first.
        if (rel == "index.html" && core.library == null) {
            val q = session.queryParameterString?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""
            return newFixedLengthResponse(Http.status(302, "Found"), "text/plain", "").apply { addHeader("Location", "/setup.html$q") }
        }
        val stream = try { core.openAsset(rel) } catch (e: FileNotFoundException) { return notFound() }
        // The fonts never change within a version (a new version starts from a clean cache, see MainActivity).
        val cache = if (rel.startsWith("fonts/") && rel.endsWith(".woff2")) "max-age=31536000" else "no-cache"
        return newChunkedResponse(Response.Status.OK, Http.mime(rel), stream).apply { addHeader("Cache-Control", cache) }
    }

    // ---------- the routes the pages call ----------
    private fun api(path: String, session: IHTTPSession): Response {
        val seg = path.removePrefix("/api/").split('/').filter { it.isNotEmpty() }
        if (seg.isEmpty()) return notFound()
        val lib = core.library
        when (seg[0]) {
            // Never asks the music server: how the shelf stands, and whether its last refresh worked.
            "health" -> return Http.json(
                200,
                JSONObject().put("ok", true).put("source", lib?.source?.kind ?: JSONObject.NULL)
                    .put("configured", lib != null).put("shelf", lib?.version() ?: "")
                    .put("server", lib?.serverName ?: JSONObject.NULL)
                    .put("albums", lib?.count() ?: 0).put("syncing", lib?.syncing ?: false)
                    .put("error", lib?.lastError ?: JSONObject.NULL).put("kind", lib?.lastKind ?: JSONObject.NULL)
            )
            "privacy.svg" -> return newFixedLengthResponse(Response.Status.OK, "image/svg+xml", Qr.svg(PRIVACY_POLICY))
            "setup" -> {
                val route = seg.drop(1).joinToString("/")
                if (route == "qr.svg") {
                    val svg = core.setup.qr() ?: return notFound()
                    return newFixedLengthResponse(Response.Status.OK, "image/svg+xml", svg).apply { addHeader("Cache-Control", "no-store") }
                }
                val r = core.setup.handle(route, session.method == Method.POST, Http.body(session), viaPhone = false)
                return Http.json(r.code, r.json)
            }
            // Settings > Storage and the version line. Works with no music server: the cache is the TV's own.
            // Not served through the phone door, which answers setup routes only.
            "settings" -> {
                val post = session.method == Method.POST
                // Read even when unused: a body left unread spoils the next request on a kept-alive connection.
                val body = Http.body(session)
                return when (seg.drop(1).joinToString("/")) {
                    "" -> if (!post) Http.json(200, core.storage.state())
                        else if (core.storage.choose(body.optString("size"))) Http.json(200, core.storage.state())
                        else Http.json(400, JSONObject().put("detail", "size is small, normal or large"))
                    "clear" -> if (post) { core.storage.clear(); Http.json(200, core.storage.state()) } else notFound()
                    else -> notFound()
                }
            }
            // New versions of the app (the GitHub build; the Play build answers that it has none). Works with
            // no music server, and like Settings is not served through the phone door.
            "update" -> {
                val post = session.method == Method.POST
                Http.body(session)
                val u = core.updates
                when (seg.drop(1).joinToString("/")) {
                    "" -> if (post) return notFound()
                    "check" -> if (post) u.check() else return notFound()
                    "install" -> if (post) u.install() else return notFound()
                    "later" -> if (post) u.later() else return notFound()
                    else -> return notFound()
                }
                return Http.json(200, u.state())
            }
        }
        if (lib == null) return Http.json(409, JSONObject().put("detail", "no music server yet"))
        val gone = trouble(Trouble.gone(lib.serverName))
        when (seg[0]) {
            // Is the music server there? One light question with the saved sign-in. The deck asks when a
            // song would not load, to tell one bad file from a server that has gone away.
            // Any answer but "signed out" counts as there: an odd answer to this one question is no reason to stop a record.
            "server" -> {
                if (seg.getOrNull(1) != "check") return notFound()
                val t = try { lib.source.test(); null } catch (e: Exception) { Trouble.of(e, lib.serverName) }
                if (t != null && (t.kind == "unreachable" || t.kind == "signedout")) return trouble(t)
                return Http.json(200, JSONObject().put("ok", true))
            }
            "records" -> {
                if (seg.size == 1) return json(lib.shelf(session.parms["q"]).toString())
                val rid = seg[1]
                val albumId = lib.albumId(rid) ?: return gone
                return when (seg.getOrNull(2)) {
                    null -> json((lib.open(rid) ?: return gone).json.toString())
                    "brief" -> json((lib.brief(rid) ?: return gone).toString())
                    // the shelf asks for hundreds of covers: answer those without building each record
                    "cover" -> {
                        val w = session.parms["w"]?.toIntOrNull()?.coerceIn(64, 2000) ?: 1200
                        val album = lib.album(albumId) ?: return notFound()
                        cover(lib, album, w, session.parms["v"], session.headers["if-none-match"])
                    }
                    // Sleeve pictures and fact cards. Trouble online must never bother the listener:
                    // the front cover alone is a fine answer.
                    "extras" -> json(
                        (try { lib.extras(rid) } catch (e: Exception) { Log.w(TAG, "extras for $rid", e); null }
                            ?: JSONObject()
                                .put("slides", JSONArray().put(JSONObject().put("src", lib.album(albumId)?.let { lib.coverUrl(rid, it) } ?: "/api/records/$rid/cover").put("cap", "Front cover")))
                                .put("facts", JSONArray()).put("songs", JSONObject())).toString()
                    )
                    else -> notFound()
                }
            }
            // A sleeve scan from the Cover Art Archive, fetched once and kept on the TV (see ImageCache).
            "img" -> {
                val (f, type) = core.smarts.images.get(session.parms["u"] ?: "") ?: return notFound()
                return file(f, null, type, cacheSeconds = 604800)
            }
            "audio" -> {
                if (seg.size != 3) return notFound()
                val rec = lib.record(seg[1]) ?: return gone
                val song = rec.songs[seg[2]] ?: return trouble(Trouble.gone(lib.serverName, "song"))
                val range = session.headers["range"]
                // The player's own Range header goes to the music server, and the server's answer comes
                // back as it is, so seeking and "how long is this song" work as they do against a server.
                if (Formats.pagePlays(song)) return proxy(lib.source.openAudio(song, range), "audio/mpeg", cacheSeconds = 0, thing = "song")
                // ALAC, DSD and the like: the server converts, the TV keeps the result, the page seeks in that.
                val (f, type) = lib.converted(song)
                return file(f, range, type)
            }
        }
        return notFound()
    }

    /**
     * The album's cover from the music server, or a drawn sleeve (Sleeve) when the server has none, sends
     * an error instead, or cannot be reached: every part of the page gets a picture. The drawn one is kept
     * only briefly, so a cover added on the server later shows up.
     *
     * A cover changed on the server must show: an address carrying the cover's current version (`v`, see
     * Library.coverUrl) is kept a month, since a new cover gets a new address. Any other address of an
     * album whose version is known is checked every time, answered "not changed" from the TV's own list
     * while the version still matches. A server that gives no version keeps the old day.
     */
    private fun cover(lib: Library, album: Album, w: Int, asked: String?, ifNoneMatch: String?): Response {
        if (!album.hasCover) return standIn(album, cacheSeconds = 600)
        val version = album.coverVersion
        val tag = version?.let { "\"" + it.replace("\"", "") + "\"" }
        if (tag != null && asked != version && ifNoneMatch != null && ifNoneMatch.split(",").any { it.trim().removePrefix("W/") == tag }) {
            return newFixedLengthResponse(Response.Status.NOT_MODIFIED, "image/jpeg", "")
                .apply { addHeader("ETag", tag); addHeader("Cache-Control", "no-cache") }
        }
        val c = try { lib.source.openCover(album, w) } catch (e: IOException) { return standIn(album, cacheSeconds = 0) }
        val code = try { c.responseCode } catch (e: IOException) { c.disconnect(); return standIn(album, cacheSeconds = 0) }
        val type = c.contentType?.substringBefore(';')?.trim().orEmpty()
        if (code != 200 || notMedia(type)) { c.disconnect(); return standIn(album, cacheSeconds = if (code == 200 || code == 404) 600 else 0) }
        return when {
            version == null -> proxy(c, "image/jpeg", cacheSeconds = 86400)
            asked == version -> proxy(c, "image/jpeg", cacheSeconds = 2592000)
            else -> proxy(c, "image/jpeg", cacheSeconds = 0).apply { addHeader("Cache-Control", "no-cache"); addHeader("ETag", tag.orEmpty()) }
        }
    }

    private fun standIn(album: Album, cacheSeconds: Int): Response =
        newFixedLengthResponse(Response.Status.OK, "image/svg+xml", Sleeve.svg(album.id, Titles.album(album.title), album.artist))
            .apply { addHeader("Cache-Control", if (cacheSeconds > 0) "max-age=$cacheSeconds" else "no-store") }

    /** Pass a file from the music server through to the page. */
    private fun proxy(c: HttpURLConnection, fallbackMime: String, cacheSeconds: Int, thing: String = "album"): Response {
        val code = c.responseCode
        if (code != 200 && code != 206) {
            c.disconnect()
            return trouble(Trouble.ofStatus(code, server(), thing))
        }
        val type = c.contentType?.substringBefore(';')?.trim().takeUnless { it.isNullOrEmpty() } ?: fallbackMime
        // A picture or a song was asked for. Some servers (Subsonic) answer an error with "200" and a
        // note in JSON or XML: that is no file, and the page must not be handed it as one.
        if (notMedia(type)) {
            val note = try { c.inputStream.use { val b = ByteArray(4096); String(b, 0, it.read(b).coerceAtLeast(0), Charsets.UTF_8) } } catch (e: IOException) { "" }
            c.disconnect()
            return trouble(
                when {
                    saysNotFound(note) -> Trouble.gone(server(), thing)
                    saysRefused(note) -> Trouble.signedOut(server())
                    else -> Trouble.Said("other", 502, "${server()} sent an error instead of the $thing. Try again in a moment.")
                }
            )
        }
        val len = c.contentLengthLong
        val st = if (code == 206) Response.Status.PARTIAL_CONTENT else Response.Status.OK
        val r = if (len >= 0) newFixedLengthResponse(st, type, c.inputStream, len) else newChunkedResponse(st, type, c.inputStream)
        r.addHeader("Accept-Ranges", "bytes")
        c.getHeaderField("Content-Range")?.let { r.addHeader("Content-Range", it) }
        r.addHeader("Cache-Control", if (cacheSeconds > 0) "max-age=$cacheSeconds" else "no-store")
        return r
    }

    /** A file kept on the TV, whole or the part the player asked for. */
    private fun file(f: File, range: String?, type: String, cacheSeconds: Int = 0): Response {
        val size = f.length()
        val span = range?.let { byteRange(it, size) }
        if (range != null && span == null) {
            return newFixedLengthResponse(Http.status(416, "Range Not Satisfiable"), "text/plain", "").apply { addHeader("Content-Range", "bytes */$size") }
        }
        val from = span?.first ?: 0L
        val to = span?.second ?: (size - 1)
        val stream = FileInputStream(f)
        var skipped = 0L
        while (skipped < from) {
            val n = stream.skip(from - skipped)
            if (n <= 0) break
            skipped += n
        }
        val r = newFixedLengthResponse(if (span != null) Response.Status.PARTIAL_CONTENT else Response.Status.OK, type, stream, to - from + 1)
        r.addHeader("Accept-Ranges", "bytes")
        if (span != null) r.addHeader("Content-Range", "bytes $from-$to/$size")
        r.addHeader("Cache-Control", if (cacheSeconds > 0) "max-age=$cacheSeconds" else "no-store")
        return r
    }

    private fun json(body: String) = newFixedLengthResponse(Response.Status.OK, "application/json", body)
    private fun notFound() = Http.json(404, JSONObject().put("detail", "not found"))

    companion object {
        private const val TAG = "SolidState"

        /** A fixed port keeps the page's address, and so its saved settings, the same between launches. */
        private const val PORT = 38787

        fun start(core: Core): LocalServer {
            for (port in intArrayOf(PORT, 0)) {
                val s = LocalServer(core, port)
                try {
                    s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                    return s
                } catch (e: IOException) {
                    Log.w(TAG, "port $port not free", e)
                }
            }
            throw IOException("could not start the in-app service")
        }

        /** True for an answer that is a note (JSON, XML, a web page) rather than a picture or a song. */
        fun notMedia(type: String): Boolean = type.lowercase().let { it.contains("json") || (it.contains("xml") && !it.contains("svg")) || it.startsWith("text/") }

        /** True when such a note says the thing is not there (Subsonic's error 70). */
        fun saysNotFound(note: String): Boolean = Regex("\"code\"\\s*:\\s*70\\b|code=\"70\"").containsMatchIn(note)

        /** True when such a note says the sign-in was turned down (Subsonic's errors 40 and 44). */
        fun saysRefused(note: String): Boolean = Regex("\"code\"\\s*:\\s*4[04]\\b|code=\"4[04]\"").containsMatchIn(note)

        /** "bytes=a-b", "bytes=a-" or "bytes=-n" as first and last byte, or null when it asks for nothing in the file. */
        fun byteRange(header: String, size: Long): Pair<Long, Long>? {
            val m = Regex("^bytes=(\\d*)-(\\d*)$").find(header.trim()) ?: return null
            val a = m.groupValues[1]
            val b = m.groupValues[2]
            if (size <= 0 || (a.isEmpty() && b.isEmpty())) return null
            if (a.isEmpty()) {
                val n = b.toLongOrNull() ?: return null
                return if (n <= 0) null else maxOf(0, size - n) to size - 1
            }
            val from = a.toLongOrNull() ?: return null
            val to = if (b.isEmpty()) size - 1 else minOf(b.toLongOrNull() ?: return null, size - 1)
            return if (from > to || from >= size) null else from to to
        }
    }
}
