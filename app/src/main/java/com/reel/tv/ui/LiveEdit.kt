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

// UHF-style channel and category management for Live TV: a side panel over the channel list.

/** Right-hand panel in its own window, so the D-pad can't wander off behind it. */
@Composable
private fun SidePanel(onDismiss: () -> Unit, width: Int = 460, content: @Composable ColumnScope.() -> Unit) {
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
private fun PanelButton(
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
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(placeholder, color = TextSecondary) },
        shape = RoundedCornerShape(22.dp),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone?.invoke() }, onSearch = { onDone?.invoke() }),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Search else androidx.compose.ui.text.input.ImeAction.Done,
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary,
            focusedBorderColor = Color.White, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), cursorColor = Accent,
        ),
        modifier = Modifier.fillMaxWidth().then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
    )
}

@Composable
private fun rememberAutoFocus(key: Any = Unit): FocusRequester {
    val fr = remember { FocusRequester() }
    LaunchedEffect(key) { delay(150); runCatching { fr.requestFocus() } }
    return fr
}

// ------------------------------------------------------------------ channel menu (☰ / hold OK on a channel)

@Composable
fun ChannelMenu(ch: Channel, group: String, isFav: Boolean, onEdit: () -> Unit, onCategories: () -> Unit, onDismiss: () -> Unit) {
    val custom = LiveStore.isCustom(group)
    SidePanel(onDismiss) {
        Text(ch.name, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (ch.providerName != ch.name) Text("Provider name: ${ch.providerName}", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            item { PanelButton("Edit channel", "Name, logo, guide source, guide offset", chevron = true, focusRequester = fr, onClick = onEdit) }
            item {
                PanelButton(if (isFav) "Remove from favourites" else "Add to favourites") { LiveStore.toggleFavourite(ch); onDismiss() }
            }
            item { PanelButton("Categories…", "Add to or remove from your own categories", chevron = true, onClick = onCategories) }
            if (custom) {
                item { PanelButton("Move up") { LiveStore.moveInGroup(group, ch.key, -1); onDismiss() } }
                item { PanelButton("Move down") { LiveStore.moveInGroup(group, ch.key, 1); onDismiss() } }
                item {
                    PanelButton("Remove from “${LiveStore.groupLabel(group)}”") { LiveStore.toggleInGroup(group, ch.key); onDismiss() }
                }
            }
            item {
                PanelButton("Hide channel", "Bring it back in Settings › Live TV", danger = true) { LiveStore.hideChannel(ch); onDismiss() }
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
            item { PanelButton("New category…", focusRequester = fr) { naming = true } }
            items(groups, key = { it.id }) { g ->
                val key = LiveStore.CUSTOM_PREFIX + g.id
                PanelButton(g.name, "${g.keys.size} channels", checked = ch.key in g.keys) { LiveStore.toggleInGroup(key, ch.key) }
            }
        }
        Spacer(Modifier.weight(1f))
        TvButton("Done", modifier = Modifier.fillMaxWidth(), onClick = onDismiss)
    }
    if (naming) {
        NameDialog("New category", "", onDismiss = { naming = false }) { name ->
            LiveStore.createGroup(name, ch.key)
            naming = false
        }
    }
}

// ------------------------------------------------------------------ category menu (☰ / hold OK on a category)

@Composable
fun CategoryMenu(group: String, onRename: () -> Unit, onDismiss: () -> Unit) {
    val custom = LiveStore.isCustom(group)
    SidePanel(onDismiss) {
        Text(LiveStore.groupLabel(group), color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(if (custom) "Your category · ${LiveStore.channelsIn(group).size} channels" else "From your playlist", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        val fr = rememberAutoFocus()
        LazyColumn {
            if (custom) {
                item { PanelButton("Rename", focusRequester = fr, onClick = onRename) }
                item { PanelButton("Move up") { LiveStore.moveGroup(group, -1); onDismiss() } }
                item { PanelButton("Move down") { LiveStore.moveGroup(group, 1); onDismiss() } }
                item { PanelButton("Delete category", "The channels stay in your playlist", danger = true) { LiveStore.deleteGroup(group); onDismiss() } }
            } else {
                item {
                    PanelButton("Copy to a new category", "Makes an editable copy you can reorder", focusRequester = fr) {
                        val key = LiveStore.createGroup(LiveStore.groupLabel(group).substringAfterLast(" · "))
                        LiveStore.channelsIn(group).forEach { LiveStore.toggleInGroup(key, it.key) }
                        onDismiss()
                    }
                }
                item { PanelButton("Hide category", "Bring it back in Settings › Live TV", danger = true) { LiveStore.hideGroup(group); onDismiss() } }
            }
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
        results = listOfNotNull(original.logo) + runCatching { Logos.search(term, all) }.getOrDefault(emptyList())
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
                if (name.trim() != original.name) Text("Provider name: ${original.name}", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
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
                    Row(Modifier.padding(top = 4.dp)) { TvButton("No logo") { logo = null } }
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
                    label = if (source == null && epgId == null) "Automatic" else LiveStore.guideLabel(source).let { if (source == null) "Any guide" else it },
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
            Text("EPG source", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Pick a guide, then the channel in it", color = TextSecondary, fontSize = 12.sp)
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
            PanelField(filter, { filter = it }, "Filter by name", fr)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                item { PanelButton("Any channel in this guide", "Guess by name, but only from this guide", checked = current.first == s && current.second == null) { onPick(s, null) } }
                items(shown, key = { it.id }) { g ->
                    PanelButton(g.name.ifBlank { g.id }, g.id, checked = current.first == s && current.second == g.id) { onPick(s, g.id) }
                }
                if (shown.isEmpty()) item { Text("Nothing matches “$filter”.", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            TvButton("Back to guides", modifier = Modifier.fillMaxWidth()) { source = null }
        }
    }
}
