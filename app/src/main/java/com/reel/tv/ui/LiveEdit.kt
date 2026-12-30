package com.reel.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.ChannelEdit
import com.reel.tv.data.live.Epg
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.Logos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// UHF-style channel and category management for Live TV: a side panel over the channel list.

/** Right-hand panel in its own window, so the D-pad can't wander off behind it. */
@Composable
internal fun SidePanel(onDismiss: () -> Unit, width: Int = 460, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier.padding(24.dp).width(width.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp)).background(Surface2.copy(alpha = 0.97f))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(22.dp))
                    .padding(22.dp),
            ) { content() }
        }
    }
}

@Composable
private fun PanelLabel(text: String) =
    Text(text.uppercase(), color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))

/** Full-width rounded row: label, optional subtitle, optional tick or chevron. */
@Composable
internal fun PanelButton(
    label: String,
    sub: String? = null,
    checked: Boolean? = null,
    chevron: Boolean = false,
    danger: Boolean = false,
    image: String? = null,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = when { focused -> Color.Black; danger -> Color(0xFFFF6B6B); else -> TextPrimary }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(16.dp))
            .background(if (focused) Color.White else Color.White.copy(alpha = 0.08f))
            .dpadClickable(onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (checked != null) {
            Box(
                Modifier.size(20.dp).clip(RoundedCornerShape(10.dp))
                    .border(2.dp, if (focused) Color.Black else TextSecondary, RoundedCornerShape(10.dp))
                    .background(if (checked) Accent else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) { if (checked) Icon(Icons.Default.Check, null, tint = OnAccent, modifier = Modifier.size(14.dp)) }
        }
        image?.let { AsyncImage(it, null, contentScale = ContentScale.Fit, modifier = Modifier.size(48.dp, 28.dp)) }
        Column(Modifier.weight(1f)) {
            Text(label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub?.let { Text(it, color = if (focused) Color.DarkGray else TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        if (chevron) Icon(Icons.Default.KeyboardArrowRight, null, tint = fg, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun PanelField(value: String, onChange: (String) -> Unit, placeholder: String, focusRequester: FocusRequester? = null, onDone: (() -> Unit)? = null) {
    TvTextField(
        value = value,
        onValueChange = onChange,
        placeholder = placeholder,
        shape = RoundedCornerShape(22.dp),
        idleBorder = Color.White.copy(alpha = 0.2f),
        onAction = onDone,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Search else androidx.compose.ui.text.input.ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth().then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
    )
}

@Composable
internal fun rememberAutoFocus(key: Any = Unit): FocusRequester {
    val fr = remember { FocusRequester() }
    LaunchedEffect(key) { delay(150); runCatching { fr.requestFocus() } }
    return fr
}

// ------------------------------------------------------------------ channel menu (☰ / hold OK on a channel)

@Composable
fun ChannelMenu(ch: Channel, group: String, isFav: Boolean, onEdit: () -> Unit, onCategories: () -> Unit, onDismiss: () -> Unit, onStreams: (() -> Unit)? = null) {
    val custom = LiveStore.isCustom(group)
    SidePanel(onDismiss) {
        Text(ch.name, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (ch.providerName != ch.name) Text("Provider Name: ${ch.providerName}", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item { PanelButton("Edit Channel", "Name, logo, guide source, guide offset", chevron = true, focusRequester = fr, onClick = onEdit) }
            if (onStreams != null) item {
                PanelButton("Streams…", "${ch.backups.size + 1} stream${if (ch.backups.isEmpty()) "" else "s"} · main and backups", chevron = true, onClick = onStreams)
            }
            item {
                PanelButton(if (isFav) "Remove From Favourites" else "Add To Favourites") { LiveStore.toggleFavourite(ch); onDismiss() }
            }
            item { PanelButton("Categories…", "Add to or remove from your own categories", chevron = true, onClick = onCategories) }
            if (custom) {
                item { PanelButton("Move Up") { LiveStore.moveInGroup(group, ch.key, -1); onDismiss() } }
                item { PanelButton("Move Down") { LiveStore.moveInGroup(group, ch.key, 1); onDismiss() } }
                item { PanelButton("Move To Top") { LiveStore.moveInGroupTo(group, ch.key, true); onDismiss() } }
                item { PanelButton("Move To Bottom") { LiveStore.moveInGroupTo(group, ch.key, false); onDismiss() } }
                item {
                    PanelButton("Remove from “${LiveStore.groupLabel(group)}”") { LiveStore.toggleInGroup(group, ch.key); onDismiss() }
                }
            }
            if (ch.key.startsWith("my:")) item {
                PanelButton("Remove Channel", "Takes it out of every category", danger = true) { LiveStore.removeChannel(ch.key); onDismiss() }
            } else item {
                PanelButton("Hide Channel", "Bring it back in Settings › Live TV", danger = true) { LiveStore.hideChannel(ch); onDismiss() }
            }
        }
    }
}

// ------------------------------------------------------------------ which of your categories a channel is in

@Composable
fun CategoryPicker(ch: Channel, onDismiss: () -> Unit) {
    val groups by LiveStore.customGroups.collectAsState()
    var naming by remember { mutableStateOf(false) }
    SidePanel(onDismiss) {
        Text("Categories", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(ch.name, color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item { PanelButton("New Category…", focusRequester = fr) { naming = true } }
            items(groups, key = { it.id }) { g ->
                val key = LiveStore.CUSTOM_PREFIX + g.id
                PanelButton(g.name, "${g.keys.size} channels", checked = ch.key in g.keys) { LiveStore.toggleInGroup(key, ch.key) }
            }
        }
        Spacer(Modifier.weight(1f))
        TvButton("Done", modifier = Modifier.fillMaxWidth(), onClick = onDismiss)
    }
    if (naming) {
        NameDialog("New Category", "", onDismiss = { naming = false }) { name ->
            LiveStore.createGroup(name, ch.key)
            naming = false
        }
    }
}

// ------------------------------------------------------------------ category menu (☰ / hold OK on a category)

@Composable
fun CategoryMenu(group: String, onRename: () -> Unit, onMove: () -> Unit, onDismiss: () -> Unit) {
    val custom = LiveStore.isCustom(group)
    SidePanel(onDismiss) {
        Text(LiveStore.groupLabel(group), color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(if (custom) "Your Category · ${LiveStore.channelsIn(group).size} Channels" else "From Your Playlist", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item {
                PanelButton("Lock Category", if (LiveStore.isProviderCat(group)) "Unlock It In Find Channels › Lock Categories" else "Unlock It In Settings › Live TV", focusRequester = fr) {
                    if (LiveStore.isProviderCat(group)) LiveStore.lockProviderCategory(group) else LiveStore.hideGroup(group)
                    onDismiss()
                }
            }
            if (custom) {
                item { PanelButton("Rename", onClick = onRename) }
            }
            if (custom || LiveStore.isProviderCat(group)) {
                item { PanelButton("Move Up Or Down", "▲ ▼ To Move, Then OK", onClick = onMove) }
            }
            item { PanelButton("Close", onClick = onDismiss) }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    SidePanel(onDismiss) {
        Text(title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        PanelLabel("Name")
        val fr = rememberAutoFocus()
        PanelField(text, { text = it }, "e.g. Sport", fr, onDone = { if (text.isNotBlank()) onSave(text) })
        Spacer(Modifier.height(16.dp))
        TvButton("Save", modifier = Modifier.fillMaxWidth()) { if (text.isNotBlank()) onSave(text) }
    }
}

// ------------------------------------------------------------------ channel editor

@Composable
fun ChannelEditor(ch: Channel, onDismiss: () -> Unit) {
    val original = remember(ch.key) { LiveStore.original(ch.key) ?: ch }
    val start = remember(ch.key) { LiveStore.editFor(ch.key) }
    var name by remember { mutableStateOf(ch.name) }
    var logo by remember { mutableStateOf(ch.logo) }
    var offset by remember { mutableIntStateOf(start.offsetMin) }
    var source by remember { mutableStateOf(start.epgSource) }
    var epgId by remember { mutableStateOf(start.epgId) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchKey by remember { mutableIntStateOf(0) }
    var pickingGuide by remember { mutableStateOf(false) }
    val all by LiveStore.channels.collectAsState()

    // Start with suggestions for the channel's own name, like UHF.
    LaunchedEffect(searchKey) {
        searching = true
        val term = query.ifBlank { original.name }
        // The channel's own logo straight away; the collection's matches follow when found.
        results = listOfNotNull(ch.logo, original.logo).distinct()
        results = listOfNotNull(ch.logo, original.logo) + runCatching { Logos.search(term, all) }.getOrDefault(emptyList())
        results = results.distinct()
        searching = false
    }

    fun save() {
        LiveStore.saveEdit(
            ch.key,
            ChannelEdit(
                name = name.trim().takeIf { it.isNotBlank() && it != original.name },
                logo = logo.takeIf { it != original.logo },
                epgSource = source,
                epgId = epgId,
                offsetMin = offset,
                hidden = false,
            ),
        )
        onDismiss()
    }

    SidePanel(onDismiss, width = 500) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
            item {
                PanelLabel("Name")
                val fr = rememberAutoFocus()
                PanelField(name, { name = it }, original.name, fr)
                if (name.trim() != original.name) Text("Provider Name: ${original.name}", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
            }
            item {
                PanelLabel("Thumbnail")
                PanelField(query, { query = it }, "URL or search term", onDone = { searchKey++ })
                Spacer(Modifier.height(8.dp))
                if (searching) Text("Searching…", color = TextSecondary, fontSize = 12.sp)
                else if (results.isEmpty()) Text("No logos found. Try a shorter name, or paste an image link.", color = TextSecondary, fontSize = 12.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(results, key = { it }) { url -> LogoChoice(url, selected = url == logo) { logo = url } }
                }
                if (logo != null) {
                    Row(Modifier.padding(top = 4.dp)) { TvButton("No Logo") { logo = null } }
                }
            }
            item {
                PanelLabel("EPG offset")
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.08f)).padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvButton("−") { offset -= 15 }
                    Text(
                        when {
                            offset == 0 -> "0 minutes"
                            offset % 60 == 0 -> "${if (offset > 0) "+" else ""}${offset / 60} hour${if (kotlin.math.abs(offset) == 60) "" else "s"}"
                            else -> "${if (offset > 0) "+" else ""}$offset minutes"
                        },
                        color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    TvButton("+") { offset += 15 }
                }
                Text("Moves this channel's guide earlier or later, in 15-minute steps.", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
            }
            item {
                PanelLabel("EPG source")
                PanelButton(
                    label = if (source == null && epgId == null) "Automatic" else LiveStore.guideLabel(source).let { if (source == null) "Any Guide" else it },
                    sub = epgId ?: "Matched by channel id, then by name",
                    chevron = true,
                ) { pickingGuide = true }
                Text(
                    "When a channel has no guide id, DebridReel guesses the guide channel by name.",
                    color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvButton("Save", modifier = Modifier.weight(1f), selected = true) { save() }
            TvButton("Reset") {
                LiveStore.saveEdit(ch.key, ChannelEdit())
                onDismiss()
            }
        }
    }

    if (pickingGuide) {
        GuidePicker(
            channelName = name.ifBlank { original.name },
            current = source to epgId,
            onDismiss = { pickingGuide = false },
        ) { s, id ->
            source = s; epgId = id; pickingGuide = false
        }
    }
}

@Composable
private fun LogoChoice(url: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(132.dp, 76.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = if (focused) 0.95f else 0.12f))
            .border(if (selected) 3.dp else 0.dp, if (selected) Accent else Color.Transparent, RoundedCornerShape(12.dp))
            .dpadClickable(onClick)
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(url, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        if (selected) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(12.dp)).background(Accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Check, "Selected", tint = OnAccent, modifier = Modifier.size(16.dp))
            }
        }
    }
}

// ------------------------------------------------------------------ choose the guide and the guide channel

@Composable
private fun GuidePicker(
    channelName: String,
    current: Pair<String?, String?>,
    onDismiss: () -> Unit,
    onPick: (source: String?, epgId: String?) -> Unit,
) {
    var source by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    val choices = remember { LiveStore.guideChoices() }

    SidePanel(onDismiss, width = 500) {
        val s = source
        if (s == null) {
            Text("EPG Source", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Pick A Guide, Then The Channel In It", color = TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            val fr = rememberAutoFocus()
            LazyColumn {
                item {
                    PanelButton("Automatic", "Match by channel id, then by name", checked = current.first == null && current.second == null, focusRequester = fr) {
                        onPick(null, null)
                    }
                }
                items(choices, key = { it.first }) { (key, label) ->
                    val n = Epg.guideChannels(key).size
                    PanelButton(label, if (n > 0) "$n channels" else "Not loaded yet · refresh the guide first", checked = current.first == key, chevron = true) {
                        source = key; filter = channelName
                    }
                }
                if (choices.isEmpty()) item { Text("No guides yet. Add a playlist with a guide, or an EPG source in Settings.", color = TextSecondary, fontSize = 13.sp) }
            }
        } else {
            val list = remember(s) { Epg.guideChannels(s) }
            val f = filter.trim().lowercase()
            val shown = remember(f, list) {
                if (f.isBlank()) list.take(300)
                else {
                    val words = f.split(' ').filter { it.isNotBlank() }
                    list.filter { g -> val t = (g.name + " " + g.id).lowercase(); words.all { it in t } }.take(300)
                }
            }
            Text(LiveStore.guideLabel(s), color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            val fr = rememberAutoFocus(s)
            PanelField(filter, { filter = it }, "Filter By Name", fr)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                item { PanelButton("Any Channel In This Guide", "Guess by name, but only from this guide", checked = current.first == s && current.second == null) { onPick(s, null) } }
                items(shown, key = { it.id }) { g ->
                    PanelButton(g.name.ifBlank { g.id }, g.id, checked = current.first == s && current.second == g.id) { onPick(s, g.id) }
                }
                if (shown.isEmpty()) item { Text("Nothing Matches “$filter”.", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            TvButton("Back To Guides", modifier = Modifier.fillMaxWidth()) { source = null }
        }
    }
}

// ------------------------------------------------------------------ find channels (search the provider's full list)

/**
 * Search every channel the provider has and add the ones you want. Each result is one channel with all its streams
 * (UHD, FHD, HD, SD…), added best first so the others become automatic backups. With [addTo], picking a result adds
 * its streams to that channel instead.
 */
@Composable
fun LiveFinder(onDismiss: () -> Unit, initial: String = "", addTo: String? = null) {
    val playlists by LiveStore.playlists.collectAsState()
    val mine by LiveStore.myChannels.collectAsState()
    var ready by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Loading The Provider's Channel List…") }
    var query by remember { mutableStateOf(initial) }
    var category by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<com.reel.tv.data.live.ProviderIndex.Group>>(emptyList()) }
    var cats by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var picking by remember { mutableStateOf<com.reel.tv.data.live.ProviderIndex.Group?>(null) }
    var choosing by remember { mutableStateOf<com.reel.tv.data.live.ProviderIndex.Group?>(null) }
    var chosen by remember { mutableStateOf<List<com.reel.tv.data.live.ProviderIndex.Entry>?>(null) }
    var locking by remember { mutableStateOf(false) }
    var lockVersion by remember { mutableStateOf(0) }
    var addingCategory by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val have = remember(mine) { mine.flatMap { m -> m.streams.map { it.pid + ":" + it.sid } }.toSet() }

    LaunchedEffect(Unit) {
        var all = com.reel.tv.data.live.ProviderIndex.load(playlists)
        if (all.isEmpty()) {
            status = "Fetching The Provider's Channel List (First Time Only)…"
            playlists.filter { it.type == com.reel.tv.data.live.PlaylistType.XTREAM }.forEach {
                runCatching { com.reel.tv.data.live.ProviderIndex.refresh(it) }.onFailure { e -> status = e.message ?: "Couldn't Load The Channel List" }
                runCatching { com.reel.tv.data.live.LiveStore.loadProviderCats() }
            }
            all = com.reel.tv.data.live.ProviderIndex.load(playlists)
        }
        cats = com.reel.tv.data.live.ProviderIndex.categories().sortedBy { it.first.lowercase() }
        ready = all.isNotEmpty()
        if (ready) status = "${"%,d".format(all.size)} Channels"
        // Out of date (over a day old): shown as it is straight away, and updated in the background.
        val stale = playlists.filter { it.type == com.reel.tv.data.live.PlaylistType.XTREAM && com.reel.tv.data.live.ProviderIndex.isStale(it.id) }
        if (ready && stale.isNotEmpty()) {
            stale.forEach { runCatching { com.reel.tv.data.live.ProviderIndex.refresh(it) } }
            runCatching { com.reel.tv.data.live.LiveStore.loadProviderCats() }
            all = com.reel.tv.data.live.ProviderIndex.load(playlists)
            cats = com.reel.tv.data.live.ProviderIndex.categories().sortedBy { it.first.lowercase() }
            if (all.isNotEmpty()) status = "${"%,d".format(all.size)} Channels"
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { com.reel.tv.data.live.ProviderIndex.release() } }
    LaunchedEffect(query, category, ready, lockVersion) {
        if (!ready) return@LaunchedEffect
        delay(250)
        results = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val c = category
            if (c != null) com.reel.tv.data.live.ProviderIndex.inCategory(c).filter { query.isBlank() || it.title.contains(query.trim(), true) }
            else com.reel.tv.data.live.ProviderIndex.search(query)
        }
    }
    LaunchedEffect(note) { if (note != null) { delay(2200); note = null } }

    Dialog(onDismissRequest = { if (category != null) category = null else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(com.reel.tv.ui.Bg.copy(alpha = 0.98f))) {
            Row(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 28.dp)) {
                Column(Modifier.width(280.dp).fillMaxHeight()) {
                    Text(if (addTo != null) "Add Streams" else "Find Channels", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(status, color = TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(14.dp))
                    val fr = rememberAutoFocus()
                    PanelField(query, { query = it }, "e.g. Sky Sports F1", fr, onDone = {})
                    Spacer(Modifier.height(10.dp))
                    if (addTo == null) {
                        PanelButton(if (category == null) "Browse Provider Categories" else "Back To Search", chevron = category == null) {
                            if (category == null) { category = ""; query = "" } else category = null
                        }
                        PanelButton("Lock Categories", "${com.reel.tv.data.live.ProviderIndex.locked.size} locked · left out of search", chevron = true) { locking = true }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (addTo != null) "OK adds that channel's streams as backups." else "OK adds a channel to one of your categories, with all its streams: the best plays, the rest take over if it fails.",
                        color = TextSecondary, fontSize = 12.sp,
                    )
                    note?.let { Text(it, color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
                }
                Spacer(Modifier.width(28.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    when {
                        !ready -> Text(status, color = TextSecondary, fontSize = 15.sp)
                        category == "" -> {
                            Text("Provider Categories · ${cats.size}", color = TextSecondary, fontSize = 13.sp)
                            Spacer(Modifier.height(8.dp))
                            LazyColumn {
                                items(cats.filter { query.isBlank() || it.first.contains(query.trim(), true) }, key = { it.first }) { (c, n) ->
                                    PanelButton(c, "$n Streams", chevron = true) { category = c; query = "" }
                                }
                            }
                        }
                        else -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (category != null) "$category · ${results.size} Channels" else if (query.isBlank()) "Type To Search" else "${results.size} Channels",
                                    color = TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f),
                                )
                                if (category != null && addTo == null && results.isNotEmpty()) TvButton("Add Whole Category") { addingCategory = true }
                            }
                            Spacer(Modifier.height(8.dp))
                            LazyColumn {
                                items(results, key = { it.key }) { g ->
                                    val added = g.entries.any { it.pid + ":" + it.sid in have }
                                    PanelButton(
                                        g.title + if (added) "  ·  Added" else "",
                                        "${g.labels.joinToString(" · ")}   ·   ${g.entries.size} Stream${if (g.entries.size == 1) "" else "s"}   ·   ${g.entries.first().cat}",
                                        image = g.entries.firstNotNullOfOrNull { it.icon },
                                    ) {
                                        choosing = g
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    choosing?.let { g ->
        StreamPicker(g, addLabel = if (addTo != null) "Add To Channel" else "Add Selected", onDismiss = { choosing = null }) { sel ->
            choosing = null
            if (addTo != null) { LiveStore.addStreams(addTo, sel); note = "Added ${sel.size} Streams" }
            else { chosen = sel; picking = g }
        }
    }
    picking?.let { g ->
        AddToCategory("Add “${g.title}” To…", onDismiss = { picking = null }, similarTo = g.title, onMerge = { key ->
            LiveStore.addStreams(key, chosen ?: g.entries)
            note = "Added ${chosen?.size ?: g.entries.size} Streams To ${LiveStore.myChannel(key)?.name}"
            picking = null
        }) { group ->
            LiveStore.addChannel(g, group, chosen)
            note = "Added ${g.title} · ${chosen?.size ?: g.entries.size} Streams"
            picking = null
        }
    }
    if (locking) CategoryLocker(onDismiss = { locking = false; lockVersion++; cats = com.reel.tv.data.live.ProviderIndex.categories() })
    if (addingCategory) {
        NameDialog("New Category From “$category”", com.reel.tv.data.live.ProviderIndex.titleOf(category.orEmpty().uppercase().replace(Regex("^\\W*[A-Z]{2,3}\\s*[:|]\\s*"), "")),
            onDismiss = { addingCategory = false }) { name ->
            val group = LiveStore.createGroup(name)
            LiveStore.addChannels(results, group)
            note = "Added ${results.size} Channels To $name"
            addingCategory = false
        }
    }
}

/** Pick one of your categories (or make a new one). */
@Composable
private fun AddToCategory(title: String, onDismiss: () -> Unit, similarTo: String? = null, onMerge: ((String) -> Unit)? = null, onPick: (String) -> Unit) {
    val groups by LiveStore.customGroups.collectAsState()
    val mine by LiveStore.myChannels.collectAsState()
    // Your channels with a similar name first (providers spell the same channel several ways).
    val words = similarTo.orEmpty().lowercase().split(' ').filter { it.length > 2 }
    val channels = remember(mine, similarTo) {
        mine.sortedByDescending { m -> words.count { m.name.lowercase().contains(it) } }
    }
    var naming by remember { mutableStateOf(false) }
    SidePanel(onDismiss) {
        Text(title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item { PanelButton("New Category…", focusRequester = fr) { naming = true } }
            items(groups, key = { it.id }) { g -> PanelButton(g.name, "${g.keys.size} Channels") { onPick(LiveStore.CUSTOM_PREFIX + g.id) } }
            if (onMerge != null && channels.isNotEmpty()) {
                item { PanelLabel("Or Add As Backups To One Of Your Channels") }
                items(channels, key = { "m" + it.id }) { m ->
                    PanelButton(m.name, "${m.streams.size} streams · re-sorted by quality and frame rate", image = m.logo) { onMerge(m.key) }
                }
            }
        }
    }
    if (naming) NameDialog("New Category", "", onDismiss = { naming = false }) { name -> naming = false; onPick(LiveStore.createGroup(name)) }
}

// ------------------------------------------------------------------ the streams behind one of your channels

@Composable
fun StreamsEditor(key: String, onAddMore: () -> Unit, onDismiss: () -> Unit) {
    val mine by LiveStore.myChannels.collectAsState()
    val m = mine.firstOrNull { it.key == key } ?: run { onDismiss(); return }
    var sel by remember { mutableStateOf<Int?>(null) }
    var testing by remember { mutableStateOf(false) }
    val results = remember { androidx.compose.runtime.mutableStateMapOf<String, com.reel.tv.data.live.StreamProbe.Result>() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SidePanel(onDismiss, width = 600) {
        Text("Streams", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("${m.name} · the first plays; the rest take over in order if it fails or buffers", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item { PanelButton("Add More Streams…", "Search the provider for backups", focusRequester = fr, onClick = onAddMore) }
            item {
                PanelButton(if (testing) "Testing…" else "Test All Streams", "One at a time · then Remove Failed to tidy up") {
                    if (testing) return@PanelButton
                    testing = true
                    scope.launch {
                        for (s in m.streams) {
                            val url = LiveStore.streamUrl(s) ?: continue
                            val pl = LiveStore.playlists.value.firstOrNull { it.id == s.pid }
                            results[s.pid + ":" + s.sid] = com.reel.tv.data.live.StreamProbe.probe(ctx, url, pl?.let { com.reel.tv.data.live.PlaylistLoader.headers(it) } ?: emptyMap())
                        }
                        // Keep what was measured, but not re-ordered: the order you've set stays as it is.
                        LiveStore.myChannel(key)?.let { cur ->
                            LiveStore.setStreams(key, cur.streams.map { s ->
                                results[s.pid + ":" + s.sid]?.takeIf { it.ok }?.let { s.copy(height = it.height, fps = it.fps) } ?: s
                            })
                        }
                        testing = false
                    }
                }
            }
            item {
                // Some providers' listings for a channel are an hour out. Cycles: As Sent → +1 Hour → -1 Hour.
                val label = when (m.guideShift) { 60 -> "Guide Times: 1 Hour Later"; -60 -> "Guide Times: 1 Hour Earlier"; else -> "Guide Times: As Sent" }
                PanelButton(label, "If The Guide Is Showing The Wrong Programme, Press To Shift It An Hour") {
                    LiveStore.setGuideShift(key, when (m.guideShift) { 0 -> 60; 60 -> -60; else -> 0 })
                }
            }
            if (results.values.any { !it.ok }) item {
                PanelButton("Remove Failed", danger = true) {
                    LiveStore.setStreams(key, m.streams.filter { results[it.pid + ":" + it.sid]?.ok != false }.ifEmpty { m.streams })
                }
            }
            items(m.streams.size, key = { m.streams[it].pid + ":" + m.streams[it].sid }) { i ->
                val s = m.streams[i]
                val r = results[s.pid + ":" + s.sid]
                val q = if (s.height > 0) "Measured ${s.height}p" + (if (s.fps > 0) " · ${s.fps} FPS" else "")
                    else com.reel.tv.data.live.ProviderIndex.labelOf(com.reel.tv.data.live.ProviderIndex.qualityOf(s.name)) +
                        com.reel.tv.data.live.ProviderIndex.fpsOf(s.name).let { if (it > 0) " · $it FPS" else "" } + " (From Name)"
                PanelButton(
                    (if (i == 0) "Main  ·  " else "Backup $i  ·  ") + s.name,
                    q + (if (m.guide == s.pid + ":" + s.sid) "   ·   TV Guide" else "") + "   ·   " +
                        (r?.let { (if (it.ok) "✓ " else "✗ ") + it.note } ?: "OK for options"),
                ) { sel = i }
            }
        }
    }
    sel?.let { i ->
        val s = m.streams.getOrNull(i) ?: run { sel = null; return@let }
        SidePanel({ sel = null }) {
            Text(s.name, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Spacer(Modifier.height(10.dp))
            val fr = rememberAutoFocus()
            fun set(l: List<com.reel.tv.data.live.StreamRef>) { LiveStore.setStreams(key, l); sel = null }
            val l = m.streams.toMutableList()
            LazyColumn {
                item { PanelButton("Make Main Stream", focusRequester = fr) { l.removeAt(i); l.add(0, s); set(l) } }
                item { PanelButton("Move Up") { if (i > 0) { l.removeAt(i); l.add(i - 1, s) }; set(l) } }
                item { PanelButton("Move Down") { if (i < l.size - 1) { l.removeAt(i); l.add(i + 1, s) }; set(l) } }
                item { PanelButton("Use For TV Guide", "Take the guide from this stream") { LiveStore.setGuideStream(key, s); sel = null } }
                item { PanelButton("Remove Stream", danger = true) { if (l.size > 1) { l.removeAt(i); set(l) } else sel = null } }
            }
        }
    }
}

// ------------------------------------------------------------------ lock provider categories you'll never need

/** Ticked = locked (left out of search and browse). Lock All, then untick the few you want. */
@Composable
private fun CategoryLocker(onDismiss: () -> Unit) {
    val all = remember { com.reel.tv.data.live.ProviderIndex.allCategories() }
    var locked by remember { mutableStateOf(com.reel.tv.data.live.ProviderIndex.locked) }
    var filter by remember { mutableStateOf("") }
    fun save(s: Set<String>) { locked = s; LiveStore.setLockedCategories(s) }
    val shown = all.filter { filter.isBlank() || it.first.contains(filter.trim(), true) }
    SidePanel(onDismiss, width = 560) {
        Text("Lock Categories", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("${locked.size} of ${all.size} locked · ticked ones are left out of search", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        val fr = rememberAutoFocus()
        PanelField(filter, { filter = it }, "Filter, e.g. UK or Sport", fr, onDone = {})
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            TvButton(if (filter.isBlank()) "Lock All" else "Lock These") { save(locked + shown.map { it.first }) }
            TvButton(if (filter.isBlank()) "Unlock All" else "Unlock These") { save(locked - shown.map { it.first }.toSet()) }
        }
        LazyColumn {
            items(shown, key = { it.first }) { (c, n) ->
                PanelButton(c, "$n Streams", checked = c in locked) { save(if (c in locked) locked - c else locked + c) }
            }
        }
    }
}

// ------------------------------------------------------------------ choose which streams of a channel to keep

/** Every stream of a channel, best first (quality, then frame rate): untick any you don't want, test them, add. */
@Composable
private fun StreamPicker(
    g: com.reel.tv.data.live.ProviderIndex.Group, addLabel: String, onDismiss: () -> Unit,
    onAdd: (List<com.reel.tv.data.live.ProviderIndex.Entry>) -> Unit,
) {
    val results = remember { androidx.compose.runtime.mutableStateMapOf<String, com.reel.tv.data.live.StreamProbe.Result>() }
    var testing by remember { mutableStateOf<String?>(null) }
    // Best first; once a test finishes, by what was measured (quality, then frame rate).
    val entries = remember(g, testing == null, results.size) {
        g.entries.sortedByDescending { e ->
            results[e.sid]?.takeIf { it.ok && it.height > 0 }?.let { com.reel.tv.data.live.StreamRef.qualityFromHeight(it.height) * 1000 + it.fps }
                ?: com.reel.tv.data.live.ProviderIndex.rank(e.name)
        }
    }
    var picked by remember { mutableStateOf(g.entries.map { it.sid }.toSet()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { job?.cancel() } }
    SidePanel({ job?.cancel(); onDismiss() }, width = 640) {
        Text(g.title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("${picked.size} of ${entries.size} streams selected · best first: quality, then frame rate", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        val fr = rememberAutoFocus()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            TvButton("$addLabel (${picked.size})", modifier = Modifier.focusRequester(fr)) {
                job?.cancel(); onAdd(entries.filter { it.sid in picked })
            }
            TvButton(if (testing != null) "Stop Test" else "Test All") {
                if (testing != null) { job?.cancel(); testing = null; return@TvButton }
                job = scope.launch {
                    // One at a time (providers often allow one connection); failures are unticked.
                    for (e in entries) {
                        if (results[e.sid] != null) continue
                        testing = e.sid
                        val url = LiveStore.streamUrl(com.reel.tv.data.live.StreamRef(e.pid, e.sid, e.name, e.epg)) ?: continue
                        val pl = LiveStore.playlists.value.firstOrNull { it.id == e.pid }
                        val r = com.reel.tv.data.live.StreamProbe.probe(ctx, url, pl?.let { com.reel.tv.data.live.PlaylistLoader.headers(it) } ?: emptyMap())
                        results[e.sid] = r
                        if (r.ok) LiveStore.measured[e.sid] = r.height to r.fps
                        if (!r.ok) picked = picked - e.sid
                    }
                    testing = null
                }
            }
            TvButton(if (picked.size == entries.size) "Select None" else "Select All") {
                picked = if (picked.size == entries.size) emptySet() else entries.map { it.sid }.toSet()
            }
        }
        LazyColumn {
            items(entries, key = { it.pid + ":" + it.sid }) { e ->
                val r = results[e.sid]
                PanelButton(
                    e.name,
                    e.spec + "   ·   " + when {
                        testing == e.sid -> "Testing…"
                        r == null -> e.cat
                        r.ok -> "✓ " + r.note
                        else -> "✗ " + r.note
                    },
                    checked = e.sid in picked,
                ) { picked = if (e.sid in picked) picked - e.sid else picked + e.sid }
            }
        }
    }
}
