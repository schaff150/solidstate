package io.github.schaff150.solidstate

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The outside world: MusicBrainz, the Cover Art Archive and Wikipedia. Everything
 * the vinyl smarts fetch goes through here, so the tests can stand in a pretend one and never go online.
 */
interface Web {
    class Reply(val code: Int, val body: ByteArray, val type: String) {
        val ok: Boolean get() = code == 200
        val text: String get() = String(body, Charsets.UTF_8)

        /** The answer as JSON. One that cannot be read counts as network trouble: nothing is kept, it is asked again. */
        fun json(): JSONObject = try { JSONObject(text) } catch (e: JSONException) { throw IOException("an answer that could not be read") }
    }

    /** Fetch one address. Throws IOException when the site cannot be reached; a refusal comes back as its code. */
    fun get(url: String, maxBytes: Int = 4 shl 20): Reply
}

/** No internet at all: every lookup fails, and the record plays with sides cut by running time. */
object NoWeb : Web {
    override fun get(url: String, maxBytes: Int): Web.Reply = throw IOException("offline")
}

/**
 * A site that could not be reached is left alone for a while: with the home network up and the
 * internet down, every lookup would otherwise wait out its own timeout, on every record opened and
 * every sleeve shown. An answer of any kind (even an error code) counts as reached.
 */
class HostBackoff(
    private val inner: Web,
    private val restMs: Long = REST_MS,
    private val now: () -> Long = System::currentTimeMillis,
) : Web {
    private val downUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun get(url: String, maxBytes: Int): Web.Reply {
        val host = try { URL(url).host.lowercase() } catch (e: Exception) { "" }
        val until = downUntil[host]
        if (until != null && now() < until) throw IOException("$host did not answer a moment ago")
        try {
            return inner.get(url, maxBytes).also { downUntil.remove(host) }
        } catch (e: IOException) {
            if (noWayThere(e)) downUntil[host] = now() + restMs
            throw e
        }
    }

    companion object {
        const val REST_MS = 2 * 60_000L

        /** No name lookup, no connection, no answer in time: the site is out of reach. (Not "too large" and the like.) */
        fun noWayThere(e: IOException) = e is java.net.UnknownHostException || e is java.net.SocketException ||
            e is java.net.SocketTimeoutException || e is javax.net.ssl.SSLException
    }
}

class RealWeb(version: String) : Web {
    // MusicBrainz and Wikipedia both ask every app to say who it is and where its makers can be found.
    private val agent = "SolidState/$version ( https://github.com/schaff150/solidstate )"

    override fun get(url: String, maxBytes: Int): Web.Reply {
        var at = url
        repeat(6) {
            if (!at.startsWith("https://")) throw IOException("not a secure address")
            val c = URL(at).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 6000
                c.readTimeout = 15000
                c.instanceFollowRedirects = false       // followed here, so every hop is checked to be https
                c.setRequestProperty("User-Agent", agent)
                c.setRequestProperty("Accept", "application/json, image/*;q=0.9, */*;q=0.5")
                val code = c.responseCode
                if (code in 301..308 && code != 304) {
                    val to = c.getHeaderField("Location") ?: throw IOException("a redirect to nowhere")
                    at = URL(URL(at), to).toString().replaceFirst(Regex("^http://"), "https://")
                    return@repeat
                }
                val stream = (if (code in 200..299) c.inputStream else c.errorStream) ?: return Web.Reply(code, ByteArray(0), "")
                val out = ByteArrayOutputStream()
                stream.use { s ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > maxBytes) throw IOException("an answer too large to keep")
                    }
                }
                return Web.Reply(code, out.toByteArray(), c.contentType?.substringBefore(';')?.trim().orEmpty())
            } finally {
                c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }
}
