package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Plain HTTP to one server that speaks the Subsonic API: Navidrome, Gonic, Airsonic, Ampache and
 * others. The sign-in travels in every request as the user name, a random "salt" and a token made
 * from the password and that salt. Only "salt:token" is kept, never the password.
 */
class SubsonicApi(base: String, private val user: String?, secret: String?) {
    private val http = ServerHttp(base)
    val base: String get() = http.base
    private val salt = secret?.substringBefore(':', "")
    private val token = secret?.substringAfter(':', "")

    /** The address of one API method, with the sign-in (when there is one) and the client's name. */
    fun path(method: String, params: String = ""): String {
        val auth = if (user.isNullOrEmpty() || salt.isNullOrEmpty() || token.isNullOrEmpty()) ""
        else "u=" + enc(user) + "&t=" + token + "&s=" + salt + "&"
        return "/rest/$method.view?${auth}v=$API&c=SolidState&f=json$params"
    }

    /** An open connection, for audio and pictures. The caller disconnects it. */
    fun open(method: String, params: String, range: String? = null, readMs: Int = 20000): HttpURLConnection =
        http.open(path(method, params), range, readMs = readMs)

    /** The answer inside "subsonic-response", or null when the server says the thing asked for is not there. */
    fun getOrNull(method: String, params: String = "", signingIn: Boolean = false): JSONObject? {
        val r = http.call(path(method, params))
        if (r.code == 401 || r.code == 403) throw refused(signingIn)
        if (!r.ok) throw SourceException("The music server answered ${r.code}", status = r.code)
        val answer = r.json().optJSONObject("subsonic-response") ?: throw SourceException("The music server sent an answer SolidState could not read")
        if (answer.optString("status") == "ok") return answer
        val error = answer.optJSONObject("error")
        val code = error?.optInt("code", 0) ?: 0
        if (code == 70) return null
        throw when (code) {
            40, 44 -> refused(signingIn)
            41 -> SourceException("This server only takes a plain password with every request, and SolidState does not keep passwords. Ask whoever runs the server to allow token sign-in for this user.", refused = true)
            50 -> SourceException("The music server does not let this user do that")
            else -> SourceException("The music server said: " + (error?.optString("message")?.takeIf { it.isNotBlank() } ?: "error $code"))
        }
    }

    fun get(method: String, params: String = ""): JSONObject =
        getOrNull(method, params) ?: throw SourceException("The music server did not find that", status = 404)

    private fun refused(signingIn: Boolean) =
        if (signingIn) SourceException("That name or password was not accepted", refused = true)
        else SourceException("The music server no longer accepts this sign-in", refused = true)

    companion object {
        /** The API version SolidState asks for: 1.16.1 is the last Subsonic one, and what OpenSubsonic builds on. */
        const val API = "1.16.1"

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        /** A fresh salt and the token for it: md5 of the password followed by the salt, in hex. */
        fun secretFor(password: String, salt: String = newSalt()): String = salt + ":" + md5(password + salt)

        fun newSalt(): String = SecureRandom().let { r -> ByteArray(8).also { r.nextBytes(it) } }.joinToString("") { "%02x".format(it) }

        fun md5(text: String): String =
            MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** A list in an answer: an array, or (from some older servers) a lone object when there is one. */
        fun list(o: JSONObject?, key: String): List<JSONObject> = when (val v = o?.opt(key)) {
            is JSONArray -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }
            is JSONObject -> listOf(v)
            else -> emptyList()
        }
    }
}

/** Signing in to a Subsonic server: a name and a password, turned into a salt and token at once. */
class SubsonicSignIn(base: String) {
    private val base = base.trim().trimEnd('/')

    class SignedIn(val secret: String, val user: String)

    /**
     * Who answers at this address, or null when it is not a Subsonic server. Asked without a sign-in:
     * such a server still answers, with an error that carries its version (and, on OpenSubsonic
     * servers, its name).
     */
    fun info(connectMs: Int = 4000): ServerInfo? {
        val r = try { ServerHttp(base).call("/rest/ping.view?v=${SubsonicApi.API}&c=SolidState&f=json", connectMs = connectMs) } catch (e: IOException) { return null }
        val answer = try { JSONObject(r.text).optJSONObject("subsonic-response") } catch (e: JSONException) { null }
        if (answer != null) {
            val version = answer.optString("version")
            if (version.isEmpty() && !answer.has("status")) return null
            return named(answer.optString("type"), answer.optString("serverVersion").ifBlank { version })
        }
        // A server that ignores f=json still says who it is, in XML.
        val xml = Regex("<subsonic-response[^>]*\\sversion=\"([^\"]+)\"").find(r.text) ?: return null
        return named("", xml.groupValues[1])
    }

    private fun named(type: String, version: String): ServerInfo {
        val name = type.trim().takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() } ?: "Subsonic server"
        return ServerInfo(name, version, name)
    }

    /** Sign in with a name and password. The password is used here once and not kept. */
    fun byName(user: String, password: String): SignedIn {
        val secret = SubsonicApi.secretFor(password)
        SubsonicApi(base, user, secret).getOrNull("ping", signingIn = true)
        return SignedIn(secret, user)
    }
}

/** A Subsonic (or OpenSubsonic) library as a MusicSource. */
class SubsonicSource(private val api: SubsonicApi) : MusicSource {
    override val kind = "subsonic"
    override val prefix = "ss"

    override fun validId(id: String) = ID.matches(id)

    override fun test(): ServerInfo {
        val a = api.get("ping")
        val name = a.optString("type").trim().takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() } ?: "Subsonic server"
        return ServerInfo(name, a.optString("serverVersion").ifBlank { a.optString("version") }, name)
    }

    override fun albums(offset: Int, limit: Int): AlbumPage {
        val size = limit.coerceIn(1, 500)
        val sent = SubsonicApi.list(api.get("getAlbumList2", "&type=alphabeticalByArtist&size=$size&offset=$offset").optJSONObject("albumList2"), "album")
        return AlbumPage(sent.mapNotNull { toAlbum(it) }, more = sent.size >= size)
    }

    override fun search(text: String, limit: Int): List<Album> {
        val got = api.get("search3", "&query=" + SubsonicApi.enc(text) + "&albumCount=${limit.coerceIn(1, 500)}&artistCount=0&songCount=0")
        return SubsonicApi.list(got.optJSONObject("searchResult3"), "album").mapNotNull { toAlbum(it) }
    }

    override fun album(id: String): AlbumDetail? {
        if (!validId(id)) return null
        val a = api.getOrNull("getAlbum", "&id=" + SubsonicApi.enc(id))?.optJSONObject("album") ?: return null
        val album = toAlbum(a) ?: return null
        val songs = SubsonicApi.list(a, "song").mapNotNull { toSong(it) }.sortedWith(compareBy({ it.disc }, { it.track }))
        return AlbumDetail(album, songs)
    }

    override fun openCover(album: Album, width: Int): HttpURLConnection =
        api.open("getCoverArt", "&id=" + SubsonicApi.enc(album.coverId ?: album.id) + "&size=$width")

    override fun openAudio(song: Song, range: String?): HttpURLConnection =
        api.open("stream", "&id=" + SubsonicApi.enc(song.id) + "&format=raw", range)

    /**
     * FLAC when the server has a FLAC converter (few do out of the box), MP3 otherwise: every Subsonic
     * server ships an MP3 one. A song that is FLAC already (too high a rate) goes straight to MP3,
     * because a server with no FLAC converter would send the same file back.
     */
    override fun openConverted(song: Song): HttpURLConnection {
        val id = "&id=" + SubsonicApi.enc(song.id)
        if (!song.container.equals("flac", ignoreCase = true)) {
            val c = api.open("stream", "$id&format=flac", readMs = 120_000)
            try {
                if (c.responseCode == 200 && c.contentType.orEmpty().contains("flac", ignoreCase = true)) return c
            } catch (e: IOException) { /* try MP3 */ }
            c.disconnect()
        }
        return api.open("stream", "$id&format=mp3&maxBitRate=320", readMs = 120_000)
    }

    private fun toAlbum(a: JSONObject): Album? {
        val id = a.optString("id")
        if (!validId(id)) return null
        val cover = a.optString("coverArt").takeIf { it.isNotBlank() && validId(it) }
        return Album(
            id = id,
            title = a.optString("name").ifBlank { a.optString("title") },
            artist = a.optString("artist").ifBlank { "Unknown artist" },
            year = a.optInt("year", 0).takeIf { it > 0 },
            hasCover = cover != null,
            mbAlbum = a.optString("musicBrainzId").takeIf { MBID.matches(it) },
            coverId = cover?.takeIf { it != id },
            coverVersion = cover,
        )
    }

    private fun toSong(s: JSONObject): Song? {
        val id = s.optString("id")
        if (!validId(id)) return null
        val suffix = s.optString("suffix").lowercase()
        val type = s.optString("contentType").lowercase()
        val bits = s.optInt("bitDepth", 0)
        // OpenSubsonic lists every artist of a song; older servers give one name.
        val artists = SubsonicApi.list(s, "artists").map { it.optString("name") }.filter { it.isNotBlank() }
            .ifEmpty { listOfNotNull(s.optString("artist").takeIf { it.isNotBlank() }) }
        return Song(
            id = id,
            title = s.optString("title"),
            seconds = s.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            disc = s.optInt("discNumber", 1).takeIf { it > 0 } ?: 1,
            track = s.optInt("track", 0),
            artists = artists,
            codec = codec(suffix, type, bits),
            container = suffix,
            sampleRate = s.optInt("samplingRate", 0),
            bitDepth = bits,
        )
    }

    companion object {
        /** Ids go into addresses on the TV: letters, digits and a few marks only. */
        val ID = Regex("[A-Za-z0-9._:-]{1,128}")
        val MBID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        /**
         * What is inside the file, as far as the file's ending and type tell. Subsonic does not say
         * the codec outright, so this is a guess, and empty when unsure (the page then tries the file
         * as it is). An .m4a with a bit depth is Apple Lossless: AAC has none.
         */
        fun codec(suffix: String, type: String, bits: Int): String = when {
            type.contains("alac") || (suffix in setOf("m4a", "m4b", "mp4", "alac") && bits > 0) -> "alac"
            suffix == "flac" -> "flac"
            suffix == "mp3" -> "mp3"
            suffix == "opus" -> "opus"
            suffix == "ogg" || suffix == "oga" -> "vorbis"
            suffix in setOf("m4a", "m4b", "mp4", "aac") -> "aac"
            suffix == "wav" -> "pcm_s16le"
            suffix in setOf("aif", "aiff", "aifc") -> "pcm_s16be"
            suffix in setOf("dsf", "dff") -> "dsd"
            suffix == "ape" -> "ape"
            suffix == "wv" -> "wavpack"
            suffix == "wma" -> "wmav2"
            else -> ""
        }
    }
}
