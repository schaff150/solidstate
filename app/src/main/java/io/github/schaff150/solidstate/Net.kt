package io.github.schaff150.solidstate

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import fi.iki.elonen.NanoHTTPD
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

/** Turning what someone typed ("192.168.1.10", "music.lan:8096", "https://...") into addresses to try. */
object Address {
    const val JELLYFIN_PORT = 8096
    const val NAVIDROME_PORT = 4533

    /** Where Subsonic servers usually listen: Navidrome, Gonic, then Airsonic and Subsonic itself. */
    val SUBSONIC_PORTS = listOf(NAVIDROME_PORT, 4747, 4040)

    /**
     * With no port typed, Jellyfin's and Navidrome's usual ports are tried before the plain web ones.
     * Plex is not found this way: it is connected through plex.tv instead.
     */
    fun candidates(typed: String): List<String> {
        val s = typed.trim().trimEnd('/')
        if (s.isEmpty() || s.any { it.isWhitespace() }) return emptyList()
        val scheme = when {
            s.startsWith("http://", ignoreCase = true) -> "http"
            s.startsWith("https://", ignoreCase = true) -> "https"
            else -> null
        }
        val rest = if (scheme != null) s.substringAfter("://") else s
        if (rest.isEmpty() || rest.startsWith("/")) return emptyList()
        val host = rest.substringBefore('/')
        val path = rest.removePrefix(host)
        val hasPort = Regex(":\\d{1,5}$").containsMatchIn(host)
        return when {
            scheme == "https" || (scheme != null && hasPort) -> listOf("$scheme://$host$path")
            scheme == "http" -> listOf("http://$host$path", "http://$host:$JELLYFIN_PORT$path", "http://$host:$NAVIDROME_PORT$path")
            hasPort -> listOf("http://$host$path", "https://$host$path")
            else -> listOf("http://$host:$JELLYFIN_PORT$path", "http://$host:$NAVIDROME_PORT$path", "https://$host$path", "http://$host$path")
        }
    }
}

object Net {
    /** This device's address on the home network (Wi-Fi or cable), or null when it has none. */
    fun lanAddress(): String? {
        System.getenv("SOLIDSTATE_DEV_LAN")?.takeIf { it.isNotBlank() }?.let { return it }
        val found = ArrayList<Pair<String, String>>()
        try {
            for (nic in NetworkInterface.getNetworkInterfaces()) {
                if (!nic.isUp || nic.isLoopback || nic.isVirtual) continue
                if (INNER_NETWORKS.any { nic.name.startsWith(it) }) continue     // containers and VMs on a dev machine
                for (a in nic.inetAddresses) if (a is Inet4Address && a.isSiteLocalAddress) found.add(nic.name to a.hostAddress!!)
            }
        } catch (e: Exception) {
            return null
        }
        return (found.firstOrNull { it.first.startsWith("eth") || it.first.startsWith("wlan") || it.first.startsWith("en") } ?: found.firstOrNull())?.second
    }

    private val INNER_NETWORKS = listOf("docker", "br-", "veth", "virbr", "tun", "tailscale")

    class Found(val name: String, val id: String, val addresses: List<String>)

    /**
     * Ask the home network for Jellyfin and Emby servers: one broadcast packet for each, answers
     * collected for a moment. Each answer gives the address the server calls its own and the address
     * the answer came from. Both answer alike, so which one it is gets asked of the server itself.
     */
    fun findServers(waitMs: Int = 1500): List<Found> {
        val out = LinkedHashMap<String, Found>()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 300
                for (who in listOf("who is JellyfinServer?", "who is EmbyServer?")) {
                    val ask = who.toByteArray()
                    socket.send(DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), 7359))
                }
                val until = System.currentTimeMillis() + waitMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < until) {
                    val p = DatagramPacket(buf, buf.size)
                    try { socket.receive(p) } catch (e: SocketTimeoutException) { continue }
                    val j = try { JSONObject(String(p.data, 0, p.length, Charsets.UTF_8)) } catch (e: JSONException) { continue }
                    val from = "http://" + p.address.hostAddress + ":" + Address.JELLYFIN_PORT
                    val own = j.optString("Address").trim().trimEnd('/')
                    val id = j.optString("Id").ifEmpty { from }
                    out[id] = Found(j.optString("Name").ifBlank { "Music server" }, id, listOf(own, from).filter { it.startsWith("http") }.distinct())
                }
            }
        } catch (e: IOException) {
            // No network, or broadcasts not allowed here: the address can still be typed.
        } catch (e: SecurityException) {
        }
        return out.values.toList()
    }

    /**
     * The addresses of this device's home network: the 254 that share its first three numbers.
     * None when it has no address, or one that is not a home-network address: nothing outside is swept.
     */
    fun neighbours(lan: String?): List<String> {
        val own = lan?.trim() ?: return emptyList()
        val parts = own.split('.')
        if (parts.size != 4 || parts.any { p -> p.toIntOrNull()?.let { it in 0..255 } != true }) return emptyList()
        if (!InetAddress.getByName(own).isSiteLocalAddress) return emptyList()
        val head = parts.take(3).joinToString(".")
        return (1..254).map { "$head.$it" }
    }

    /**
     * Which of these addresses have something listening on this port. All are tried at once and
     * given a moment to answer, so a whole home network takes no longer than one address.
     */
    fun listening(hosts: List<String>, port: Int, waitMs: Int = 500): List<String> {
        if (hosts.isEmpty()) return emptyList()
        val open = ArrayList<String>()
        val channels = ArrayList<SocketChannel>()
        try {
            Selector.open().use { selector ->
                var waiting = 0
                for (host in hosts) {
                    try {
                        val ch = SocketChannel.open().also { channels.add(it) }
                        ch.configureBlocking(false)
                        if (ch.connect(InetSocketAddress(InetAddress.getByName(host), port))) open.add(host)
                        else { ch.register(selector, SelectionKey.OP_CONNECT, host); waiting++ }
                    } catch (e: IOException) {
                        // No way there from here: not listening.
                    }
                }
                val until = System.currentTimeMillis() + waitMs
                while (waiting > 0) {
                    val left = until - System.currentTimeMillis()
                    if (left <= 0) break
                    selector.select(left)
                    val keys = selector.selectedKeys().iterator()
                    while (keys.hasNext()) {
                        val key = keys.next(); keys.remove()
                        val up = try { (key.channel() as SocketChannel).finishConnect() } catch (e: IOException) { false }
                        if (up) open.add(key.attachment() as String)
                        key.cancel(); waiting--
                    }
                }
            }
        } catch (e: IOException) {
        } catch (e: SecurityException) {
        } finally {
            for (ch in channels) try { ch.close() } catch (e: IOException) {}
        }
        return open
    }
}

/** Where the privacy policy is. Settings > About shows this address as text and as a QR code for a phone. */
const val PRIVACY_POLICY = "https://github.com/schaff150/solidstate/blob/main/PRIVACY.md"

/** A QR code as a small SVG picture, drawn by the TV itself. */
object Qr {
    fun svg(text: String): String {
        val m = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        )
        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${m.width} ${m.height}\" shape-rendering=\"crispEdges\">")
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#fff\"/><path fill=\"#000\" d=\"")
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) sb.append("M").append(x).append(' ').append(y).append("h1v1h-1z")
        sb.append("\"/></svg>")
        return sb.toString()
    }
}

/** Small helpers shared by the in-app service and the phone door. */
object Http {
    /** The JSON a page posted, or an empty object. */
    fun body(session: NanoHTTPD.IHTTPSession): JSONObject {
        if (session.method != NanoHTTPD.Method.POST) return JSONObject()
        val files = HashMap<String, String>()
        try { session.parseBody(files) } catch (e: Exception) { return JSONObject() }
        val text = files["postData"] ?: return JSONObject()
        return try { JSONObject(text) } catch (e: JSONException) { JSONObject() }
    }

    fun status(code: Int, text: String) = object : NanoHTTPD.Response.IStatus {
        override fun getDescription() = "$code $text"
        override fun getRequestStatus() = code
    }

    fun json(code: Int, body: JSONObject): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(status(code, if (code == 200) "OK" else "Error"), "application/json", body.toString())
            .apply { addHeader("Cache-Control", "no-store") }

    fun mime(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json" -> "application/json"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "woff2" -> "font/woff2"
        "txt" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}
