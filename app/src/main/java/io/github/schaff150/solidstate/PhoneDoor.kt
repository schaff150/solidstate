package io.github.schaff150.solidstate

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.Timer
import kotlin.concurrent.schedule
import kotlin.concurrent.thread

/**
 * Setup from a phone, with nothing but the home network in between. While the TV's setup screen
 * is showing, the TV itself serves one small page on its home-network address; the QR code on the
 * TV is the link to it. The phone types the server address and sign-in there, and the TV does the rest.
 *
 * What keeps it tight:
 *  - it listens only while setup is open, shuts a minute after a sign-in, and after ten minutes regardless;
 *  - every request must carry the random code from the QR (a wrong one twenty times shuts the door);
 *  - it serves the setup page and the connect-a-server steps only: no music, no library, no saved sign-in.
 * There is no SolidState server anywhere; the page comes from the TV and talks only to the TV.
 */
class PhoneDoor(private val host: String, private val setup: Setup, private val openAsset: (String) -> InputStream) {

    /** The code in the link: eight characters that are hard to mix up, shown as ABCD-EFGH. */
    val token: String = SecureRandom().let { r -> (1..8).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("") }.let { it.take(4) + "-" + it.drop(4) }

    @Volatile var open = false
        private set
    @Volatile private var closesAt = 0L
    @Volatile private var wrong = 0
    private val timer = Timer("solidstate-phone-door", true)
    private val http: NanoHTTPD

    val url: String get() = "http://$host:${http.listeningPort}/$token"

    init {
        var started: NanoHTTPD? = null
        var last: IOException? = null
        for (port in intArrayOf(PORT, 0)) {
            val s = object : NanoHTTPD(host, port) {
                override fun serve(session: IHTTPSession): Response = answer(session)
            }
            try { s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true); started = s; break } catch (e: IOException) { last = e }
        }
        http = started ?: throw (last ?: IOException("could not open the phone door"))
        open = true
        extend()
        timer.schedule(5_000, 5_000) { if (open && System.currentTimeMillis() > closesAt) shut() }
    }

    fun secondsLeft(): Int = ((closesAt - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)

    /** The setup screen is still showing: give the phone the full time again. */
    fun extend() { closesAt = System.currentTimeMillis() + OPEN_MS }

    fun shutIn(ms: Long) { closesAt = minOf(closesAt, System.currentTimeMillis() + ms) }

    fun shut() {
        if (!open) return
        open = false
        timer.cancel()
        // Not on the thread that is answering a request: stopping waits for that thread.
        thread(isDaemon = true) { http.stop() }
    }

    private fun answer(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        if (!open) return gone()
        val uri = session.uri ?: "/"
        val parts = uri.trim('/').split('/')
        val first = parts.firstOrNull().orEmpty()
        if (!first.equals(token, ignoreCase = true)) {
            // A phone's own extra requests (an icon for the tab) are not guesses; anything else is.
            if (first.isNotEmpty() && first != "favicon.ico" && !first.startsWith("apple-touch-icon")) {
                if (++wrong >= MAX_WRONG) shut()
            }
            return gone()
        }
        val rest = parts.drop(1).joinToString("/")
        if (rest.isEmpty() && !uri.endsWith("/")) {
            return NanoHTTPD.newFixedLengthResponse(Http.status(302, "Found"), "text/plain", "").apply { addHeader("Location", "/$token/") }
        }
        return try {
            when {
                rest.isEmpty() -> page("setup.html")
                rest in FILES -> page(rest)
                rest.startsWith("api/setup/") -> {
                    val post = session.method == NanoHTTPD.Method.POST
                    val r = setup.handle(rest.removePrefix("api/setup/"), post, Http.body(session), viaPhone = true)
                    Http.json(r.code, r.json)
                }
                // Read a posted body even here: left unread, it spoils the phone's next request on the same connection.
                else -> { Http.body(session); gone() }
            }
        } catch (e: Exception) {
            Http.json(503, JSONObject().put("detail", "failed"))
        }
    }

    private fun page(name: String): NanoHTTPD.Response {
        val stream = try { openAsset(name) } catch (e: FileNotFoundException) { return gone() }
        return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, Http.mime(name), stream).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("X-Content-Type-Options", "nosniff")
            // The page may load its own files and nothing else: no fonts, scripts or pictures from the internet.
            addHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
        }
    }

    private fun gone() = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "text/plain", "Not found")

    companion object {
        const val PORT = 38788
        const val OPEN_MS = 10 * 60_000L
        const val MAX_WRONG = 20
        /** No 0/O, 1/I/L: the code may be typed from across the room. */
        const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val FILES = setOf("setup.css", "setup.js", "icon.png", "brand-deck.webp", "brand-line.webp")
    }
}
