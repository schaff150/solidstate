package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest {
    private val jf = FakeJellyfin()
    private val settings = MemorySettings()
    private val core = freshCore(settings).also { it.setup.pollMs = 30 }
    private val setup = core.setup

    @After fun stop() { jf.stop(); setup.closePhone() }

    private fun post(route: String, body: JSONObject = JSONObject(), viaPhone: Boolean = false) = setup.handle(route, true, body, viaPhone)
    private fun connect() = post("check", JSONObject().put("address", jf.base.removePrefix("http://")))

    @Test fun aFreshInstallHasNothingConnected() {
        val s = setup.state(false)
        assertFalse(s.getBoolean("configured"))
        assertTrue(s.isNull("server")); assertTrue(s.isNull("pending")); assertTrue(s.isNull("phone"))
        assertNull(core.library)
    }

    @Test fun quickConnectSignsInAndFillsTheShelf() {
        val r = connect()
        assertTrue(r.json.toString(), r.json.getBoolean("ok"))
        val p = r.json.getJSONObject("state").getJSONObject("pending")
        assertEquals("Test Shelf", p.getString("name"))
        assertEquals(jf.base, p.getString("address"))            // the typed address had no http://
        assertEquals("123456", p.getString("code"))
        assertFalse("the Quick Connect secret stays on the TV", r.json.toString().contains(FakeJellyfin.SECRET))

        Thread.sleep(120)
        assertFalse("not signed in before the code is approved", setup.state(false).getBoolean("configured"))
        jf.approved = true
        waitFor("the sign-in") { setup.state(false).getBoolean("configured") }

        val s = setup.state(false)
        assertTrue(s.isNull("pending"))
        assertEquals("sam", s.getJSONObject("server").getString("user"))
        assertEquals("tok-qc", settings.getSecret("source.token"))
        assertFalse("the sign-in key is never sent to a page", s.toString().contains("tok-qc"))

        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 5 }
        val shelf = lib.shelf()
        assertEquals(5, shelf.length())
        assertTrue(shelf.getJSONObject(0).getString("id").startsWith("jf-"))
        // "The Evens" sorts under E, before "Odds"
        assertEquals("The Evens", shelf.getJSONObject(0).getString("artist"))

        val rec = lib.record(shelf.getJSONObject(0).getString("id"))!!
        val tracks = rec.json.getJSONArray("tracks")
        assertEquals(10, tracks.length())
        assertEquals("A1", tracks.getJSONObject(0).getString("pos"))
        assertEquals("B", tracks.getJSONObject(9).getString("side"))
        assertEquals("[\"Odds\",\"A Guest\"]", tracks.getJSONObject(0).getJSONArray("artists").toString())
        assertEquals(10, rec.songs.size)
        assertFalse("ALAC is converted by the server", Formats.pagePlays(rec.songs.values.first { it.codec == "alac" }))
        assertTrue(Formats.pagePlays(rec.songs.values.first { it.codec == "flac" }))
    }

    @Test fun aWrongPasswordIsRefusedAndTheRightOneSignsIn() {
        jf.quickConnect = false
        assertTrue(connect().json.getBoolean("ok"))
        assertFalse(setup.state(false).getJSONObject("pending").getBoolean("quickConnect"))
        val bad = post("login", JSONObject().put("user", "sam").put("password", "wrong"))
        assertFalse(bad.json.getBoolean("ok"))
        assertEquals("That name or password was not accepted", bad.json.getString("error"))
        assertNull(core.library)
        val good = post("login", JSONObject().put("user", "sam").put("password", "right"))
        assertTrue(good.json.toString(), good.json.getBoolean("ok"))
        assertTrue(good.json.getJSONObject("state").getBoolean("configured"))
        assertEquals("tok-pw", settings.getSecret("source.token"))
        assertFalse(good.json.toString().contains("tok-pw"))
    }

    @Test fun tooManyWrongPasswordsEndTheSignIn() {
        jf.quickConnect = false
        connect()
        repeat(Setup.MAX_LOGIN_FAILURES) { post("login", JSONObject().put("user", "sam").put("password", "guess$it")) }
        assertTrue(setup.state(false).isNull("pending"))
    }

    @Test fun anAddressWithNoServerSaysSo() {
        val r = post("check", JSONObject().put("address", "127.0.0.1:9"))
        assertFalse(r.json.getBoolean("ok"))
        assertTrue(r.json.getString("error").startsWith("No music server answered"))
    }

    @Test fun aSavedSignInOpensTheLibraryAtLaunchAndSigningOutForgetsIt() {
        jf.quickConnect = false
        connect(); post("login", JSONObject().put("user", "sam").put("password", "right"))
        waitFor("the shelf") { core.library?.let { !it.syncing && it.count() == 5 } == true }
        val again = freshCore(settings)                          // the app started again with the same settings
        assertNotNull(again.library)
        assertEquals("Test Shelf", again.setup.state(false).getJSONObject("server").getString("name"))
        assertEquals(core.device.id, again.device.id)

        post("signout")
        assertNull(core.library)
        assertNull(settings.getSecret("source.token"))
        assertEquals(1, jf.logouts)
        assertFalse(setup.state(false).getBoolean("configured"))
    }

    @Test fun aBigLibraryIsReadInPagesAndRemovedAlbumsLeaveTheShelf() {
        jf.albums = 450
        jf.quickConnect = false
        connect(); post("login", JSONObject().put("user", "sam").put("password", "right"))
        val lib = core.library!!
        waitFor("the shelf") { !lib.syncing && lib.count() == 450 }
        jf.albums = 449
        assertEquals(449, lib.sync())
        assertEquals(13, lib.shelf("album 44").length())         // 44, 144, 244, 344 and 440 to 448; 449 has gone
    }

    @Test fun aPhoneMayConnectAServerAndNothingElse() {
        for (route in listOf("signout", "refresh", "phone/open", "phone/close")) assertEquals(route, 404, post(route, viaPhone = true).code)
        assertEquals(200, post("cancel", viaPhone = true).code)
        assertEquals("phone", setup.state(true).getString("via"))
    }
}
