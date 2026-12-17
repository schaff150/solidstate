package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Connecting a music server. The same steps serve the setup screen on the TV and the setup page
 * a phone opens from the QR code (PhoneDoor):
 *  - Jellyfin: find or type the server, then Quick Connect (a code approved in Jellyfin) or a name
 *    and password;
 *  - Emby: find or type the server, then a name and password (Emby has no Quick Connect);
 *  - Subsonic servers (Navidrome and the like): find or type the server, then a name and password;
 *  - Plex: a short code typed at plex.tv/link, then the server and the music library, picked
 *    automatically when there is only one;
 *  - the demo library, for somebody with no music server: Navidrome's public demo, one press.
 *
 * Nothing here goes anywhere but the music server itself, and plex.tv for Plex. A password is used
 * once and dropped: Jellyfin and Emby hand back a token, and for Subsonic only a salted hash of it is kept.
 * No sign-in key, code secret or Plex token is ever sent to a page.
 */
class Setup(private val core: Core) {

    class Reply(val code: Int, val json: JSONObject)

    private class Choice(val id: String, val name: String)

    /** A server that answered (or a Plex link on its way), waiting for the sign-in to finish. */
    private class Pending(val kind: String, @Volatile var address: String, @Volatile var info: ServerInfo, @Volatile var quickConnect: Boolean) {
        /** "signin"; for Plex "code" (waiting for the code), "working", "server" or "library" (a choice to make). */
        @Volatile var stage = "signin"
        @Volatile var code: String? = null
        /** The Quick Connect secret, or the Plex code's own number. Never shown. */
        @Volatile var secret: String? = null
        @Volatile var error: String? = null
        @Volatile var failures = 0
        @Volatile var choices: List<Choice> = emptyList()
        // Plex only, never shown: who signed in, and the servers that answered with their addresses.
        @Volatile var plexUser: PlexLink.User? = null
        @Volatile var servers: List<Pair<PlexLink.Server, String>> = emptyList()
        @Volatile var server: PlexLink.Server? = null
    }

    @Volatile private var pending: Pending? = null
    @Volatile private var door: PhoneDoor? = null

    /** How often Quick Connect and plex.tv are asked whether the code was approved. Tests shorten it. */
    @Volatile var pollMs = 2000L

    /** Where the phone door listens. Tests point it at 127.0.0.1. */
    @Volatile var lanAddress: () -> String? = Net::lanAddress

    /** The home network's addresses, and the ports tried on each for a Subsonic server. Tests point these at 127.0.0.1. */
    @Volatile var neighbours: () -> List<String> = { Net.neighbours(Net.lanAddress()) }
    @Volatile var sweepPorts: List<Int> = Address.SUBSONIC_PORTS

    /** plex.tv's address. Tests point it at a pretend one. */
    @Volatile var plexTv = "https://plex.tv"

    /** A public server with a sign-in its makers publish for anybody to use. */
    class Demo(val address: String, val user: String, val password: String)

    /** The demo library. Tests point it at a pretend one. */
    @Volatile var demoLibrary = Demo("https://demo.navidrome.org", "demo", "demo")

    /** The wait before the demo library is tried again. Tests shorten it. */
    @Volatile var demoRetryMs = 3000L

    // ---------- the routes under /api/setup/ ----------

    fun handle(route: String, post: Boolean, body: JSONObject, viaPhone: Boolean): Reply = try {
        when {
            route == "state" -> Reply(200, state(viaPhone))
            route == "discover" -> Reply(200, JSONObject().put("servers", discover()))
            !post -> notFound()
            route == "check" -> check(body.optString("address"), viaPhone)
            route == "quickconnect" -> newCode(viaPhone)
            route == "login" -> login(body.optString("user"), body.optString("password"), viaPhone)
            route == "demo" -> demo(viaPhone)
            route == "plex/start" -> plexStart(viaPhone)
            route == "plex/choose" -> plexChoose(body.optString("id"), viaPhone)
            route == "cancel" -> { pending = null; ok(viaPhone) }
            // The rest belongs to the TV itself: a phone page may connect a server, nothing more.
            viaPhone -> notFound()
            route == "refresh" -> { core.library?.refresh(force = true); ok(false) }
            route == "signout" -> { pending = null; core.signOut(); ok(false) }
            route == "phone/open" -> { openPhone(); ok(false) }
            route == "phone/close" -> { closePhone(); ok(false) }
            else -> notFound()
        }
    } catch (e: IOException) {
        fail(e.message ?: "The music server did not answer", viaPhone)
    }

    private fun notFound() = Reply(404, JSONObject().put("detail", "not found"))
    private fun ok(viaPhone: Boolean) = Reply(200, JSONObject().put("ok", true).put("state", state(viaPhone)))
    private fun fail(message: String, viaPhone: Boolean) =
        Reply(200, JSONObject().put("ok", false).put("error", message).put("state", state(viaPhone)))

    /** Everything a setup page draws from. No secrets: not the token, not the Quick Connect secret, nothing of Plex's. */
    fun state(viaPhone: Boolean): JSONObject {
        val account = core.account()
        val lib = core.library
        val p = pending
        val d = door
        return JSONObject()
            .put("via", if (viaPhone) "phone" else "tv")
            .put("device", core.device.name)
            .put("configured", account != null && lib != null)
            .put(
                "server",
                if (account == null) JSONObject.NULL
                else JSONObject().put("kind", account.kind).put("name", account.serverName).put("address", account.address).put("user", account.userName)
            )
            .put(
                "library",
                if (lib == null) JSONObject.NULL
                else JSONObject().put("albums", lib.count()).put("syncing", lib.syncing).put("error", lib.lastError ?: JSONObject.NULL)
            )
            .put(
                "pending",
                if (p == null) JSONObject.NULL
                else JSONObject().put("kind", p.kind).put("product", p.info.product).put("name", p.info.name).put("version", p.info.version)
                    .put("address", p.address).put("stage", p.stage)
                    .put("choices", JSONArray(p.choices.map { JSONObject().put("id", it.id).put("name", it.name) }))
                    .put("quickConnect", p.quickConnect).put("code", p.code ?: JSONObject.NULL).put("error", p.error ?: JSONObject.NULL)
            )
            .put("phone", if (viaPhone || d == null || !d.open) JSONObject.NULL else JSONObject().put("url", d.url).put("seconds", d.secondsLeft()))
    }

    // ---------- finding the server ----------

    private fun discover(): JSONArray {
        // Subsonic servers announce nothing, so the home network is swept for them while the broadcast waits for its answers.
        val swept = CopyOnWriteArrayList<JSONObject>()
        val sweep = thread(isDaemon = true, name = "solidstate-sweep") { sweepForSubsonic(swept) }
        val out = JSONArray()
        for (f in Net.findServers()) {
            for (address in f.addresses) {
                // Jellyfin and Emby answer the network alike: ask each address which it is.
                val (kind, info) = try {
                    JellyfinSignIn(address, core.device).info(connectMs = 2000)?.let { "jellyfin" to it }
                        ?: JellyfinSignIn(address, core.device, Flavour.EMBY).info(connectMs = 2000)?.let { "emby" to it }
                } catch (e: IOException) { null } ?: continue
                out.put(JSONObject().put("kind", kind).put("product", Flavour.of(kind).product).put("name", info.name).put("version", info.version).put("address", address))
                break
            }
        }
        try { sweep.join(SWEEP_MS) } catch (e: InterruptedException) {}
        for (s in swept) out.put(s)
        return out
    }

    /**
     * Navidrome and the other Subsonic servers answer no broadcast. Their usual ports are tried on
     * every address of the home network, and whatever is listening is asked whether it is one: a
     * question such a server answers without a sign-in. One on another port is still typed in.
     */
    internal fun sweepForSubsonic(into: MutableList<JSONObject> = ArrayList()): List<JSONObject> {
        val hosts = neighbours()
        for (port in sweepPorts) for (host in Net.listening(hosts, port)) {
            val address = "http://$host:$port"
            val info = SubsonicSignIn(address).info(connectMs = 1500) ?: continue
            into.add(JSONObject().put("kind", "subsonic").put("product", info.product).put("name", info.name).put("version", info.version).put("address", address))
        }
        return into
    }

    /** Try each way of reading the typed address: is Jellyfin there? Emby? A Subsonic server? */
    private fun check(typed: String, viaPhone: Boolean): Reply {
        val tries = Address.candidates(typed)
        if (tries.isEmpty()) return fail("Type the address of your music server, like 192.168.1.10:8096", viaPhone)
        var found: Pending? = null
        for (address in tries) {
            // Nothing listening there at all: no need to ask the second question.
            val jf = try { JellyfinSignIn(address, core.device).info() } catch (e: IOException) { continue }
            if (jf != null) { found = Pending("jellyfin", address, jf, false); break }
            val em = try { JellyfinSignIn(address, core.device, Flavour.EMBY).info() } catch (e: IOException) { null }
            if (em != null) { found = Pending("emby", address, em, false); break }
            val ss = SubsonicSignIn(address).info()
            if (ss != null) { found = Pending("subsonic", address, ss, false); break }
        }
        if (found == null) {
            if (tries.any { it.contains(":32400") && PlexLink.isPlex(it, core.device) })
                return fail("That is a Plex server. Use Connect Plex instead: Plex signs in through plex.tv.", viaPhone)
            return fail("No music server answered at that address. Check it, and that the TV is on the same network.", viaPhone)
        }
        if (found.kind == "jellyfin") {
            found.quickConnect = try { JellyfinSignIn(found.address, core.device).quickConnectEnabled() } catch (e: IOException) { false }
        }
        pending = found
        if (found.quickConnect) startQuickConnect(found)
        return ok(viaPhone)
    }

    // ---------- signing in ----------

    /** A new code: Quick Connect for Jellyfin, a plex.tv code for Plex. */
    private fun newCode(viaPhone: Boolean): Reply {
        val p = pending ?: return fail("Choose the server first", viaPhone)
        when (p.kind) {
            "plex" -> try { startPlexCode(p) } catch (e: IOException) { return fail(plexTvTrouble(e), viaPhone) }
            "jellyfin" -> startQuickConnect(p)
            else -> return fail("This server signs in with a name and password", viaPhone)
        }
        return ok(viaPhone)
    }

    private fun startQuickConnect(p: Pending) {
        val sign = JellyfinSignIn(p.address, core.device)
        val q = try { sign.quickConnectStart() } catch (e: IOException) {
            p.quickConnect = false; p.code = null; p.secret = null
            return
        }
        p.secret = q.secret
        p.code = q.code
        p.error = null
        // Wait for the code to be approved in Jellyfin, for as long as this is still the sign-in on screen.
        thread(isDaemon = true, name = "solidstate-quickconnect") {
            val until = System.currentTimeMillis() + QUICK_CONNECT_MS
            while (pending === p && p.secret == q.secret) {
                if (System.currentTimeMillis() > until) { expire(p, q.secret); break }
                try { Thread.sleep(pollMs) } catch (e: InterruptedException) { break }
                val approved = try { sign.quickConnectApproved(q.secret) } catch (e: IOException) { continue }
                if (approved == null) { expire(p, q.secret); break }
                if (!approved) continue
                try {
                    val s = sign.finishQuickConnect(q.secret)
                    if (pending === p) signedIn(p, Account("jellyfin", p.address, p.info.name, s.userId, s.userName, s.token))
                } catch (e: IOException) {
                    if (pending === p) { p.code = null; p.secret = null; p.error = e.message ?: "Signing in did not work. Try again." }
                }
                break
            }
        }
    }

    private fun expire(p: Pending, secret: String) {
        if (p.secret != secret) return
        p.code = null
        p.secret = null
        p.error = "That code ran out. Get a new one."
    }

    private fun login(user: String, password: String, viaPhone: Boolean): Reply {
        val p = pending ?: return fail("Choose the server first", viaPhone)
        if (p.kind == "plex") return fail("Plex signs in with a code at plex.tv/link, not a password", viaPhone)
        if (user.isBlank()) return fail("Type your user name", viaPhone)
        try {
            val account = if (p.kind == "subsonic") {
                val s = SubsonicSignIn(p.address).byName(user.trim(), password)
                Account("subsonic", p.address, p.info.name, s.user, s.user, s.secret)
            } else {
                val flavour = Flavour.of(p.kind)
                val s = JellyfinSignIn(p.address, core.device, flavour).byName(user.trim(), password)
                Account(flavour.kind, p.address, p.info.name, s.userId, s.userName, s.token)
            }
            signedIn(p, account)
            return ok(viaPhone)
        } catch (e: SourceException) {
            if (e.refused && ++p.failures >= MAX_LOGIN_FAILURES) {
                // Somebody guessing: stop here. The TV's own screen can start again.
                pending = null
                closePhone()
                return fail("Too many wrong tries. Start again from the TV.", viaPhone)
            }
            return fail(e.message ?: "Signing in did not work", viaPhone)
        }
    }

    /** Connect the demo library. Only when nothing is connected: one press must not replace somebody's own server. */
    private fun demo(viaPhone: Boolean): Reply {
        if (core.account() != null) return fail("A music server is already connected", viaPhone)
        val d = demoLibrary
        // The public demo has slow moments (it failed twice and then answered at once, 2026-12-17): three tries before giving up.
        var s: SubsonicSignIn.SignedIn? = null
        val until = System.currentTimeMillis() + DEMO_MS
        for (attempt in 1..DEMO_TRIES) {
            if (attempt > 1) Thread.sleep(demoRetryMs)
            try { s = SubsonicSignIn(d.address).byName(d.user, d.password); break } catch (e: IOException) {
                if ((e as? SourceException)?.refused == true || System.currentTimeMillis() > until) break
            }
        }
        if (s == null) {
            return fail("The demo library did not answer. Check that the TV is connected to the internet, or try again later.", viaPhone)
        }
        val p = Pending("subsonic", d.address, ServerInfo("Navidrome demo", "", "Navidrome"), false)
        pending = p
        signedIn(p, Account("subsonic", p.address, p.info.name, s.user, s.user, s.secret))
        return ok(viaPhone)
    }

    private fun signedIn(p: Pending, account: Account) {
        // A different Jellyfin or Emby server or user is replaced: tell the old server to forget its sign-in.
        val old = core.account()
        core.connect(account)
        if (old != null && (old.kind == "jellyfin" || old.kind == "emby") && old.token != account.token) {
            thread(isDaemon = true) { JellyfinSignIn.signOut(old.address, core.device, old.token, Flavour.of(old.kind)) }
        }
        if (pending === p) pending = null
        // The phone page gets a moment to show "done", then the door shuts.
        door?.shutIn(DOOR_AFTER_DONE_MS)
    }

    // ---------- Plex ----------

    private fun plexTvTrouble(e: IOException) =
        (e.message ?: "Could not reach plex.tv") + ". Check that the TV is connected to the internet."

    private fun plexStart(viaPhone: Boolean): Reply {
        val p = Pending("plex", "", ServerInfo("Plex", "", "Plex"), false).apply { stage = "code" }
        pending = p
        try { startPlexCode(p) } catch (e: IOException) {
            if (pending === p) pending = null
            return fail(plexTvTrouble(e), viaPhone)
        }
        return ok(viaPhone)
    }

    /** Ask plex.tv for a code, then wait for it to be typed at plex.tv/link, for as long as this sign-in is on screen. */
    private fun startPlexCode(p: Pending) {
        val link = PlexLink(core.device, plexTv)
        val pin = link.start()
        p.stage = "code"; p.choices = emptyList(); p.error = null
        p.secret = pin.id
        p.code = pin.code
        thread(isDaemon = true, name = "solidstate-plex") {
            val until = System.currentTimeMillis() + PLEX_CODE_MS
            while (pending === p && p.secret == pin.id) {
                if (System.currentTimeMillis() > until) { expire(p, pin.id); break }
                try { Thread.sleep(pollMs) } catch (e: InterruptedException) { break }
                val token = try { link.token(pin.id) } catch (e: IOException) { continue }
                if (token == null) { expire(p, pin.id); break }
                if (token.isEmpty()) continue
                if (pending !== p || p.secret != pin.id) break
                p.code = null; p.secret = null; p.stage = "working"
                try { plexFindServers(p, link, token) } catch (e: IOException) { if (pending === p) plexError(p, e.message ?: "Plex did not answer") }
                break
            }
        }
    }

    private fun plexError(p: Pending, message: String) {
        p.stage = "code"; p.code = null; p.secret = null; p.choices = emptyList(); p.error = message
    }

    /** The account is linked: find its servers that answer from here, and go on when there is only one. */
    private fun plexFindServers(p: Pending, link: PlexLink, token: String) {
        p.plexUser = link.user(token)
        val servers = link.servers(token)
        if (servers.isEmpty()) return plexError(p, "This Plex account has no Plex server. Sign in with the account that owns your server, or one it is shared with.")
        val reachable = servers.mapNotNull { s -> PlexLink.reach(s, core.device)?.let { s to it } }
        if (pending !== p) return
        if (reachable.isEmpty()) return plexError(p, "None of this account's Plex servers answered. Check that the server is on, and that the TV is on the same network.")
        p.servers = reachable
        if (reachable.size == 1) plexServer(p, reachable[0])
        else { p.choices = reachable.map { Choice(it.first.id, it.first.name) }; p.stage = "server" }
    }

    /** One server chosen: find its music libraries, and connect when there is only one. */
    private fun plexServer(p: Pending, pick: Pair<PlexLink.Server, String>) {
        val (s, base) = pick
        p.server = s
        p.address = base
        p.info = ServerInfo(s.name, s.version, "Plex")
        val libs = PlexLink.musicLibraries(base, core.device, s.token)
        if (pending !== p) return
        when (libs.size) {
            0 -> plexError(p, "${s.name} has no music library. Add one in Plex, then connect again.")
            1 -> plexConnect(p, libs[0].first)
            else -> { p.choices = libs.map { Choice(it.first, it.second) }; p.stage = "library" }
        }
    }

    private fun plexConnect(p: Pending, library: String) {
        val s = p.server ?: return
        val u = p.plexUser
        signedIn(p, Account("plex", p.address, s.name, u?.id.orEmpty(), u?.name.orEmpty(), s.token, library))
    }

    private fun plexChoose(id: String, viaPhone: Boolean): Reply {
        val p = pending?.takeIf { it.kind == "plex" } ?: return fail("Connect Plex first", viaPhone)
        when (p.stage) {
            "server" -> {
                val pick = p.servers.firstOrNull { it.first.id == id } ?: return fail("Choose one of the servers", viaPhone)
                p.choices = emptyList(); p.stage = "working"
                try { plexServer(p, pick) } catch (e: IOException) { plexError(p, e.message ?: "The Plex server did not answer") }
            }
            "library" -> {
                if (p.choices.none { it.id == id }) return fail("Choose one of the libraries", viaPhone)
                plexConnect(p, id)
            }
            else -> return fail("There is nothing to choose yet", viaPhone)
        }
        return ok(viaPhone)
    }

    // ---------- the phone door ----------

    /** Open the door for a phone (or keep the one that is open) and return it; null with no home network. */
    @Synchronized fun openPhone(): PhoneDoor? {
        door?.let { if (it.open) { it.extend(); return it } }
        val host = lanAddress() ?: return null
        return try { PhoneDoor(host, this, core.openAsset).also { door = it } } catch (e: IOException) { null }
    }

    @Synchronized fun closePhone() {
        door?.shut()
        door = null
    }

    /** The QR picture for the open door, or null when it is shut. */
    fun qr(): String? = door?.takeIf { it.open }?.let { Qr.svg(it.url + "/") }

    companion object {
        const val QUICK_CONNECT_MS = 10 * 60_000L
        /** The longest the list of found servers waits for the sweep. What it has found by then is shown. */
        const val SWEEP_MS = 6000L
        const val PLEX_CODE_MS = 15 * 60_000L
        const val MAX_LOGIN_FAILURES = 8
        const val DEMO_TRIES = 3
        /** No new try at the demo library is begun after this long. */
        const val DEMO_MS = 20_000L
        const val DOOR_AFTER_DONE_MS = 60_000L
    }
}
