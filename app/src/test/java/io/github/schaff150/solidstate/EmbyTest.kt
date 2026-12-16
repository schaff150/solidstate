package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** Emby against a pretend one (FakeJellyfin in Emby mode), built from Emby's published API: no real Emby was used. */
class EmbyTest {
    private val em = FakeJellyfin(emby = true)
    private val settings = MemorySettings()
    private val core = freshCore(settings).also { it.setup.pollMs = 30 }
    private val setup = core.setup

    private var local: LocalServer? = null

    @After fun stop() { em.stop(); setup.closePhone(); local?.stop() }

    /** A page's request to the in-app service: status, Cache-Control, ETag and body. */
    private fun get(path: String, ifNoneMatch: String? = null): List<String> {
        val server = local ?: LocalServer.start(core).also { local = it }
        val c = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        try {
            c.useCaches = false
            if (ifNoneMatch != null) c.setRequestProperty("If-None-Match", ifNoneMatch)
            val code = c.responseCode
            val body = if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else ""
            return listOf(code.toString(), c.getHeaderField("Cache-Control").orEmpty(), c.getHeaderField("ETag").orEmpty(), body)
        } finally { c.disconnect() }
    }

    private fun post(route: String, body: JSONObject = JSONObject(), viaPhone: Boolean = false) = setup.handle(route, true, body, viaPhone)
    private fun check(base: String) = post("check", JSONObject().put("address", base.removePrefix("http://")))

    private fun signIn(): Library {
        assertTrue(check(em.base).json.getBoolean("ok"))
        val r = post("login", JSONObject().put("user", "sam").put("password", "right"))
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        return lib
    }

    @Test fun anEmbyServerIsFoundAndSignedInToWithANameAndPassword() {
        val r = check(em.base)
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val p = r.json.getJSONObject("state").getJSONObject("pending")
        assertEquals("emby", p.getString("kind"))
        assertEquals("Emby", p.getString("product"))
        assertEquals("Test Shelf", p.getString("name"))
        assertEquals("4.8.10.0", p.getString("version"))
        assertEquals(em.base, p.getString("address"))
        assertFalse("Emby has no Quick Connect", p.getBoolean("quickConnect"))
        assertTrue(p.isNull("code"))
        assertFalse("no Quick Connect was asked for", em.asked.any { it.contains("QuickConnect") })

        val bad = post("login", JSONObject().put("user", "sam").put("password", "wrong"))
        assertFalse(bad.json.getBoolean("ok"))
        assertEquals("That name or password was not accepted", bad.json.getString("error"))
        assertNull(core.library)

        val good = post("login", JSONObject().put("user", "sam").put("password", "right"))
        assertTrue(good.json.toString(), good.json.getBoolean("ok"))
        assertEquals("tok-pw", settings.getSecret("source.token"))
        val a = core.account()!!
        assertEquals("emby", a.kind)
        assertEquals("u7", a.userId)
        for (s in listOf(good.json, setup.state(false), setup.state(true))) {
            assertFalse("the sign-in key is never sent to a page", s.toString().contains("tok-pw"))
            assertFalse("nor the password", s.toString().contains("right\""))
        }
        assertEquals("emby", setup.state(false).getJSONObject("server").getString("kind"))
        assertTrue("every request after the first went under /emby", em.asked.filter { !it.endsWith("/System/Info/Public") }.all { it.startsWith("/emby/") })
    }

    @Test fun theShelfFillsARecordOpensAndConvertedSongsCome() {
        val lib = signIn()
        val shelf = lib.shelf()
        assertEquals(5, shelf.length())
        assertTrue(shelf.getJSONObject(0).getString("id").startsWith("em-"))
        assertEquals("The Evens", shelf.getJSONObject(0).getString("artist"))
        assertTrue("Emby's documented list under the user", em.asked.any { it.startsWith("/emby/Users/u7/Items?") && it.contains("StartIndex=0") })

        val rid = shelf.getJSONObject(0).getString("id")
        val rec = lib.record(rid)!!
        val tracks = rec.json.getJSONArray("tracks")
        assertEquals(10, tracks.length())
        assertEquals("A1", tracks.getJSONObject(0).getString("pos"))
        assertEquals("B", tracks.getJSONObject(9).getString("side"))
        val alac = rec.songs.values.first { it.codec == "alac" }
        assertFalse(Formats.pagePlays(alac))
        val (f, type) = lib.converted(alac)
        assertEquals("audio/flac", type)
        assertTrue(f.name.endsWith(".flac"))
        assertTrue("Emby's own spelling", em.asked.any { it.startsWith("/emby/Audio/${alac.id}/stream.flac?AudioCodec=flac&MaxAudioChannels=2") })

        val c = lib.source.openAudio(rec.songs.getValue("A1"), null)
        try { assertEquals(200, c.responseCode) } finally { c.disconnect() }
        val cover = lib.source.openCover(lib.album("0")!!, 320)
        try { assertEquals(200, cover.responseCode) } finally { cover.disconnect() }
        assertTrue(em.asked.any { it == "/emby/Items/0/Images/Primary?MaxWidth=320&Quality=90" })
    }

    @Test fun aCoverChangedOnTheServerGetsANewAddressAndTheOldOneIsNotKept() {
        val lib = signIn()
        val first = lib.shelf().getJSONObject(0).getString("cover")
        assertEquals("/api/records/em-0/cover?w=320&v=tag", first)
        assertEquals(listOf("200", "max-age=2592000", "", "JPEG tag"), get(first))
        // An address without the version (the record page's early cover) is checked every time.
        val plain = get("/api/records/em-0/cover")
        assertEquals(listOf("200", "no-cache", "\"tag\"", "JPEG tag"), plain)
        val asks = em.asked.size
        assertEquals("unchanged: answered from the TV's list", "304", get("/api/records/em-0/cover", "\"tag\"")[0])
        assertEquals("without asking the server", asks, em.asked.size)

        em.coverTag = "new"
        Thread.sleep(5)
        lib.sync()
        val now = lib.shelf().getJSONObject(0).getString("cover")
        assertEquals("/api/records/em-0/cover?w=320&v=new", now)
        assertEquals("JPEG new", get(now)[3])
        assertEquals("the old copy is not reused", listOf("200", "no-cache", "\"new\"", "JPEG new"), get("/api/records/em-0/cover", "\"tag\""))
        assertEquals("/api/records/em-0/cover?v=new", lib.brief("em-0")!!.getString("cover"))
    }

    @Test fun theAppStartedAgainOpensTheLibraryAndSigningOutTellsTheServer() {
        signIn()
        val again = freshCore(settings)
        assertNotNull(again.library)
        assertEquals("emby", again.library!!.source.kind)
        assertEquals("Test Shelf", again.library!!.source.test().name)
        post("signout")
        assertNull(core.library)
        assertNull(settings.getSecret("source.token"))
        assertEquals(1, em.logouts)
    }

    @Test fun theJellyfinWayOfAskingIsRefused() {
        val jellyfinWay = ServerHttp(em.base, sign = { it.setRequestProperty("Authorization", "MediaBrowser Client=\"SolidState\", DeviceId=\"d\", Token=\"tok-pw\"") })
        assertEquals(400, jellyfinWay.call("/emby/System/Info").code)
        val embyWay = JellyfinApi(em.base, core.device, "tok-pw", Flavour.EMBY)
        assertEquals(200, embyWay.call("/System/Info").code)
    }

    @Test fun jellyfinAndEmbyAreToldApartWhenBothAnswer() {
        val jf = FakeJellyfin()                     // answers under /emby as well, as Jellyfin still does
        try {
            assertEquals("jellyfin", check(jf.base).json.getJSONObject("state").getJSONObject("pending").getString("kind"))
            assertEquals("emby", check(em.base).json.getJSONObject("state").getJSONObject("pending").getString("kind"))
            assertNull("Jellyfin is not Emby", JellyfinSignIn(jf.base, core.device, Flavour.EMBY).info())
            assertNull("Emby is not Jellyfin", JellyfinSignIn(em.base, core.device).info())
        } finally { jf.stop() }
    }

    @Test fun anyOldJsonIsNotEmby() {
        val other = object : fi.iki.elonen.NanoHTTPD("127.0.0.1", 0) {
            override fun serve(s: IHTTPSession) = newFixedLengthResponse(Response.Status.OK, "application/json", "{\"ServerName\":\"x\",\"status\":\"ok\"}")
        }.also { it.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, true) }
        try {
            assertNull(JellyfinSignIn("http://127.0.0.1:${other.listeningPort}", core.device, Flavour.EMBY).info())
        } finally { other.stop() }
    }
}
