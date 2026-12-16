package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.UUID

/*
 * Plex. Written from Plex's published API with no Plex server to try it on: everything here is
 * untested against a real server until outside testers have played a record from one.
 */

/**
 * Plain HTTP to plex.tv or to one Plex Media Server. Every request says who is asking (SolidState on
 * this TV) and, once signed in, carries the token in a header: never in an address, where it could
 * end up in a log.
 */
class PlexApi(base: String, private val device: Device, private val token: String?, place: String = "the Plex server at " + base.trim().trimEnd('/')) {
    private val http = ServerHttp(base, place, sign = { c ->
        c.setRequestProperty("X-Plex-Product", "SolidState")
        c.setRequestProperty("X-Plex-Client-Identifier", device.id)
        c.setRequestProperty("X-Plex-Version", device.version)
        c.setRequestProperty("X-Plex-Device-Name", device.name)
        c.setRequestProperty("X-Plex-Platform", "Android")
        if (!token.isNullOrBlank()) c.setRequestProperty("X-Plex-Token", token)
    })
    val base: String get() = http.base

    fun open(path: String, range: String? = null, connectMs: Int = 8000, readMs: Int = 20000): HttpURLConnection =
        http.open(path, range, connectMs, readMs)

    fun call(path: String, method: String = "GET", connectMs: Int = 8000): ServerHttp.Reply =
        http.call(path, method, connectMs = connectMs, accept = "application/json")

    /** The answer as JSON; null when the thing asked for is not there. */
    fun getOrNull(path: String, connectMs: Int = 8000): JSONObject? {
        val r = call(path, connectMs = connectMs)
        if (r.code == 401 || r.code == 403) throw SourceException("Plex no longer accepts this sign-in", refused = true)
        if (r.code == 404) return null
        if (!r.ok) throw SourceException("The Plex server answered ${r.code}", status = r.code)
        return r.json()
    }

    /** The "MediaContainer" inside an answer, where Plex keeps everything it sends. */
    fun container(path: String): JSONObject =
        (getOrNull(path) ?: throw SourceException("The Plex server did not find that", status = 404)).optJSONObject("MediaContainer") ?: JSONObject()

    companion object {
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun list(o: JSONObject?, key: String): List<JSONObject> {
            val a = o?.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        }
    }
}

/**
 * Linking SolidState to a Plex account with a short code: the TV asks plex.tv for a code, the person
 * types it at plex.tv/link on a phone or computer, and plex.tv hands the TV a token. No password
 * passes through the TV. `plexTv` is plex.tv's address; the tests point it at a pretend one.
 */
class PlexLink(private val device: Device, plexTv: String = "https://plex.tv") {
    private val tv = PlexApi(plexTv, device, null, place = "plex.tv")

    class Pin(val id: String, val code: String)
    class Connection(val uri: String, val address: String, val port: Int, val local: Boolean, val relay: Boolean)
    class Server(val id: String, val name: String, val token: String, val version: String, val connections: List<Connection>)
    class User(val id: String, val name: String)

    /** A new code to type at plex.tv/link (four characters, good for about 15 minutes). */
    fun start(): Pin {
        val r = tv.call("/api/v2/pins", "POST")
        if (!r.ok) throw SourceException("plex.tv did not give out a code (it answered ${r.code})")
        val j = r.json()
        val id = j.opt("id")?.toString().orEmpty()
        val code = j.optString("code")
        if (!id.all { it.isDigit() } || id.isEmpty() || code.isEmpty()) throw SourceException("plex.tv did not give out a code")
        return Pin(id, code)
    }

    /** The account's token once the code was typed, "" while waiting, null when the code has run out. */
    fun token(pinId: String): String? {
        if (!pinId.all { it.isDigit() }) return null
        val r = tv.call("/api/v2/pins/$pinId")
        if (r.code == 404 || r.code == 410) return null
        if (!r.ok) throw SourceException("plex.tv answered ${r.code}")
        val j = r.json()
        return if (j.isNull("authToken")) "" else j.optString("authToken")
    }

    /** Who signed in, for the screen. Best effort: null when plex.tv does not say. */
    fun user(token: String): User? = try {
        val r = PlexApi(tv.base, device, token, "plex.tv").call("/api/v2/user")
        if (!r.ok) null else r.json().let { j ->
            User(j.opt("uuid")?.toString()?.takeIf { it.isNotBlank() } ?: j.opt("id")?.toString().orEmpty(),
                j.optString("title").ifBlank { j.optString("username") })
        }
    } catch (e: IOException) { null }

    /** The Plex servers this account can use, its own and those shared with it. */
    fun servers(token: String): List<Server> {
        val r = PlexApi(tv.base, device, token, "plex.tv").call("/api/v2/resources?includeHttps=1&includeRelay=1")
        if (r.code == 401 || r.code == 403) throw SourceException("plex.tv did not accept the sign-in", refused = true)
        if (!r.ok) throw SourceException("plex.tv answered ${r.code}")
        val all = try { JSONArray(r.text) } catch (e: JSONException) { throw SourceException("plex.tv sent an answer SolidState could not read") }
        return (0 until all.length()).mapNotNull { all.optJSONObject(it) }
            .filter { it.optString("provides").split(',').any { p -> p.trim() == "server" } }
            .map { s ->
                Server(
                    s.optString("clientIdentifier"), s.optString("name").ifBlank { "Plex server" },
                    // A shared server has its own token for this user, unlike the account's.
                    s.optString("accessToken").takeIf { it.isNotBlank() && it != "null" } ?: token,
                    s.optString("productVersion"),
                    PlexApi.list(s, "connections").map { c ->
                        Connection(c.optString("uri"), c.optString("address"), c.optInt("port", 32400), c.optBoolean("local"), c.optBoolean("relay"))
                    },
                )
            }
    }

    companion object {
        /**
         * The addresses to try for a server, best first: on the home network before over the internet,
         * direct before Plex's relay. A home-network one is also tried as plain http://address:port,
         * for networks that will not look up Plex's own "plex.direct" names.
         */
        fun addresses(s: Server): List<String> =
            s.connections.sortedWith(compareBy({ it.relay }, { !it.local })).flatMap { c ->
                listOfNotNull(
                    c.uri.takeIf { it.startsWith("http") },
                    if (c.local && c.address.isNotBlank() && !c.address.contains(':')) "http://${c.address}:${c.port}" else null,
                )
            }.map { it.trimEnd('/') }.distinct()

        /** The first of the server's addresses that answers, or null when none does. */
        fun reach(s: Server, device: Device, connectMs: Int = 3000): String? = addresses(s).firstOrNull { base ->
            try { PlexApi(base, device, s.token).call("/identity", connectMs = connectMs).ok } catch (e: IOException) { false }
        }

        /** True when a Plex server answers at this address (someone typed it instead of linking). */
        fun isPlex(base: String, device: Device): Boolean = try {
            val r = PlexApi(base, device, null).call("/identity", connectMs = 3000)
            r.ok && JSONObject(r.text).optJSONObject("MediaContainer")?.has("machineIdentifier") == true
        } catch (e: IOException) { false } catch (e: JSONException) { false }

        /** The server's music libraries, as (key, name). */
        fun musicLibraries(base: String, device: Device, token: String): List<Pair<String, String>> =
            PlexApi.list(PlexApi(base, device, token).container("/library/sections"), "Directory")
                .filter { it.optString("type") == "artist" && it.optString("key").let { k -> k.isNotEmpty() && k.all(Char::isDigit) } }
                .map { it.optString("key") to it.optString("title").ifBlank { "Music" } }
    }
}

/** One music library on a Plex Media Server as a MusicSource. */
class PlexSource(private val api: PlexApi, private val section: String) : MusicSource {
    override val kind = "plex"
    override val prefix = "px"

    override fun validId(id: String) = ID.matches(id)

    override fun test(): ServerInfo {
        val c = api.getOrNull("/")?.optJSONObject("MediaContainer") ?: api.container("/identity")
        return ServerInfo(c.optString("friendlyName").ifBlank { "Plex" }, c.optString("version"), "Plex Media Server")
    }

    private fun albumList(extra: String): List<JSONObject> {
        if (!validId(section)) throw SourceException("The Plex music library was not chosen. Connect Plex again.")
        return PlexApi.list(api.container("/library/sections/$section/all?type=9&sort=titleSort$extra"), "Metadata")
    }

    override fun albums(offset: Int, limit: Int): AlbumPage {
        val sent = albumList("&X-Plex-Container-Start=$offset&X-Plex-Container-Size=$limit")
        return AlbumPage(sent.mapNotNull { toAlbum(it) }, more = sent.size >= limit)
    }

    override fun search(text: String, limit: Int): List<Album> =
        albumList("&title=" + PlexApi.enc(text) + "&X-Plex-Container-Start=0&X-Plex-Container-Size=$limit").mapNotNull { toAlbum(it) }

    override fun album(id: String): AlbumDetail? {
        if (!validId(id)) return null
        val a = PlexApi.list(api.getOrNull("/library/metadata/$id")?.optJSONObject("MediaContainer"), "Metadata").firstOrNull() ?: return null
        val album = toAlbum(a) ?: return null
        val songs = PlexApi.list(api.container("/library/metadata/$id/children"), "Metadata")
            .mapNotNull { toSong(it, album.artist) }.sortedWith(compareBy({ it.disc }, { it.track }))
        return AlbumDetail(album, songs)
    }

    /** The cover through Plex's picture resizer, so a shelf of covers does not fetch full-size scans. */
    override fun openCover(album: Album, width: Int): HttpURLConnection {
        if (!validId(album.id)) throw SourceException("The Plex server does not know that album")
        return api.open("/photo/:/transcode?width=$width&height=$width&minSize=1&upscale=0&url=" + PlexApi.enc("/library/metadata/${album.id}/thumb"))
    }

    override fun openAudio(song: Song, range: String?): HttpURLConnection {
        if (!PART.matches(song.path) || song.path.contains("..")) throw SourceException("Plex did not say where this song's file is")
        return api.open(song.path, range)
    }

    /**
     * Plex's own converter, asked for MP3. Written from Plex's documentation and other players'
     * code; not yet tried against a real server.
     */
    override fun openConverted(song: Song): HttpURLConnection {
        if (!validId(song.id)) throw SourceException("The Plex server does not know that song")
        return api.open(
            "/music/:/transcode/universal/start.mp3?path=" + PlexApi.enc("/library/metadata/${song.id}") +
                "&mediaIndex=0&partIndex=0&protocol=http&directPlay=0&directStream=0&audioCodec=mp3&maxAudioBitrate=320" +
                "&session=" + UUID.randomUUID(),
            readMs = 120_000
        )
    }

    private fun toAlbum(a: JSONObject): Album? {
        val id = a.opt("ratingKey")?.toString().orEmpty()
        if (!validId(id)) return null
        return Album(
            id = id,
            title = a.optString("title"),
            artist = a.optString("parentTitle").ifBlank { "Unknown artist" },
            year = a.optInt("year", 0).takeIf { it > 0 },
            hasCover = a.optString("thumb").isNotBlank(),
            coverVersion = a.optString("thumb").takeIf { it.isNotBlank() },
        )
    }

    private fun toSong(t: JSONObject, albumArtist: String): Song? {
        val id = t.opt("ratingKey")?.toString().orEmpty()
        if (!validId(id)) return null
        val media = PlexApi.list(t, "Media").firstOrNull()
        val part = PlexApi.list(media, "Part").firstOrNull()
        val box = media?.optString("container").orEmpty().lowercase()
        var codec = media?.optString("audioCodec").orEmpty().lowercase()
        if (codec == "pcm" && box == "wav") codec = "pcm_s16le"
        // A song by someone other than the album's artist names them in originalTitle.
        val artist = t.optString("originalTitle").ifBlank { t.optString("grandparentTitle").ifBlank { albumArtist } }
        return Song(
            id = id,
            title = t.optString("title"),
            seconds = t.optLong("duration", 0L) / 1000.0,
            disc = t.optInt("parentIndex", 1).takeIf { it > 0 } ?: 1,
            track = t.optInt("index", 0),
            artists = listOf(artist).filter { it.isNotBlank() },
            codec = codec,
            container = box,
            path = part?.optString("key").orEmpty(),
        )
    }

    companion object {
        /** Plex's ratingKey: a number. */
        val ID = Regex("[0-9]{1,12}")
        /** Where Plex keeps a song's file: /library/parts/<number>/... and nothing that leaves that place. */
        val PART = Regex("/library/parts/[0-9]+/[A-Za-z0-9._/-]+")
    }
}
