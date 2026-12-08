package com.reel.tv.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.Icons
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

@Composable
fun SettingsScreen(app: AppState) {
    // Re-read when the phone setup page saves something.
    val v by Prefs.version.collectAsState()
    val scope = rememberCoroutineScope()
    var pmStatus by remember { mutableStateOf<String?>(null) }
    var tmdbStatus by remember { mutableStateOf<String?>(null) }
    val url = remember { ConfigServer.url() }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(120); if (!app.browsingNav) runCatching { first.requestFocus() } }

    Row(Modifier.fillMaxSize()) {
    Column(
        Modifier.weight(0.3f).fillMaxHeight().padding(start = 32.dp, top = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Default.Settings, null, tint = TextPrimary, modifier = Modifier.size(48.dp))
        Text("Settings", color = TextPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        if (url != null) {
            Text("Set up from your phone", color = TextSecondary, fontSize = 13.sp)
            Text(url.removePrefix("http://"), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    LazyColumn(
        Modifier.weight(0.7f).fillMaxHeight().padding(end = 40.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {

        item { Header("Accounts") }
        item { TraktSection(app, v, Modifier.focusRequester(first)) }
        item {
            Cycle(
                "Debrid service", Prefs.debridProvider,
                DebridProvider.values().map { it to it.label }, v,
            ) { Prefs.debridProvider = it; pmStatus = null }
        }
        item {
            when (Prefs.debridProvider) {
                DebridProvider.PREMIUMIZE -> KeyField("Premiumize API key", Prefs.premiumizeKey, v) { Prefs.premiumizeKey = it }
                DebridProvider.REALDEBRID -> KeyField("Real-Debrid API token (real-debrid.com/apitoken)", Prefs.realDebridKey, v) { Prefs.realDebridKey = it }
                DebridProvider.TORBOX -> KeyField("TorBox API key (torbox.app/settings)", Prefs.torboxKey, v) { Prefs.torboxKey = it }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton("Test ${Prefs.debridProvider.label}") {
                    pmStatus = "Checking…"
                    scope.launch { pmStatus = runCatching { Debrid.accountStatus() }.getOrElse { "Failed: ${it.message}" } }
                }
                pmStatus?.let { Text(it, color = TextSecondary, fontSize = 14.sp) }
            }
        }
        item { KeyField("TMDB API key (v3 key or read access token)", Prefs.tmdbKey, v) { Prefs.tmdbKey = it } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton("Test TMDB") {
                    tmdbStatus = "Checking…"
                    scope.launch {
                        tmdbStatus = runCatching { "OK · ${Tmdb.list("/trending/movie/week", MediaType.MOVIE).size} trending titles" }
                            .getOrElse { "Failed: ${it.message}" }
                    }
                }
                tmdbStatus?.let { Text(it, color = TextSecondary, fontSize = 14.sp) }
            }
        }
        item { Header("Link sources") }
        items(Scrapers.builtIn, key = { "scraper:" + it.id }) { sc ->
            val on = remember(v) { Scrapers.enabled(sc.id) }
            val h = Scrapers.health[sc.name]
            val last = when {
                h == null -> null
                h.error != null -> "Last search failed"
                else -> "Last search: ${h.count} links"
            }
            SettingRow(sc.name, listOfNotNull(sc.about, last).joinToString(" · "), switch = on) { Scrapers.setEnabled(sc.id, !on) }
        }
        item {
            KeyField("Extra addons (optional, one per line)", Prefs.addons, v, singleLine = false) { Prefs.addons = it }
            Text(
                "Built in above, so nothing else is needed. You can still add Stremio addons (…/manifest.json) or a DebridStream scraper list. Every link is checked against your debrid account to see if it's cached.",
                color = TextSecondary, fontSize = 12.sp,
            )
        }

        item { Header("App") }
        item { UpdatesRow(app) }
        item { Header("Appearance") }
        item { SchemePicker() }

        item { Header("Live TV") }
        item { LivePlaylistsSection(app, v) }
        item { EpgSourcesSection(app) }
        item { HiddenLiveSection() }
        item { Toggle("Use IPTV films & series as other sources", Prefs.vodOtherSources, v) { Prefs.vodOtherSources = it; LiveStore.refresh() } }
        item { Toggle("Open Live TV when the app starts", Prefs.startOnLive, v) { Prefs.startOnLive = it } }
        item { Toggle("Preview the highlighted channel", Prefs.livePreview, v) { Prefs.livePreview = it } }
        item {
            Cycle(
                "Xtream stream format", Prefs.liveHls,
                listOf(false to "MPEG-TS (recommended)", true to "HLS (m3u8)"), v,
            ) { Prefs.liveHls = it; LiveStore.refresh() }
        }

        item { Header("Playback") }
        item { Toggle("Auto link select (OK plays the best link)", Prefs.autoplay, v) { Prefs.autoplay = it } }
        item {
            Cycle(
                "Video quality", Prefs.maxResolution,
                listOf(2160 to "4K, then lower", 1080 to "1080p max", 720 to "720p max"), v,
            ) { Prefs.maxResolution = it }
        }
        item {
            Cycle(
                "HDR", Prefs.hdrPref,
                listOf("PREFER_DV" to "Prefer Dolby Vision", "PREFER_HDR10" to "Prefer HDR10", "ANY" to "No preference", "SDR_ONLY" to "SDR only"), v,
            ) { Prefs.hdrPref = it }
        }
        item {
            Cycle(
                "Source type", Prefs.preferRemux,
                listOf(true to "REMUX / BluRay first", false to "Smaller WEB files first"), v,
            ) { Prefs.preferRemux = it }
        }
        item {
            Cycle(
                "Audio quality", Prefs.audioPref,
                listOf("BEST" to "Atmos / TrueHD / DTS-HD first", "SURROUND" to "5.1 surround is fine", "STEREO" to "Stereo (TV speakers)", "ANY" to "No preference"), v,
            ) { Prefs.audioPref = it }
        }
        item {
            Cycle(
                "Max file size", Prefs.maxSizeGb,
                listOf(0 to "No limit", 5 to "5 GB", 10 to "10 GB", 20 to "20 GB", 40 to "40 GB", 60 to "60 GB", 80 to "80 GB"), v,
            ) { Prefs.maxSizeGb = it }
        }
        item { Toggle("Autoplay next episode", Prefs.autoplayNext, v) { Prefs.autoplayNext = it } }
        item {
            Cycle(
                "Skip intro & recap", Prefs.autoSkipIntro,
                listOf(false to "Show a Skip button", true to "Skip automatically"), v,
            ) { Prefs.autoSkipIntro = it }
        }
        item { Toggle("Match frame rate (smooth 24p films)", Prefs.matchFrameRate, v) { Prefs.matchFrameRate = it } }

        item { Header("Player & subtitles") }
        item {
            InfoRow(
                "Player",
                "DebridReel's built-in player (ExoPlayer): Dolby Vision, HDR10, 4K remux, Atmos/TrueHD passthrough",
            )
        }
        item {
            InfoRow(
                "Subtitles",
                "Off by default. ☰ Menu during playback shows English SRT and English SDH only (from the file or OpenSubtitles).",
            )
        }

        item { Header("Trailers") }
        item { Toggle("Autoplay trailers when browsing", Prefs.trailerAutoplay, v) { Prefs.trailerAutoplay = it } }
        item { Toggle("Trailer sound when browsing", Prefs.trailerSound, v) { Prefs.trailerSound = it } }

        item {
            Spacer(Modifier.height(16.dp))
            Text("DebridReel ${appVersion(app)} · keys are stored only on this TV", color = TextSecondary, fontSize = 12.sp)
        }
    }
}
}

private fun appVersion(app: AppState): String = runCatching {
    app.ctx.packageManager.getPackageInfo(app.ctx.packageName, 0).versionName ?: ""
}.getOrDefault("")

@Composable
private fun Header(text: String) {
    Text(text.uppercase(), color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(top = 16.dp, start = 8.dp))
}

@Composable
private fun KeyField(
    label: String,
    value: String,
    version: Int,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    onSave: (String) -> Unit,
) {
    var text by remember(version) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onSave(it) },
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary,
            focusedBorderColor = Color.White, unfocusedBorderColor = TextSecondary,
            focusedLabelColor = Color.White, unfocusedLabelColor = TextSecondary, cursorColor = Accent,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun SettingRow(label: String, value: String, switch: Boolean? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(28.dp))
            .background(if (focused) Color.White else Surface2)
            .dpadClickable(onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (focused) Color.Black else TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (value.isNotBlank()) Text(value, color = if (focused) Color.DarkGray else TextSecondary, fontSize = 12.sp, maxLines = 1)
        }
        if (switch != null) {
            Box(
                Modifier.size(40.dp, 22.dp).clip(RoundedCornerShape(11.dp))
                    .background(if (switch) Accent else Color.White.copy(alpha = 0.2f)).padding(3.dp),
                contentAlignment = if (switch) Alignment.CenterEnd else Alignment.CenterStart,
            ) { Box(Modifier.size(16.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)) }
        } else {
            Text("›", color = if (focused) Color.DarkGray else TextSecondary, fontSize = 20.sp)
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, version: Int, onChange: (Boolean) -> Unit) {
    var on by remember(version) { mutableStateOf(value) }
    SettingRow(label, if (on) "On" else "Off", switch = on) { on = !on; onChange(on) }
}

@Composable
private fun <T> Cycle(label: String, value: T, options: List<Pair<T, String>>, version: Int, onChange: (T) -> Unit) {
    var current by remember(version) { mutableStateOf(value) }
    val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
    SettingRow(label, options[idx].second) {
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
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary,
            focusedBorderColor = Color.White, unfocusedBorderColor = TextSecondary,
            focusedLabelColor = Color.White, unfocusedLabelColor = TextSecondary, cursorColor = Accent,
        ),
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Trakt: connected as ${Prefs.traktUser.ifBlank { "you" }}", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                TvButton("Sync now") { Trakt.syncNow(); app.showToast("Syncing with Trakt…") }
                TvButton("Disconnect") { Trakt.signOut() }
            }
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(if (c == null) "Connect Trakt" else "Get a new code") {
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
                status?.let { Text(it, color = TextSecondary, fontSize = 14.sp) }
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
