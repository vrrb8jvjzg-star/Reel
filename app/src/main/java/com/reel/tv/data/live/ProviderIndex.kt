package com.reel.tv.data.live

import android.util.JsonReader
import android.util.JsonToken
import com.reel.tv.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Every channel an Xtream provider has (57,000 for some), kept only for searching: read once a day straight into a
 * small file on the TV, without holding the provider's giant answer in memory, and loaded into memory only while
 * you're searching or browsing it.
 */
object ProviderIndex {
    data class Entry(val pid: String, val sid: String, val name: String, val cat: String, val icon: String?, val epg: String?) {
        val quality: Int get() = qualityOf(name)
        val fps: Int get() = fpsOf(name)
        val label: String get() = labelOf(quality)
        /** "UHD · 50 FPS" */
        val spec: String get() = label + (if (fps > 0) " · $fps FPS" else "")
    }

    /** One channel as you'd think of it ("Sky Sports F1"), with every stream of it the provider has, best first. */
    data class Group(val key: String, val title: String, val entries: List<Entry>) {
        val labels: List<String> get() = entries.map { it.label }.distinct()
    }

    private const val MAX_AGE = 24 * 3600_000L
    private var dir: File? = null
    @Volatile private var loaded: List<Entry>? = null
    @Volatile private var upper: Array<String> = emptyArray()

    fun init(d: File) { dir = d }

    private fun file(pid: String) = File(dir, "index_$pid.tsv")

    fun isStale(pid: String): Boolean {
        val f = file(pid)
        return !f.exists() || System.currentTimeMillis() - f.lastModified() > MAX_AGE
    }

    /** Re-reads a provider's channel list into its index file. */
    suspend fun refresh(p: Playlist) = withContext(Dispatchers.IO) {
        val base = p.server
        val auth = PlaylistLoader.xtreamAuth(p)
        val client = Http.client.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
        fun open(action: String) = client.newCall(
            Request.Builder().url("$base/player_api.php?$auth&action=$action")
                .header("User-Agent", p.userAgent.ifBlank { Http.UA }).build(),
        ).execute()
        val cats = HashMap<String, String>()
        open("get_live_categories").use { r ->
            JsonReader(r.body!!.charStream()).use { j ->
                j.beginArray()
                while (j.hasNext()) {
                    var id = ""; var name = ""
                    j.beginObject()
                    while (j.hasNext()) when (j.nextName()) {
                        "category_id" -> id = j.str()
                        "category_name" -> name = j.str()
                        else -> j.skipValue()
                    }
                    j.endObject()
                    cats[id] = name.trim()
                }
                j.endArray()
            }
        }
        val tmp = File(file(p.id).path + ".tmp")
        var n = 0
        tmp.bufferedWriter().use { w ->
            open("get_live_streams").use { r ->
                JsonReader(r.body!!.charStream()).use { j ->
                    j.beginArray()
                    while (j.hasNext()) {
                        var sid = ""; var name = ""; var cat = ""; var icon = ""; var epg = ""
                        j.beginObject()
                        while (j.hasNext()) when (j.nextName()) {
                            "stream_id" -> sid = j.str()
                            "name" -> name = j.str()
                            "category_id" -> cat = j.str()
                            "stream_icon" -> icon = j.str()
                            "epg_channel_id" -> epg = j.str()
                            else -> j.skipValue()
                        }
                        j.endObject()
                        if (sid.isBlank() || name.isBlank()) continue
                        fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').trim()
                        w.append(sid).append('\t').append(clean(name)).append('\t').append(clean(cats[cat] ?: "Other"))
                            .append('\t').append(clean(icon)).append('\t').append(clean(epg)).append('\n')
                        n++
                    }
                    j.endArray()
                }
            }
        }
        if (n > 0) { tmp.renameTo(file(p.id)); loaded = null; catNames = null } else tmp.delete()
    }

    private fun JsonReader.str(): String = when (peek()) {
        JsonToken.NULL -> { nextNull(); "" }
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> { skipValue(); "" }
    }

    /** Loads every provider's index into memory (for search / browse). */
    suspend fun load(playlists: List<Playlist>): List<Entry> = withContext(Dispatchers.IO) {
        loaded?.let { return@withContext it }
        val out = ArrayList<Entry>(60_000)
        for (p in playlists.filter { it.type == PlaylistType.XTREAM }) {
            val f = file(p.id)
            if (!f.exists()) continue
            f.forEachLine { line ->
                val c = line.split('\t')
                if (c.size >= 3) out += Entry(p.id, c[0], c[1], c[2], c.getOrNull(3)?.ifBlank { null }, c.getOrNull(4)?.ifBlank { null })
            }
        }
        upper = Array(out.size) { norm(out[it].name) }
        loaded = out
        out
    }

    /** Category names in the provider's order, read straight from the saved index (without loading it all). */
    @Volatile private var catNames: List<String>? = null
    suspend fun categoryNames(playlists: List<Playlist>): List<String> = withContext(Dispatchers.IO) {
        catNames?.let { return@withContext it }
        val out = LinkedHashSet<String>()
        for (p in playlists.filter { it.type == PlaylistType.XTREAM }) {
            val f = file(p.id)
            if (!f.exists()) continue
            f.forEachLine { line ->
                val a = line.indexOf('\t'); val b = if (a < 0) -1 else line.indexOf('\t', a + 1)
                if (b > 0) { val e = line.indexOf('\t', b + 1); out += if (e < 0) line.substring(b + 1) else line.substring(b + 1, e) }
            }
        }
        out.toList().also { catNames = it }
    }

    /**
     * Your unlocked categories and their streams, for Other Categories. Kept in a small file of its own, so the app's
     * start reads a few hundred lines instead of the provider's whole list; it's rebuilt (one read of the list) only
     * when the list is refreshed or you lock or unlock a category.
     */
    suspend fun unlocked(playlists: List<Playlist>): Map<String, List<Entry>> = withContext(Dispatchers.IO) {
        val xs = playlists.filter { it.type == PlaylistType.XTREAM }
        val stamp = xs.joinToString("|") { "${it.id}:${file(it.id).lastModified()}" } + "#" + locked.sorted().joinToString("\u0001").hashCode()
        val cache = File(dir, "unlocked_cats.tsv")
        runCatching {
            if (cache.exists()) cache.bufferedReader().use { r ->
                if (r.readLine() == stamp) {
                    val out = LinkedHashMap<String, ArrayList<Entry>>()
                    r.forEachLine { line ->
                        val c = line.split('\t')
                        if (c.size >= 4) out.getOrPut(c[3]) { ArrayList() } += Entry(c[0], c[1], c[2], c[3], c.getOrNull(4)?.ifBlank { null }, c.getOrNull(5)?.ifBlank { null })
                    }
                    return@withContext out
                }
            }
        }
        // One pass over the provider's list: every category name in order, and the streams of the unlocked ones.
        val out = LinkedHashMap<String, ArrayList<Entry>>()
        val names = LinkedHashSet<String>()
        for (p in xs) {
            val f = file(p.id)
            if (!f.exists()) continue
            f.forEachLine { line ->
                val c = line.split('\t')
                if (c.size >= 3) {
                    names += c[2]
                    if (c[2] !in locked) out.getOrPut(c[2]) { ArrayList() } += Entry(p.id, c[0], c[1], c[2], c.getOrNull(3)?.ifBlank { null }, c.getOrNull(4)?.ifBlank { null })
                }
            }
        }
        catNames = names.toList()
        runCatching {
            val tmp = File(dir, "unlocked_cats.tsv.tmp")
            tmp.bufferedWriter().use { w ->
                w.write(stamp); w.newLine()
                out.values.flatten().forEach { e ->
                    w.write(listOf(e.pid, e.sid, e.name, e.cat, e.icon.orEmpty(), e.epg.orEmpty()).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }); w.newLine()
                }
            }
            tmp.renameTo(cache)
        }
        out
    }

    /** The streams in several categories at once, in one read of the saved index. */
    suspend fun entriesInAll(playlists: List<Playlist>, cats: Set<String>): Map<String, List<Entry>> = withContext(Dispatchers.IO) {
        val out = HashMap<String, ArrayList<Entry>>()
        for (p in playlists.filter { it.type == PlaylistType.XTREAM }) {
            val f = file(p.id)
            if (!f.exists()) continue
            f.forEachLine { line ->
                val c = line.split('\t')
                if (c.size >= 3 && c[2] in cats) out.getOrPut(c[2]) { ArrayList() } += Entry(p.id, c[0], c[1], c[2], c.getOrNull(3)?.ifBlank { null }, c.getOrNull(4)?.ifBlank { null })
            }
        }
        out
    }

    /** The streams in one category, read straight from the saved index. */
    suspend fun entriesIn(playlists: List<Playlist>, cat: String): List<Entry> = withContext(Dispatchers.IO) {
        val out = ArrayList<Entry>()
        for (p in playlists.filter { it.type == PlaylistType.XTREAM }) {
            val f = file(p.id)
            if (!f.exists()) continue
            f.forEachLine { line ->
                val c = line.split('\t')
                if (c.size >= 3 && c[2] == cat) out += Entry(p.id, c[0], c[1], c[2], c.getOrNull(3)?.ifBlank { null }, c.getOrNull(4)?.ifBlank { null })
            }
        }
        out
    }

    /** Frees the index (it's only needed while searching). */
    fun release() { loaded = null; upper = emptyArray() }

    /** Every provider category, locked ones included (for managing them). */
    fun allCategories(): List<Pair<String, Int>> = loaded.orEmpty().groupingBy { it.cat }.eachCount().toList().sortedBy { it.first.lowercase() }

    fun categories(): List<Pair<String, Int>> = allCategories().filter { it.first !in locked }


    /** Channels whose name holds every word you typed, grouped by channel. */
    fun search(q: String): List<Group> {
        val all = loaded ?: return emptyList()
        val words = norm(q).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val u = upper
        val hits = ArrayList<Entry>()
        for (i in all.indices) {
            val s = u.getOrNull(i) ?: continue
            if (words.all { w -> s.contains(w) } && all[i].cat !in locked) hits += all[i]
            if (hits.size > 3000) break
        }
        val qBase = baseOf(q)
        return group(hits).sortedWith(compareBy<Group>({ if (it.key == qBase) 0 else if (it.key.startsWith(qBase)) 1 else 2 }, { -it.entries.size }, { it.title }))
            .take(150)
    }

    fun inCategory(cat: String): List<Group> = group(loaded.orEmpty().filter { it.cat == cat })

    private fun group(list: List<Entry>): List<Group> =
        list.groupBy { baseOf(it.name) }.map { (k, v) ->
            Group(k, titleOf(k), v.sortedWith(compareByDescending<Entry> { it.quality }.thenByDescending { it.fps }.thenBy { it.name }))
        }

    // ---- names

    private fun norm(s: String) = s.uppercase().replace(Regex("[^A-Z0-9+]+"), " ").trim()

    private val prefix = Regex("""^\W*(?:[A-Z]{2,3}|UK|US|EU)\s*[:|\-]\s*|^\W*\|[A-Z]{2,3}\|\s*|^\W*\[[A-Z]{2,3}]\s*""")
    private val tags = Regex("""\b(UHD|4K|8K|FHD|HD|SD|HQ|LQ|HEVC|H ?265|H ?264|1080P?|720P?|2160P?|50 ?FPS|60 ?FPS|RAW|VIP|BACKUP|BKP|ALT|MULTI|ᴿᴬᵂ|ᵁᴴᴰ|ᶠᴴᴰ|ᴴᴰ)\b""")

    /** "UK: SKY SPORTS F1 UHD ᴿᴬᵂ" → "SKY SPORTS F1" (what makes two streams the same channel). */
    fun baseOf(name: String): String {
        var s = name.uppercase().replace(Regex("[ᴿᴬᵂᵁᴴᴰᶠ]+"), " ")
        s = prefix.replace(s, "")
        s = s.replace(Regex("""\(.*?\)|\[.*?]"""), " ")
        s = tags.replace(s, " ")
        return s.replace(Regex("[^A-Z0-9+&]+"), " ").trim().replace(Regex(" +"), " ")
    }

    fun titleOf(base: String): String = base.split(' ').joinToString(" ") { w ->
        if (w.length <= 3 && w.any { it.isDigit() } || w in setOf("TV", "BBC", "ITV", "TNT", "BT", "DAZN", "EPL", "UFC", "WWE", "NFL", "NBA", "MLB", "F1", "PL", "EFL", "SPFL", "UEFA", "ESPN", "HBO", "AMC", "MTV")) w
        else w.lowercase().replaceFirstChar { it.uppercase() }
    }

    fun qualityOf(name: String): Int {
        val u = name.uppercase()
        return when {
            Regex("""\b(UHD|4K|8K|2160P?)\b|ᵁᴴᴰ""").containsMatchIn(u) -> 4
            Regex("""\b(FHD|1080P?)\b|ᶠᴴᴰ""").containsMatchIn(u) -> 3
            Regex("""\b(HD|720P?)\b|ᴴᴰ""").containsMatchIn(u) -> 2
            Regex("""\bSD\b""").containsMatchIn(u) -> 1
            else -> 2
        }
    }

    /** Frame rate from the name ("50FPS", "50 FPS", "60fps"); 0 if it doesn't say. */
    fun fpsOf(name: String): Int = Regex("""(\d{2,3})\s*FPS""", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** Best first: quality, then frame rate (UHD 50 FPS > UHD; FHD 60 > 50 > 30 > 25 FPS…). */
    fun rank(name: String) = qualityOf(name) * 1000 + fpsOf(name)

    // ---- categories you've locked out (left out of search and browse)

    @Volatile var locked: Set<String> = emptySet()

    fun labelOf(q: Int) = when (q) { 4 -> "UHD"; 3 -> "FHD"; 2 -> "HD"; else -> "SD" }
}
