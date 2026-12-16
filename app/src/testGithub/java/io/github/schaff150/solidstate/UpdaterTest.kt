package io.github.schaff150.solidstate

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * A pretend GitHub on 127.0.0.1, as a test build made with SOLIDSTATE_UPDATE_BASE would see it: the
 * permanent address of the newest version.json answers with two redirects (as github.com does), and so
 * does the release's APK.
 */
class FakeReleases : NanoHTTPD("127.0.0.1", 0) {
    @Volatile var apk: ByteArray = ByteArray(300_000) { (it % 251).toByte() }
    /** Bytes actually sent for the APK (to send more than version.json says). */
    @Volatile var sent: ByteArray? = null
    @Volatile var code = 11
    @Volatile var sha: String? = null
    @Volatile var version: String? = null
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    val base: String get() = "http://127.0.0.1:$listeningPort"

    init { start(SOCKET_READ_TIMEOUT, true) }

    fun versionJson(): String = version ?: JSONObject().put("versionCode", code).put("versionName", "1.$code").put("size", apk.size)
        .put("url", "$base/releases/download/v1.$code/solidstate.apk").put("sha256", sha ?: sha256(apk)).put("notes", "Steadier song starts.").toString()

    private fun moved(to: String) = newFixedLengthResponse(Http.status(302, "Found"), "text/plain", "").apply { addHeader("Location", to) }

    override fun serve(s: IHTTPSession): Response {
        val path = s.uri ?: ""
        asked.add(path)
        return when {
            path == "/releases/latest/download/version.json" -> moved("/releases/download/v1.$code/version.json")       // relative, as GitHub's first hop
            path.endsWith("/version.json") && path.startsWith("/releases/download/") -> moved("$base/assets/version.json") // then another "host"
            path == "/assets/version.json" -> newFixedLengthResponse(Response.Status.OK, "application/octet-stream", versionJson())
            path.startsWith("/releases/download/") && path.endsWith("/solidstate.apk") -> moved("$base/assets/solidstate.apk")
            path == "/assets/solidstate.apk" -> (sent ?: apk).let { newFixedLengthResponse(Response.Status.OK, "application/vnd.android.package-archive", it.inputStream(), it.size.toLong()) }
            path == "/loop" -> moved("/loop")
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "")
        }
    }

    companion object {
        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}

/** Android, pretended: who installed the app, the install permission, and the installer. */
class FakePlatform : UpdaterPlatform {
    @Volatile var byPlay = false
    @Volatile var may = true
    @Volatile var hasSetting = true
    @Volatile var refusal: String? = null
    @Volatile var asks = 0
    val installed = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
    override fun installedByPlay() = byPlay
    override fun mayInstall() = may
    override fun askToInstall(): Boolean { asks++; return hasSetting }
    override fun refuse(apk: File, installedCode: Int, where: String) = refusal
    override fun install(apk: File) { installed.add(apk.readBytes()) }
}

class UpdaterTest {
    private fun tmp() = File(System.getProperty("java.io.tmpdir"), "solidstate-update-" + System.nanoTime())
    private var clock = 1_000_000_000_000L

    private fun updater(server: FakeReleases, platform: FakePlatform = FakePlatform(), settings: SettingsStore = MemorySettings(),
                        version: String = "1.10", code: Int = 10, dir: File = tmp()) =
        Updater(settings, platform, dir, code, version, server.base, anyHost = true, now = { clock })

    private fun settled(u: Updater) = waitFor("the check") { u.stage != "checking" }

    @Test fun versionJsonIsReadCarefully() {
        val base = "https://github.com/schaff150/solidstate"
        fun j(vararg kv: Pair<String, Any>) = JSONObject().put("versionCode", 12).put("versionName", "1.0.1")
            .put("url", "$base/releases/download/v1.0.1/solidstate.apk").put("sha256", "ab".repeat(32)).put("size", 1234)
            .apply { for ((k, v) in kv) put(k, v) }.toString()
        val r = UpdaterRelease.read(j("notes" to "Steadier song starts."), base)
        assertEquals(12, r.code); assertEquals("1.0.1", r.name); assertEquals(1234L, r.size); assertEquals("Steadier song starts.", r.notes)
        assertEquals("read back from what is kept", r.json().toString(), UpdaterRelease.read(r.json().toString(), base).json().toString())
        fun refused(why: String, text: String) {
            try { UpdaterRelease.read(text, base); fail(why) } catch (e: UpdaterFetch.Refused) {}
        }
        refused("not JSON", "<html>Not Found</html>")
        refused("no version code", j("versionCode" to 0))
        refused("no fingerprint", j("sha256" to "nope"))
        refused("no size", j("size" to 0))
        refused("too large", j("size" to UpdaterRelease.MAX_BYTES + 1))
        refused("another repository", j("url" to "https://github.com/someone/else/releases/download/v1/solidstate.apk"))
        refused("another site", j("url" to "https://example.com/releases/download/v1/solidstate.apk"))
        refused("plain http", j("url" to "http://github.com/schaff150/solidstate/releases/download/v1/solidstate.apk"))
        refused("a way out of the releases", j("url" to "$base/releases/download/../../../x/solidstate.apk"))
        refused("a look-alike repository", j("url" to "https://github.com/schaff150/solidstate-evil/releases/download/v1/solidstate.apk"))
    }

    @Test fun onlyAHigherVersionCodeIsOffered() {
        val server = FakeReleases()
        try {
            for ((code, offered) in listOf(9 to false, 10 to false, 11 to true)) {
                server.code = code
                val u = updater(server)
                u.check(); settled(u)
                val s = u.state()
                assertEquals("version code $code", offered, !s.isNull("available"))
                assertEquals(if (offered) "Version 1.11 is available." else "This is the newest version.", s.getString("told"))
            }
        } finally { server.stop() }
    }

    @Test fun eachOpenChecksAndLaterKeepsQuietAboutThatVersionForADay() {
        val server = FakeReleases()
        val settings = MemorySettings()
        try {
            val u = updater(server, settings = settings)
            u.checkAtOpen(); settled(u)
            val s = u.state()
            assertEquals("1.11", s.getJSONObject("available").getString("name"))
            assertEquals("Steadier song starts.", s.getJSONObject("available").getString("notes"))
            assertFalse(s.getBoolean("quiet"))
            val asked = server.asked.size
            assertEquals("version.json through two redirects", 3, asked)
            clock += 10 * 60_000L
            u.checkAtOpen(); settled(u)
            assertEquals("not asked again within the hour (back from Android's screens)", asked, server.asked.size)

            // a check by hand earlier does not hide a version put up since: the next open after the hour finds it
            u.check(); settled(u)
            assertEquals(asked + 3, server.asked.size)
            server.code = 12
            clock += 3_600_000L
            u.checkAtOpen(); settled(u)
            assertEquals(asked + 6, server.asked.size)
            assertEquals(12, u.state().getJSONObject("available").getInt("code"))

            u.later()
            assertTrue(u.state().getBoolean("quiet"))
            assertEquals("still offered in Settings", 12, u.state().getJSONObject("available").getInt("code"))
            clock += 20 * 3_600_000L
            u.checkAtOpen(); settled(u)
            assertEquals(asked + 9, server.asked.size)
            assertTrue("the same version stays quiet within the day", u.state().getBoolean("quiet"))

            clock += 4 * 3_600_000L                                    // a day since Later
            u.checkAtOpen(); settled(u)
            assertFalse("a day later it speaks up again", u.state().getBoolean("quiet"))

            u.later()
            server.code = 13
            clock += 3_600_000L
            u.checkAtOpen(); settled(u)
            assertEquals(13, u.state().getJSONObject("available").getInt("code"))
            assertFalse("a newer version than the one put off speaks up at once", u.state().getBoolean("quiet"))

            // the button asks at once, whatever the time
            val before = server.asked.size
            u.check(); settled(u)
            assertEquals(before + 3, server.asked.size)

            // a fresh start asks even within the hour (after a check by hand, say), then waits out the hour
            val again = updater(server, settings = settings)
            again.checkAtOpen(); settled(again)
            assertEquals("a fresh start always asks", before + 6, server.asked.size)
            assertEquals(13, again.state().getJSONObject("available").getInt("code"))
            again.checkAtOpen(); settled(again)
            assertEquals("back from Android's screens within the hour: not again", before + 6, server.asked.size)

            // no release file there (as now, before the first release): a sentence saying so
            server.version = null; server.code = 11
            val noFile = Updater(MemorySettings(), FakePlatform(), tmp(), 10, "1.10", server.base + "/nothing", anyHost = true, now = { clock })
            noFile.check(); settled(noFile)
            assertEquals("GitHub did not have the update information just now. Try again later.", noFile.state().getString("told"))

            // GitHub out of reach: quiet at start, a sentence after the button
            server.stop()
            clock += 2 * Updater.DAY_MS
            again.checkAtOpen(); settled(again)
            again.check(); settled(again)
            assertTrue(again.state().getString("told").startsWith("SolidState could not reach GitHub"))
        } finally { server.stop() }
    }

    @Test fun aTestBuildChecksOnlyWhenAsked() {
        val server = FakeReleases()
        try {
            val u = updater(server, version = "0.7.0-dev")
            u.checkAtOpen(); settled(u)
            assertEquals(0, server.asked.size)
            u.check(); settled(u)
            assertEquals("1.11", u.state().getJSONObject("available").getString("name"))
        } finally { server.stop() }
    }

    @Test fun aCopyFromThePlayStoreIsLeftToPlay() {
        val server = FakeReleases()
        val platform = FakePlatform().apply { byPlay = true }
        val settings = MemorySettings()
        try {
            val u = updater(server, platform, settings)
            u.checkAtOpen(); u.check(); u.install()
            Thread.sleep(200)
            assertEquals("GitHub is never asked", 0, server.asked.size)
            val s = u.state()
            assertTrue(s.getBoolean("byPlay"))
            assertTrue(s.isNull("available"))
            assertEquals("idle", s.getString("stage"))
            assertEquals(0, platform.installed.size)
        } finally { server.stop() }
    }

    @Test fun aDownloadThatDoesNotMatchItsFingerprintIsThrownAway() {
        val server = FakeReleases()
        val platform = FakePlatform()
        val dir = tmp()
        try {
            server.sha = "00".repeat(32)
            val u = updater(server, platform, dir = dir)
            u.check(); settled(u)
            u.install()
            waitFor("the download") { u.stage == "failed" }
            val say = u.state().getString("say")
            assertTrue(say, say.contains("fingerprint"))
            assertTrue("the address to get it by hand", say.contains("127.0.0.1:${server.listeningPort}/releases"))
            assertEquals(0, platform.installed.size)
            assertEquals("nothing left behind", 0, dir.listFiles()?.size ?: 0)

            // more bytes than version.json says: stopped
            server.sha = null
            u.check(); settled(u)
            server.sent = server.apk + ByteArray(10)
            u.install()
            waitFor("the download") { u.stage == "failed" }
            assertTrue(u.state().getString("say").contains("larger than the release said"))
            assertEquals(0, platform.installed.size)

            // the file itself is refused (another app, not newer, signed differently)
            server.sent = null
            platform.refusal = "This download is signed differently."
            u.install()
            waitFor("the download") { u.stage == "failed" }
            assertTrue(u.state().getString("say").startsWith("This download is signed differently."))
            assertEquals(0, platform.installed.size)
            assertEquals(0, dir.listFiles()?.size ?: 0)

            // all well: Android is handed exactly the release's bytes
            platform.refusal = null
            u.install()
            waitFor("the hand-over") { u.stage == "installing" }
            assertEquals(1, platform.installed.size)
            assertTrue(platform.installed[0].contentEquals(server.apk))
            u.prompting(); assertEquals("confirm", u.stage)
            u.finished(android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED, null)
            assertEquals("failed", u.stage)
            assertTrue(u.state().getString("say").startsWith("The update was cancelled on the TV"))
            assertEquals("the download goes when the install fails", 0, dir.listFiles()?.size ?: 0)
        } finally { server.stop(); dir.deleteRecursively() }
    }

    @Test fun theInstallPermissionIsExplainedBeforeItIsAskedFor() {
        val server = FakeReleases()
        val platform = FakePlatform().apply { may = false }
        try {
            val u = updater(server, platform)
            u.check(); settled(u)
            u.install()
            assertEquals("first a sentence saying what Android will ask", "allow", u.stage)
            assertEquals(0, platform.asks)
            u.install()
            assertEquals("then the setting opens", "allowing", u.stage)
            assertEquals(1, platform.asks)
            u.resumed()
            assertEquals("back with the setting still off", "allow", u.stage)
            assertTrue(u.state().getString("say").startsWith("The setting is still off"))
            platform.hasSetting = false
            u.install()
            assertEquals("no such screen on this TV: plain instructions", "manual", u.stage)
            assertTrue(u.state().getString("say").contains("Install unknown apps"))
            assertEquals("nothing downloaded until allowed", 0, server.asked.count { it.contains("solidstate.apk") })
            platform.may = true
            platform.hasSetting = true
            u.install()
            waitFor("the hand-over") { u.stage == "installing" }
            assertEquals(1, platform.installed.size)
        } finally { server.stop() }
    }

    @Test fun laterDuringTheDownloadStopsIt() {
        val server = FakeReleases()
        val platform = FakePlatform()
        val dir = tmp()
        try {
            server.apk = ByteArray(40 shl 20)        // big enough to be caught mid-way
            val u = updater(server, platform, dir = dir)
            u.check(); settled(u)
            u.install()
            u.later()
            waitFor("the download to stop") { dir.listFiles()?.isEmpty() != false && u.stage == "idle" }
            Thread.sleep(300)
            assertEquals(0, platform.installed.size)
            assertTrue(u.state().getBoolean("quiet"))
        } finally { server.stop(); dir.deleteRecursively() }
    }

    @Test fun aStartAfterTheUpdateForgetsItAndItsFile() {
        val server = FakeReleases()
        val settings = MemorySettings()
        val dir = tmp()
        try {
            val u = updater(server, settings = settings, dir = dir)
            u.check(); settled(u)
            File(dir, "solidstate-11.apk").apply { parentFile.mkdirs(); writeBytes(ByteArray(10)) }
            // the next start is version 11 itself
            val now = updater(server, settings = settings, code = 11, version = "1.11", dir = dir)
            assertTrue(now.state().isNull("available"))
            assertNull(settings.get(Updater.K_RELEASE))
            assertEquals(0, dir.listFiles()?.size ?: 0)
        } finally { server.stop(); dir.deleteRecursively() }
    }

    @Test fun redirectsAreFollowedOnlyOverHttpsToGitHubInANormalBuild() {
        val normal = UpdaterFetch(anyHost = false, agent = "test")
        fun refused(from: String?, to: String) {
            try { normal.hop(from, to); fail("$from -> $to") } catch (e: UpdaterFetch.Refused) {}
        }
        assertEquals("https://github.com/schaff150/solidstate/releases/latest/download/version.json",
            normal.hop(null, "https://github.com/schaff150/solidstate/releases/latest/download/version.json"))
        assertEquals("https://objects.githubusercontent.com/x/version.json", normal.hop("https://github.com/a/b", "https://objects.githubusercontent.com/x/version.json"))
        assertEquals("a relative hop stays on its host", "https://github.com/a/c", normal.hop("https://github.com/a/b", "/a/c"))
        refused(null, "http://github.com/schaff150/solidstate/releases/latest/download/version.json")
        refused("https://github.com/a/b", "http://objects.githubusercontent.com/x")
        refused("https://github.com/a/b", "https://example.com/x")
        refused("https://github.com/a/b", "https://github.com.example.com/x")
        refused("https://github.com/a/b", "https://user@github.com/x")
        refused(null, "ftp://github.com/x")

        val server = FakeReleases()
        try {
            try { normal.text(server.base + "/releases/latest/download/version.json"); fail("plain http in a normal build") } catch (e: UpdaterFetch.Refused) {}
            assertEquals("refused before anything is sent", 0, server.asked.size)
            // the same with any host allowed (a test build): followed through both redirects
            val test = UpdaterFetch(anyHost = true, agent = "test")
            assertEquals(server.versionJson(), test.text(server.base + "/releases/latest/download/version.json"))
            try { test.text(server.base + "/loop"); fail("a redirect loop") } catch (e: IOException) { assertEquals("too many redirects", e.message) }
        } finally { server.stop() }
    }

    @Test fun theUpdateRoutesWorkWithNoMusicServer() {
        val server = FakeReleases()
        val platform = FakePlatform()
        val dir = tmp()
        val settings = MemorySettings()
        val core = Core(
            settings = settings, store = MemoryCatalogue(), cacheDir = File(dir, "cache"), dataDir = File(dir, "data"),
            openAsset = { File("src/main/assets/web", it).inputStream() }, deviceName = "Test TV", version = "1.10", web = NoWeb,
            updates = Updater(settings, platform, File(dir, "updates"), 10, "1.10", server.base, anyHost = true, now = { clock }),
        )
        val http = LocalServer.start(core)
        fun call(path: String, post: Boolean = false): Pair<Int, JSONObject> {
            val c = URL("http://127.0.0.1:${http.listeningPort}$path").openConnection() as HttpURLConnection
            try {
                if (post) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write("{}".toByteArray()) } }
                val code = c.responseCode
                val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
                return code to JSONObject(text)
            } finally { c.disconnect() }
        }
        try {
            assertNull("no music server", core.library)
            val (code, s) = call("/api/update")
            assertEquals(200, code)
            assertEquals("github", s.getString("channel"))
            assertEquals(10, s.getJSONObject("installed").getInt("code"))
            assertTrue(s.isNull("available"))
            assertEquals("127.0.0.1:${server.listeningPort}/releases", s.getString("where"))
            assertEquals(200, call("/api/update/check", post = true).first)
            waitFor("the check") { call("/api/update").second.getString("stage") == "idle" }
            assertEquals("1.11", call("/api/update").second.getJSONObject("available").getString("name"))
            assertEquals(200, call("/api/update/install", post = true).first)
            waitFor("the hand-over") { call("/api/update").second.getString("stage") == "installing" }
            assertEquals(1, platform.installed.size)
            val later = call("/api/update/later", post = true)
            assertEquals(200, later.first)
            assertTrue(later.second.getBoolean("quiet"))
            assertEquals("a change needs a POST", 404, call("/api/update/check").first)
            assertEquals(404, call("/api/update/other", post = true).first)
            assertEquals("the music routes still want a server", 409, call("/api/records").first)
        } finally { http.stop(); server.stop(); dir.deleteRecursively() }
    }
}
