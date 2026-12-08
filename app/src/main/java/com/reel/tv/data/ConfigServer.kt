package com.reel.tv.data

import android.os.Handler
import android.os.Looper
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.Playlist
import com.reel.tv.data.live.PlaylistType
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Tiny web page on your home network so you can paste API keys and addon URLs from your phone
 * instead of typing them with the Fire TV remote. Only runs while the app is open.
 */
object ConfigServer {
    const val PORT = 8642
    @Volatile private var server: ServerSocket? = null
    private val main = Handler(Looper.getMainLooper())

    fun url(): String? = address()?.let { "http://$it:$PORT" }

    @Synchronized
    fun start() {
        if (server != null) return
        val ss = runCatching { ServerSocket(PORT) }.getOrNull() ?: return
        server = ss
        thread(isDaemon = true, name = "reel-config") {
            while (!ss.isClosed) {
                val socket = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(socket) } }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun address(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun readLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("UTF-8")
    }

    private fun handle(socket: Socket) = socket.use { s ->
        s.soTimeout = 10_000
        val input = BufferedInputStream(s.getInputStream())
        val requestLine = readLine(input)
        val parts = requestLine.split(" ")
        if (parts.size < 2) return@use
        val method = parts[0]
        val path = parts[1]
        var length = 0
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            if (line.lowercase().startsWith("content-length:")) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val body = if (length > 0) {
            val buf = ByteArray(minOf(length, 64_000))
            var read = 0
            while (read < buf.size) {
                val n = input.read(buf, read, buf.size - read)
                if (n <= 0) break
                read += n
            }
            String(buf, 0, read, Charsets.UTF_8)
        } else ""

        val html = if (method == "GET" && path.startsWith("/remove?id=")) {
            val id = URLDecoder.decode(path.substringAfter("id="), "UTF-8")
            main.post { LiveStore.removePlaylist(id) }
            page("<p class='ok'>Playlist removed.</p>" + formHtml(removedId = id))
        } else if (method == "POST" && path.startsWith("/save")) {
            val form = body.split("&").mapNotNull {
                val kv = it.split("=", limit = 2)
                if (kv.size == 2) URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv[1], "UTF-8") else null
            }.toMap()
            // Prefs writes go through the main thread so Compose sees a consistent state.
            main.post {
                form["debrid"]?.let { d -> runCatching { Prefs.debridProvider = DebridProvider.valueOf(d) } }
                form["pm_key"]?.takeIf { it.isNotBlank() }?.let { Prefs.premiumizeKey = it }
                form["rd_key"]?.takeIf { it.isNotBlank() }?.let { Prefs.realDebridKey = it }
                form["tb_key"]?.takeIf { it.isNotBlank() }?.let { Prefs.torboxKey = it }
                form["trakt_id"]?.takeIf { it.isNotBlank() }?.let { Prefs.traktClientId = it }
                form["trakt_secret"]?.takeIf { it.isNotBlank() }?.let { Prefs.traktClientSecret = it }
                form["tmdb_key"]?.takeIf { it.isNotBlank() }?.let { Prefs.tmdbKey = it }
                form["addons"]?.let { Prefs.addons = it }
                form["epg_extra"]?.let { text ->
                    val wanted = text.lines().map { it.trim() }.filter { it.isNotBlank() }
                    LiveStore.epgExtra.value.filterNot { it in wanted }.forEach { LiveStore.removeEpgSource(it) }
                    wanted.forEach { LiveStore.addEpgSource(it) }
                }
                val plUrl = form["pl_url"]?.trim().orEmpty()
                if (plUrl.isNotBlank()) {
                    LiveStore.addPlaylist(
                        Playlist(
                            id = "",
                            name = form["pl_name"]?.trim()?.ifBlank { null } ?: "IPTV",
                            type = if (form["pl_type"] == "m3u") PlaylistType.M3U else PlaylistType.XTREAM,
                            url = plUrl,
                            username = form["pl_user"]?.trim().orEmpty(),
                            password = form["pl_pass"]?.trim().orEmpty(),
                            epgUrl = form["pl_epg"]?.trim().orEmpty(),
                            userAgent = form["pl_ua"]?.trim().orEmpty(),
                        )
                    )
                }
            }
            val added = if (!form["pl_url"].isNullOrBlank()) " Your playlist is loading on the TV." else ""
            page("<p class='ok'>Saved. Your TV has the new settings.$added</p>" + formHtml(addonsOverride = form["addons"]))
        } else page(formHtml())

        val bytes = html.toByteArray(Charsets.UTF_8)
        val out = s.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()
        )
        out.write(bytes)
        out.flush()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun formHtml(addonsOverride: String? = null, removedId: String? = null): String {
        val pmSet = Prefs.premiumizeKey.isNotBlank()
        val tmdbSet = Prefs.tmdbKey.isNotBlank()
        val existing = LiveStore.playlists.value.filter { it.id != removedId }.joinToString("") {
            "<li>${esc(it.name)} <span>(${it.type.label})</span> <a href='/remove?id=${it.id}'>Remove</a></li>"
        }.let { if (it.isBlank()) "<p class='muted'>No playlists yet.</p>" else "<ul>$it</ul>" }
        return """
        <form method="post" action="/save">
          <label>Debrid service</label>
          <select name="debrid">${DebridProvider.values().joinToString("") { "<option value='${it.name}'${if (it == Prefs.debridProvider) " selected" else ""}>${it.label}</option>" }}</select>
          <label>Premiumize API key ${if (pmSet) "<span>(saved, leave blank to keep)</span>" else ""}</label>
          <input name="pm_key" autocomplete="off" placeholder="From premiumize.me/account">
          <label>Real-Debrid API token ${if (Prefs.realDebridKey.isNotBlank()) "<span>(saved, leave blank to keep)</span>" else ""}</label>
          <input name="rd_key" autocomplete="off" placeholder="From real-debrid.com/apitoken">
          <label>TorBox API key ${if (Prefs.torboxKey.isNotBlank()) "<span>(saved, leave blank to keep)</span>" else ""}</label>
          <input name="tb_key" autocomplete="off" placeholder="From torbox.app/settings">
          <h2>Trakt</h2>
          <p class='muted'>Create a free API app at trakt.tv/oauth/applications with redirect URI <b>urn:ietf:wg:oauth:2.0:oob</b>, paste its details here, then press Connect Trakt in the TV's Settings.</p>
          <label>Trakt Client ID ${if (Prefs.traktClientId.isNotBlank()) "<span>(saved)</span>" else ""}</label>
          <input name="trakt_id" autocomplete="off">
          <label>Trakt Client Secret ${if (Prefs.traktClientSecret.isNotBlank()) "<span>(saved)</span>" else ""}</label>
          <input name="trakt_secret" autocomplete="off">
          <h2>Films &amp; shows</h2>
          <label>TMDB API key or read access token ${if (tmdbSet) "<span>(saved, leave blank to keep)</span>" else ""}</label>
          <input name="tmdb_key" autocomplete="off" placeholder="From themoviedb.org/settings/api">
          <label>Extra addons (optional, one per line; Torrentio, MediaFusion, Meteor and StremThru are already built in)</label>
          <textarea name="addons" rows="5" placeholder="Stremio addon …/manifest.json, or a DebridStream scraper list such as …/LightningFast.json">${esc(addonsOverride ?: Prefs.addons)}</textarea>
          <h2>Live TV (IPTV)</h2>
          $existing
          <label>Add a playlist</label>
          <select name="pl_type"><option value="xtream">Xtream Codes login</option><option value="m3u">M3U playlist link</option></select>
          <label>Name</label>
          <input name="pl_name" placeholder="My IPTV">
          <label>Server URL (Xtream) or M3U link</label>
          <input name="pl_url" autocomplete="off" placeholder="http://provider.example:8080">
          <label>Username <span>(Xtream only)</span></label>
          <input name="pl_user" autocomplete="off">
          <label>Password <span>(Xtream only)</span></label>
          <input name="pl_pass" autocomplete="off">
          <label>Guide (EPG) URL <span>(optional, Xtream provides one automatically)</span></label>
          <input name="pl_epg" autocomplete="off">
          <label>User agent <span>(optional, only if your provider asks for one)</span></label>
          <input name="pl_ua" autocomplete="off">
          <label>Extra EPG / TV guide URLs <span>(one per line, XMLTV .xml or .xml.gz, used for every playlist)</span></label>
          <textarea name="epg_extra" rows="3">${esc(LiveStore.epgExtra.value.joinToString("\n"))}</textarea>
          <button type="submit">Save to TV</button>
        </form>
        """.trimIndent()
    }

    private fun page(content: String) = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>DebridReel setup</title><style>
        body{font-family:system-ui,sans-serif;background:#0e0e12;color:#eee;max-width:560px;margin:0 auto;padding:20px}
        h1{font-size:22px} label{display:block;margin:18px 0 6px;font-weight:600} label span{font-weight:400;color:#9a9}
        input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:8px;border:1px solid #444;background:#1b1b22;color:#fff;font-size:15px}
        button{margin-top:22px;width:100%;padding:14px;border:0;border-radius:8px;background:#e50914;color:#fff;font-size:17px;font-weight:700}
        .ok{background:#143d1e;padding:12px;border-radius:8px}
        h2{font-size:18px;margin-top:34px;border-top:1px solid #333;padding-top:20px}
        select{width:100%;padding:12px;border-radius:8px;background:#1b1b22;color:#fff;border:1px solid #444;font-size:15px}
        ul{padding-left:18px} li{margin:6px 0} a{color:#e50914} .muted,span{color:#9a9}
        </style></head><body><h1>DebridReel setup</h1>$content</body></html>
    """.trimIndent()
}
