package com.reel.tv.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.*
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.data.ConfigServer
import com.reel.tv.data.Debrid
import com.reel.tv.data.DebridProvider
import com.reel.tv.data.Trakt
import com.reel.tv.data.Prefs
import com.reel.tv.data.Scrapers
import com.reel.tv.data.Tmdb
import com.reel.tv.data.MediaType
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.Playlist
import com.reel.tv.data.live.PlaylistType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val subLanguages = listOf(
    "en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian",
    "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "ro" to "Romanian", "ar" to "Arabic",
    "tr" to "Turkish", "hi" to "Hindi", "sv" to "Swedish", "no" to "Norwegian", "da" to "Danish",
)

private enum class SPage(val title: String) {
    MAIN("Settings"), TRAKT("Trakt"), TMDB("TMDB"), FINDERS("Link Finders"), DEBRID("Debrid Service"),
    FILTER("Link Filtering"), PLAYBACK("Playback"), TRAILERS("Trailers"), APPEARANCE("Appearance"), LIVE("Live TV"),
}

private val qualityNames = listOf(
    "REMUX" to "Remux", "DV" to "Dolby Vision", "DV-P5" to "Dolby Vision P5", "DV-P7" to "Dolby Vision P7",
    "HDR" to "HDR", "UPSCALE" to "AI Upscale", "AV1" to "AV1", "HEVC" to "HEVC", "1080P" to "1080p", "4K" to "4K",
)
private val audioNames = listOf("ATMOS" to "Atmos", "TRUEHD" to "TrueHD", "DTS-HD" to "DTS-HD", "DTS" to "DTS")
private val linkLanguages = listOf("en" to "English", "any" to "Any language", "fr" to "French", "de" to "German", "es" to "Spanish", "it" to "Italian", "pt" to "Portuguese", "hi" to "Hindi", "ru" to "Russian")

/**
 * DebridStream-style settings: a title panel on the left and a list of rounded rows on the right. The main list
 * opens sub-pages (Back returns to it). Every row, including Connect/Test actions, is a full-width row, so moving
 * up and down always lands on it.
 */
@Composable
fun SettingsScreen(app: AppState) {
    val v by Prefs.version.collectAsState()
    var page by rememberSaveable { mutableStateOf(SPage.MAIN) }
    val first = remember(page) { FocusRequester() }
    val mainRows = remember { SPage.values().associateWith { FocusRequester() } }
    var cameFrom by remember { mutableStateOf<SPage?>(null) }
    LaunchedEffect(page) {
        delay(120)
        if (app.browsingNav) return@LaunchedEffect
        val back = cameFrom
        if (page == SPage.MAIN && back != null) { runCatching { mainRows[back]?.requestFocus() }; cameFrom = null }
        else runCatching { first.requestFocus() }
    }
    if (page != SPage.MAIN) BackHandler { cameFrom = page; page = SPage.MAIN }
    fun open(p: SPage) { page = p }
    val url = remember { ConfigServer.url() }

    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(0.34f).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(pageIcon(page), null, tint = TextPrimary, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(10.dp))
            Text(page.title, color = TextPrimary, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            if (page == SPage.MAIN && url != null) {
                Spacer(Modifier.height(10.dp))
                Text("Set up from your phone", color = TextSecondary, fontSize = 12.sp)
                Text(url.removePrefix("http://"), color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        LazyColumn(
            Modifier.weight(0.66f).fillMaxHeight().padding(end = 40.dp),
            contentPadding = PaddingValues(top = 60.dp, bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            when (page) {
                SPage.MAIN -> {
                    item { Header("Account") }
                    item {
                        SettingRow(
                            "Trakt", if (Prefs.traktLinked) "Connected as ${Prefs.traktUser.ifBlank { "you" }}" else "Not connected",
                            icon = Icons.Default.Person, modifier = Modifier.focusRequester(first).focusRequester(mainRows.getValue(SPage.TRAKT)),
                        ) { open(SPage.TRAKT) }
                    }
                    item { SettingRow("TMDB", if (Prefs.tmdbKey.isBlank()) "No API key" else "API key added", icon = Icons.Default.Info, modifier = Modifier.focusRequester(mainRows.getValue(SPage.TMDB))) { open(SPage.TMDB) } }
                    item { Header("Add-ons") }
                    item {
                        val names = remember(v) { Scrapers.builtIn.filter { Scrapers.enabled(it.id) }.joinToString(", ") { it.name } }
                        SettingRow("Link Finders", names.ifBlank { "None switched on" }, icon = Icons.Default.Search, modifier = Modifier.focusRequester(mainRows.getValue(SPage.FINDERS))) { open(SPage.FINDERS) }
                    }
                    item { Header("Debrid service") }
                    item { SettingRow("Choose Debrid Service", Prefs.debridProvider.label, icon = Icons.Default.Share, modifier = Modifier.focusRequester(mainRows.getValue(SPage.DEBRID))) { open(SPage.DEBRID) } }
                    item { Header("Link filtering") }
                    item { SettingRow("Filter Sources", filterSummary(), icon = Icons.Default.List, modifier = Modifier.focusRequester(mainRows.getValue(SPage.FILTER))) { open(SPage.FILTER) } }
                    item { Header("Player") }
                    item { SettingRow("Playback", "Next episode, skip intro, frame rate", icon = Icons.Default.PlayArrow, modifier = Modifier.focusRequester(mainRows.getValue(SPage.PLAYBACK))) { open(SPage.PLAYBACK) } }
                    item { SettingRow("Trailers", if (Prefs.trailerAutoplay) "Autoplay on" else "Autoplay off", icon = Icons.Default.Star, modifier = Modifier.focusRequester(mainRows.getValue(SPage.TRAILERS))) { open(SPage.TRAILERS) } }
                    item { Header("App") }
                    item { SettingRow("Appearance", "Colours", icon = Icons.Default.Face, modifier = Modifier.focusRequester(mainRows.getValue(SPage.APPEARANCE))) { open(SPage.APPEARANCE) } }
                    item { SettingRow("Live TV", "Playlists, guide, hidden channels", icon = Icons.Default.DateRange, modifier = Modifier.focusRequester(mainRows.getValue(SPage.LIVE))) { open(SPage.LIVE) } }
                    item { UpdatesRow(app) }
                    item {
                        Spacer(Modifier.height(12.dp))
                        Text("DebridReel ${appVersion(app)} · keys are stored only on this TV", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                SPage.TRAKT -> item { TraktSection(app, v, Modifier.focusRequester(first)) }
                SPage.TMDB -> {
                    item { KeyField("TMDB API key (v3 key or read access token)", Prefs.tmdbKey, v, Modifier.focusRequester(first)) { Prefs.tmdbKey = it } }
                    item { TestRow("Test TMDB") { runCatching { "OK · ${Tmdb.list("/trending/movie/week", MediaType.MOVIE).size} trending titles" }.getOrElse { "Failed: ${it.message}" } } }
                }
                SPage.FINDERS -> {
                    item { Header("Built-in link finders") }
                    items(Scrapers.builtIn, key = { "scraper:" + it.id }) { sc ->
                        val on = remember(v) { Scrapers.enabled(sc.id) }
                        val h = Scrapers.health[sc.name]
                        val last = when { h == null -> null; h.error != null -> "Last search failed"; else -> "Last search: ${h.count} links" }
                        SettingRow(
                            sc.name, listOfNotNull(sc.about, last).joinToString(" · "), switch = on,
                            modifier = if (sc == Scrapers.builtIn.first()) Modifier.focusRequester(first) else Modifier,
                        ) { Scrapers.setEnabled(sc.id, !on) }
                    }
                    item { Header("Extra addons") }
                    item {
                        KeyField("Extra addons", Prefs.addons, v, singleLine = false) { Prefs.addons = it }
                    }
                }
                SPage.DEBRID -> {
                    item { Header("Services") }
                    DebridProvider.values().forEachIndexed { i, dp ->
                        item {
                            SettingRow(
                                dp.label, if (Prefs.debridProvider == dp) "On" else "Off", switch = Prefs.debridProvider == dp,
                                modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                                logoUrl = debridLogo(dp),
                            ) { Prefs.debridProvider = dp }
                        }
                    }
                    item { Header("${Prefs.debridProvider.label} key") }
                    item {
                        when (Prefs.debridProvider) {
                            DebridProvider.PREMIUMIZE -> KeyField("Premiumize API key", Prefs.premiumizeKey, v) { Prefs.premiumizeKey = it }
                            DebridProvider.REALDEBRID -> KeyField("Real-Debrid API token (real-debrid.com/apitoken)", Prefs.realDebridKey, v) { Prefs.realDebridKey = it }
                            DebridProvider.TORBOX -> KeyField("TorBox API key (torbox.app/settings)", Prefs.torboxKey, v) { Prefs.torboxKey = it }
                        }
                    }
                    item { TestRow("Test ${Prefs.debridProvider.label}") { runCatching { Debrid.accountStatus() }.getOrElse { "Failed: ${it.message}" } } }
                }
                SPage.FILTER -> {
                    item {
                        Cycle(
                            "Max bitrate", Prefs.maxBitrate,
                            listOf(0 to "No limit", 80 to "80 Mbps", 60 to "60 Mbps", 40 to "40 Mbps", 25 to "25 Mbps", 15 to "15 Mbps", 8 to "8 Mbps"), v,
                            Modifier.focusRequester(first),
                        ) { Prefs.maxBitrate = it }
                    }
                    item {
                        Cycle(
                            "Max file size", Prefs.maxSizeGb,
                            listOf(0 to "No limit", 5 to "5 GB", 10 to "10 GB", 20 to "20 GB", 40 to "40 GB", 60 to "60 GB", 80 to "80 GB"), v,
                        ) { Prefs.maxSizeGb = it }
                    }
                    item { Header("Show video quality") }
                    qualityNames.forEach { (k, label) -> item { QualityToggle(k, label, v) } }
                    item { Header("Show audio quality") }
                    audioNames.forEach { (k, label) -> item { QualityToggle(k, label, v) } }
                    item { Header("Auto link select") }
                    item { Toggle("Auto link select (OK plays the best link)", Prefs.autoplay, v) { Prefs.autoplay = it } }
                    item { Toggle("Prefer Atmos", Prefs.preferAtmos, v) { Prefs.preferAtmos = it } }
                    item { Toggle("Prefer Dolby Vision", Prefs.preferDV, v) { Prefs.preferDV = it } }
                    item { Toggle("Prefer HDR", Prefs.preferHDR, v) { Prefs.preferHDR = it } }
                    item { Toggle("Prefer 3D", Prefs.prefer3D, v) { Prefs.prefer3D = it } }
                    item { Cycle("Prefer link language", Prefs.linkLanguage, linkLanguages, v) { Prefs.linkLanguage = it } }
                }
                SPage.PLAYBACK -> {
                    item { Toggle("Autoplay next episode", Prefs.autoplayNext, v, Modifier.focusRequester(first)) { Prefs.autoplayNext = it } }
                    item { Cycle("Skip intro & recap", Prefs.autoSkipIntro, listOf(false to "Show a Skip button", true to "Skip automatically"), v) { Prefs.autoSkipIntro = it } }
                    item { Toggle("Match frame rate (smooth 24p films)", Prefs.matchFrameRate, v) { Prefs.matchFrameRate = it } }
                    item { InfoRow("Subtitles", "Foreign parts only by default: English subtitles appear only when non-English is spoken. ☰ Menu during playback for full English or SDH.") }
                    item { Header("OpenSubtitles (foreign parts)") }
                    item { KeyField("OpenSubtitles API key (opensubtitles.com/consumers)", Prefs.osApiKey, v) { Prefs.osApiKey = it } }
                    item { KeyField("OpenSubtitles username (optional, more downloads a day)", Prefs.osUser, v, reveal = true) { Prefs.osUser = it } }
                    item { KeyField("OpenSubtitles password (optional)", Prefs.osPass, v, hideAll = true) { Prefs.osPass = it } }
                }
                SPage.TRAILERS -> {
                    item { Toggle("Autoplay trailers when browsing", Prefs.trailerAutoplay, v, Modifier.focusRequester(first)) { Prefs.trailerAutoplay = it } }
                    item { Toggle("Trailer sound when browsing", Prefs.trailerSound, v) { Prefs.trailerSound = it } }
                    item { Toggle("Show smoothness meter (for troubleshooting)", Prefs.perfOverlay, v) { Prefs.perfOverlay = it } }
                }
                SPage.APPEARANCE -> item { Box(Modifier.focusRequester(first)) { SchemePicker() } }
                SPage.LIVE -> {
                    item { Box(Modifier.focusRequester(first)) { LivePlaylistsSection(app, v) } }
                    item { EpgSourcesSection(app) }
                    item { HiddenLiveSection() }
                    item { Toggle("Open Live TV when the app starts", Prefs.startOnLive, v) { Prefs.startOnLive = it } }
                    item { Toggle("Preview the highlighted channel", Prefs.livePreview, v) { Prefs.livePreview = it } }
                    item { Cycle("Xtream stream format", Prefs.liveHls, listOf(false to "MPEG-TS (recommended)", true to "HLS (m3u8)"), v) { Prefs.liveHls = it; LiveStore.refresh() } }
                }
            }
        }
    }
}

/** Each service's own site icon, fetched from the web (shown on the Debrid Service page). */
private fun debridLogo(dp: DebridProvider): String {
    val domain = when (dp) {
        DebridProvider.PREMIUMIZE -> "premiumize.me"
        DebridProvider.REALDEBRID -> "real-debrid.com"
        DebridProvider.TORBOX -> "torbox.app"
    }
    return "https://www.google.com/s2/favicons?domain=$domain&sz=128"
}

private fun pageIcon(p: SPage) = when (p) {
    SPage.MAIN -> Icons.Default.Settings
    SPage.TRAKT -> Icons.Default.Person
    SPage.TMDB -> Icons.Default.Info
    SPage.FINDERS -> Icons.Default.Search
    SPage.DEBRID -> Icons.Default.Share
    SPage.FILTER -> Icons.Default.List
    SPage.PLAYBACK -> Icons.Default.PlayArrow
    SPage.TRAILERS -> Icons.Default.Star
    SPage.APPEARANCE -> Icons.Default.Face
    SPage.LIVE -> Icons.Default.DateRange
}

private fun filterSummary(): String {
    val hidden = Prefs.hiddenQualities
    val shown = (qualityNames + audioNames).filter { it.first !in hidden }.joinToString(", ") { it.second }
    val br = if (Prefs.maxBitrate > 0) "Max ${Prefs.maxBitrate} Mbps" else "Any bitrate"
    return "$br, $shown"
}

@Composable
private fun QualityToggle(key: String, label: String, version: Int) {
    Toggle(label, key !in Prefs.hiddenQualities, version) { on ->
        Prefs.hiddenQualities = if (on) Prefs.hiddenQualities - key else Prefs.hiddenQualities + key
    }
}

/** A full-width action row that runs a check and shows the result underneath. */
@Composable
private fun TestRow(label: String, check: suspend () -> String) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    SettingRow(label, status ?: "Press OK to check", icon = Icons.Default.Check) {
        status = "Checking…"
        scope.launch { status = check() }
    }
}

private fun appVersion(app: AppState): String = runCatching {
    app.ctx.packageManager.getPackageInfo(app.ctx.packageName, 0).versionName ?: ""
}.getOrDefault("")

@Composable
private fun Header(text: String) {
    Text(text.uppercase(), color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp, modifier = Modifier.padding(top = 14.dp, start = 10.dp, bottom = 2.dp))
}

@Composable
private fun KeyField(
    label: String,
    value: String,
    version: Int,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    reveal: Boolean = false,
    hideAll: Boolean = false,
    onSave: (String) -> Unit,
) {
    var text by remember(version) { mutableStateOf(value) }
    var editing by remember { mutableStateOf(false) }
    var refocusRow by remember { mutableStateOf(false) }
    val rowFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    if (!editing) {
        // Keys stay hidden behind a row: press OK to change them.
        val shown = when {
            text.isBlank() -> "Not added · press OK to add"
            !singleLine -> "${text.lines().count { it.isNotBlank() }} added · press OK to edit"
            reveal -> "${text.trim()} · press OK to change"
            hideAll -> "Added · press OK to change"
            else -> "Added · ••••${text.trim().takeLast(4)} · press OK to change"
        }
        SettingRow(label, shown, icon = Icons.Default.Edit, modifier = modifier.focusRequester(rowFocus)) { editing = true }
        LaunchedEffect(refocusRow) { if (refocusRow) { delay(60); runCatching { rowFocus.requestFocus() }; refocusRow = false } }
    } else {
        var had by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(60); runCatching { fieldFocus.requestFocus() } }
        TvTextField(
            value = text,
            onValueChange = { text = it; onSave(it) },
            label = label,
            singleLine = singleLine,
            minLines = 1,
            modifier = modifier.fillMaxWidth().focusRequester(fieldFocus)
                .onFocusChanged { if (it.hasFocus) had = true else if (had) editing = false },
            onAction = { editing = false; refocusRow = true },
        )
    }
}

@Composable
private fun SettingRow(
    label: String, value: String, switch: Boolean? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, modifier: Modifier = Modifier,
    logoUrl: String? = null, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(28.dp))
            .background(if (focused) Color.White else Surface2)
            .dpadClickable(onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (logoUrl != null) {
            coil.compose.AsyncImage(
                logoUrl, null,
                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(Color.White).padding(3.dp),
            )
            Spacer(Modifier.width(14.dp))
        } else if (icon != null) {
            Icon(icon, null, tint = if (focused) Color.Black else TextPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = if (focused) Color.Black else TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (value.isNotBlank()) Text(value, color = if (focused) Color.DarkGray else TextSecondary, fontSize = 12.sp, maxLines = 1)
        }
        if (switch != null) {
            Box(
                Modifier.size(40.dp, 22.dp).clip(RoundedCornerShape(11.dp))
                    .background(if (switch) Accent else if (focused) Color.Black.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.2f))
                    .padding(3.dp),
                contentAlignment = if (switch) Alignment.CenterEnd else Alignment.CenterStart,
            ) { Box(Modifier.size(16.dp).clip(RoundedCornerShape(8.dp)).background(if (!switch && focused) Color(0xFF6B6F7A) else Color.White)) }
        } else {
            Text("›", color = if (focused) Color.DarkGray else TextSecondary, fontSize = 20.sp)
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, version: Int, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    var on by remember(version) { mutableStateOf(value) }
    SettingRow(label, if (on) "On" else "Off", switch = on, modifier = modifier) { on = !on; onChange(on) }
}

@Composable
private fun <T> Cycle(label: String, value: T, options: List<Pair<T, String>>, version: Int, modifier: Modifier = Modifier, onChange: (T) -> Unit) {
    var current by remember(version) { mutableStateOf(value) }
    val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
    SettingRow(label, options[idx].second, modifier = modifier) {
        val next = options[(idx + 1) % options.size].first
        current = next
        onChange(next)
    }
}

@Composable
private fun LivePlaylistsSection(app: AppState, version: Int) {
    val playlists by LiveStore.playlists.collectAsState()
    val channels by LiveStore.channels.collectAsState()
    val status by LiveStore.status.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (playlists.isEmpty()) {
            Text("No IPTV playlists yet. Add an Xtream Codes login or an M3U link below (or from your phone).", color = TextSecondary, fontSize = 13.sp)
        }
        playlists.forEach { p ->
            val count = channels.count { it.playlistId == p.id }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${p.name}  ·  ${p.type.label}  ·  $count channels", color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                TvButton("Remove") { LiveStore.removePlaylist(p.id) }
            }
        }
        if (playlists.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton("Reload channels & guide") { LiveStore.refresh(); app.showToast("Reloading channels…") }
                status?.let { Text(it, color = TextSecondary, fontSize = 13.sp) }
            }
        }

        // ---- add a playlist from the TV
        var type by remember { mutableStateOf(PlaylistType.XTREAM) }
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        var epg by remember { mutableStateOf("") }
        Spacer(Modifier.height(6.dp))
        Text("Add a playlist", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        SettingRow("Type", type.label) {
            type = if (type == PlaylistType.XTREAM) PlaylistType.M3U else PlaylistType.XTREAM
        }
        PlainField("Name (e.g. My IPTV)", name) { name = it }
        PlainField(if (type == PlaylistType.XTREAM) "Server URL (http://host:port)" else "M3U playlist URL", url) { url = it }
        if (type == PlaylistType.XTREAM) {
            PlainField("Username", user) { user = it }
            PlainField("Password", pass) { pass = it }
        }
        PlainField("Guide (EPG) URL, optional", epg) { epg = it }
        TvButton("Add playlist") {
            if (url.isBlank() || (type == PlaylistType.XTREAM && (user.isBlank() || pass.isBlank()))) {
                app.showToast("Fill in the server/URL" + if (type == PlaylistType.XTREAM) ", username and password" else "")
            } else {
                LiveStore.addPlaylist(
                    Playlist(id = "", name = name.ifBlank { "IPTV" }, type = type, url = url.trim(), username = user.trim(), password = pass.trim(), epgUrl = epg.trim())
                )
                name = ""; url = ""; user = ""; pass = ""; epg = ""
                app.showToast("Playlist added. Loading channels…")
            }
        }
    }
}

@Composable
private fun PlainField(label: String, value: String, onChange: (String) -> Unit) {
    TvTextField(
        value = value,
        onValueChange = onChange,
        label = label,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SchemePicker() {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Schemes.all.forEach { sc ->
            var focused by remember { mutableStateOf(false) }
            val selected = Schemes.current.name == sc.name
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(76.dp, 46.dp)
                        .onFocusChanged { focused = it.isFocused }
                        .clip(RoundedCornerShape(8.dp))
                        .background(sc.bg)
                        .border(
                            if (focused || selected) 3.dp else 1.dp,
                            if (focused) Color.White else if (selected) sc.accent else Color.White.copy(alpha = 0.2f),
                            RoundedCornerShape(8.dp),
                        )
                        .dpadClickable({ Schemes.select(sc) })
                        .padding(6.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(sc.accent))
                }
                Text(sc.name, color = if (selected) TextPrimary else TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun TraktSection(app: AppState, version: Int, firstFocus: Modifier) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<Trakt.DeviceCode?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (Prefs.traktLinked) {
            SettingRow("Connected as ${Prefs.traktUser.ifBlank { "you" }}", "Press OK to sync now", icon = Icons.Default.Refresh, modifier = firstFocus) {
                Trakt.syncNow(); app.showToast("Syncing with Trakt…")
            }
            SettingRow("Disconnect Trakt", "", icon = Icons.Default.Close) { Trakt.signOut() }
            Text("Watching, progress, watched episodes and your watchlist sync to your Trakt account.", color = TextSecondary, fontSize = 12.sp)
        } else {
            Text(
                "Trakt: create a free API app at trakt.tv/oauth/applications (redirect URI: urn:ietf:wg:oauth:2.0:oob), then paste its Client ID and Secret here or on the phone page.",
                color = TextSecondary, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(0.8f),
            )
            KeyField("Trakt Client ID", Prefs.traktClientId, version, firstFocus) { Prefs.traktClientId = it }
            KeyField("Trakt Client Secret", Prefs.traktClientSecret, version) { Prefs.traktClientSecret = it }
            val c = code
            if (c != null) {
                Text("On your phone go to ${c.verificationUrl} and enter", color = TextSecondary, fontSize = 14.sp)
                Text(c.userCode, color = Accent, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            }
            run {
                SettingRow(if (c == null) "Connect Trakt" else "Get a new code", status ?: "Press OK, then approve on your phone", icon = Icons.Default.Person) {
                    job?.cancel()
                    status = "Contacting Trakt…"
                    job = scope.launch {
                        try {
                            val dc = Trakt.startDeviceAuth()
                            code = dc
                            status = "Waiting for you to approve…"
                            val user = Trakt.pollForToken(dc)
                            code = null
                            status = "Connected as $user"
                            Trakt.syncNow()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status = e.message
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, text: String) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Surface2).padding(horizontal = 22.dp, vertical = 12.dp)
    ) {
        Text(label, color = TextPrimary, fontSize = 15.sp)
        Text(text, color = TextSecondary, fontSize = 12.sp)
    }
}

@Composable
private fun EpgSourcesSection(app: AppState) {
    val extra by LiveStore.epgExtra.collectAsState()
    val playlists by LiveStore.playlists.collectAsState()
    var newUrl by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("EPG sources", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, top = 6.dp))
        val fromPlaylists = remember(playlists) { LiveStore.guideSources().filter { it.first != "Extra guide" } }
        fromPlaylists.forEach { (label, _) -> Text("• $label", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp)) }
        extra.forEach { url ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(url, color = TextPrimary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp))
                TvButton("Remove") { LiveStore.removeEpgSource(url) }
            }
        }
        PlainField("Add an EPG (XMLTV) URL, .xml or .xml.gz", newUrl) { newUrl = it }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("Add EPG source") {
                if (newUrl.isNotBlank()) { LiveStore.addEpgSource(newUrl); newUrl = ""; app.showToast("Guide added. Updating…") }
            }
            TvButton("Update guide now") { LiveStore.refreshGuide(); app.showToast("Updating the TV guide…") }
        }
    }
}

/** Channels and categories you hid from Live TV, with a way to bring each one back. */
@Composable
private fun HiddenLiveSection() {
    val hiddenGroups by LiveStore.hiddenGroups.collectAsState()
    val edits by LiveStore.edits.collectAsState()
    val hiddenChannels = remember(edits) { LiveStore.hiddenChannels() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Hidden channels & categories", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, top = 6.dp))
        if (hiddenGroups.isEmpty() && hiddenChannels.isEmpty()) {
            Text("Nothing hidden. Hold OK on a channel or category in Live TV to hide it, edit it, or make your own categories.", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
        }
        hiddenGroups.forEach { g ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Category · $g", color = TextPrimary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp))
                TvButton("Show") { LiveStore.unhideGroup(g) }
            }
        }
        hiddenChannels.forEach { c ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Channel · ${c.name}", color = TextPrimary, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp))
                TvButton("Show") { LiveStore.unhideChannel(c.key) }
            }
        }
    }
}

@Composable
private fun UpdatesRow(app: AppState) {
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    SettingRow(
        "Updates",
        msg ?: "Reel ${com.reel.tv.data.Updater.currentVersion} · checks GitHub on start-up · press to check now",
    ) {
        msg = "Checking…"
        scope.launch { msg = runCatching { com.reel.tv.data.Updater.check() }.getOrElse { "Couldn't check: ${it.message}" } }
    }
}
