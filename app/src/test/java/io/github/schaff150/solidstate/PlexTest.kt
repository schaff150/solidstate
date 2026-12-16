package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plex against a pretend plex.tv and Plex server (FakePlex): no real Plex was used. */
class PlexTest {
    private val px = FakePlex()
    private val settings = MemorySettings()
    private val core = freshCore(settings).also { it.setup.pollMs = 30; it.setup.plexTv = px.base }
    private val setup = core.setup

    @After fun stop() { px.stop(); setup.closePhone() }

    private fun post(route: String, body: JSONObject = JSONObject(), viaPhone: Boolean = false) = setup.handle(route, true, body, viaPhone)
    private fun pending() = setup.state(false).optJSONObject("pending")

    /** Nothing secret in what a page sees: not the account's token, not the server's, not the code's own number. */
    private fun assertNoSecrets(vararg json: JSONObject) {
        for (j in json.toList() + setup.state(false) + setup.state(true)) {
            val s = j.toString()
            for (secret in listOf(FakePlex.USER_TOKEN, FakePlex.SERVER_TOKEN, FakePlex.PIN.toString())) assertFalse("$secret in $s", s.contains(secret))
        }
    }

    @Test fun aLinkCodeConnectsTheOnlyServerAndLibraryByItself() {
        val r = post("plex/start")
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val p = r.json.getJSONObject("state").getJSONObject("pending")
        assertEquals("plex", p.getString("kind"))
        assertEquals("code", p.getString("stage"))
        assertEquals("AB3D", p.getString("code"))
        assertNoSecrets(r.json)
        assertEquals("Plex signs in with a code at plex.tv/link, not a password", post("login", JSONObject().put("user", "sam").put("password", "x")).json.getString("error"))

        Thread.sleep(120)
        assertFalse("not connected before the code is typed", setup.state(false).getBoolean("configured"))
        px.approved = true
        waitFor("the Plex sign-in") { setup.state(false).getBoolean("configured") }
        assertNoSecrets()

        val a = core.account()!!
        assertEquals("plex", a.kind)
        assertEquals("the address that answered, not the one that did not", px.base, a.address)
        assertEquals("Den", a.serverName)
        assertEquals("Sam", a.userName)
        assertEquals("the server's own token, not the account's", FakePlex.SERVER_TOKEN, settings.getSecret("source.token"))
        assertEquals("2", a.library)
        assertEquals("plex|${px.base}|u-1|2", a.identity)
        assertEquals("plex", setup.state(false).getJSONObject("server").getString("kind"))

        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        val shelf = lib.shelf()
        assertTrue(shelf.getJSONObject(0).getString("id").startsWith("px-"))
        assertEquals("The Evens", shelf.getJSONObject(0).getString("artist"))
        assertTrue(px.asked.any { it.startsWith("/library/sections/2/all?") && it.contains("type=9") })

        val rec = lib.open("px-101")!!
        val tracks = rec.json.getJSONArray("tracks")
        assertEquals(10, tracks.length())
        assertEquals(210, tracks.getJSONObject(0).getInt("dur"))                  // milliseconds from Plex
        assertEquals("[\"A Guest\"]", tracks.getJSONObject(1).getJSONArray("artists").toString())
        val song = rec.songs.getValue("A1")
        assertEquals("/library/parts/10101/1700000000/file.flac", song.path)
        assertFalse("ALAC is converted", Formats.pagePlays(rec.songs.values.first { it.codec == "alac" }))

        val c = lib.source.openAudio(song, "bytes=0-3")
        try {
            assertEquals(206, c.responseCode)
            assertEquals("PART", c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
        assertTrue(px.asked.toString(), px.asked.any { it.startsWith(song.path) })    // (NanoHTTPD may carry an old query over on a kept-alive connection)
        val cover = lib.source.openCover(lib.album("101")!!, 320)
        try { assertEquals(200, cover.responseCode) } finally { cover.disconnect() }
        assertTrue(px.asked.any { it.startsWith("/photo/:/transcode?") && it.contains("width=320") && it.contains("%2Flibrary%2Fmetadata%2F101%2Fthumb") })
        val (mp3, type) = lib.converted(rec.songs.values.first { it.codec == "alac" })
        assertEquals("audio/mpeg", type)
        assertTrue(mp3.readText().startsWith("ID3"))

        assertTrue("the token travels in a header", px.tokens.contains(FakePlex.SERVER_TOKEN))
        assertFalse("and never in an address", px.asked.any { it.contains("token-xyz") })
    }

    @Test fun withTwoMusicLibrariesThePersonChooses() {
        px.musicLibraries = 2
        px.approved = true
        post("plex/start")
        waitFor("the libraries") { pending()?.optString("stage") == "library" }
        val p = pending()!!
        assertEquals("Den", p.getString("name"))
        assertEquals(listOf("Music", "Records"), (0 until 2).map { p.getJSONArray("choices").getJSONObject(it).getString("name") })
        assertFalse(post("plex/choose", JSONObject().put("id", "1")).json.getBoolean("ok"))      // the film library is not offered
        val r = post("plex/choose", JSONObject().put("id", "3"))
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        assertTrue(r.json.getJSONObject("state").getBoolean("configured"))
        assertEquals("3", core.account()!!.library)
        assertNoSecrets(r.json)
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        assertTrue(px.asked.any { it.startsWith("/library/sections/3/all?") })
    }

    @Test fun withTwoServersThePersonChooses() {
        px.servers = 2
        px.approved = true
        post("plex/start")
        waitFor("the servers") { pending()?.optString("stage") == "server" }
        val choices = pending()!!.getJSONArray("choices")
        assertEquals(listOf("Den", "Attic"), (0 until choices.length()).map { choices.getJSONObject(it).getString("name") })
        val r = post("plex/choose", JSONObject().put("id", "srv-2"))
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        assertEquals("Attic", core.account()!!.serverName)
        assertNoSecrets(r.json)
    }

    @Test fun aPhoneMayLinkPlexButNotSignOut() {
        val r = post("plex/start", viaPhone = true)
        assertEquals(200, r.code)
        assertTrue(r.json.getBoolean("ok"))
        assertEquals(200, post("plex/choose", JSONObject().put("id", "2"), viaPhone = true).code)
        for (route in listOf("signout", "refresh")) assertEquals(route, 404, post(route, viaPhone = true).code)
        assertEquals("a new code", 200, post("quickconnect", viaPhone = true).code)
        assertEquals("AB3D", pending()!!.getString("code"))
    }

    @Test fun theServersAddressesAreTriedHomeFirstRelayLast() {
        val s = PlexLink.Server("x", "x", "t", "1", listOf(
            PlexLink.Connection("https://relay.example:8443", "1.2.3.4", 8443, local = false, relay = true),
            PlexLink.Connection("https://5-6-7-8.abc.plex.direct:32400", "5.6.7.8", 32400, local = false, relay = false),
            PlexLink.Connection("https://192-168-1-9.abc.plex.direct:32400/", "192.168.1.9", 32400, local = true, relay = false),
        ))
        assertEquals(
            listOf("https://192-168-1-9.abc.plex.direct:32400", "http://192.168.1.9:32400", "https://5-6-7-8.abc.plex.direct:32400", "https://relay.example:8443"),
            PlexLink.addresses(s)
        )
    }

    @Test fun anOddPartKeyIsRefused() {
        val src = PlexSource(PlexApi(px.base, core.device, FakePlex.SERVER_TOKEN), "2")
        for (bad in listOf("", "/library/parts/1/../../../etc", "https://elsewhere/library/parts/1/2/f.flac", "/status/sessions"))
            assertTrue(bad, try { src.openAudio(Song("1", "t", 1.0, 1, 1, emptyList(), path = bad), null); false } catch (e: SourceException) { true })
        assertNull(src.album("999"))
        assertNull(src.album("../1"))
    }

    @Test fun plexTvOutOfReachSaysSo() {
        px.stop()                                     // plex.tv gone: no code to be had
        val r = post("plex/start")
        assertFalse(r.json.getBoolean("ok"))
        assertTrue(r.json.getString("error"), r.json.getString("error").contains("plex.tv"))
        assertTrue(setup.state(false).isNull("pending"))
    }
}
