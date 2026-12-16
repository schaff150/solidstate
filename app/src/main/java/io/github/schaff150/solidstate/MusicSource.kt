package io.github.schaff150.solidstate

import java.io.IOException
import java.net.HttpURLConnection

/**
 * A problem with the music server, worded for the person at the TV. `refused`: the sign-in was turned
 * down; `unreachable`: no answer at all; `status`: the server's HTTP answer, 0 when there was none.
 * Trouble turns these into what the page shows.
 */
class SourceException(message: String, val refused: Boolean = false, val status: Int = 0, val unreachable: Boolean = false) : IOException(message)

data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: Int?,
    val hasCover: Boolean,
    /** MusicBrainz release and release-group ids, when the server has them (Phase 2 uses them). */
    val mbAlbum: String? = null,
    val mbGroup: String? = null,
    /** The id the server wants when asked for the cover, when it is not the album's own (Subsonic's coverArt). */
    val coverId: String? = null,
    /**
     * Changes whenever the server's cover does: Jellyfin and Emby's image tag, Plex's thumb address,
     * Subsonic's coverArt (Navidrome puts the time the art changed in it). Null when the server gives none.
     * It goes into the cover's address on the page, so a cover changed on the server is fetched anew.
     */
    val coverVersion: String? = null,
) {
    /** Shelf order: by artist (ignoring a leading "The"), then year, then title. */
    val sortKey: String
        get() = (artist.replace(LEADING_THE, "") + " " + (year ?: "") + " " + title).lowercase()

    private companion object { val LEADING_THE = Regex("^the\\s+", RegexOption.IGNORE_CASE) }
}

data class Song(
    val id: String,
    val title: String,
    /** Running time in seconds; 0 when the server does not know. */
    val seconds: Double,
    val disc: Int,
    val track: Int,
    val artists: List<String>,
    /** How the file is stored, in the server's own words ("flac", "alac", "mp3"...). Empty when unknown. */
    val codec: String = "",
    val container: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val mbTrack: String? = null,
    /** Where the server finds the file, in its own words (Plex's part key). Empty when the id is enough. */
    val path: String = "",
)

data class AlbumDetail(val album: Album, val songs: List<Song>)

/** One page of the album list; `more` is false on the last page. */
data class AlbumPage(val albums: List<Album>, val more: Boolean)

data class ServerInfo(val name: String, val version: String, val product: String)

/**
 * What SolidState needs from a music server: Jellyfin, Subsonic (Navidrome and its cousins) and Plex
 * all answer through it. Every call may throw SourceException (an IOException) with a message for the screen.
 */
interface MusicSource {
    /** "jellyfin", "subsonic", "plex". */
    val kind: String

    /** Short tag at the front of this source's record ids on the shelf ("jf"). */
    val prefix: String

    /** True when the text could be one of this server's ids. Anything else never reaches a URL. */
    fun validId(id: String): Boolean

    /** Ask the server who it is, with the saved sign-in. Throws when it is unreachable or refuses. */
    fun test(): ServerInfo

    /** One page of the album list, in a steady order. */
    fun albums(offset: Int, limit: Int): AlbumPage

    /** Albums matching the text, asked of the server itself. */
    fun search(text: String, limit: Int): List<Album>

    /** One album and its songs in running order (disc, then track), or null when it is gone. */
    fun album(id: String): AlbumDetail?

    /** The front cover, no wider than asked. The caller reads and closes the connection. */
    fun openCover(album: Album, width: Int): HttpURLConnection

    /** The song file as it sits on the server. Range passes through, for seeking. */
    fun openAudio(song: Song, range: String?): HttpURLConnection

    /**
     * The song converted by the server into something the deck page can play (see Formats): FLAC
     * where the server can make it, MP3 otherwise. The answer's Content-Type says which.
     */
    fun openConverted(song: Song): HttpURLConnection
}
