package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.xml.parsers.DocumentBuilderFactory

/** Dead ends a stranger can hit: what the page is told, and the pictures and lookups that must not get in the way. */
class TroubleTest {
    private val jf = FakeJellyfin()
    private var local: LocalServer? = null

    @After fun stop() { jf.stop(); local?.stop() }

    /** A TV signed in to the pretend Jellyfin already, as after a restart, with this sign-in key. */
    private fun signedIn(token: String = "tok-pw"): Core {
        val settings = MemorySettings()
        Account("jellyfin", jf.base, "Test Shelf", "%032x".format(7), "sam", token).save(settings)
        return freshCore(settings)
    }

    private fun get(core: Core, path: String): Triple<Int, String, String> {
        val server = local ?: LocalServer.start(core).also { local = it }
        val c = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        try {
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Triple(code, c.contentType.orEmpty(), text)
        } finally { c.disconnect() }
    }

    @Test fun failuresBecomeAKindAndAPlainSentence() {
        val s = "Jellyfin"
        for (e in listOf(UnknownHostException("nas"), ConnectException("refused"), SocketTimeoutException("8000ms"), IOException("reset"),
                SourceException("Could not reach the music server at http://x", unreachable = true))) {
            val t = Trouble.of(e, s)
            assertEquals(e.toString(), "unreachable", t.kind)
            assertEquals(503, t.code)
            assertEquals("Jellyfin is not answering. Check that it is switched on and that the TV is on the same network.", t.detail)
        }
        val out = Trouble.of(SourceException("The music server no longer accepts this sign-in", refused = true), s)
        assertEquals("signedout", out.kind); assertEquals(401, out.code)
        assertEquals("Jellyfin no longer accepts this sign-in. Sign in again from Settings.", out.detail)
        assertEquals("gone", Trouble.of(SourceException("x", status = 404), s, "song").kind)
        assertEquals("Jellyfin no longer has this song.", Trouble.of(SourceException("x", status = 404), s, "song").detail)
        assertEquals("a proxy in front of a stopped server", "unreachable", Trouble.ofStatus(502, s).kind)
        assertEquals("signedout", Trouble.ofStatus(403, s).kind)
        val other = Trouble.ofStatus(500, s)
        assertEquals("other", other.kind); assertEquals(502, other.code)
        assertEquals("The music server could not convert this song.", Trouble.of(SourceException("The music server could not convert this song"), s).detail)
        assertEquals("other", Trouble.of(IllegalStateException("bug"), s).kind)
        // How the server is named
        assertEquals("Plex", Trouble.serverName("plex", "Living room"))
        assertEquals("Navidrome", Trouble.serverName("subsonic", "Navidrome"))
        assertEquals("Your music server", Trouble.serverName("subsonic", "Subsonic server"))
    }

    @Test fun aSwitchedOffServerIsNotAnsweringAndThePageIsToldSo() {
        val core = signedIn()
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        assertEquals(200, get(core, "/api/server/check").first)
        jf.stop()
        val (code, _, body) = get(core, "/api/records/jf-" + "%032x".format(1))
        assertEquals(503, code)
        val j = JSONObject(body)
        assertEquals("unreachable", j.getString("kind"))
        assertTrue(j.getString("detail"), j.getString("detail").startsWith("Jellyfin is not answering."))
        assertFalse("no raw Java message", body.contains("127.0.0.1") || body.contains("Exception"))
        assertEquals(503, get(core, "/api/server/check").first)
    }

    @Test fun aSignInTheServerTurnsDownSaysSignInAgain() {
        val core = signedIn(token = "tok-revoked")
        val lib = core.library!!
        waitFor("the refresh to fail") { !lib.syncing && lib.lastKind != null }
        assertEquals("signedout", lib.lastKind)
        assertEquals("Jellyfin no longer accepts this sign-in. Sign in again from Settings.", lib.lastError)
        // Nothing on the shelf yet and no way to fill it: the shelf itself answers with the trouble.
        val (code, _, body) = get(core, "/api/records")
        assertEquals(401, code)
        assertEquals("signedout", JSONObject(body).getString("kind"))
        val health = JSONObject(get(core, "/api/health").third)
        assertEquals("signedout", health.getString("kind"))
        assertEquals(0, health.getInt("albums"))
    }

    @Test fun anEmptyLibraryIsAnEmptyShelfNotAnError() {
        jf.albums = 0
        val core = signedIn()
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.version().substringBefore(':') != "0" }
        val (code, _, body) = get(core, "/api/records")
        assertEquals(200, code)
        assertEquals("[]", body.trim())
        val health = JSONObject(get(core, "/api/health").third)
        assertEquals(0, health.getInt("albums")); assertFalse(health.getBoolean("syncing")); assertTrue(health.isNull("error"))
        assertEquals("Jellyfin", health.getString("server"))
    }

    @Test fun aCoverTheServerDoesNotHaveIsDrawnInstead() {
        val core = signedIn()
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        // The pretend Jellyfin answers 404 for every picture.
        val (code, type, body) = get(core, "/api/records/jf-" + "%032x".format(2) + "/cover?w=320")
        assertEquals(200, code)
        assertEquals("image/svg+xml", type)
        assertTrue(body, body.contains(">Album 2<"))
        assertTrue("every shelf tile has a picture", lib.shelf().let { s -> (0 until s.length()).all { s.getJSONObject(it).getString("cover").contains("/cover?w=320") } })
    }

    @Test fun theDrawnSleeveIsSafeAndFitsLongTitles() {
        val svg = Sleeve.svg("jf-1", "Tom & \"Jerry\" <Live> at Max's", "Ben & the 'Kings' <b>")
        assertFalse(svg.contains("<Live>")); assertFalse(svg.contains("<b>"))
        assertTrue(svg, svg.contains("Tom &amp;") && svg.contains("&quot;Jerry&quot;") &&svg.contains("&lt;Live&gt;") && svg.contains("BEN &amp; THE &#39;KINGS&#39; &lt;B&gt;"))
        // what the picture shows is the text as it was, whatever the escaping
        val shown = (parse(svg).getElementsByTagName("text")).let { t -> (0 until t.length).joinToString(" ") { t.item(it).textContent } }
        assertTrue(shown, shown.startsWith("Tom & \"Jerry\" <Live> at Max's"))
        parse(Sleeve.svg("x", "Control\u0001chars\u0000 and a lone \uD800 surrogate", "🎵 music"))

        val long = "The Most Extraordinarily Long Album Title That Anyone Has Ever Given To A Record Of Songs, Volume Two (Deluxe)"
        val doc = parse(Sleeve.svg("y", long, "Someone"))
        val texts = doc.getElementsByTagName("text")
        val titleLines = (0 until texts.length).map { texts.item(it).textContent }.filter { it != "SOMEONE" }
        assertEquals(3, titleLines.size)
        assertTrue(titleLines.last(), titleLines.last().endsWith("…"))
        // a word longer than a line is broken rather than run off the sleeve
        assertTrue(Sleeve.wrap("Supercalifragilisticexpialidocious", 10).all { it.length <= 10 })
        assertEquals(listOf("one two", "three"), Sleeve.wrap("one two three", 8))
        // the same album always gets the same card; a shelf of them is not all one colour
        assertEquals(Sleeve.paper("jf-1"), Sleeve.paper("jf-1"))
        assertTrue((1..40).map { Sleeve.paper("jf-$it") }.toSet().size > 6)
    }

    private fun parse(svg: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.byteInputStream())

    @Test fun aSiteThatDoesNotAnswerIsLeftAloneForAWhile() {
        var clock = 1_000_000L
        val asked = ArrayList<String>()
        var down = true
        val inner = object : Web {
            override fun get(url: String, maxBytes: Int): Web.Reply {
                asked.add(url)
                if (down && url.contains("musicbrainz")) throw UnknownHostException("musicbrainz.org")
                return Web.Reply(if (url.contains("missing")) 404 else 200, "{}".toByteArray(), "application/json")
            }
        }
        val web = HostBackoff(inner, restMs = 120_000L) { clock }
        try { web.get("https://musicbrainz.org/ws/2/a"); fail() } catch (e: IOException) {}
        try { web.get("https://musicbrainz.org/ws/2/b"); fail() } catch (e: IOException) {}
        assertEquals("the second try never went out", 1, asked.size)
        assertEquals("another site is still asked", 200, web.get("https://en.wikipedia.org/x").code)
        assertEquals("an answer, even an error, is not trouble", 404, web.get("https://en.wikipedia.org/missing").code)
        assertEquals(200, web.get("https://en.wikipedia.org/y").code)
        clock += 121_000L
        down = false
        assertEquals("asked again after the rest", 200, web.get("https://musicbrainz.org/ws/2/c").code)
    }

    @Test fun theWebViewVersionIsReadFromItsName() {
        assertEquals(158, WebViewFloor.major("158.0.8127.92"))
        assertEquals(87, WebViewFloor.major("87.0.4280.141"))
        assertNull(WebViewFloor.major("junk"))
        assertNull(WebViewFloor.major(""))
        assertNull(WebViewFloor.major(null))
        assertNull(WebViewFloor.major("1.2"))
        assertTrue(WebViewFloor.tooOld("87.0.4280.141"))
        assertFalse(WebViewFloor.tooOld("88.0.4324.93"))
        assertFalse(WebViewFloor.tooOld("158.0.8127.92"))
        assertFalse("unknown: carry on", WebViewFloor.tooOld("Chromium"))
    }
}
