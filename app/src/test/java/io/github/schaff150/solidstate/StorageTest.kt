package io.github.schaff150.solidstate

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class StorageTest {
    private fun tmp() = File(System.getProperty("java.io.tmpdir"), "solidstate-storage-" + System.nanoTime()).apply { mkdirs() }

    /** Three converted songs of 400 bytes, played long ago, a while ago and just now. */
    private fun songs(dir: File): List<File> = listOf("a.flac", "b.mp3", "c.flac").mapIndexed { i, n ->
        File(dir, n).apply { writeBytes(ByteArray(400)); setLastModified(1_000_000L * (i + 1)) }
    }

    @Test fun theSizeChoiceHalvesOrDoublesBothCapsAndIsKeptTo() {
        val dir = tmp()
        val converted = File(dir, "converted").apply { mkdirs() }
        val web = FakeWeb("archive.org" to { Web.Reply(200, ByteArray(400), "image/jpeg") })
        val images = ImageCache(File(dir, "img"), web)
        val settings = MemorySettings()
        try {
            val st = Storage(settings, images, converted, "1.2.3", picturesBase = 2000, convertedBase = 2000)
            assertEquals("normal", st.size)
            assertEquals(2000L, images.capBytes)
            val pics = (1..3).map { images.get("https://coverartarchive.org/release/x/$it.jpg")!!.first }
            pics.forEachIndexed { i, f -> f.setLastModified(1_000_000L * (i + 1)) }
            val (oldSong, _, newSong) = songs(converted)
            val s = st.state()
            assertEquals("1.2.3", s.getString("version"))
            assertEquals(1200L, s.getJSONObject("pictures").getLong("used"))
            assertEquals(1200L, s.getJSONObject("converted").getLong("used"))
            assertEquals(2000L, s.getJSONObject("converted").getLong("cap"))

            assertTrue(st.choose("small"))
            assertEquals("small", settings.get(Storage.KEY))
            assertEquals(1000L, st.picturesCap())
            assertEquals(1000L, st.convertedCap())
            assertFalse("the picture looked at longest ago made room at once", pics[0].exists())
            assertFalse("so did the song played longest ago", oldSong.exists())
            assertTrue(pics[2].exists() && newSong.exists())
            assertEquals(800L, images.usedBytes())
            assertEquals(800L, Library.convertedBytes(converted))

            assertFalse(st.choose("huge"))
            assertEquals("small", st.size)
            assertTrue(st.choose("large"))
            assertEquals(4000L, st.state().getJSONObject("pictures").getLong("cap"))

            // the choice holds after a restart, and is kept to from the start
            settings.put(Storage.KEY, "small")
            songs(converted)
            Storage(settings, ImageCache(File(dir, "img"), web), converted, "1.2.3", 2000, 2000)
            assertEquals(800L, Library.convertedBytes(converted))
        } finally { dir.deleteRecursively() }
    }

    @Test fun clearingEmptiesPicturesAndSongsButNotTheLookUps() {
        val dir = tmp()
        val converted = File(dir, "converted").apply { mkdirs() }
        val web = FakeWeb("archive.org" to { Web.Reply(200, ByteArray(400), "image/jpeg") })
        val smarts = offlineSmarts(dir, web)
        try {
            val st = Storage(MemorySettings(), smarts.images, converted, "t")
            smarts.images.get("https://coverartarchive.org/release/x/1.jpg")
            songs(converted)
            val part = File(converted, "d.part").apply { writeBytes(ByteArray(10)) }   // a song still being converted
            val lookup = File(dir, "smarts/lookups/kept.json").apply { parentFile.mkdirs(); writeText("{}") }
            st.clear()
            assertEquals(0L, smarts.images.usedBytes())
            assertEquals(0L, Library.convertedBytes(converted))
            assertTrue(part.exists())
            assertTrue("album look-ups are kept", lookup.exists())
            assertEquals("normal", st.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun theSettingsRoutesWorkWithNoMusicServer() {
        val core = freshCore()
        val server = LocalServer.start(core)
        fun call(path: String, body: String? = null): Pair<Int, String> {
            val c = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
            try {
                if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
                val code = c.responseCode
                return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
            } finally { c.disconnect() }
        }
        try {
            val (code, text) = call("/api/settings")
            assertEquals(200, code)
            val s = JSONObject(text)
            assertEquals("test", s.getString("version"))
            assertEquals("normal", s.getString("size"))
            assertEquals(ImageCache.CAP_BYTES, s.getJSONObject("pictures").getLong("cap"))
            assertEquals(Library.CONVERTED_CAP_BYTES, s.getJSONObject("converted").getLong("cap"))
            val big = call("/api/settings", "{\"size\":\"large\"}")
            assertEquals(200, big.first)
            assertEquals(2 * ImageCache.CAP_BYTES, JSONObject(big.second).getJSONObject("pictures").getLong("cap"))
            assertEquals("large", core.settings.get(Storage.KEY))
            assertEquals(400, call("/api/settings", "{\"size\":\"huge\"}").first)
            assertEquals(200, call("/api/settings/clear", "{}").first)
            assertEquals("clearing needs a POST", 404, call("/api/settings/clear").first)
            assertEquals(404, call("/api/settings/other").first)
            assertEquals("the music routes still want a server", 409, call("/api/records").first)
        } finally { server.stop() }
    }

    /** The Play build (and the tests and the dev service) have no updater: the page is told so, and nothing else happens. */
    @Test fun withNoUpdaterTheUpdateRoutesSayPlay() {
        val server = LocalServer.start(freshCore())
        fun call(path: String, post: Boolean = false): Pair<Int, String> {
            val c = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
            try {
                if (post) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write("{}".toByteArray()) } }
                val code = c.responseCode
                return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
            } finally { c.disconnect() }
        }
        try {
            val (code, text) = call("/api/update")
            assertEquals(200, code)
            val s = JSONObject(text)
            assertEquals("play", s.getString("channel"))
            assertTrue(s.isNull("available"))
            for (what in listOf("check", "install", "later")) assertEquals(what, 200, call("/api/update/$what", post = true).first)
            assertEquals("a change needs a POST", 404, call("/api/update/install").first)
            assertEquals(404, call("/api/update", post = true).first)
        } finally { server.stop() }
    }
}
