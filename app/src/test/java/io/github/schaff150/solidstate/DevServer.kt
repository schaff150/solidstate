package io.github.schaff150.solidstate

import org.junit.Test
import java.io.File
import java.util.Properties

/**
 * Not a test of anything by itself: it runs the app's real in-app service on an ordinary computer,
 * so the pages can be opened in a desktop browser without a TV. Skipped unless asked for:
 *   SOLIDSTATE_DEV_MINUTES=20 gradle :app:testGithubReleaseUnitTest --tests '*DevServer*' --rerun
 * It serves the pages from app/src/main/assets/web. With dev.properties beside the project it starts
 * signed in to that server (Jellyfin or Emby with a key, or a Subsonic server such as Navidrome with a
 * name and password; source=jellyfin, emby or subsonic picks one when several are filled in); without it, or with
 * SOLIDSTATE_DEV_FRESH=1, it starts at the setup screen.
 * Nothing is saved: settings and the album list live in memory. See buildhost/devserve.sh.
 */
class DevServer {
    /** A picture as 24 x 24 pixels, read the desktop way (the TV uses Android's own reader). */
    private fun pixels(bytes: ByteArray): IntArray? {
        // Found by name: the desktop's picture reader is there when this runs, but not among Android's classes at compile time.
        val im = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java).invoke(null, bytes.inputStream()) ?: return null
        val c = im.javaClass
        val w = c.getMethod("getWidth").invoke(im) as Int
        val h = c.getMethod("getHeight").invoke(im) as Int
        val rgb = c.getMethod("getRGB", Int::class.java, Int::class.java)
        return IntArray(24 * 24) { i -> (rgb.invoke(im, (i % 24) * w / 24, (i / 24) * h / 24) as Int) and 0xffffff }
    }

    @Test fun serve() {
        val minutes = System.getenv("SOLIDSTATE_DEV_MINUTES")?.toLongOrNull() ?: return
        val web = File("src/main/assets/web").absoluteFile
        val settings = MemorySettings()
        val props = File("../dev.properties")
        if (props.exists() && System.getenv("SOLIDSTATE_DEV_FRESH").isNullOrBlank()) {
            val p = Properties().apply { props.inputStream().use { load(it) } }
            fun prop(k: String) = p.getProperty(k, "").trim()
            val jellyfin = prop("jellyfin.url").isNotEmpty() && prop("jellyfin.token").isNotEmpty()
            val subsonic = prop("subsonic.url").isNotEmpty() && prop("subsonic.user").isNotEmpty() && prop("subsonic.password").isNotEmpty()
            val emby = prop("emby.url").isNotEmpty() && prop("emby.token").isNotEmpty()
            val chosen = prop("source").takeIf { it.isNotEmpty() }
                ?: listOf("jellyfin" to jellyfin, "subsonic" to subsonic, "emby" to emby).firstOrNull { it.second }?.first
            if (chosen == "emby" && emby) {
                Account("emby", prop("emby.url").trimEnd('/'), "Dev server", prop("emby.userId"), "dev key", prop("emby.token")).save(settings)
            } else if (subsonic && (chosen == "subsonic" || !jellyfin)) {
                // The same as signing in on the setup screen: the password makes a salt and token, and only those are kept.
                val user = prop("subsonic.user")
                Account("subsonic", prop("subsonic.url").trimEnd('/'), "Dev server", user, user, SubsonicApi.secretFor(prop("subsonic.password"))).save(settings)
            } else if (jellyfin) {
                Account("jellyfin", prop("jellyfin.url").trimEnd('/'), "Dev server", prop("jellyfin.userId"), "dev key", prop("jellyfin.token")).save(settings)
            }
        }
        Formats.convertEverything = !System.getenv("SOLIDSTATE_DEV_CONVERT").isNullOrBlank()
        val core = Core(
            settings = settings, store = MemoryCatalogue(),
            cacheDir = File(System.getProperty("java.io.tmpdir"), "solidstate-dev"),
            dataDir = File(System.getProperty("java.io.tmpdir"), "solidstate-dev-data"),
            openAsset = { File(web, it).inputStream() },
            deviceName = "Dev service", version = "dev",
            pixels = ::pixels,
        )
        val server = LocalServer.start(core)
        println("SolidState dev service on 127.0.0.1:${server.listeningPort} for $minutes min, page files from $web, " +
            (if (core.library != null) "signed in from dev.properties" else "at the setup screen") +
            (if (Formats.convertEverything) ", converting every song" else ""))
        try { Thread.sleep(minutes * 60_000) } finally { server.stop(); core.setup.closePhone() }
    }
}
