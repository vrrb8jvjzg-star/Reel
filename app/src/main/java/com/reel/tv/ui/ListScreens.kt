package com.reel.tv.ui

import androidx.compose.foundation.background
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.Prefs
import androidx.compose.foundation.lazy.items
import com.reel.tv.data.Source
import com.reel.tv.data.Title
import com.reel.tv.data.Tmdb
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------- Sources ----------------

/** Quality groups down the left, the links for the chosen one on the right (design B). */
private enum class QGroup(val label: String) { UHD("4K"), FHD("1080p"), HD("720p"), OTHER("Other") }
private fun groupOf(s: Source) = when {
    s.resolution >= 2160 -> QGroup.UHD
    s.resolution >= 1080 -> QGroup.FHD
    s.resolution >= 720 -> QGroup.HD
    else -> QGroup.OTHER
}

@Composable
fun SourcesScreen(app: AppState, s: Screen.Sources) {
    val indexed = remember(s.found) { s.found.sources.withIndex().toList() }
    val groups = remember(indexed) { QGroup.values().map { g -> g to indexed.filter { groupOf(it.value) == g }
        // Choosing by hand: cached first, then biggest first (Play itself still picks by your preferences).
        .sortedWith(compareByDescending<IndexedValue<Source>> { it.value.cached == true }.thenByDescending { it.value.sizeBytes }) }.filter { it.second.isNotEmpty() } }
    var sel by rememberSaveable { mutableStateOf(groups.firstOrNull()?.first?.name ?: QGroup.UHD.name) }
    val tabFr = remember(groups) { groups.associate { it.first to FocusRequester() } }
    val listFirst = remember { FocusRequester() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Into the list (from a tab, or on arriving / coming back from the player): always the top link, scrolled to it
    // first — the top row may be scrolled out of view, and then it couldn't take focus (the page froze).
    fun toTop() = scope.launch {
        runCatching { listState.scrollToItem(0) }
        delay(40)
        runCatching { listFirst.requestFocus() }
    }
    LaunchedEffect(sel) { runCatching { listState.scrollToItem(0) } } // each tab's list starts at its top
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
            groups.firstOrNull()?.let { sel = it.first.name } // back to the first tab too
            toTop()
        } }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val cached = s.found.sources.count { it.cached == true }

    Column(Modifier.fillMaxSize().background(Bg).padding(start = 56.dp, top = 30.dp, end = 56.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(s.title.name, color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            if (s.season != null) {
                Spacer(Modifier.width(12.dp))
                Text("S${s.season}:E${s.episode}" + (s.episodeName?.let { "  ·  $it" } ?: ""), color = TextSecondary, fontSize = 16.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 2.dp), maxLines = 1)
            }
        }
        Text(
            "${s.found.sources.size} Sources" + (if (cached > 0) "  ·  $cached Cached Via ${Prefs.debridProvider.label}" else ""),
            color = TextSecondary, fontSize = 12.sp,
        )
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxSize()) {
            // Quality tabs: landing on one shows its links.
            Column(Modifier.width(150.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.forEach { (g, list) ->
                    var focused by remember { mutableStateOf(false) }
                    val on = sel == g.name
                    Row(
                        Modifier.fillMaxWidth().height(40.dp)
                            .focusRequester(tabFr.getValue(g))
                            .onFocusChanged { focused = it.isFocused; if (it.isFocused) sel = g.name }
                            .onPreviewKeyEvent { e ->
                                if (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) {
                                    toTop(); true
                                } else false
                            }
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (focused) Color.White else if (on) Color(0x1FFFFFFF) else Color.Transparent)
                            .border(1.dp, if (on && !focused) Color(0xB3FFFFFF) else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { sel = g.name }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val fg = if (focused) Color(0xFF0D0D10) else if (on) TextPrimary else TextSecondary
                        Text(g.label, color = fg, fontSize = 15.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text("${list.size}", color = if (focused) Color(0xFF555555) else TextSecondary, fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.width(24.dp))
            val list = groups.firstOrNull { it.first.name == sel }?.second.orEmpty()
            val back = tabFr[QGroup.valueOf(sel)]
            LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 60.dp)) {
                itemsIndexed(list, key = { _, it -> "${sel}:${it.index}" }) { n, (i, src) ->
                    SourceRow(src, if (n == 0) listFirst else null, back) {
                        Launcher.play(app.ctx, s.title, s.found, i, s.season, s.episode, s.episodeName)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRow(src: Source, fr: FocusRequester?, back: FocusRequester?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) Color(0xFF0D0D10) else TextPrimary
    val sub = if (focused) Color(0xFF5A5C64) else TextSecondary
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                // Left from any link goes back to its quality tab.
                if (e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN && back != null) {
                    runCatching { back.requestFocus() }; true
                } else false
            }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color(0xF2FFFFFF) else Color(0x0EFFFFFF))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                chipsFor(src).forEach { SourceChip(it, focused) }
            }
            when (src.cached) {
                true -> Text("⚡", color = if (focused) Color(0xFF1E9650) else Green, fontSize = 15.sp)
                false -> Text("Not Cached", color = sub, fontSize = 11.sp)
                null -> {}
            }
            if (src.sizeText.isNotBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(src.sizeText, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(src.release.ifBlank { src.name }, color = sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Source type · codec · Dolby Vision/HDR · audio, from what the link's name says. */
private fun chipsFor(s: Source): List<String> = buildList {
    val t = s.tags
    when {
        "VOD" in t -> add("VOD")
        "REMUX" in t -> add("REMUX")
        "BLURAY" in t -> add("BluRay")
        "WEB" in t -> add(if (Regex("(?i)webrip").containsMatchIn(s.release)) "WEBRip" else "WEB-DL")
        "CAM" in t -> add("CAM")
    }
    when {
        "AV1" in t -> add("AV1")
        "HEVC" in t -> add("HEVC")
        Regex("(?i)x264|h[ .]?264|avc").containsMatchIn(s.release) -> add("H.264")
    }
    if ("DV" in t) add("DV")
    if ("HDR10+" in t) add("HDR10+") else if ("HDR" in t) add("HDR10")
    val ch = when { "7.1" in t -> " 7.1"; "5.1" in t -> " 5.1"; else -> "" }
    when {
        "ATMOS" in t -> add("Atmos")
        "TRUEHD" in t -> add("TrueHD$ch")
        "DTS-HD" in t -> add("DTS-HD$ch")
        "DD+" in t -> add("DDP$ch")
        "DD" in t -> add("DD$ch")
        "DTS" in t -> add("DTS$ch")
    }
}

@Composable
private fun SourceChip(text: String, focused: Boolean) {
    Text(
        text, color = if (focused) Color(0xFF0D0D10) else TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(if (focused) Color(0x14000000) else Color(0x1FFFFFFF))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

// ---------------- Search ----------------

@Composable
fun SearchScreen(app: AppState) {
    val screen = Screen.Search.stateKey
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Title>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); if (!app.browsingNav) runCatching { fieldFocus.requestFocus() } }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(450)
        searching = true
        results = runCatching { Tmdb.search(query.trim()) }.getOrDefault(emptyList())
        searching = false
    }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, top = 12.dp, end = 40.dp)) {
        TvTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Search movies and shows",
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            modifier = Modifier.fillMaxWidth(0.6f).focusRequester(fieldFocus),
        )
        Spacer(Modifier.height(20.dp))
        if (searching && results.isEmpty()) Text("Searching…", color = TextSecondary)
        PosterGrid(app, screen, results)
    }
}

// ---------------- Watchlist ----------------

@Composable
fun WatchlistScreen(app: AppState) {
    val list by Library.watchlist.collectAsState()
    if (list.isEmpty()) {
        Text("Nothing Here Yet. Add Titles From Their Details Page.", color = TextSecondary, modifier = Modifier.padding(start = 40.dp, top = 24.dp))
        return
    }
    // Same as Home (like DebridStream): a Watchlist Movies row and a Watchlist Series row.
    val movies = remember(list) { list.filter { it.type == com.reel.tv.data.MediaType.MOVIE } }
    val shows = remember(list) { list.filter { it.type != com.reel.tv.data.MediaType.MOVIE } }
    NativeWatchlist(app, movies, shows)
}

@Composable
private fun PosterGrid(app: AppState, screen: String, list: List<Title>, defaultFirst: Boolean = false) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 60.dp, start = 12.dp, end = 12.dp), // room for the selected poster's lift and outline
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(list, key = { _, t -> t.key }) { i, t ->
            PosterCard(app, screen, t, isDefault = defaultFirst && i == 0)
        }
    }
}
