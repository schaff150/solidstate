package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class PhoneDoorTest {
    private val core = freshCore().also { it.setup.lanAddress = { "127.0.0.1" } }
    private val door = core.setup.openPhone()!!
    private val root = door.url.substringBeforeLast('/')

    @After fun stop() = core.setup.closePhone()

    private fun get(url: String, post: Boolean = false): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            if (post) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write("{}".toByteArray()) } }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } catch (e: java.io.IOException) {
            return -1 to ""                                      // the door shut in our face
        } finally {
            c.disconnect()
        }
    }

    @Test fun theLinkFromTheQrCodeOpensTheSetupPage() {
        assertTrue(door.url, Regex("http://127\\.0\\.0\\.1:\\d+/[A-Z2-9]{4}-[A-Z2-9]{4}").matches(door.url))
        assertEquals(302, get(door.url).first)
        val (code, page) = get(door.url + "/")
        assertEquals(200, code)
        assertTrue(page.contains("SolidState setup"))
        assertEquals(200, get(door.url + "/setup.js").first)
        for (art in listOf("icon.png", "brand-deck.webp", "brand-line.webp")) assertEquals(art, 200, get(door.url + "/" + art).first)
        assertEquals("the code may be typed in small letters", 200, get(door.url.lowercase() + "/setup.css").first)
        val state = JSONObject(get(door.url + "/api/setup/state").second)
        assertEquals("phone", state.getString("via"))
        assertTrue("a phone is not told the door's own link", state.isNull("phone"))
    }

    @Test fun withoutTheCodeThereIsNothing() {
        assertEquals(404, get("$root/").first)
        assertEquals(404, get("$root/setup.html").first)
        assertEquals(404, get("$root/api/setup/state").first)
        assertEquals(404, get("$root/AAAA-AAAA/").first)
    }

    @Test fun onlyTheSetupPageIsServed() {
        for (path in listOf("index.html", "app.js", "settings.js", "api/records", "api/health", "api/audio/x/A1", "api/settings", "api/update", "update.js", "../setup.html"))
            assertEquals(path, 404, get(door.url + "/" + path).first)
        assertEquals(404, get(door.url + "/api/setup/signout", post = true).first)
        assertEquals(404, get(door.url + "/api/settings", post = true).first)
        assertEquals(404, get(door.url + "/api/settings/clear", post = true).first)
        assertEquals(404, get(door.url + "/api/setup/phone/open", post = true).first)
        assertEquals(404, get(door.url + "/api/update/install", post = true).first)
        assertEquals(404, get(door.url + "/api/update/check", post = true).first)
    }

    @Test fun wrongCodesShutTheDoor() {
        repeat(PhoneDoor.MAX_WRONG) { get("$root/WRNG-$it/") }
        assertFalse(door.open)
        waitFor("the door to shut") { get(door.url + "/").first != 200 }
        assertNull(core.setup.qr())
    }

    @Test fun theTvSideShowsTheLinkAndTheQr() {
        val phone = core.setup.state(false).getJSONObject("phone")
        assertEquals(door.url, phone.getString("url"))
        assertTrue(core.setup.qr()!!.startsWith("<svg"))
        core.setup.closePhone()
        assertTrue(core.setup.state(false).isNull("phone"))
    }
}
