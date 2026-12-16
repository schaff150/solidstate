package io.github.schaff150.solidstate

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.security.MessageDigest

/**
 * One release as its version.json describes it. The file is attached to every GitHub release, so
 * `<repository>/releases/latest/download/version.json` always describes the newest one; that address
 * needs no GitHub API (which allows 60 questions an hour from one home).
 */
class UpdaterRelease(val code: Int, val name: String, val url: String, val sha256: String, val size: Long, val notes: String) {
    fun json(): JSONObject = JSONObject().put("versionCode", code).put("versionName", name).put("url", url)
        .put("sha256", sha256).put("size", size).put("notes", notes)

    companion object {
        /** No SolidState comes near this; a bigger file is not ours. */
        const val MAX_BYTES = 100L shl 20

        /**
         * The release in `text`, or Refused when anything in it is wrong. The download must be one of the
         * repository's own release files (`<base>/releases/download/...`), so a changed version.json cannot
         * send the TV anywhere else.
         */
        fun read(text: String, base: String): UpdaterRelease {
            val j = try { JSONObject(text) } catch (e: JSONException) { throw UpdaterFetch.Refused("not JSON") }
            val code = j.optInt("versionCode", 0)
            val name = j.optString("versionName").trim()
            val url = j.optString("url").trim()
            val sha = j.optString("sha256").trim().lowercase()
            val size = j.optLong("size", 0)
            if (code <= 0 || name.isEmpty() || name.length > 40) throw UpdaterFetch.Refused("no version")
            if (!url.startsWith("$base/releases/download/") || Regex("\\.\\.|[\\\\\\s@#?%]").containsMatchIn(url.removePrefix(base)))
                throw UpdaterFetch.Refused("not one of the repository's release files")
            if (!Regex("[0-9a-f]{64}").matches(sha)) throw UpdaterFetch.Refused("no fingerprint")
            if (size <= 0 || size > MAX_BYTES) throw UpdaterFetch.Refused("no size, or too large")
            val notes = j.optString("notes").trim().take(400)
            return UpdaterRelease(code, name, url, sha, size, notes)
        }
    }
}

/**
 * Fetching from GitHub for the updater. Redirects are followed here one hop at a time, so every hop is
 * checked: https only, and only GitHub's own hosts (github.com sends release files on to a
 * githubusercontent.com address). A test build made with SOLIDSTATE_UPDATE_BASE (`anyHost`) may use any
 * host, over plain http too.
 */
class UpdaterFetch(private val anyHost: Boolean, private val agent: String) {
    /** An answer or an address that is not to be trusted, as opposed to a network that is down. */
    class Refused(why: String) : IOException(why)

    /** The next address to ask, `to` read against `from`; Refused when it is not one the updater may go to. */
    fun hop(from: String?, to: String): String {
        val u = try { if (from == null) URL(to) else URL(URL(from), to) } catch (e: MalformedURLException) { throw Refused("not an address") }
        val host = u.host?.lowercase().orEmpty()
        if (host.isEmpty() || u.userInfo != null) throw Refused("not an address")
        if (anyHost) { if (u.protocol != "https" && u.protocol != "http") throw Refused("not a web address") }
        else {
            if (u.protocol != "https") throw Refused("not a secure address")
            if (host != "github.com" && !host.endsWith(".githubusercontent.com")) throw Refused("not GitHub")
        }
        return u.toString()
    }

    /** An open answer of 200 for `url`, redirects followed and checked. The caller disconnects it. */
    fun open(url: String): HttpURLConnection {
        var at = hop(null, url)
        repeat(MAX_HOPS) {
            val c = URL(at).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept-Encoding", "identity")
            val code = try { c.responseCode } catch (e: IOException) { c.disconnect(); throw e }
            if (code in 301..308 && code != 304) {
                val to = c.getHeaderField("Location")
                c.disconnect()
                at = hop(at, to ?: throw IOException("a redirect to nowhere"))
                return@repeat
            }
            if (code != 200) { c.disconnect(); throw Status(code) }
            return c
        }
        throw IOException("too many redirects")
    }

    /** A small text file (version.json). */
    fun text(url: String, maxBytes: Int = 64 * 1024): String {
        val c = open(url)
        try {
            val out = ByteArrayOutputStream()
            c.inputStream.use { s ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw Refused("too large for version.json")
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    /**
     * Stream `url` into `to`, never more than `limit` bytes, and return its sha256 as hex. `progress` hears
     * the bytes so far; `cancelled` is asked as it goes. A partial file is deleted.
     */
    fun download(url: String, to: File, limit: Long, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): String {
        val c = open(url)
        val sha = MessageDigest.getInstance("SHA-256")
        var ok = false
        try {
            if (c.contentLengthLong > limit) throw TooLarge()
            to.parentFile?.mkdirs()
            var got = 0L
            c.inputStream.use { s ->
                to.outputStream().use { f ->
                    val buf = ByteArray(65536)
                    while (true) {
                        if (cancelled()) throw IOException("cancelled")
                        val n = s.read(buf)
                        if (n < 0) break
                        got += n
                        if (got > limit) throw TooLarge()
                        sha.update(buf, 0, n)
                        f.write(buf, 0, n)
                        progress(got)
                    }
                }
            }
            ok = true
            return sha.digest().joinToString("") { "%02x".format(it) }
        } finally {
            c.disconnect()
            if (!ok) to.delete()
        }
    }

    /** The site answered, but not with the file (404 before any release exists, 5xx when GitHub is busy). */
    class Status(val code: Int) : IOException("answered $code")

    /** More bytes than the release said it has. */
    class TooLarge : IOException("larger than the release said")

    companion object {
        const val MAX_HOPS = 6
    }
}
