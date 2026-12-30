package com.reel.tv.data.live

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.reel.tv.data.Prefs
import com.reel.tv.data.objects
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Playlists, channels, favourites and recently watched for Live TV. */
object LiveStore {
    const val GROUP_FAVOURITES = "★ Favourites"
    const val GROUP_RECENT = "Recently watched"
    const val GROUP_ALL = "All channels"

    private const val CHANNELS_MAX_AGE = 24 * 3600_000L
    private const val EPG_MAX_AGE = 4 * 3600_000L

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var sp: SharedPreferences
    private lateinit var channelsFile: File

    val playlists = MutableStateFlow<List<Playlist>>(emptyList())
    /** What you see: the provider's channels with your edits applied and hidden ones removed. */
    val channels = MutableStateFlow<List<Channel>>(emptyList())
    /** Exactly what the playlists sent. */
    private var raw: List<Channel> = emptyList()

    val edits = MutableStateFlow<Map<String, ChannelEdit>>(emptyMap())
    val customGroups = MutableStateFlow<List<CustomGroup>>(emptyList())
    val hiddenGroups = MutableStateFlow<Set<String>>(emptySet())
    val favourites = MutableStateFlow<Set<String>>(emptySet())
    val recents = MutableStateFlow<List<String>>(emptyList())
    /** Your channels (Xtream): one entry per channel, with its streams behind it. */
    val myChannels = MutableStateFlow<List<MyChannel>>(emptyList())
    val status = MutableStateFlow<String?>(null)

    /** Set by the full-screen player when you press ☰ / Guide; the main screen opens the TV Guide for that group. */
    val guideRequest = MutableStateFlow<String?>(null)

    private val epgUrls = HashMap<String, String>()
    private val serverTz = HashMap<String, String>()
    /** The provider's own time zone (from its server info), for reading its guide times. */
    fun serverTzFor(playlistId: String): String? = serverTz[playlistId]
    private var channelsUpdatedAt = 0L
    private var refreshJob: Job? = null

    private var appCtx: Context? = null

    /** The channel last previewed (on Live TV or in the guide), so the other screen carries on with it. */
    val lastPreview = MutableStateFlow<String?>(null)

    /** Fetches every channel's logo ahead (into the image cache), so the guide and list don't fill in as you scroll. */
    private fun warmLogos() {
        val c = appCtx ?: return
        val loader = coil.Coil.imageLoader(c)
        channels.value.mapNotNull { it.logo }.distinct().forEach { url ->
            loader.enqueue(coil.request.ImageRequest.Builder(c).data(url).size(256, 144).build())
        }
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        sp = ctx.getSharedPreferences("reel_live", Context.MODE_PRIVATE)
        channelsFile = File(ctx.filesDir, "channels.json")
        playlists.value = runCatching {
            JSONArray(sp.getString("playlists", "[]") ?: "[]").objects().map { Playlist.fromJson(it) }
        }.getOrDefault(emptyList())
        favourites.value = sp.getStringSet("favourites", emptySet())?.toSet() ?: emptySet()
        recents.value = sp.getString("recents", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        epgExtra.value = sp.getString("epg_extra", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        runCatching {
            val o = JSONObject(sp.getString("edits", "{}") ?: "{}")
            edits.value = o.keys().asSequence().associateWith { ChannelEdit.fromJson(o.getJSONObject(it)) }
        }
        customGroups.value = runCatching {
            JSONArray(sp.getString("custom_groups", "[]") ?: "[]").objects().map { CustomGroup.fromJson(it) }
        }.getOrDefault(emptyList())
        hiddenGroups.value = sp.getStringSet("hidden_groups", emptySet())?.toSet() ?: emptySet()
        catOrder = sp.getString("cat_order", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        com.reel.tv.data.live.ProviderIndex.locked = sp.getStringSet("locked_cats", emptySet())?.toSet() ?: emptySet()
        // Your channels live in their own file (they can be big; settings storage choked on them).
        ProviderIndex.init(ctx.filesDir)
        mineFile = File(ctx.filesDir, "my_channels.json")
        myChannels.value = runCatching {
            val txt = if (mineFile.exists()) mineFile.readText() else sp.getString("my_channels", "[]") ?: "[]"
            JSONArray(txt).objects().map { MyChannel.fromJson(it) }
        }.getOrDefault(emptyList())
        if (sp.contains("my_channels")) { saveMineFile(); sp.edit().remove("my_channels").apply() }
        // Your provider's guide is an hour out on every channel: one setting for all channels (set to an hour
        // earlier, which you confirmed by hand on every channel), with the per-channel shifts cleared.
        // Saved listings had the old shifts baked in: fetch them again, exactly as sent.
        if (!sp.getBoolean("guide_shift_read_time", false)) { guideNeedsReload = true; sp.edit().putBoolean("guide_shift_read_time", true).apply() }
        if (!sp.getBoolean("guide_shift_all", false)) {
            guideNeedsReload = true
            if (myChannels.value.any { it.guideShift != 0 }) {
                myChannels.value = myChannels.value.map { it.copy(guideShift = 0) }
                saveMineFile()
            }
            if (myChannels.value.isNotEmpty()) com.reel.tv.data.Prefs.liveGuideShift = -60
            sp.edit().putBoolean("guide_shift_all", true).apply()
        }
        followCategories(save = false) // categories you'd already re-ordered take effect straight away
        runCatching {
            val o = JSONObject(sp.getString("meta", "{}") ?: "{}")
            o.optJSONObject("epg")?.let { e -> e.keys().forEach { epgUrls[it] = e.getString(it) } }
            o.optJSONObject("tz")?.let { e -> e.keys().forEach { serverTz[it] = e.getString(it) } }
        }
        filesDir = ctx.filesDir
    }

    private var filesDir: java.io.File? = null
    fun filesDirOrNull(): java.io.File? = filesDir
    private var loadJob: kotlinx.coroutines.Job? = null

    /**
     * Loads channels, the TV guide, logos and the IPTV film/series catalogue, and refreshes them if they're old.
     * These can be very large, so it only happens when something actually needs Live TV (the Live TV tab, the guide,
     * the channel player, or looking for IPTV copies of a film), never just from opening the app.
     */
    @Synchronized
    fun ensureLoaded(): kotlinx.coroutines.Job = loadJob ?: scope.launch {
        val dir = filesDir ?: return@launch
        // Each part on its own: one failing must never leave Live TV empty.
        // Your channels first, so Live TV and its preview can start; the guide, logos and films follow.
        runCatching {
            val o = JSONObject(channelsFile.readText())
            channelsUpdatedAt = o.optLong("at")
            raw = o.getJSONArray("channels").objects().map { Channel.fromJson(it) }
        }
        runCatching { migrateToMyChannels() }
        publish()
        withContext(Dispatchers.Main) { runCatching { warmLogos() } }
        runCatching { Epg.init(dir) }
        runCatching { Logos.init(dir) }
        runCatching { loadProviderCats() }
        // The provider's film list isn't used: free the space it took, if it's still there.
        runCatching { java.io.File(dir, "vod.json").delete() }
        com.reel.tv.data.PlayFirst.wait()
        refreshIfStale()
        // While the app's open, the guide quietly tops itself up every few hours (from disk in between).
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(30 * 60_000L)
                if (playlists.value.isNotEmpty() && System.currentTimeMillis() - Epg.updatedAt > EPG_MAX_AGE) runCatching { refreshGuideNow() }
            }
        }
    }.also { loadJob = it }

    private fun saveMeta() {
        val o = JSONObject()
            .put("epg", JSONObject(epgUrls as Map<*, *>))
            .put("tz", JSONObject(serverTz as Map<*, *>))
        sp.edit().putString("meta", o.toString()).apply()
    }

    // ------------------------------------------------------------------ playlists

    fun addPlaylist(p: Playlist) {
        val withId = if (p.id.isBlank()) p.copy(id = UUID.randomUUID().toString().take(8)) else p
        playlists.value = playlists.value.filterNot { it.id == withId.id } + withId
        sp.edit().putString("playlists", JSONArray(playlists.value.map { it.toJson() }).toString()).apply()
        refresh()
    }

    fun removePlaylist(id: String) {
        playlists.value = playlists.value.filterNot { it.id == id }
        sp.edit().putString("playlists", JSONArray(playlists.value.map { it.toJson() }).toString()).apply()
        raw = raw.filterNot { it.playlistId == id }
        publish()
        saveChannels()
    }

    fun playlistFor(ch: Channel): Playlist? = playlists.value.firstOrNull { it.id == ch.playlistId }

    fun headersFor(ch: Channel): Map<String, String> = playlistFor(ch)?.let { PlaylistLoader.headers(it) } ?: emptyMap()

    // ------------------------------------------------------------------ loading

    private fun refreshIfStale() {
        if (playlists.value.isEmpty()) return
        val now = System.currentTimeMillis()
        if (channels.value.isEmpty() || now - channelsUpdatedAt > CHANNELS_MAX_AGE) refresh()
        else if (guideNeedsReload || now - Epg.updatedAt > EPG_MAX_AGE) { guideNeedsReload = false; refreshGuide() }
    }

    /** Set when the saved guide was read the old way, so it's fetched again on first use. */
    private var guideNeedsReload = false

    /** Reloads every playlist, then the guide. */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val lists = playlists.value
            if (lists.isEmpty()) return@launch
            status.value = "Loading Channels…"
            val all = ArrayList<Channel>()
            val errors = mutableListOf<String>()
            val multi = lists.size > 1
            for (p in lists) {
                if (p.type == PlaylistType.XTREAM) {
                    // Xtream: only your own channels are kept. The provider's full list (57,000 channels) is only
                    // fetched when you open Find Channels, never at start-up.
                    continue
                }
                runCatching { PlaylistLoader.load(p) }
                    .onSuccess { r ->
                        all += if (multi) r.channels.map { it.copy(group = "${p.name} · ${it.group}") } else r.channels
                        r.epgUrl?.let { epgUrls[p.id] = it } ?: epgUrls.remove(p.id)
                        r.serverTz?.let { serverTz[p.id] = it }
                    }
                    .onFailure { e ->
                        errors += (e.message ?: p.name)
                        all += raw.filter { it.playlistId == p.id } // keep what we had
                    }
            }
            saveMeta()
            if (all.isNotEmpty() || lists.all { it.type == PlaylistType.XTREAM }) {
                raw = all
                publish()
                channelsUpdatedAt = System.currentTimeMillis()
                saveChannels()
            }
            status.value = errors.firstOrNull()
            refreshGuideNow()
        }
    }

    fun refreshGuide() { scope.launch { refreshGuideNow() } }

    val guideUpdatedAt get() = Epg.updatedAt

    private suspend fun refreshGuideNow() {
        val sources = playlists.value.filter { it.type != PlaylistType.XTREAM }.mapNotNull { p ->
            epgUrls[p.id]?.let { url -> p.id to (url to PlaylistLoader.headers(p)) }
        }.toMap() + epgExtra.value.associate { url -> "*$url" to (url to emptyMap<String, String>()) }
        Epg.refresh(channels.value.filterNot { it.key.startsWith("my:") }, sources)
        XtreamGuide.refresh(myChannels.value)
    }

    // ------------------------------------------------------------------ extra EPG (XMLTV) sources

    /** Guide URLs that aren't tied to one playlist; matched against every channel. */
    val epgExtra = MutableStateFlow<List<String>>(emptyList())

    fun addEpgSource(url: String) {
        val u = url.trim()
        if (u.isBlank() || u in epgExtra.value) return
        epgExtra.value = epgExtra.value + u
        sp.edit().putString("epg_extra", epgExtra.value.joinToString("\n")).apply()
        refreshGuide()
    }

    fun removeEpgSource(url: String) {
        epgExtra.value = epgExtra.value - url
        sp.edit().putString("epg_extra", epgExtra.value.joinToString("\n")).apply()
    }

    /** Every guide in use, for Settings: (label, url). */
    fun guideSources(): List<Pair<String, String>> =
        playlists.value.mapNotNull { p -> epgUrls[p.id]?.let { "${p.name} (from playlist)" to it } } +
            epgExtra.value.map { "Extra guide" to it }

    private fun saveChannels() {
        runCatching {
            val o = JSONObject().put("at", channelsUpdatedAt).put("channels", JSONArray(raw.map { it.toJson() }))
            val tmp = File(channelsFile.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(channelsFile)
        }
    }

    // ------------------------------------------------------------------ groups, favourites, recents

    /** Custom categories are keyed "◆<id>" so renaming one doesn't lose your place. */
    const val CUSTOM_PREFIX = "◆"

    fun isCustom(group: String) = group.startsWith(CUSTOM_PREFIX)

    /** The provider's categories you haven't locked, shown under All Channels: keyed "⊞<name>". */
    const val PROVIDER_PREFIX = "⊞"
    fun isProviderCat(group: String) = group.startsWith(PROVIDER_PREFIX)
    val providerCats = MutableStateFlow<List<String>>(emptyList())
    /** Bumped when a provider category's channels have been read in. */
    val catVersion = MutableStateFlow(0)
    private val catCache = java.util.concurrent.ConcurrentHashMap<String, List<Channel>>()
    private val catLoading = java.util.Collections.synchronizedSet(HashSet<String>())

    suspend fun loadProviderCats() {
        // Every unlocked category with its channels, from a small saved file (rebuilt only when needed), so none
        // shows empty while it loads and the start never reads the provider's whole list.
        val byCat = runCatching { ProviderIndex.unlocked(playlists.value) }.getOrDefault(emptyMap())
        byCat.forEach { (name, es) -> catCache[name] = toChannels(name, es) }
        providerCats.value = inYourOrder(byCat.keys.toList())
        catVersion.value++
    }

    /** The order you've put the provider's categories in (empty: the provider's own). Locked ones keep their place in it. */
    private var catOrder: List<String> = emptyList()

    /** [cats] (in the provider's order) in yours. One the provider has since added goes after the one it follows in theirs. */
    private fun inYourOrder(cats: List<String>): List<String> {
        if (catOrder.isEmpty()) return cats
        val order = catOrder.toMutableList()
        val known = order.toHashSet()
        cats.forEachIndexed { i, c -> if (known.add(c)) order.add(if (i == 0) 0 else order.indexOf(cats[i - 1]) + 1, c) }
        catOrder = order
        val have = cats.toHashSet()
        return order.filter { it in have }
    }

    private fun moveProviderCat(name: String, delta: Int) {
        val l = providerCats.value.toMutableList()
        val i = l.indexOf(name)
        val j = i + delta
        if (i < 0 || j !in l.indices) return
        l.add(j, l.removeAt(i))
        // Those on show take their new order; any locked ones stay where they were among them.
        val on = l.toHashSet()
        val next = l.iterator()
        catOrder = if (catOrder.isEmpty()) l.toList() else catOrder.map { if (it in on) next.next() else it }
        providerCats.value = l
        sp.edit().putString("cat_order", catOrder.joinToString("\n")).apply()
    }

    private fun toChannels(name: String, es: List<ProviderIndex.Entry>): List<Channel> = es.mapIndexedNotNull { i, e ->
        val p = playlists.value.firstOrNull { it.id == e.pid } ?: return@mapIndexedNotNull null
        val ext = if (Prefs.liveHls) "m3u8" else "ts"
        Channel(
            key = "px:${e.pid}:${e.sid}", playlistId = e.pid, name = e.name, group = PROVIDER_PREFIX + name,
            logo = e.icon, url = "${p.server}/live/${p.username}/${p.password}/${e.sid}.$ext",
            epgId = e.epg, number = i + 1, catchupDays = 0, streamId = e.sid,
        )
    }

    private fun providerChannels(name: String): List<Channel> {
        catCache[name]?.let { return it }
        if (catLoading.add(name)) scope.launch {
            runCatching {
                catCache[name] = toChannels(name, ProviderIndex.entriesIn(playlists.value, name))
                catVersion.value++
            }
            catLoading.remove(name)
        }
        return emptyList()
    }

    /** Locks one of the provider's categories (from its menu): it leaves the list and search. */
    fun lockProviderCategory(group: String) {
        setLockedCategories(ProviderIndex.locked + group.removePrefix(PROVIDER_PREFIX))
    }

    fun groupLabel(group: String): String = when {
        isCustom(group) -> customGroups.value.firstOrNull { CUSTOM_PREFIX + it.id == group }?.name ?: "Category"
        isProviderCat(group) -> group.removePrefix(PROVIDER_PREFIX)
        group == GROUP_ALL -> "All Channels"
        group == GROUP_FAVOURITES -> "Favourites"
        group == GROUP_RECENT -> "Recently Watched"
        else -> group
    }

    /** Favourites, All, your categories, then the provider's (minus any you hid). */
    fun groups(): List<String> {
        val base = listOf(GROUP_FAVOURITES, GROUP_ALL)
        val custom = customGroups.value.map { CUSTOM_PREFIX + it.id }.filter { it !in hiddenGroups.value }
        return base + custom + providerCats.value.map { PROVIDER_PREFIX + it } + providerGroups().filter { it !in hiddenGroups.value }
    }

    fun providerGroups(): List<String> = raw.map { it.group }.distinct()

    fun channelsIn(group: String): List<Channel> {
        val all = channels.value
        return when {
            group == GROUP_ALL -> all
            isProviderCat(group) -> providerChannels(group.removePrefix(PROVIDER_PREFIX))
            group == GROUP_FAVOURITES -> all.filter { it.key in favourites.value }
            group == GROUP_RECENT -> {
                val byKey = all.associateBy { it.key }
                recents.value.mapNotNull { byKey[it] }
            }
            isCustom(group) -> {
                val g = customGroups.value.firstOrNull { CUSTOM_PREFIX + it.id == group } ?: return emptyList()
                val byKey = all.associateBy { it.key }
                g.keys.mapNotNull { byKey[it] }
            }
            else -> all.filter { it.group == group }
        }
    }

    // ------------------------------------------------------------------ your edits

    /** Rebuilds [channels] from the provider list plus your edits. */
    private fun publish() {
        val e = edits.value
        channels.value = (raw + myChannels.value.mapIndexedNotNull { i, m -> asChannel(m, i) }).mapNotNull { c ->
            val ed = e[c.key] ?: return@mapNotNull c
            if (ed.hidden) return@mapNotNull null
            c.copy(
                name = ed.name ?: c.name,
                logo = ed.logo ?: c.logo,
                epgId = ed.epgId ?: c.epgId,
                epgSource = ed.epgSource,
                epgOffsetMin = c.epgOffsetMin + ed.offsetMin,
                providerName = c.name,
            )
        }
    }

    /** The provider's version of a channel, before your edits. */
    fun original(key: String): Channel? = raw.firstOrNull { it.key == key }
        ?: myChannels.value.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.let { asChannel(myChannels.value[it], it) }

    // ------------------------------------------------------------------ your channels (Xtream)

    fun streamUrl(s: StreamRef): String? {
        val p = playlists.value.firstOrNull { it.id == s.pid } ?: return null
        val ext = if (Prefs.liveHls) "m3u8" else "ts"
        return "${p.server}/live/${p.username}/${p.password}/${s.sid}.$ext"
    }

    private fun asChannel(m: MyChannel, i: Int): Channel? {
        val live = m.streams.filter { streamUrl(it) != null }
        val urls = live.mapNotNull { streamUrl(it) }
        val first = m.streams.firstOrNull { streamUrl(it) != null } ?: return null
        return Channel(
            key = m.key, playlistId = first.pid, name = m.name, group = "", logo = m.logo, url = urls.first(),
            epgId = m.streams.firstNotNullOfOrNull { it.epg }, number = i + 1, catchupDays = 0, streamId = first.sid,
            backups = urls.drop(1),
            heights = live.map { it.height }, fpss = live.map { it.fps },
            epgOffsetMin = m.guideShift,
        )
    }

    fun setLockedCategories(cats: Set<String>) {
        ProviderIndex.locked = cats
        sp.edit().putStringSet("locked_cats", cats).apply()
        providerCats.value = providerCats.value.filter { it !in cats }
        scope.launch { runCatching { loadProviderCats() } }
    }

    fun setGuideStream(key: String, s: StreamRef) {
        updateMine(key) { it.copy(guide = s.pid + ":" + s.sid) }
        myChannel(key)?.let { m -> scope.launch { XtreamGuide.refresh(listOf(m), merge = true) } }
    }

    /**
     * The stream for the small preview: the best one below UHD. UHD streams are usually HDR, which the preview
     * (drawn like a picture, not as video) shows dim and flat, and they're heavy for this TV to decode twice.
     */
    /** Streams to try for a preview, best below 4K first, then the rest in your order (4K last). */
    fun previewUrls(ch: Channel): List<String> {
        val m = myChannel(ch.key) ?: return listOf(ch.url)
        fun uhd(s: StreamRef) = if (s.height > 0) s.height >= 2000 else ProviderIndex.qualityOf(s.name) >= 4
        val ordered = m.streams.filterNot { uhd(it) } + m.streams.filter { uhd(it) }
        val all = ordered.mapNotNull { streamUrl(it) }.distinct().ifEmpty { listOf(ch.url) }
        // Streams already found dead this session (in the preview or the player) are skipped. If every one has
        // failed, try them all again rather than showing nothing.
        val dead = com.reel.tv.player.LivePlayerActivity.deadStreams
        return all.filterNot { it in dead }.ifEmpty { all }
    }

    fun previewUrl(ch: Channel): String {
        val m = myChannel(ch.key) ?: return ch.url
        val s = m.streams.firstOrNull { if (it.height > 0) it.height < 2000 else ProviderIndex.qualityOf(it.name) < 4 } ?: return ch.url
        return streamUrl(s) ?: ch.url
    }

    fun myChannel(key: String): MyChannel? = myChannels.value.firstOrNull { it.key == key }

    private lateinit var mineFile: File
    private var mineSave: Job? = null

    /** Saves your channels to their file, off the main thread and at most every half second. */
    private fun saveMine() {
        publish()
        mineSave?.cancel()
        mineSave = scope.launch { kotlinx.coroutines.delay(500); saveMineFile() }
    }

    private val mineLock = Any()

    // Its own lock: the main thread must never wait on a file being written.
    private fun saveMineFile() = synchronized(mineLock) {
        runCatching {
            val tmp = File(mineFile.path + ".tmp")
            tmp.writeText(JSONArray(myChannels.value.map { it.toJson() }).toString())
            tmp.renameTo(mineFile)
        }
    }

    /** Adds a channel from search, all its streams best first, to one of your categories. Returns its key. */
    /** Heights and frame rates measured by the stream test, by stream id (used when a channel is added). */
    val measured = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()

    fun addChannel(g: ProviderIndex.Group, group: String, only: List<ProviderIndex.Entry>? = null): String {
        val streams = (only ?: g.entries).map { StreamRef(it.pid, it.sid, it.name, it.epg, measured[it.sid]?.first ?: 0, measured[it.sid]?.second ?: 0) }
            .sortedByDescending { it.rank }
        val m = MyChannel(UUID.randomUUID().toString().take(10), g.title, g.entries.firstNotNullOfOrNull { it.icon }, streams)
        myChannels.value = myChannels.value + m
        saveMine()
        if (!inGroup(group, m.key)) toggleInGroup(group, m.key)
        scope.launch { XtreamGuide.refresh(listOf(m), merge = true) }
        return m.key
    }

    /** Adds many channels at once (a whole provider category): one save, one guide fetch. */
    fun addChannels(gs: List<ProviderIndex.Group>, group: String) {
        val made = gs.map { g ->
            MyChannel(UUID.randomUUID().toString().take(10), g.title, g.entries.firstNotNullOfOrNull { it.icon },
                g.entries.map { StreamRef(it.pid, it.sid, it.name, it.epg) }.sortedByDescending { it.rank })
        }
        myChannels.value = myChannels.value + made
        saveMine()
        updateGroup(group) { it.copy(keys = it.keys + made.map { m -> m.key }.filter { k -> k !in it.keys }) }
        scope.launch { XtreamGuide.refresh(made, merge = true) }
    }

    fun addStreams(key: String, more: List<ProviderIndex.Entry>) = updateMine(key) { m ->
        val have = m.streams.map { it.pid + ":" + it.sid }.toSet()
        // The streams you already have keep the order you've set; each new one slots in by quality, just above
        // the first existing stream it beats.
        val out = m.streams.toMutableList()
        more.filter { it.pid + ":" + it.sid !in have }
            .map { StreamRef(it.pid, it.sid, it.name, it.epg, measured[it.sid]?.first ?: 0, measured[it.sid]?.second ?: 0) }
            .sortedByDescending { it.rank }
            .forEach { n -> val at = out.indexOfFirst { n.rank > it.rank }; if (at < 0) out.add(n) else out.add(at, n) }
        m.copy(streams = out)
    }

    fun setStreams(key: String, streams: List<StreamRef>) = updateMine(key) { it.copy(streams = streams) }

    /** Moves this channel's guide times by [minutes] (e.g. +60 when the guide is an hour behind) and reloads it. */
    fun setGuideShift(key: String, minutes: Int) {
        updateMine(key) { it.copy(guideShift = minutes) }
        Epg.version.value++
    }

    private fun updateMine(key: String, f: (MyChannel) -> MyChannel) {
        myChannels.value = myChannels.value.map { if (it.key == key) f(it) else it }
        saveMine()
    }

    /** Removes one of your channels completely (from every category). */
    fun removeChannel(key: String) {
        myChannels.value = myChannels.value.filterNot { it.key == key }
        customGroups.value = customGroups.value.map { it.copy(keys = it.keys - key) }
        saveGroups()
        saveMine()
    }

    /**
     * The first time: channels you'd already put in your own categories (or favourites) from an Xtream list become
     * your channels, so nothing you set up is lost; the provider's full list is no longer kept.
     */
    private fun migrateToMyChannels() {
        val xtream = playlists.value.filter { it.type == PlaylistType.XTREAM }.map { it.id }.toSet()
        if (xtream.isEmpty()) return
        val old = raw.filter { it.playlistId in xtream }
        if (old.isEmpty()) return
        if (myChannels.value.isEmpty()) {
            val used = (customGroups.value.flatMap { it.keys } + favourites.value).toSet()
            val byKey = old.associateBy { it.key }
            val map = HashMap<String, String>()
            val mine = used.mapNotNull { k ->
                val c = byKey[k] ?: return@mapNotNull null
                val ed = edits.value[k]
                val m = MyChannel(UUID.randomUUID().toString().take(10), ed?.name ?: c.name, ed?.logo ?: c.logo,
                    listOf(StreamRef(c.playlistId, c.streamId ?: return@mapNotNull null, c.name, c.epgId)))
                map[k] = m.key
                m
            }
            if (mine.isNotEmpty()) {
                myChannels.value = mine
                customGroups.value = customGroups.value.map { g -> g.copy(keys = g.keys.mapNotNull { map[it] ?: it.takeIf { k -> k !in byKey } }) }
                favourites.value = favourites.value.mapNotNull { map[it] ?: it.takeIf { k -> k !in byKey } }.toSet()
                sp.edit().putStringSet("favourites", favourites.value).apply()
                saveGroups()
                saveMineFile()
            }
        }
        raw = raw.filterNot { it.playlistId in xtream }
        saveChannels()
    }

    fun editFor(key: String): ChannelEdit = edits.value[key] ?: ChannelEdit()

    /** Saves an edit. Refreshes the guide when the guide match changed. */
    fun saveEdit(key: String, edit: ChannelEdit) {
        val before = editFor(key)
        val m = edits.value.toMutableMap()
        if (edit.isEmpty) m.remove(key) else m[key] = edit
        edits.value = m
        persistEdits()
        publish()
        if (before.epgSource != edit.epgSource || before.epgId != edit.epgId || before.name != edit.name) refreshGuide()
    }

    fun hideChannel(ch: Channel) = saveEdit(ch.key, editFor(ch.key).copy(hidden = true))

    fun hiddenChannels(): List<Channel> = raw.filter { edits.value[it.key]?.hidden == true }

    fun unhideChannel(key: String) = saveEdit(key, editFor(key).copy(hidden = false))

    private fun persistEdits() {
        val o = JSONObject()
        edits.value.forEach { (k, v) -> o.put(k, v.toJson()) }
        sp.edit().putString("edits", o.toString()).apply()
    }

    /** Guides a channel can be matched against: (key, label). */
    fun guideChoices(): List<Pair<String, String>> =
        playlists.value.filter { epgUrls[it.id] != null }.map { it.id to "${it.name} guide" } +
            epgExtra.value.map { "*$it" to (runCatching { java.net.URI(it).host }.getOrNull() ?: it) }

    fun guideLabel(source: String?): String = when (source) {
        null -> "Automatic"
        else -> guideChoices().firstOrNull { it.first == source }?.second ?: "Removed guide"
    }

    // ------------------------------------------------------------------ your categories

    private fun saveGroups() {
        sp.edit().putString("custom_groups", JSONArray(customGroups.value.map { it.toJson() }).toString()).apply()
    }

    /** Creates a category and returns its group key. */
    fun createGroup(name: String, firstChannel: String? = null): String {
        val g = CustomGroup(UUID.randomUUID().toString().take(8), name.trim().ifBlank { "My channels" }, listOfNotNull(firstChannel))
        customGroups.value = customGroups.value + g
        saveGroups()
        return CUSTOM_PREFIX + g.id
    }

    private fun updateGroup(group: String, f: (CustomGroup) -> CustomGroup?) {
        customGroups.value = customGroups.value.mapNotNull { if (CUSTOM_PREFIX + it.id == group) f(it) else it }
        saveGroups()
    }

    fun renameGroup(group: String, name: String) = updateGroup(group) { it.copy(name = name.trim().ifBlank { it.name }) }

    fun deleteGroup(group: String) = updateGroup(group) { null }

    fun moveGroup(group: String, delta: Int) {
        if (isProviderCat(group)) { moveProviderCat(group.removePrefix(PROVIDER_PREFIX), delta); return }
        val l = customGroups.value.toMutableList()
        val i = l.indexOfFirst { CUSTOM_PREFIX + it.id == group }
        val j = i + delta
        if (i < 0 || j !in l.indices) return
        l.add(j, l.removeAt(i))
        customGroups.value = l
        saveGroups()
        followCategories()
    }

    /**
     * All Channels (and so the channel numbers, the TV Guide and channel up/down) follow the order of your
     * categories: the first category's channels first, in their order, then the next category's, and so on.
     * Channels in no category keep their place at the end.
     */
    private fun followCategories(save: Boolean = true) {
        val byKey = myChannels.value.associateBy { it.key }
        val ordered = LinkedHashMap<String, MyChannel>()
        customGroups.value.forEach { g -> g.keys.forEach { k -> byKey[k]?.let { ordered.putIfAbsent(k, it) } } }
        myChannels.value.forEach { ordered.putIfAbsent(it.key, it) }
        val next = ordered.values.toList()
        if (next.map { it.key } == myChannels.value.map { it.key }) return
        myChannels.value = next
        if (save) saveMine()
    }

    fun moveGroupTo(group: String, top: Boolean) {
        val l = customGroups.value.toMutableList()
        val i = l.indexOfFirst { CUSTOM_PREFIX + it.id == group }
        if (i < 0) return
        val g = l.removeAt(i)
        if (top) l.add(0, g) else l.add(g)
        customGroups.value = l
        saveGroups()
        followCategories()
    }

    fun moveInGroupTo(group: String, key: String, top: Boolean) = updateGroup(group) {
        val l = it.keys.toMutableList()
        if (l.remove(key)) { if (top) l.add(0, key) else l.add(key) }
        it.copy(keys = l)
    }.also { followCategories() }

    fun inGroup(group: String, key: String) = customGroups.value.any { CUSTOM_PREFIX + it.id == group && key in it.keys }

    fun toggleInGroup(group: String, key: String) = updateGroup(group) {
        it.copy(keys = if (key in it.keys) it.keys - key else it.keys + key)
    }

    fun moveInGroup(group: String, key: String, delta: Int) = updateGroup(group) {
        val l = it.keys.toMutableList()
        val i = l.indexOf(key)
        val j = i + delta
        if (i >= 0 && j in l.indices) l.add(j, l.removeAt(i))
        it.copy(keys = l)
    }.also { followCategories() }

    fun hideGroup(group: String) {
        hiddenGroups.value = hiddenGroups.value + group
        sp.edit().putStringSet("hidden_groups", hiddenGroups.value).apply()
    }

    fun unhideGroup(group: String) {
        hiddenGroups.value = hiddenGroups.value - group
        sp.edit().putStringSet("hidden_groups", hiddenGroups.value).apply()
    }

    fun toggleFavourite(ch: Channel) {
        val set = favourites.value.toMutableSet()
        if (!set.add(ch.key)) set.remove(ch.key)
        favourites.value = set
        sp.edit().putStringSet("favourites", set).apply()
    }

    fun markWatched(ch: Channel) {
        recents.value = (listOf(ch.key) + recents.value.filterNot { it == ch.key }).take(30)
        sp.edit().putString("recents", recents.value.joinToString("\n")).apply()
    }

    // ------------------------------------------------------------------ catch-up

    fun canCatchUp(ch: Channel, p: Programme, now: Long = System.currentTimeMillis()): Boolean =
        ch.catchupDays > 0 && ch.streamId != null && p.stop <= now && p.start >= now - ch.catchupDays * 24 * 3600_000L &&
            playlistFor(ch)?.type == PlaylistType.XTREAM

    /** Xtream timeshift URL for a past programme. */
    fun catchupUrl(ch: Channel, p: Programme): String? {
        val pl = playlistFor(ch) ?: return null
        val id = ch.streamId ?: return null
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
            timeZone = serverTz[pl.id]?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()
        }
        val minutes = ((p.stop - p.start) / 60_000).coerceAtLeast(1)
        return "${pl.server}/timeshift/${pl.username}/${pl.password}/$minutes/${fmt.format(Date(p.start))}/$id.ts"
    }
}
