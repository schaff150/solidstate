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

class SubsonicTest {
    private val ss = FakeSubsonic()
    private val settings = MemorySettings()
    private val core = freshCore(settings).also { it.setup.pollMs = 30 }
    private val setup = core.setup
    private var local: LocalServer? = null

    @After fun stop() { ss.stop(); setup.closePhone(); local?.stop() }

    private fun post(route: String, body: JSONObject = JSONObject(), viaPhone: Boolean = false) = setup.handle(route, true, body, viaPhone)

    /** Connect and sign in as a person would: the address typed without http://, then a name and password. */
    private fun signIn(): Library {
        val r = post("check", JSONObject().put("address", ss.base.removePrefix("http://")))
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val good = post("login", JSONObject().put("user", "sam").put("password", FakeSubsonic.PASSWORD))
        assertTrue(good.json.toString(), good.json.getBoolean("ok"))
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == ss.albums }
        return lib
    }

    private fun get(path: String, range: String? = null): Triple<Int, String, String> {
        val server = local ?: LocalServer.start(core).also { local = it }
        val c = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        try {
            if (range != null) c.setRequestProperty("Range", range)
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Triple(code, c.contentType.orEmpty(), text)
        } finally { c.disconnect() }
    }

    @Test fun aNavidromeServerOnTheHomeNetworkIsFoundWithoutTyping() {
        val notMusic = FakeJellyfin()                       // something else listening: asked, and passed over
        try {
            val port = java.net.URL(ss.base).port
            assertEquals(listOf("127.0.0.1"), Net.listening(listOf("127.0.0.1"), port))
            setup.neighbours = { listOf("127.0.0.1") }
            setup.sweepPorts = listOf(java.net.URL(notMusic.base).port, port)
            val found = setup.sweepForSubsonic()
            assertEquals(found.toString(), 1, found.size)
            assertEquals("subsonic", found[0].getString("kind"))
            assertEquals("Navidrome", found[0].getString("name"))
            assertEquals("0.53.3", found[0].getString("version"))
            assertEquals(ss.base, found[0].getString("address"))
            // The address it was found at is one the sign-in takes as it is.
            assertTrue(post("check", JSONObject().put("address", found[0].getString("address"))).json.getBoolean("ok"))

            ss.stop()
            assertEquals("nothing listening, nothing found", emptyList<String>(), Net.listening(listOf("127.0.0.1"), port))
        } finally { notMusic.stop() }
    }

    @Test fun theDemoLibraryConnectsWithOnePress() {
        setup.demoLibrary = Setup.Demo(ss.base, "sam", FakeSubsonic.PASSWORD)
        val r = post("demo", viaPhone = true)
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val s = r.json.getJSONObject("state")
        assertTrue(s.getBoolean("configured")); assertTrue(s.isNull("pending"))
        assertEquals("Navidrome demo", s.getJSONObject("server").getString("name"))
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == ss.albums }
    }

    @Test fun theDemoLibraryNeverReplacesAServerThatIsConnected() {
        signIn()
        val before = settings.getSecret("source.token")
        setup.demoLibrary = Setup.Demo("http://127.0.0.1:9", "demo", "demo")
        assertFalse(post("demo").json.getBoolean("ok"))
        assertEquals(before, settings.getSecret("source.token"))
        assertEquals(ss.base, setup.state(false).getJSONObject("server").getString("address"))
    }

    @Test fun aDemoLibraryWithASlowMomentIsTriedAgain() {
        setup.demoLibrary = Setup.Demo(ss.base, "sam", FakeSubsonic.PASSWORD)
        setup.demoRetryMs = 10
        ss.busyFor = 2
        val r = post("demo")
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        assertEquals(3, ss.asked.count { it.startsWith("ping") })
    }

    @Test fun aDemoLibraryThatDoesNotAnswerSaysSo() {
        setup.demoRetryMs = 10
        setup.demoLibrary = Setup.Demo("http://127.0.0.1:9", "demo", "demo")
        val r = post("demo")
        assertFalse(r.json.getBoolean("ok"))
        assertTrue(r.json.getString("error").startsWith("The demo library did not answer"))
        assertNull(core.library)
    }

    @Test fun onlyTheHomeNetworkIsSwept() {
        val near = Net.neighbours("192.168.1.50")
        assertEquals(254, near.size)
        assertEquals("192.168.1.1", near.first()); assertEquals("192.168.1.254", near.last())
        assertEquals(254, Net.neighbours("10.1.2.3").size)
        assertEquals("an address out on the internet", emptyList<String>(), Net.neighbours("8.8.8.8"))
        assertEquals(emptyList<String>(), Net.neighbours(null))
        assertEquals(emptyList<String>(), Net.neighbours("music.lan"))
    }

    @Test fun aNavidromeServerIsFoundSignedInToAndKeepsNoPassword() {
        val r = post("check", JSONObject().put("address", ss.base.removePrefix("http://")))
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val p = r.json.getJSONObject("state").getJSONObject("pending")
        assertEquals("subsonic", p.getString("kind"))
        assertEquals("Navidrome", p.getString("product"))
        assertEquals("0.53.3", p.getString("version"))
        assertEquals(ss.base, p.getString("address"))
        assertFalse("Subsonic has no Quick Connect", p.getBoolean("quickConnect"))
        assertEquals("This server signs in with a name and password", post("quickconnect").json.getString("error"))

        val bad = post("login", JSONObject().put("user", "sam").put("password", "wrong"))
        assertFalse(bad.json.getBoolean("ok"))
        assertEquals("That name or password was not accepted", bad.json.getString("error"))
        assertNull(core.library)

        val good = post("login", JSONObject().put("user", "sam").put("password", FakeSubsonic.PASSWORD))
        assertTrue(good.json.toString(), good.json.getBoolean("ok"))
        val secret = settings.getSecret("source.token")!!
        assertTrue(secret, Regex("[0-9a-f]{16}:[0-9a-f]{32}").matches(secret))
        assertEquals("the token is md5(password + salt)", SubsonicApi.md5(FakeSubsonic.PASSWORD + secret.substringBefore(':')), secret.substringAfter(':'))
        val account = core.account()!!
        assertEquals("subsonic", account.kind)
        assertEquals("sam", account.userId)
        assertEquals("subsonic|${ss.base}|sam", account.identity)
        for (json in listOf(good.json.toString(), setup.state(false).toString(), setup.state(true).toString())) {
            assertFalse("the password is never shown", json.contains(FakeSubsonic.PASSWORD))
            assertFalse("the key is never shown", json.contains(secret.substringAfter(':')) || json.contains(secret.substringBefore(':')))
        }
        for (k in listOf("source.kind", "source.address", "source.name", "source.userId", "source.userName", "source.library"))
            assertFalse("the password is never kept", settings.get(k).orEmpty().contains(FakeSubsonic.PASSWORD))
        assertEquals("Navidrome", setup.state(false).getJSONObject("server").getString("name"))
        assertEquals("subsonic", setup.state(false).getJSONObject("server").getString("kind"))
    }

    @Test fun theShelfFillsAndARecordOpensWithSides() {
        ss.albums = 450                                              // more than two pages of 200
        val lib = signIn()
        assertTrue(ss.asked.any { it.startsWith("getAlbumList2?") && it.contains("offset=400") })
        val shelf = lib.shelf()
        assertEquals(450, shelf.length())
        assertTrue(shelf.getJSONObject(0).getString("id").startsWith("ss-al-"))
        assertEquals("The Evens", shelf.getJSONObject(0).getString("artist"))
        assertEquals("25a7c583-e82c-4306-a7f0-ee53cd66b837", lib.album("al-1")!!.mbAlbum)
        assertNull("not a MusicBrainz id", lib.album("al-2")!!.mbAlbum)
        assertEquals(1, lib.shelf("album 449").length())

        val rec = lib.open("ss-al-1")!!
        val tracks = rec.json.getJSONArray("tracks")
        assertEquals(10, tracks.length())
        assertEquals("A1", tracks.getJSONObject(0).getString("pos"))
        assertEquals("Song 1", tracks.getJSONObject(0).getString("title"))  // sent last, played first
        assertEquals("B", tracks.getJSONObject(9).getString("side"))
        assertEquals("[\"A Guest\"]", tracks.getJSONObject(0).getJSONArray("artists").toString())
        assertEquals("Your music server", tracks.getJSONObject(0).getString("artists_from"))
        assertEquals(210, tracks.getJSONObject(0).getInt("dur"))
        val songs = rec.songs.values
        assertFalse("Apple Lossless in .m4a is converted", Formats.pagePlays(songs.first { it.container == "m4a" }))
        assertTrue(Formats.pagePlays(songs.first { it.container == "flac" }))
        assertNull(lib.open("ss-al-9999"))
        assertNull("an id that is not one of this server's", lib.albumId("ss-al/../x"))
    }

    @Test fun theAppStartedAgainOpensTheSameLibrary() {
        signIn()
        val again = freshCore(settings)
        assertNotNull(again.library)
        assertEquals("subsonic", again.library!!.source.kind)
        assertEquals("Navidrome", again.library!!.source.test().name)
    }

    @Test fun coversUseTheCoverIdAndAnAlbumWithNoneGetsADrawnSleeve() {
        signIn()
        val (code, type, body) = get("/api/records/ss-al-1/cover?w=320")
        assertEquals(200, code)
        assertEquals("image/jpeg", type)
        assertEquals("JPEG cv-1", body)
        assertTrue(ss.asked.any { it.startsWith("getCoverArt?") && it.contains("id=cv-1") && it.contains("size=320") })
        // Album 0 has no cover: the page gets a drawn sleeve with its title and artist, kept only briefly.
        val (code0, type0, body0) = get("/api/records/ss-al-0/cover")
        assertEquals(200, code0)
        assertEquals("image/svg+xml", type0)
        assertTrue(body0, body0.contains(">Album 0<") && body0.contains(">THE EVENS<"))
        assertEquals("an album not on the shelf", 404, get("/api/records/ss-al-777/cover").first)
    }

    @Test fun troubleWithTheServerReachesThePageInPlainWords() {
        signIn()
        assertEquals(200, get("/api/server/check").first)
        val health = JSONObject(get("/api/health").third)
        assertEquals("Navidrome", health.getString("server"))
        assertTrue(health.isNull("error"))
        assertEquals("gone", JSONObject(get("/api/records/ss-al-9999").third).getString("kind"))
        assertEquals(404, get("/api/records/ss-al-9999").first)

        ss.stop()                                                    // the server is switched off
        val (code, _, body) = get("/api/server/check")
        assertEquals(503, code)
        val j = JSONObject(body)
        assertEquals("unreachable", j.getString("kind"))
        assertEquals("Navidrome is not answering. Check that it is switched on and that the TV is on the same network.", j.getString("detail"))
        val rec = get("/api/records/ss-al-2")
        assertEquals(503, rec.first)
        assertEquals("unreachable", JSONObject(rec.third).getString("kind"))
        // A cover with no server to ask: still a picture.
        assertEquals("image/svg+xml", get("/api/records/ss-al-3/cover").second)
        // The shelf refresh fails: the library and the setup state carry the same plain sentence.
        val lib = core.library!!
        try { lib.sync() } catch (e: java.io.IOException) {}
        assertEquals(j.getString("detail"), lib.lastError)
        assertEquals("unreachable", lib.lastKind)
        assertEquals(j.getString("detail"), setup.state(false).getJSONObject("library").getString("error"))
        assertEquals(j.getString("detail"), JSONObject(get("/api/health").third).getString("error"))
    }

    @Test fun songsPlayAsTheyAreWithSeeking() {
        signIn()
        val (code, type, body) = get("/api/audio/ss-al-1/A1", range = "bytes=0-9")
        assertEquals(206, code)
        assertEquals("audio/flac", type)
        assertEquals("FILE tr-1-", body)
        assertTrue(ss.asked.any { it.startsWith("stream?") && it.contains("id=tr-1-1") && it.contains("format=raw") })
    }

    @Test fun convertedSongsAreFlacWhenTheServerCanAndMp3Otherwise() {
        val lib = signIn()
        val alac = lib.open("ss-al-1")!!.songs.values.first { it.id == "tr-1-3" }
        val (f, type) = lib.converted(alac)
        assertEquals("audio/mpeg", type)
        assertTrue(f.name.endsWith(".mp3"))
        assertEquals("ID3 mp3 of tr-1-3", f.readText())
        assertTrue("FLAC was asked for first", ss.asked.any { it.contains("id=tr-1-3") && it.contains("format=flac") })
        assertEquals("kept for next time", f to "audio/mpeg", lib.converted(alac))

        ss.flacConverter = true
        val other = lib.open("ss-al-2")!!.songs.values.first { it.id == "tr-2-3" }
        val (f2, type2) = lib.converted(other)
        assertEquals("audio/flac", type2)
        assertTrue(f2.name.endsWith(".flac"))
        assertEquals("fLaC", f2.readBytes().copyOf(4).toString(Charsets.ISO_8859_1))

        // A FLAC with too high a rate (above 192 kHz) goes straight to MP3: a server with no converter would send the same file back.
        val hiRes = Song("tr-3-1", "t", 200.0, 1, 1, emptyList(), "flac", "flac", 352800, 24)
        val before = ss.asked.size
        assertEquals("audio/mpeg", lib.converted(hiRes).second)
        assertFalse(ss.asked.drop(before).any { it.contains("format=flac") })
    }

    @Test fun aPhoneMaySignInToSubsonicToo() {
        assertTrue(post("check", JSONObject().put("address", ss.base), viaPhone = true).json.getBoolean("ok"))
        val r = post("login", JSONObject().put("user", "sam").put("password", FakeSubsonic.PASSWORD), viaPhone = true)
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        assertEquals("phone", r.json.getJSONObject("state").getString("via"))
    }

    @Test fun refusedAndMissingAnswersAreToldApart() {
        val api = SubsonicApi(ss.base, "sam", SubsonicApi.secretFor("wrong"))
        val e = try { SubsonicSource(api).albums(0, 10); null } catch (e: SourceException) { e }
        assertTrue(e!!.refused)
        assertEquals("The music server no longer accepts this sign-in", e.message)
        assertNull(SubsonicSource(SubsonicApi(ss.base, "sam", SubsonicApi.secretFor(FakeSubsonic.PASSWORD))).album("al-12345"))
        assertNull("not a Subsonic server", SubsonicSignIn("http://127.0.0.1:9").info(connectMs = 500))
    }

    @Test fun whatTheFileEndingTells() {
        assertEquals("alac", SubsonicSource.codec("m4a", "audio/mp4", 16))
        assertEquals("aac", SubsonicSource.codec("m4a", "audio/mp4", 0))
        assertEquals("alac", SubsonicSource.codec("m4a", "audio/x-alac", 0))
        assertEquals("", SubsonicSource.codec("xyz", "", 0))
        for ((suffix, plays) in listOf("flac" to true, "mp3" to true, "ogg" to true, "opus" to true, "wav" to true,
                "dsf" to false, "dff" to false, "ape" to false, "wv" to false, "wma" to false, "aiff" to false, "aif" to false))
            assertEquals(suffix, plays, Formats.pagePlays(Song("1", "t", 1.0, 1, 1, emptyList(), SubsonicSource.codec(suffix, "", 0), suffix)))
    }
}
