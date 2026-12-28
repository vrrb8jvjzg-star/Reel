package com.reel.tv.data.live

import android.util.Xml
import com.reel.tv.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * TV guide from XMLTV (Xtream's xmltv.php, the playlist's url-tvg, or a URL you set).
 * Streams the file so even huge guides don't blow the Fire TV's memory, keeps a window of
 * [-catch-up .. +36h], and caches it to disk so the guide is instant on the next launch.
 */
object Epg {
    private const val KEEP_BEFORE_MS = 7 * 24 * 3600_000L
    private const val KEEP_AFTER_MS = 36 * 3600_000L
    private const val FILE_VERSION = 2

    @Volatile private var data: Map<String, List<Programme>> = emptyMap()
    val version = MutableStateFlow(0)
    val status = MutableStateFlow<String?>(null)
    var updatedAt = 0L
        private set
    private var file: File? = null

    fun init(dir: File) {
        file = File(dir, "epg.bin")
        catalogueFile = File(dir, "epg_channels.json")
        runCatching { loadFromDisk() }
        runCatching { loadCatalogue() }
    }

    /** Adds (or replaces) programmes for some channels, e.g. from the Xtream guide, and saves. */
    fun merge(add: Map<String, List<Programme>>) {
        if (add.isEmpty()) return
        val m = HashMap(data)
        add.forEach { (k, v) -> m[k] = v.sortedBy { it.start }.distinctBy { it.start } }
        data = m
        updatedAt = System.currentTimeMillis()
        runCatching { saveToDisk() }
        version.value++
    }

    /**
     * Programmes for a channel, moved by the guide time settings as they're read: Settings › Live TV › TV Guide
     * Times (every channel) plus the channel's own shift. Applied here, so a change takes effect on every channel
     * at once, whatever guide the listings came from and without fetching them again.
     */
    fun programmes(ch: Channel): List<Programme> {
        val list = data[ch.key].orEmpty()
        val off = ch.epgOffsetMin + com.reel.tv.data.Prefs.liveGuideShift
        if (off == 0) return list
        val d = off * 60_000L
        return list.map { it.copy(start = it.start + d, stop = it.stop + d) }
    }

    // ---- every channel each guide lists, so you can pick one by hand

    data class GuideChannel(val id: String, val name: String)

    private var catalogueFile: File? = null
    @Volatile private var catalogue: Map<String, List<GuideChannel>> = emptyMap()

    fun guideChannels(source: String): List<GuideChannel> = catalogue[source].orEmpty()

    private fun loadCatalogue() {
        val o = org.json.JSONObject(catalogueFile?.readText() ?: return)
        catalogue = o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k)
            (0 until a.length()).map { i -> a.getJSONArray(i).let { GuideChannel(it.getString(0), it.getString(1)) } }
        }
    }

    private fun saveCatalogue() {
        val o = org.json.JSONObject()
        catalogue.forEach { (k, v) -> o.put(k, org.json.JSONArray(v.map { org.json.JSONArray().put(it.id).put(it.name) })) }
        catalogueFile?.writeText(o.toString())
    }

    fun now(ch: Channel, t: Long = System.currentTimeMillis()): Programme? =
        programmes(ch).firstOrNull { it.isLive(t) }

    fun next(ch: Channel, t: Long = System.currentTimeMillis()): Programme? =
        programmes(ch).firstOrNull { it.start >= t }

    fun between(ch: Channel, from: Long, to: Long): List<Programme> =
        programmes(ch).filter { it.stop > from && it.start < to }

    private fun norm(s: String) = s.lowercase().replace(Regex("""\b(hd|fhd|uhd|4k|sd|\+1)\b|[^a-z0-9]"""), "")

    /** [sources]: playlistId -> (guide URL, headers). */
    suspend fun refresh(channels: List<Channel>, sources: Map<String, Pair<String, Map<String, String>>>) =
        withContext(Dispatchers.IO) {
            if (sources.isEmpty()) return@withContext
            status.value = "Updating TV guide…"
            val result = HashMap<String, ArrayList<Programme>>()
            val errors = mutableListOf<String>()
            val cat = HashMap(catalogue)
            for ((pid, src) in sources) {
                // "*<url>" = an extra guide that applies to every playlist's channels.
                // A channel you pinned to one guide is only matched against that guide.
                val chans = channels.filter { c ->
                    c.epgSource?.let { it == pid } ?: (pid.startsWith("*") || c.playlistId == pid)
                }
                val listed = ArrayList<GuideChannel>()
                runCatching { parse(src.first, src.second, chans, result, listed) }
                    .onSuccess { cat[pid] = listed.distinctBy { it.id }.sortedBy { it.name.lowercase() } }
                    .onFailure { errors += (it.message ?: "guide failed") }
            }
            catalogue = cat.filterKeys { it in sources.keys }
            runCatching { saveCatalogue() }
            if (result.isNotEmpty()) {
                result.forEach { (k, list) ->
                    list.sortBy { it.start }
                    // Two guides can list the same programme: keep one per start time.
                    if (list.size > 1) result[k] = ArrayList(list.distinctBy { it.start })
                }
                data = result
                updatedAt = System.currentTimeMillis()
                runCatching { saveToDisk() }
                version.value++
            }
            status.value = if (errors.isNotEmpty() && result.isEmpty()) "Guide: ${errors.first()}" else null
        }

    private fun parse(
        url: String,
        headers: Map<String, String>,
        chans: List<Channel>,
        out: HashMap<String, ArrayList<Programme>>,
        listed: MutableList<GuideChannel>,
    ) {
        val idMap = HashMap<String, List<Channel>>()
        chans.filter { it.epgId != null }.groupBy { it.epgId!!.lowercase() }.forEach { (k, v) -> idMap[k] = v }
        val unmatchedByName = chans.filter { it.epgId == null || it.epgId.lowercase() !in idMap }
            .groupBy { norm(it.name) }

        val now = System.currentTimeMillis()
        val from = now - KEEP_BEFORE_MS
        val to = now + KEEP_AFTER_MS

        val client = Http.client.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(url).header("User-Agent", headers["User-Agent"] ?: Http.UA).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("guide HTTP ${r.code}")
            val body = r.body ?: return
            val input = maybeGunzip(BufferedInputStream(body.byteStream(), 64 * 1024))
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, null)

            var curChannelId: String? = null
            var curRawId: String? = null
            var namedThis = false
            var targets: List<Channel>? = null
            var start = 0L
            var stop = 0L
            var title = ""
            var desc = ""

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    if (com.reel.tv.data.PlayFirst.on) com.reel.tv.data.PlayFirst.hold()
                    when (p.name) {
                        "channel" -> {
                            curRawId = p.getAttributeValue(null, "id")
                            curChannelId = curRawId?.lowercase()
                            namedThis = false
                        }
                        "display-name" -> {
                            val id = curChannelId
                            val name = runCatching { p.nextText() }.getOrDefault("")
                            if (!namedThis && curRawId != null) { listed += GuideChannel(curRawId!!, name.trim()); namedThis = true }
                            if (id != null && id !in idMap) unmatchedByName[norm(name)]?.let { idMap[id] = it }
                        }
                        "programme" -> {
                            val id = p.getAttributeValue(null, "channel")?.lowercase()
                            val s = parseTime(p.getAttributeValue(null, "start"))
                            val e = parseTime(p.getAttributeValue(null, "stop"))
                            targets = if (id != null && s != null && e != null && e > from && s < to) idMap[id] else null
                            start = s ?: 0L; stop = e ?: 0L; title = ""; desc = ""
                        }
                        "title" -> if (targets != null && title.isEmpty()) title = runCatching { p.nextText() }.getOrDefault("")
                        "desc" -> if (targets != null && desc.isEmpty()) desc = runCatching { p.nextText() }.getOrDefault("").take(400)
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "channel" -> curChannelId = null
                        "programme" -> {
                            targets?.forEach { ch ->
                                out.getOrPut(ch.key) { ArrayList() } += Programme(start, stop, title.trim(), desc.trim())
                            }
                            targets = null
                        }
                    }
                }
                ev = p.next()
            }
        }
    }

    private fun maybeGunzip(input: BufferedInputStream): InputStream {
        input.mark(4)
        val b1 = input.read()
        val b2 = input.read()
        input.reset()
        return if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(input, 64 * 1024) else input
    }

    /** "20261208093000 +0000" (offset optional). */
    fun parseTime(raw: String?): Long? {
        val s = raw?.trim() ?: return null
        if (s.length < 12) return null
        return runCatching {
            val y = s.substring(0, 4).toInt()
            val mo = s.substring(4, 6).toInt()
            val d = s.substring(6, 8).toInt()
            val h = s.substring(8, 10).toInt()
            val mi = s.substring(10, 12).toInt()
            val se = if (s.length >= 14 && s[12].isDigit()) s.substring(12, 14).toInt() else 0
            val tzPart = s.substringAfter(' ', "").trim()
            val offset = if (tzPart.length >= 5 && (tzPart[0] == '+' || tzPart[0] == '-')) {
                val sign = if (tzPart[0] == '-') -1 else 1
                ZoneOffset.ofHoursMinutes(sign * tzPart.substring(1, 3).toInt(), sign * tzPart.substring(3, 5).toInt())
            } else ZoneOffset.UTC
            LocalDateTime.of(y, mo, d, h, mi, se).toEpochSecond(offset) * 1000
        }.getOrNull()
    }

    // ------------------------------------------------------------------ disk cache

    private fun saveToDisk() {
        val f = file ?: return
        val tmp = File(f.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 256 * 1024)).use { out ->
            out.writeInt(FILE_VERSION)
            out.writeLong(updatedAt)
            out.writeInt(data.size)
            data.forEach { (key, list) ->
                out.writeUTF(key)
                out.writeInt(list.size)
                list.forEach { pr ->
                    out.writeLong(pr.start); out.writeLong(pr.stop)
                    out.writeUTF(pr.title.take(300)); out.writeUTF(pr.desc.take(400))
                }
            }
        }
        tmp.renameTo(f)
    }

    private fun loadFromDisk() {
        val f = file ?: return
        if (!f.exists()) return
        val cutoff = System.currentTimeMillis() - KEEP_BEFORE_MS
        DataInputStream(BufferedInputStream(FileInputStream(f), 256 * 1024)).use { input ->
            if (input.readInt() != FILE_VERSION) return
            val at = input.readLong()
            val n = input.readInt()
            val map = HashMap<String, List<Programme>>(n * 2)
            repeat(n) {
                val key = input.readUTF()
                val count = input.readInt()
                val list = ArrayList<Programme>(count)
                repeat(count) {
                    val pr = Programme(input.readLong(), input.readLong(), input.readUTF(), input.readUTF())
                    if (pr.stop > cutoff) list += pr
                }
                map[key] = list
            }
            data = map
            updatedAt = at
            version.value++
        }
    }
}
