package io.github.schaff150.solidstate

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** This TV as the music server sees it in its list of devices. */
class Device(name: String, val id: String, val version: String) {
    val name: String = name.filter { it.code in 32..126 && it != '"' }.trim().ifEmpty { "Android TV" }
}

/**
 * Plain HTTP to one server, the same for every kind of music server: the same waits, bodies passed
 * through untouched, and network trouble turned into a message for the screen. `sign` adds whatever
 * the server wants to know about SolidState (and the sign-in) to each request; `place` names the
 * server in those messages.
 */
class ServerHttp(
    base: String,
    private val place: String = "the music server at " + base.trim().trimEnd('/'),
    private val sign: (HttpURLConnection) -> Unit = {},
) {
    val base: String = base.trim().trimEnd('/')

    class Reply(val code: Int, val text: String, val type: String = "") {
        val ok: Boolean get() = code in 200..299
        fun json(): JSONObject = try { JSONObject(text) } catch (e: JSONException) { throw SourceException("The music server sent an answer SolidState could not read") }
    }

    /** An open connection, for passing audio and pictures through. The caller disconnects it. */
    fun open(path: String, range: String? = null, connectMs: Int = 8000, readMs: Int = 20000): HttpURLConnection {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        sign(c)
        // Audio and pictures go through untouched: no transparent gzip, so lengths and ranges stay true.
        c.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    /**
     * One request and its whole answer. Network trouble becomes a SourceException in plain words.
     * A POST sends `body` with `type`; with no type it sends nothing at all. `accept` asks for an answer
     * of that kind (Plex answers in XML unless asked for JSON).
     */
    fun call(path: String, method: String = "GET", body: String? = null, type: String? = null, connectMs: Int = 8000, accept: String? = null): Reply {
        try {
            val c = open(path, connectMs = connectMs)
            try {
                c.requestMethod = method
                if (accept != null) c.setRequestProperty("Accept", accept)
                if (method == "POST") {
                    val bytes = (body ?: "").toByteArray(Charsets.UTF_8)
                    c.doOutput = true
                    if (type != null) c.setRequestProperty("Content-Type", type)
                    c.setFixedLengthStreamingMode(bytes.size)
                    c.outputStream.use { it.write(bytes) }
                }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                return Reply(code, stream?.bufferedReader()?.use { it.readText() } ?: "", c.contentType.orEmpty())
            } finally {
                c.disconnect()
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: IOException) {
            throw SourceException("Could not reach $place", unreachable = true)
        } catch (e: IllegalArgumentException) {
            throw SourceException("That does not look like a server address")
        }
    }
}
