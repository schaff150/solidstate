package io.github.schaff150.solidstate

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A pretend Subsonic server (it says it is Navidrome) on 127.0.0.1: sign-in by salt and token,
 * paged albums, one album's songs, covers, and songs as files or converted.
 */
class FakeSubsonic(@Volatile var albums: Int = 5) : NanoHTTPD("127.0.0.1", 0) {
    /** True: asked for FLAC, it converts. False: it sends the file as it is, like a server with no FLAC converter. */
    @Volatile var flacConverter = false
    /** This many requests are turned away first, like a server having a slow moment. */
    @Volatile var busyFor = 0
    /** Every request, as method and query, for checking what was asked. */
    val asked = CopyOnWriteArrayList<String>()
    val base: String get() = "http://127.0.0.1:$listeningPort"

    init { start(SOCKET_READ_TIMEOUT, true) }

    private fun answer(status: String, body: JSONObject = JSONObject()): Response {
        body.put("status", status).put("version", "1.16.1").put("type", "navidrome").put("serverVersion", "0.53.3").put("openSubsonic", true)
        return newFixedLengthResponse(Response.Status.OK, "application/json", JSONObject().put("subsonic-response", body).toString())
    }
    private fun failed(code: Int, message: String) = answer("failed", JSONObject().put("error", JSONObject().put("code", code).put("message", message)))
    private fun bytes(type: String, data: ByteArray, range: String? = null): Response {
        val span = range?.let { LocalServer.byteRange(it, data.size.toLong()) }
        if (span == null) return newFixedLengthResponse(Response.Status.OK, type, data.inputStream(), data.size.toLong())
        val (from, to) = span
        return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, type, data.copyOfRange(from.toInt(), to.toInt() + 1).inputStream(), to - from + 1)
            .apply { addHeader("Content-Range", "bytes $from-$to/${data.size}") }
    }

    private fun album(i: Int) = JSONObject()
        .put("id", "al-$i").put("name", "Album $i").put("artist", if (i % 2 == 0) "The Evens" else "Odds").put("year", 1970 + i)
        .put("musicBrainzId", if (i == 1) "25a7c583-e82c-4306-a7f0-ee53cd66b837" else "")
        .apply { if (i != 0) put("coverArt", "cv-$i") }                 // album 0 has no cover

    private fun song(album: Int, n: Int) = JSONObject()
        .put("id", "tr-$album-$n").put("title", "Song $n").put("track", n).put("discNumber", 1).put("duration", 200 + n * 10)
        .put("artists", JSONArray().put(JSONObject().put("name", "Odds")).put(JSONObject().put("name", "A Guest")))
        .put("suffix", if (n == 3) "m4a" else "flac").put("contentType", if (n == 3) "audio/mp4" else "audio/flac")
        .put("samplingRate", 44100).put("bitDepth", 16)

    override fun serve(s: IHTTPSession): Response {
        val uri = s.uri ?: ""
        if (!uri.startsWith("/rest/")) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
        val method = uri.removePrefix("/rest/").removeSuffix(".view")
        asked.add(method + "?" + (s.queryParameterString ?: ""))
        if (busyFor > 0) { busyFor--; return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "text/plain", "busy") }
        val p = s.parms
        val user = p["u"] ?: return failed(10, "Required parameter is missing: u")
        if (user != "sam" || p["t"] != SubsonicApi.md5(PASSWORD + p["s"])) return failed(40, "Wrong username or password")
        return when (method) {
            "ping" -> answer("ok")
            "getAlbumList2" -> {
                val from = p["offset"]?.toInt() ?: 0
                val size = p["size"]?.toInt() ?: 10
                val list = JSONArray()
                for (i in from until minOf(albums, from + size)) list.put(album(i))
                answer("ok", JSONObject().put("albumList2", JSONObject().put("album", list)))
            }
            "search3" -> {
                val q = p["query"].orEmpty().lowercase()
                val list = JSONArray()
                for (i in 0 until albums) if (album(i).getString("name").lowercase().contains(q)) list.put(album(i))
                answer("ok", JSONObject().put("searchResult3", JSONObject().put("album", list)))
            }
            "getAlbum" -> {
                val i = p["id"]?.removePrefix("al-")?.toIntOrNull()?.takeIf { it in 0 until albums } ?: return failed(70, "Album not found")
                // Sent out of order, as some servers do: SolidState puts them in running order.
                val songs = JSONArray()
                for (n in 10 downTo 1) songs.put(song(i, n))
                answer("ok", JSONObject().put("album", album(i).put("song", songs)))
            }
            "getCoverArt" ->
                if (p["id"]?.startsWith("cv-") == true) bytes("image/jpeg", "JPEG ${p["id"]}".toByteArray())
                else failed(70, "Artwork not found")                  // an error with "200", as Subsonic does
            "stream" -> {
                val id = p["id"] ?: return failed(10, "Required parameter is missing: id")
                val file = ("FILE $id ").repeat(10).toByteArray()
                when (p["format"]) {
                    "raw" -> bytes(if (id.endsWith("-3")) "audio/mp4" else "audio/flac", file, s.headers["range"])
                    "flac" -> if (flacConverter) bytes("audio/flac", "fLaC".toByteArray() + ByteArray(60)) else bytes("audio/mp4", file)
                    "mp3" -> bytes("audio/mpeg", "ID3 mp3 of $id".toByteArray())
                    else -> failed(0, "unknown format")
                }
            }
            else -> failed(0, "Unknown method")
        }
    }

    companion object { const val PASSWORD = "c0rrect-h0rse" }
}
