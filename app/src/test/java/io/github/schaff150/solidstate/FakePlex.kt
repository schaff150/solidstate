package io.github.schaff150.solidstate

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A pretend Plex on 127.0.0.1, playing both parts: plex.tv (link codes, the account, its servers)
 * and a Plex Media Server with a film library and one or two music libraries. Built from Plex's
 * published API, like the real thing it stands in for; no real Plex server was compared with it.
 */
class FakePlex(@Volatile var albums: Int = 5) : NanoHTTPD("127.0.0.1", 0) {
    @Volatile var approved = false
    @Volatile var musicLibraries = 1
    @Volatile var servers = 1
    /** Every request, as path and query, and every token that came in a header. */
    val asked = CopyOnWriteArrayList<String>()
    val tokens = CopyOnWriteArrayList<String>()
    val base: String get() = "http://127.0.0.1:$listeningPort"

    init { start(SOCKET_READ_TIMEOUT, true) }

    private fun json(o: Any, code: Int = 200) = newFixedLengthResponse(Http.status(code, "x"), "application/json", o.toString())
    private fun box(o: JSONObject) = json(JSONObject().put("MediaContainer", o))

    private fun album(i: Int) = JSONObject()
        .put("ratingKey", "${100 + i}").put("type", "album").put("title", "Album $i").put("parentTitle", if (i % 2 == 0) "The Evens" else "Odds")
        .put("year", 1970 + i).put("thumb", "/library/metadata/${100 + i}/thumb/1700000000")

    private fun track(album: Int, n: Int) = JSONObject()
        .put("ratingKey", "${album * 100 + n}").put("type", "track").put("title", "Song $n").put("index", n).put("parentIndex", 1)
        .put("duration", (200 + n * 10) * 1000).put("grandparentTitle", "Odds")
        .apply { if (n == 2) put("originalTitle", "A Guest") }
        .put("Media", JSONArray().put(JSONObject().put("audioCodec", if (n == 3) "alac" else "flac").put("container", if (n == 3) "mp4" else "flac")
            .put("Part", JSONArray().put(JSONObject().put("key", "/library/parts/${album * 100 + n}/1700000000/file.flac")))))

    private fun server(id: String, name: String) = JSONObject()
        .put("name", name).put("provides", "server").put("clientIdentifier", id).put("accessToken", SERVER_TOKEN).put("productVersion", "1.40.0")
        .put("connections", JSONArray()
            .put(JSONObject().put("uri", base).put("address", "127.0.0.1").put("port", listeningPort).put("local", false).put("relay", false))
            // On the home network, but nothing listens there: tried first, and passed over.
            .put(JSONObject().put("uri", "http://127.0.0.1:9").put("address", "127.0.0.1").put("port", 9).put("local", true).put("relay", false)))

    override fun serve(s: IHTTPSession): Response {
        val uri = s.uri ?: ""
        asked.add(uri + (s.queryParameterString?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""))
        val token = s.headers["x-plex-token"]
        token?.let { tokens.add(it) }
        if (s.headers["x-plex-client-identifier"].isNullOrBlank() || s.headers["x-plex-product"] != "SolidState") return json(JSONObject(), 400)
        // ---------- plex.tv ----------
        when {
            uri == "/api/v2/pins" && s.method == Method.POST -> return json(JSONObject().put("id", PIN).put("code", "AB3D").put("authToken", JSONObject.NULL), 201)
            uri == "/api/v2/pins/$PIN" -> return json(JSONObject().put("id", PIN).put("code", "AB3D").put("authToken", if (approved) USER_TOKEN else JSONObject.NULL))
            uri.startsWith("/api/v2/pins/") -> return json(JSONObject(), 404)
            uri == "/api/v2/user" -> return if (token == USER_TOKEN) json(JSONObject().put("uuid", "u-1").put("username", "sam").put("title", "Sam")) else json(JSONObject(), 401)
            uri == "/api/v2/resources" -> {
                if (token != USER_TOKEN) return json(JSONObject(), 401)
                val list = JSONArray().put(JSONObject().put("name", "Sam's phone").put("provides", "client,player").put("clientIdentifier", "phone"))
                list.put(server("srv-1", "Den"))
                if (servers > 1) list.put(server("srv-2", "Attic"))
                return json(list)
            }
            uri == "/identity" -> return box(JSONObject().put("machineIdentifier", "srv-1").put("version", "1.40.0"))
        }
        // ---------- the media server ----------
        if (token != SERVER_TOKEN) return json(JSONObject(), 401)
        val sections = listOf("2", "3").take(musicLibraries)
        return when {
            uri == "/" -> box(JSONObject().put("friendlyName", "Den").put("version", "1.40.0"))
            uri == "/library/sections" -> box(JSONObject().put("Directory", JSONArray()
                .put(JSONObject().put("key", "1").put("type", "movie").put("title", "Films"))
                .put(JSONObject().put("key", "2").put("type", "artist").put("title", "Music"))
                .apply { if (musicLibraries > 1) put(JSONObject().put("key", "3").put("type", "artist").put("title", "Records")) }))
            Regex("/library/sections/(\\d+)/all").matches(uri) -> {
                if (uri.split('/')[3] !in sections || s.parms["type"] != "9") return json(JSONObject(), 404)
                val from = s.parms["X-Plex-Container-Start"]?.toInt() ?: 0
                val size = s.parms["X-Plex-Container-Size"]?.toInt() ?: albums
                val list = JSONArray()
                for (i in from until minOf(albums, from + size)) if (s.parms["title"] == null || album(i).getString("title").contains(s.parms["title"]!!, true)) list.put(album(i))
                box(JSONObject().put("Metadata", list))
            }
            Regex("/library/metadata/1\\d\\d").matches(uri) -> {
                val i = uri.substringAfterLast('/').toInt() - 100
                if (i !in 0 until albums) json(JSONObject(), 404) else box(JSONObject().put("Metadata", JSONArray().put(album(i))))
            }
            Regex("/library/metadata/1\\d\\d/children").matches(uri) -> {
                val a = uri.split('/')[3].toInt()
                val list = JSONArray()
                for (n in 1..10) list.put(track(a, n))
                box(JSONObject().put("Metadata", list))
            }
            uri.startsWith("/library/parts/") -> {
                val data = ("PART $uri ").repeat(5).toByteArray()
                val span = s.headers["range"]?.let { LocalServer.byteRange(it, data.size.toLong()) }
                if (span == null) newFixedLengthResponse(Response.Status.OK, "audio/flac", data.inputStream(), data.size.toLong())
                else newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "audio/flac", data.copyOfRange(span.first.toInt(), span.second.toInt() + 1).inputStream(), span.second - span.first + 1)
                    .apply { addHeader("Content-Range", "bytes ${span.first}-${span.second}/${data.size}") }
            }
            uri == "/photo/:/transcode" -> newFixedLengthResponse(Response.Status.OK, "image/jpeg", "JPEG ${s.parms["url"]}")
            uri == "/music/:/transcode/universal/start.mp3" -> newFixedLengthResponse(Response.Status.OK, "audio/mpeg", "ID3 mp3 of ${s.parms["path"]}")
            else -> json(JSONObject(), 404)
        }
    }

    companion object {
        const val PIN = 987654321
        const val USER_TOKEN = "plex-user-token-xyz"
        const val SERVER_TOKEN = "plex-server-token-xyz"
    }
}
