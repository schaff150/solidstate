package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Jellyfin and Emby. Jellyfin began in 2018 as a copy of Emby, so the two still speak nearly the
 * same language and one body of code serves both. Where they differ (how SolidState introduces
 * itself, a few addresses and spellings, Quick Connect) this says which.
 *
 * The Emby side follows Emby's published API reference (dev.emby.media, swagger.emby.media) and
 * has not yet been tried on a real Emby server.
 */
enum class Flavour(val kind: String, val prefix: String, val product: String, val root: String) {
    JELLYFIN("jellyfin", "jf", "Jellyfin", ""),
    /** Emby's own documentation puts every address under /emby. */
    EMBY("emby", "em", "Emby", "/emby");

    companion object {
        fun of(kind: String) = if (kind == EMBY.kind) EMBY else JELLYFIN
    }
}

/** Plain HTTP to one Jellyfin or Emby server, signed in or not. */
class JellyfinApi(base: String, private val device: Device, private val token: String?, val flavour: Flavour = Flavour.JELLYFIN) {
    private val http = ServerHttp(base, sign = { c ->
        c.setRequestProperty("Authorization", header())
        // Emby takes the sign-in key in a header of its own; Jellyfin inside the one above.
        if (flavour == Flavour.EMBY && !token.isNullOrBlank()) c.setRequestProperty("X-Emby-Token", token)
    })
    val base: String get() = http.base

    private fun header(): String {
        val about = "Client=\"SolidState\", Device=\"${device.name}\", DeviceId=\"${device.id}\", Version=\"${device.version}\""
        if (flavour == Flavour.EMBY) return "Emby $about"
        val who = "MediaBrowser $about"
        return if (token.isNullOrBlank()) who else "$who, Token=\"$token\""
    }

    /** An open connection, for passing audio and pictures through. The caller disconnects it. */
    fun open(path: String, range: String? = null, connectMs: Int = 8000, readMs: Int = 20000): HttpURLConnection =
        http.open(flavour.root + path, range, connectMs, readMs)

    /** One request and its whole answer. Network trouble becomes a SourceException in plain words. */
    fun call(path: String, method: String = "GET", body: JSONObject? = null, connectMs: Int = 8000): ServerHttp.Reply =
        http.call(flavour.root + path, method, body?.toString(), "application/json", connectMs)

    fun getJson(path: String): JSONObject {
        val r = call(path)
        if (r.code == 401 || r.code == 403) throw SourceException("The music server no longer accepts this sign-in", refused = true, status = r.code)
        if (!r.ok) throw SourceException("The music server answered ${r.code}", status = r.code)
        return r.json()
    }
}

/** Signing in to Jellyfin (Quick Connect, or a name and password) or Emby (a name and password). */
class JellyfinSignIn(base: String, private val device: Device, private val flavour: Flavour = Flavour.JELLYFIN) {
    private val api = JellyfinApi(base, device, null, flavour)

    class QuickConnect(val secret: String, val code: String)
    class SignedIn(val token: String, val userId: String, val userName: String)

    /** Who answers at this address, or null when it is not this kind of server. */
    fun info(connectMs: Int = 4000): ServerInfo? {
        val r = api.call("/System/Info/Public", connectMs = connectMs)
        if (!r.ok) return null
        val j = try { JSONObject(r.text) } catch (e: JSONException) { return null }
        val product = j.optString("ProductName")
        if (flavour == Flavour.JELLYFIN) {
            if (!product.contains("jellyfin", ignoreCase = true)) return null
            return ServerInfo(j.optString("ServerName").ifBlank { "Jellyfin" }, j.optString("Version"), product)
        }
        // Emby's public answer has ServerName, Version and Id, and no product name. Anything else is not Emby.
        if (product.contains("jellyfin", ignoreCase = true) || (product.isNotEmpty() && !product.contains("emby", ignoreCase = true))) return null
        val version = j.optString("Version")
        if (!j.has("ServerName") || j.optString("Id").isBlank() || !EMBY_VERSION.matches(version)) return null
        return ServerInfo(j.optString("ServerName").ifBlank { "Emby" }, version, "Emby")
    }

    /** Emby has no Quick Connect. */
    fun quickConnectEnabled(): Boolean {
        if (flavour != Flavour.JELLYFIN) return false
        val r = api.call("/QuickConnect/Enabled")
        return r.ok && r.text.trim().equals("true", ignoreCase = true)
    }

    fun quickConnectStart(): QuickConnect {
        if (flavour != Flavour.JELLYFIN) throw SourceException("Quick Connect is not available on this server")
        var r = api.call("/QuickConnect/Initiate", "POST")
        if (r.code == 405 || r.code == 404) r = api.call("/QuickConnect/Initiate")   // servers before 10.9
        if (!r.ok) throw SourceException("Quick Connect is not available on this server")
        val j = r.json()
        val secret = j.optString("Secret")
        val code = j.optString("Code")
        if (secret.isEmpty() || code.isEmpty()) throw SourceException("Quick Connect is not available on this server")
        return QuickConnect(secret, code)
    }

    /** True once the code was approved, false while waiting, null when the code has run out. */
    fun quickConnectApproved(secret: String): Boolean? {
        val r = api.call("/QuickConnect/Connect?secret=" + URLEncoder.encode(secret, "UTF-8"))
        if (r.code == 404 || r.code == 400) return null
        if (!r.ok) throw SourceException("The music server answered ${r.code}")
        return r.json().optBoolean("Authenticated", false)
    }

    fun finishQuickConnect(secret: String): SignedIn =
        signedIn(api.call("/Users/AuthenticateWithQuickConnect", "POST", JSONObject().put("Secret", secret)))

    fun byName(user: String, password: String): SignedIn =
        signedIn(api.call("/Users/AuthenticateByName", "POST", JSONObject().put("Username", user).put("Pw", password)))

    private fun signedIn(r: ServerHttp.Reply): SignedIn {
        // Emby's documentation says a refusal may come as any 400 or 500 answer, not only 401.
        if (r.code == 401 || r.code == 403 || (flavour == Flavour.EMBY && r.code in 400..499)) throw SourceException("That name or password was not accepted", refused = true)
        if (!r.ok) throw SourceException("The music server answered ${r.code}")
        val j = r.json()
        val token = j.optString("AccessToken")
        val user = j.optJSONObject("User")
        if (token.isEmpty() || user == null) throw SourceException("The music server did not sign SolidState in")
        return SignedIn(token, user.optString("Id"), user.optString("Name"))
    }

    companion object {
        /** Emby versions look like 4.8.10.0. */
        private val EMBY_VERSION = Regex("\\d+(\\.\\d+){1,3}")

        /** Tell the server to forget this sign-in. Best effort: a server that is off is no reason to stay signed in. */
        fun signOut(base: String, device: Device, token: String, flavour: Flavour = Flavour.JELLYFIN) {
            try { JellyfinApi(base, device, token, flavour).call("/Sessions/Logout", "POST", connectMs = 3000) } catch (e: IOException) { }
        }
    }
}

/** A Jellyfin or Emby library as a MusicSource. */
class JellyfinSource(private val api: JellyfinApi, private val userId: String) : MusicSource {
    private val emby = api.flavour == Flavour.EMBY
    override val kind = api.flavour.kind
    override val prefix = api.flavour.prefix

    override fun validId(id: String) = (if (emby) EMBY_ID else ID).matches(id)

    private fun user() = if (userId.isBlank()) "" else "&userId=" + URLEncoder.encode(userId, "UTF-8")

    /**
     * The list of items, as the signed-in user sees it. Emby documents it under the user
     * (/Users/{id}/Items); Jellyfin takes the user as a parameter.
     */
    private fun items(query: String): JSONObject =
        if (emby && userId.isNotBlank()) api.getJson("/Users/" + URLEncoder.encode(userId, "UTF-8") + "/Items?" + query)
        else api.getJson("/Items?" + query + user())

    override fun test(): ServerInfo {
        val j = api.getJson("/System/Info")
        val product = api.flavour.product
        return ServerInfo(j.optString("ServerName").ifBlank { product }, j.optString("Version"), j.optString("ProductName", if (emby) product else "Jellyfin Server"))
    }

    /** The albums of one request, and how many items the server sent (some may be set aside by toAlbum). */
    private fun albumList(extra: String): Pair<List<Album>, Int> {
        val got = items(
            "IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=SortName&SortOrder=Ascending&Fields=ProviderIds" +
                "&EnableUserData=false&EnableTotalRecordCount=false&EnableImageTypes=Primary" + extra
        )
        val items = got.optJSONArray("Items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { toAlbum(items.getJSONObject(it)) } to items.length()
    }

    override fun albums(offset: Int, limit: Int): AlbumPage {
        val (albums, sent) = albumList("&StartIndex=$offset&Limit=$limit")
        return AlbumPage(albums, more = sent >= limit)
    }

    override fun search(text: String, limit: Int): List<Album> =
        albumList("&SearchTerm=" + URLEncoder.encode(text, "UTF-8") + "&Limit=$limit").first

    override fun album(id: String): AlbumDetail? {
        if (!validId(id)) return null
        val a = items("Ids=$id&Fields=ProviderIds").optJSONArray("Items")?.optJSONObject(0) ?: return null
        val album = toAlbum(a) ?: return null
        val items = items(
            "ParentId=$id&IncludeItemTypes=Audio&Recursive=true&SortBy=ParentIndexNumber,IndexNumber,SortName" +
                "&SortOrder=Ascending&Fields=MediaSources,ProviderIds&EnableUserData=false&EnableTotalRecordCount=false"
        ).optJSONArray("Items") ?: JSONArray()
        val songs = (0 until items.length()).mapNotNull { toSong(items.getJSONObject(it)) }
        return AlbumDetail(album, songs)
    }

    override fun openCover(album: Album, width: Int): HttpURLConnection {
        if (!validId(album.id)) throw SourceException("The music server does not know that album")
        return api.open("/Items/${album.id}/Images/Primary?" + (if (emby) "MaxWidth=$width&Quality=90" else "maxWidth=$width&quality=90"))
    }

    override fun openAudio(song: Song, range: String?): HttpURLConnection =
        api.open("/Audio/${song.id}/stream?" + (if (emby) "Static=true" else "static=true"), range)

    override fun openConverted(song: Song): HttpURLConnection {
        // FLAC keeps the sound whole; the server does the work and may take a while on long songs.
        if (emby) {
            // Emby's stream has no bit-depth setting: the server picks it.
            val rate = Formats.convertRate(song)?.let { "&AudioSampleRate=$it" } ?: ""
            return api.open("/Audio/${song.id}/stream.flac?AudioCodec=flac&MaxAudioChannels=2$rate", readMs = 120_000)
        }
        val rate = Formats.convertRate(song)?.let { "&audioSampleRate=$it" } ?: ""
        return api.open(
            "/Audio/${song.id}/stream.flac?audioCodec=flac&maxAudioBitDepth=${Formats.convertBits(song)}&maxAudioChannels=2$rate",
            readMs = 120_000
        )
    }

    private fun toAlbum(a: JSONObject): Album? {
        val id = a.optString("Id")
        if (!validId(id)) return null
        val ids = a.optJSONObject("ProviderIds")
        return Album(
            id = id,
            title = a.optString("Name"),
            artist = albumArtist(a),
            year = a.optInt("ProductionYear", 0).takeIf { it > 0 },
            hasCover = a.optJSONObject("ImageTags")?.has("Primary") == true,
            coverVersion = a.optJSONObject("ImageTags")?.optString("Primary")?.takeIf { it.isNotBlank() },
            mbAlbum = ids?.optString("MusicBrainzAlbum")?.takeIf { it.isNotBlank() },
            mbGroup = ids?.optString("MusicBrainzReleaseGroup")?.takeIf { it.isNotBlank() },
        )
    }

    private fun toSong(s: JSONObject): Song? {
        val id = s.optString("Id")
        if (!validId(id)) return null
        val media = s.optJSONArray("MediaSources")?.optJSONObject(0)
        val streams = media?.optJSONArray("MediaStreams")
        val audio = (0 until (streams?.length() ?: 0)).map { streams!!.getJSONObject(it) }.firstOrNull { it.optString("Type") == "Audio" }
        val artists = s.optJSONArray("Artists")
        return Song(
            id = id,
            title = s.optString("Name"),
            seconds = s.optLong("RunTimeTicks", 0L) / 1e7,
            disc = s.optInt("ParentIndexNumber", 1),
            track = s.optInt("IndexNumber", 0),
            artists = (0 until (artists?.length() ?: 0)).map { artists!!.optString(it) }.filter { it.isNotBlank() },
            codec = audio?.optString("Codec").orEmpty(),
            container = (media?.optString("Container")?.takeIf { it.isNotBlank() } ?: s.optString("Container")),
            sampleRate = audio?.optInt("SampleRate", 0) ?: 0,
            bitDepth = audio?.optInt("BitDepth", 0) ?: 0,
            mbTrack = s.optJSONObject("ProviderIds")?.optString("MusicBrainzTrack")?.takeIf { it.isNotBlank() },
        )
    }

    private fun albumArtist(a: JSONObject): String {
        a.optString("AlbumArtist").takeIf { it.isNotBlank() && it != "null" }?.let { return it }
        a.optJSONArray("AlbumArtists")?.optJSONObject(0)?.optString("Name")?.takeIf { it.isNotBlank() }?.let { return it }
        return "Unknown artist"
    }

    companion object {
        /** Jellyfin item ids: hex, with or without dashes. */
        val ID = Regex("[0-9a-fA-F-]{32,36}")
        /** Emby's item ids are short numbers today and were hex once: letters, digits and dashes. */
        val EMBY_ID = Regex("[0-9A-Za-z-]{1,64}")
    }
}
