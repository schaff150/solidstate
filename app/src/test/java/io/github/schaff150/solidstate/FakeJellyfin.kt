package io.github.schaff150.solidstate

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject

/**
 * A pretend Jellyfin server on 127.0.0.1, just enough of one to sign in to and read albums from.
 * With `emby` it plays Emby instead, as Emby's published API describes it: its own way of saying who
 * is asking (the Jellyfin way is refused), addresses under /emby, number ids, no Quick Connect.
 */
class FakeJellyfin(@Volatile var albums: Int = 5, val emby: Boolean = false) : NanoHTTPD("127.0.0.1", 0) {
    @Volatile var quickConnect = true
    @Volatile var approved = false
    @Volatile var logouts = 0
    /** Every album's cover tag: changing it is a cover changed on the server. */
    @Volatile var coverTag = "tag"
    @Volatile var itemRequests = 0
    /** Every request, as path and query. */
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    val base: String get() = "http://127.0.0.1:$listeningPort"

    init { start(SOCKET_READ_TIMEOUT, true) }

    private fun json(o: Any, code: Int = 200) = newFixedLengthResponse(Http.status(code, "x"), "application/json", o.toString())
    private fun id(n: Int) = if (emby) n.toString() else "%032x".format(n)
    private fun num(id: String) = if (emby) id.toInt() else id.toInt(16)

    private fun album(i: Int) = JSONObject()
        .put("Id", id(i)).put("Name", "Album $i").put("AlbumArtist", if (i % 2 == 0) "The Evens" else "Odds")
        .put("ProductionYear", 1970 + i % 50).put("ImageTags", JSONObject().put("Primary", coverTag))
        .put("ProviderIds", JSONObject().put("MusicBrainzAlbum", "mb-$i"))

    private fun song(album: Int, n: Int) = JSONObject()
        .put("Id", id(1_000_000 + album * 100 + n)).put("Name", "Song $n").put("IndexNumber", n).put("ParentIndexNumber", 1)
        .put("RunTimeTicks", (200L + n * 10) * 10_000_000L).put("Artists", JSONArray().put("Odds").put("A Guest"))
        .put(
            "MediaSources",
            JSONArray().put(
                JSONObject().put("Container", if (n == 3) "m4a" else "flac").put(
                    "MediaStreams",
                    JSONArray().put(JSONObject().put("Type", "Audio").put("Codec", if (n == 3) "alac" else "flac").put("SampleRate", 44100).put("BitDepth", 16))
                )
            )
        )

    override fun serve(s: IHTTPSession): Response {
        val body = Http.body(s)
        val raw = s.uri ?: ""
        asked.add(raw + (s.queryParameterString?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""))
        if (emby) return serveEmby(s, raw, body)
        val signedIn = Regex("Token=\"(tok-qc|tok-pw)\"").containsMatchIn(s.headers["authorization"] ?: "")
        // Jellyfin still answers under the old /emby prefix too.
        return when (raw.removePrefix("/emby")) {
            "/System/Info/Public" -> json(JSONObject().put("ServerName", "Test Shelf").put("Version", "10.9.0").put("ProductName", "Jellyfin Server").put("Id", "abc"))
            "/System/Info" -> if (signedIn) json(JSONObject().put("ServerName", "Test Shelf").put("Version", "10.9.0").put("ProductName", "Jellyfin Server")) else json(JSONObject(), 401)
            "/QuickConnect/Enabled" -> json(quickConnect)
            "/QuickConnect/Initiate" ->
                if (s.method == Method.POST && quickConnect) json(JSONObject().put("Secret", SECRET).put("Code", "123456").put("Authenticated", false))
                else json(JSONObject(), 401)
            "/QuickConnect/Connect" -> if (s.parms["secret"] == SECRET) json(JSONObject().put("Authenticated", approved)) else json(JSONObject(), 404)
            "/Users/AuthenticateWithQuickConnect" ->
                if (body.optString("Secret") == SECRET && approved) json(JSONObject().put("AccessToken", "tok-qc").put("User", JSONObject().put("Id", id(7)).put("Name", "sam")))
                else json(JSONObject(), 401)
            "/Users/AuthenticateByName" ->
                if (body.optString("Username") == "sam" && body.optString("Pw") == "right") json(JSONObject().put("AccessToken", "tok-pw").put("User", JSONObject().put("Id", id(7)).put("Name", "sam")))
                else json(JSONObject(), 401)
            "/Sessions/Logout" -> { logouts++; json(JSONObject(), 204) }
            "/Items" -> {
                itemRequests++
                if (!signedIn) return json(JSONObject(), 401)
                val items = JSONArray()
                val parent = s.parms["ParentId"]
                val one = s.parms["Ids"]
                when {
                    parent != null -> for (n in 1..10) items.put(song(parent.toInt(16), n))
                    one != null -> if (one.toInt(16) < albums) items.put(album(one.toInt(16)))
                    else -> {
                        val from = s.parms["StartIndex"]?.toInt() ?: 0
                        val limit = s.parms["Limit"]?.toInt() ?: albums
                        for (i in from until minOf(albums, from + limit)) items.put(album(i))
                    }
                }
                json(JSONObject().put("Items", items))
            }
            else -> json(JSONObject(), 404)
        }
    }

    /** Emby: the public answer has no product name; everything else wants Emby's header form. */
    private fun serveEmby(s: IHTTPSession, raw: String, body: JSONObject): Response {
        val info = JSONObject().put("LocalAddress", base).put("ServerName", "Test Shelf").put("Version", "4.8.10.0").put("OperatingSystem", "Linux").put("Id", "e1")
        if (raw == "/System/Info/Public" || raw == "/emby/System/Info/Public") return json(info)
        if (!raw.startsWith("/emby/")) return json(JSONObject(), 404)
        val auth = s.headers["authorization"] ?: ""
        if (!auth.startsWith("Emby ") || !auth.contains("Client=\"SolidState\"") || !auth.contains("DeviceId=")) return json(JSONObject(), 400)
        val signedIn = s.headers["x-emby-token"] == "tok-pw" && !auth.contains("Token=")
        val uri = raw.removePrefix("/emby")
        return when {
            uri == "/Users/AuthenticateByName" ->
                if (body.optString("Username") == "sam" && body.optString("Pw") == "right") json(JSONObject().put("AccessToken", "tok-pw").put("User", JSONObject().put("Id", "u7").put("Name", "sam")))
                else json(JSONObject(), 401)
            uri == "/Sessions/Logout" -> { if (signedIn) logouts++; json(JSONObject(), 204) }
            uri == "/System/Info" -> if (signedIn) json(info) else json(JSONObject(), 401)
            uri == "/Users/u7/Items" -> {
                itemRequests++
                if (!signedIn) return json(JSONObject(), 401)
                val items = JSONArray()
                val parent = s.parms["ParentId"]
                val one = s.parms["Ids"]
                when {
                    parent != null -> for (n in 1..10) items.put(song(num(parent), n))
                    one != null -> if (num(one) < albums) items.put(album(num(one)))
                    else -> {
                        val from = s.parms["StartIndex"]?.toInt() ?: 0
                        val limit = s.parms["Limit"]?.toInt() ?: albums
                        for (i in from until minOf(albums, from + limit)) items.put(album(i))
                    }
                }
                json(JSONObject().put("Items", items))
            }
            Regex("/Items/\\d+/Images/Primary").matches(uri) -> if (signedIn) newFixedLengthResponse(Response.Status.OK, "image/jpeg", "JPEG $coverTag") else json(JSONObject(), 401)
            Regex("/Audio/\\d+/stream\\.flac").matches(uri) ->
                if (signedIn && s.parms["AudioCodec"] == "flac") newFixedLengthResponse(Response.Status.OK, "audio/flac", "fLaC" + "x".repeat(60)) else json(JSONObject(), 400)
            Regex("/Audio/\\d+/stream").matches(uri) ->
                if (signedIn && s.parms["Static"] == "true") newFixedLengthResponse(Response.Status.OK, "audio/flac", "FILE $uri") else json(JSONObject(), 400)
            else -> json(JSONObject(), 404)
        }
    }

    companion object { const val SECRET = "s3cret-never-shown" }
}

/** A Core with nothing saved, as on a fresh install, reading the page's files from the source tree. */
fun freshCore(settings: SettingsStore = MemorySettings(), web: Web = NoWeb): Core {
    val dir = java.io.File(System.getProperty("java.io.tmpdir"), "solidstate-test-" + System.nanoTime())
    return Core(
        settings = settings, store = MemoryCatalogue(),
        cacheDir = java.io.File(dir, "cache"), dataDir = java.io.File(dir, "data"),
        openAsset = { java.io.File("src/main/assets/web", it).inputStream() },
        deviceName = "Test TV", version = "test",
        web = web,                                    // the tests never go online
    )
}

/** The vinyl smarts with no internet: every album falls back to sides cut by running time. */
fun offlineSmarts(dir: java.io.File, web: Web = NoWeb) = Smarts(web, java.io.File(dir, "smarts"), java.io.File(dir, "cache")) { null }

fun waitFor(what: String, ms: Long = 5000, done: () -> Boolean) {
    val until = System.currentTimeMillis() + ms
    while (!done()) {
        check(System.currentTimeMillis() < until) { "timed out waiting for $what" }
        Thread.sleep(20)
    }
}
