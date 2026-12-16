package io.github.schaff150.solidstate

import java.io.IOException

/**
 * Music-server trouble in plain words, for the page to show. One place, so the deck, the shelf and
 * the setup screen all say the same thing. Each answer has a kind the page acts on, the HTTP code
 * the in-app service answers with, and a sentence for the person at the TV:
 *  - unreachable: no answer at all (switched off, another network, a proxy in front of a stopped server);
 *  - signedout: the server turned the saved sign-in down;
 *  - gone: the album or song is no longer on the server;
 *  - other: anything else.
 */
object Trouble {
    class Said(val kind: String, val code: Int, val detail: String)

    /** How the server is named in these sentences: the product for the big three, else the server's own name. */
    fun serverName(kind: String, name: String): String = when (kind) {
        "jellyfin" -> "Jellyfin"
        "emby" -> "Emby"
        "plex" -> "Plex"
        else -> name.trim().takeIf { it.isNotEmpty() && it != "Subsonic server" && it != "Music server" } ?: "Your music server"
    }

    fun unreachable(server: String) =
        Said("unreachable", 503, "$server is not answering. Check that it is switched on and that the TV is on the same network.")

    fun signedOut(server: String) =
        Said("signedout", 401, "$server no longer accepts this sign-in. Sign in again from Settings.")

    /** `thing` is "album" or "song". */
    fun gone(server: String, thing: String = "album") =
        Said("gone", 404, "$server no longer has this $thing.")

    private fun other(server: String, said: String? = null) =
        Said("other", 502, said ?: "$server sent an answer SolidState could not use. Try again in a moment.")

    /** What the music server's HTTP answer means. */
    fun ofStatus(status: Int, server: String, thing: String = "album"): Said = when (status) {
        401, 403 -> signedOut(server)
        404, 410 -> gone(server, thing)
        // A web server in front of a music server that is off answers like this.
        502, 503, 504 -> unreachable(server)
        else -> other(server, "$server answered with an error ($status). Try again in a moment.")
    }

    /** What went wrong, from whatever was thrown while asking the music server. */
    fun of(e: Throwable, server: String, thing: String = "album"): Said = when {
        e is SourceException && e.refused -> signedOut(server)
        e is SourceException && e.unreachable -> unreachable(server)
        e is SourceException && e.status != 0 -> ofStatus(e.status, server, thing)
        // Already worded for the screen where it was raised ("The music server could not convert this song").
        e is SourceException -> other(server, e.message?.takeIf { it.isNotBlank() }?.let { if (it.endsWith(".")) it else "$it." })
        // No such host, connection refused, no route, timed out, a connection dropped half way: all "not answering".
        e is IOException -> unreachable(server)
        else -> other(server)
    }
}
