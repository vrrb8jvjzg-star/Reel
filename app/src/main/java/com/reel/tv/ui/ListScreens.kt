package com.reel.tv.ui

import androidx.compose.foundation.background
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

// ---------------- Sources ----------------

@Composable
fun SourcesScreen(app: AppState, s: Screen.Sources) {
    val header = s.title.name + if (s.season != null) " · S${s.season}:E${s.episode}" else ""
    Column(Modifier.fillMaxSize().background(Bg).padding(start = 56.dp, top = 32.dp, end = 56.dp)) {
        Text(header, color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("${s.found.sources.size} sources · best match first", color = TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(16.dp))
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(100); runCatching { first.requestFocus() } }
        // Debrid links first, then the IPTV provider's VOD as "Other sources".
        val indexed = s.found.sources.withIndex().toList()
        val debrid = indexed.filter { "VOD" !in it.value.tags }
        val vod = indexed.filter { "VOD" in it.value.tags }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 60.dp)) {
            if (debrid.isNotEmpty()) item("h1") { SourceHeader(Prefs.debridProvider.label.uppercase(), Accent) }
            items(debrid, key = { "d${it.index}" }) { (i, src) ->
                SourceRow(src, if (i == 0) first else null) {
                    Launcher.play(app.ctx, s.title, s.found, i, s.season, s.episode, s.episodeName)
                }
            }
            if (vod.isNotEmpty()) item("h2") { SourceHeader("OTHER SOURCES · IPTV VOD", TextSecondary) }
            items(vod, key = { "v${it.index}" }) { (i, src) ->
                SourceRow(src, if (i == 0) first else null) {
                    Launcher.play(app.ctx, s.title, s.found, i, s.season, s.episode, s.episodeName)
                }
            }
        }
    }
}

@Composable
private fun SourceHeader(text: String, color: Color) {
    Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
}

@Composable
private fun SourceRow(src: Source, fr: FocusRequester?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color.White else Surface2)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(150.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val res = when (src.resolution) { 2160 -> "4K"; 0 -> "?"; else -> "${src.resolution}p" }
                Badge(res, Accent)
                if ("VOD" in src.tags) Badge("VOD", Color.White.copy(alpha = 0.18f))
                when (src.cached) {
                    true -> Badge("⚡ Cached", Green)
                    false -> Badge("Not cached", Color.DarkGray)
                    null -> {}
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                src.tags.filter { it in setOf("DV", "HDR10+", "HDR", "REMUX") }.forEach {
                    Badge(it, if (it == "DV") Purple else if (it == "REMUX") Gold else Color.White.copy(alpha = 0.25f))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            val fg = if (focused) Color.Black else TextPrimary
            Text(src.release.ifBlank { src.name }, color = fg, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val extra = src.tags.filter { it in setOf("ATMOS", "TRUEHD", "DTS-HD", "HEVC", "AV1", "WEB", "BLURAY") }.joinToString(" · ")
            Text(
                listOf(src.sizeText, extra, src.addon).filter { it.isNotBlank() }.joinToString("   ·   "),
                color = if (focused) Color.DarkGray else TextSecondary, fontSize = 12.sp, maxLines = 1,
            )
        }
    }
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
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Search movies and shows") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary,
                focusedBorderColor = Color.White, unfocusedBorderColor = TextSecondary, cursorColor = Accent,
            ),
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
    Column(Modifier.fillMaxSize().padding(start = 40.dp, top = 12.dp, end = 40.dp)) {
        Text("My Watchlist", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        if (list.isEmpty()) Text("Nothing here yet. Add titles from their details page.", color = TextSecondary)
        PosterGrid(app, Screen.Watchlist.stateKey, list, defaultFirst = true)
    }
}

@Composable
private fun PosterGrid(app: AppState, screen: String, list: List<Title>, defaultFirst: Boolean = false) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 60.dp, start = 4.dp, end = 4.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(list, key = { _, t -> t.key }) { i, t ->
            PosterCard(app, screen, t, isDefault = defaultFirst && i == 0)
        }
    }
}
