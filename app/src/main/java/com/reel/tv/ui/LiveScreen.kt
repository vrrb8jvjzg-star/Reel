package com.reel.tv.ui

import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import android.view.KeyEvent
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import com.reel.tv.data.ConfigServer
import com.reel.tv.data.Prefs
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.Epg
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.LiveConn
import com.reel.tv.data.live.Programme
import com.reel.tv.player.LiveMedia
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Material "tv" icon (not in icons-core). */
val TvIcon: ImageVector by lazy {
    ImageVector.Builder("Tv", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = addPathNodes(
                "M21,3H3c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h5v2h8v-2h5c1.1,0 1.99,-0.9 1.99,-2L23,5c0,-1.1 -0.9,-2 -2,-2zM21,17H3V5h18v12z"
            ),
            fill = SolidColor(Color.Black),
        )
        .build()
}

private val hm = SimpleDateFormat("HH:mm", Locale.UK)
fun timeOf(t: Long): String = hm.format(Date(t))
fun timeRange(p: Programme) = "${timeOf(p.start)}–${timeOf(p.stop)}"

/** The clock as state, for screens that want to read it only in the few places that move. */
@Composable
fun rememberClockState(periodMs: Long = 30_000): androidx.compose.runtime.State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) {
        while (true) { delay(periodMs); now.longValue = System.currentTimeMillis() }
    }
    return now
}

@Composable
fun rememberClock(periodMs: Long = 30_000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) {
        while (true) { delay(periodMs); now = System.currentTimeMillis() }
    }
    return now
}

@Composable
fun LiveScreen(app: AppState) {
    LaunchedEffect(Unit) { LiveStore.ensureLoaded() }
    val screen = Screen.Live.stateKey
    val playlists by LiveStore.playlists.collectAsState()
    val channels by LiveStore.channels.collectAsState()
    val favs by LiveStore.favourites.collectAsState()
    val recents by LiveStore.recents.collectAsState()
    val status by LiveStore.status.collectAsState()
    val epgStatus by Epg.status.collectAsState()
    val epgVersion by Epg.version.collectAsState()
    val clock = rememberClock()

    if (playlists.isEmpty()) {
        LiveSetupPrompt(app)
        return
    }

    val custom by LiveStore.customGroups.collectAsState()
    val hidden by LiveStore.hiddenGroups.collectAsState()
    val providerCats by LiveStore.providerCats.collectAsState()
    val catVersion by LiveStore.catVersion.collectAsState()
    val groups = remember(channels, custom, hidden, providerCats) { LiveStore.groups() }
    // Coming back from the guide: All Channels, on the channel that was previewing there.
    val cameBack = LiveStore.lastPreview.value
    var group by rememberSaveable { mutableStateOf(LiveStore.GROUP_ALL) }
    LaunchedEffect(Unit) { if (cameBack != null) { group = LiveStore.GROUP_ALL; app.rememberFocus(screen, cameBack) } }
    LaunchedEffect(groups) { if (group !in groups) group = LiveStore.GROUP_ALL }
    val list = remember(channels, group, favs, recents, custom, catVersion) { LiveStore.channelsIn(group) }

    // Channel and category management (UHF-style)
    var menuFor by remember { mutableStateOf<Channel?>(null) }
    var editing by remember { mutableStateOf<Channel?>(null) }
    var categoriesFor by remember { mutableStateOf<Channel?>(null) }
    var groupMenu by remember { mutableStateOf<String?>(null) }
    // Your categories sit under All Channels, opened and closed with OK on All Channels.
    var expanded by rememberSaveable { mutableStateOf(false) }
    // A category being moved: ▲ ▼ move it, OK or Back puts it down.
    var moving by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = moving != null) { moving = null }
    var renaming by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf<Channel?>(null) }
    var previewOn by remember { mutableStateOf(true) }
    var finder by remember { mutableStateOf<String?>(null) }
    var streamsFor by remember { mutableStateOf<String?>(null) }
    var addStreamsTo by remember { mutableStateOf<Pair<String, String>?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) previewOn = true }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // The preview stays on the top channel (or the one picked with OK) while scrolling.
    // It only changes with OK on a channel, never by moving around the categories.
    var previewCh by remember { mutableStateOf(cameBack?.let { k -> channels.firstOrNull { it.key == k } }) }
    val firstOfAll = remember(channels) { LiveStore.channelsIn(LiveStore.GROUP_ALL).firstOrNull() }
    val previewing = previewCh ?: firstOfAll
    LaunchedEffect(previewing?.key) { previewing?.let { LiveStore.lastPreview.value = it.key } }
    // The provider's categories, opened and closed with OK on Other Categories.
    var otherExpanded by rememberSaveable { mutableStateOf(false) }
    val sideScope = rememberCoroutineScope()
    var groupJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val channelState = rememberLazyListState()
    var lastGroup by rememberSaveable { mutableStateOf(group) }
    LaunchedEffect(group) {
        if (group != lastGroup) { channelState.scrollToItem(0); lastGroup = group }
    }

    Row(Modifier.fillMaxSize().padding(start = 32.dp, top = 6.dp, end = 24.dp)) {
        // ---- groups
        Column(Modifier.width(190.dp).fillMaxHeight()) {
            Text("Live TV", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            // The TV Guide always shows All Channels.
            TvButton("TV Guide", icon = Icons.Default.DateRange) { app.push(Screen.Guide(LiveStore.GROUP_ALL)) }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton("", icon = Icons.Default.Search) { finder = "" }
                TvButton("", icon = Icons.Default.Add) { creating = true }
                TvButton("", icon = Icons.Default.Refresh) { LiveStore.refresh() }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                val top = listOf(LiveStore.GROUP_FAVOURITES, LiveStore.GROUP_ALL)
                val OTHER = "__other__"
                val provider = groups.filter { LiveStore.isProviderCat(it) }
                val yours = groups.filter { it !in top && !LiveStore.isProviderCat(it) }
                // Favourites · All Channels (your categories under it) · Other Categories (the provider's under it)
                val shown = groups.filter { it in top } +
                    (if (expanded) yours else emptyList()) +
                    (if (provider.isNotEmpty()) listOf(OTHER) else emptyList()) +
                    (if (otherExpanded) provider else emptyList())
                items(shown, key = { it }) { g ->
                    val isAll = g == LiveStore.GROUP_ALL
                    val isOther = g == OTHER
                    GroupItem(
                        if (isOther) "Other Categories" else LiveStore.groupLabel(g), selected = g == group,
                        indent = g !in top && !isOther,
                        chevron = when { isAll -> expanded; isOther -> otherExpanded; else -> null },
                        moving = moving == g,
                        onMove = { d -> LiveStore.moveGroup(g, d) },
                        onMoveDone = { moving = null },
                        // The list switches once you pause on a category (not at every step of a scroll).
                        onFocus = {
                            groupJob?.cancel()
                            if (!isOther) groupJob = sideScope.launch { kotlinx.coroutines.delay(220); group = g }
                        },
                        onMenu = { if (g !in top && !isOther) groupMenu = g },
                    ) {
                        when {
                            isOther -> otherExpanded = !otherExpanded
                            isAll -> { group = g; expanded = !expanded }
                            else -> group = g
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))

        // ---- channels
        Column(Modifier.width(340.dp).fillMaxHeight()) {
            Text("${LiveStore.groupLabel(group)} · ${list.size}", color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            if (list.isEmpty() && !(LiveStore.isProviderCat(group) && channels.isNotEmpty())) {
                Text(
                    when {
                        channels.isEmpty() -> status ?: "Loading Channels…"
                        group == LiveStore.GROUP_FAVOURITES -> "Hold OK (or press ☰) on any channel to add it to your favourites."
                        LiveStore.isCustom(group) -> "Empty for now. Hold OK on any channel › Categories… to add it here."
                        group == LiveStore.GROUP_RECENT -> "Channels you watch will show up here."
                        else -> "No Channels In This Group."
                    },
                    color = TextSecondary, fontSize = 14.sp,
                )
            }
            LazyColumn(state = channelState, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(bottom = 60.dp)) {
                itemsIndexed(list, key = { _, c -> c.key }) { i, c ->
                    val now = remember(c.key, clock, epgVersion) { Epg.now(c, clock) }
                    ChannelRow(
                        app, screen, c, now, clock,
                        isFav = c.key in favs,
                        isDefault = i == 0,
                        onFocus = { focused = c },
                        onMenu = { menuFor = c },
                        // OK once previews the channel; OK on the channel already previewing watches it.
                        onClick = {
                            if (c.key == previewing?.key) { previewOn = false; app.playLive(c, group) }
                            else previewCh = c
                        },
                    )
                }
            }
        }
        Spacer(Modifier.width(16.dp))

        // ---- preview + programme info
        Column(Modifier.weight(1f).fillMaxHeight()) {
            LivePreview(
                // Paused while any menu or editor is open: the preview plus a panel was too much for this TV.
                previewing, enabled = previewOn && Prefs.livePreview && finder == null && streamsFor == null && addStreamsTo == null &&
                    menuFor == null && editing == null && categoriesFor == null && groupMenu == null && renaming == null && !creating,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.height(12.dp))
            focused?.let { ch ->
                val now = remember(ch.key, clock, epgVersion) { Epg.now(ch, clock) }
                val next = remember(ch.key, clock, epgVersion) { Epg.next(ch, clock) }
                Text("${ch.number}  ${ch.name}", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                if (now != null) {
                    Text(now.title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    Text(timeRange(now), color = TextSecondary, fontSize = 12.sp)
                    ProgressLine(now.progress(clock), Modifier.padding(vertical = 6.dp))
                    if (now.desc.isNotBlank()) Text(now.desc, color = TextSecondary, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(if (epgStatus != null) epgStatus!! else "No Guide Information", color = TextSecondary, fontSize = 13.sp)
                }
                next?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("Next  ${timeOf(it.start)}  ${it.title}", color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.weight(1f))
            val footer = listOfNotNull(status, epgStatus).joinToString("  ·  ")
            Text(
                if (moving != null) "▲ ▼ To Move  ·  OK When Done" else footer.ifBlank { "OK To Watch  ·  Hold OK Or ☰ For Options  ·  + For A New Category" },
                color = TextSecondary, fontSize = 11.sp, modifier = Modifier.padding(bottom = 16.dp),
            )
        }
    }

    menuFor?.let { c ->
        ChannelMenu(
            c, group, isFav = c.key in favs,
            onEdit = { menuFor = null; editing = c },
            onCategories = { menuFor = null; categoriesFor = c },
            onDismiss = { menuFor = null },
            onStreams = if (c.key.startsWith("my:")) ({ menuFor = null; streamsFor = c.key }) else null,
        )
    }
    editing?.let { c -> ChannelEditor(c) { editing = null } }
    categoriesFor?.let { c -> CategoryPicker(c) { categoriesFor = null } }
    groupMenu?.let { g -> CategoryMenu(g, onRename = { groupMenu = null; renaming = g }, onMove = { groupMenu = null; moving = g }) { groupMenu = null } }
    renaming?.let { g ->
        NameDialog("Rename Category", LiveStore.groupLabel(g), onDismiss = { renaming = null }) { LiveStore.renameGroup(g, it); renaming = null }
    }
    finder?.let { q -> LiveFinder(onDismiss = { finder = null }, initial = q) }
    streamsFor?.let { k ->
        StreamsEditor(k, onAddMore = { addStreamsTo = k to (LiveStore.myChannel(k)?.name ?: "") }) { streamsFor = null }
    }
    addStreamsTo?.let { (k, name) -> LiveFinder(onDismiss = { addStreamsTo = null }, initial = name, addTo = k) }
    if (creating) {
        NameDialog("New Category", "", onDismiss = { creating = false }) { group = LiveStore.createGroup(it); creating = false }
    }
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, dark: Boolean = false) {
    Box(modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (dark) Color.Black.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.2f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Accent))
    }
}

@Composable
private fun GroupItem(
    name: String,
    selected: Boolean,
    indent: Boolean,
    chevron: Boolean?,
    moving: Boolean,
    onMove: (Int) -> Unit,
    onMoveDone: () -> Unit,
    onFocus: () -> Unit,
    onMenu: () -> Unit,
    onSelect: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = when { moving -> Color.Black; focused -> Color.Black; selected -> TextPrimary; else -> TextSecondary }
    // While moving a category, the list follows it, so it never slides out of sight past the bottom (or top).
    val inView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var moves by remember { mutableStateOf(0) }
    LaunchedEffect(moves) {
        if (moves == 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        inView.bringIntoView()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = if (indent) 14.dp else 0.dp)
            .bringIntoViewRequester(inView)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && !moving) onFocus() }
            .clip(RoundedCornerShape(8.dp))
            .background(when { moving -> Gold; focused -> Color.White; selected -> Color.White.copy(alpha = 0.1f); else -> Color.Transparent })
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent
                if (moving) {
                    when (k.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> { if (k.action == KeyEvent.ACTION_DOWN) { onMove(-1); moves++ }; true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> { if (k.action == KeyEvent.ACTION_DOWN) { onMove(1); moves++ }; true }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK -> {
                            if (k.action == KeyEvent.ACTION_UP) onMoveDone(); true
                        }
                        else -> true
                    }
                } else if (k.keyCode == KeyEvent.KEYCODE_MENU) {
                    if (k.action == KeyEvent.ACTION_UP) onMenu()
                    true
                } else false
            }
            .dpadClickable(onSelect, onLongClick = onMenu)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (moving) Text("↕ ", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(
            name, color = fg, fontSize = 14.sp,
            fontWeight = if (selected || moving) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (chevron != null) Icon(
            if (chevron) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
            contentDescription = null, tint = fg, modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ChannelRow(
    app: AppState,
    screen: String,
    ch: Channel,
    now: Programme?,
    clock: Long,
    isFav: Boolean,
    isDefault: Boolean,
    onFocus: () -> Unit,
    onMenu: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fr = rememberRestoringFocus(app, screen, ch.key, isDefault)
    val fg = if (focused) Color.Black else TextPrimary
    val sub = if (focused) Color.DarkGray else TextSecondary
    Row(
        Modifier
            .fillMaxWidth()
            .height(58.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MENU) {
                    if (ev.nativeKeyEvent.action == KeyEvent.ACTION_UP) onMenu()
                    true
                } else false
            }
            .focusRequester(fr)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) { app.rememberFocus(screen, ch.key); onFocus() }
            }
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) Color.White else Surface2.copy(alpha = 0.6f))
            .dpadClickable(onClick, onLongClick = onMenu)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${ch.number}", color = sub, fontSize = 12.sp, modifier = Modifier.width(34.dp))
        // On its own dark plate, so logos with white lettering (TNT Sports) still show on the white focused row.
        ChannelLogo(ch, Modifier.width(60.dp).height(38.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF161A24)).padding(3.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(ch.name, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                Text(now.title, color = sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProgressLine(now.progress(clock), Modifier.padding(top = 3.dp), dark = focused)
            }
        }
        if (isFav) Text("★", color = Gold, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
fun ChannelLogo(ch: Channel, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (ch.logo != null) {
            AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Text(ch.name.take(3).uppercase(), color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Small live preview of the focused channel, started after a short pause so scrolling stays fast. */
@OptIn(UnstableApi::class)
@Composable
fun LivePreview(ch: Channel?, enabled: Boolean, modifier: Modifier = Modifier, showLogo: Boolean = true, delayMs: Long = 900) {
    val ctx = LocalContext.current
    val player = remember { ExoPlayer.Builder(ctx).setLoadControl(LiveMedia.liveLoadControl()).build() }
    var showing by remember { mutableStateOf(false) }
    // Bumped when you come back (from the player), so the preview starts again.
    var resumed by remember { mutableStateOf(0) }
    // The first preview starts straight away; after that a short pause, so scrolling stays quick.
    var startedOnce by remember { mutableStateOf(false) }
    val stopPreview = remember { { player.stop(); player.clearMediaItems(); showing = false } }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    val alpha by animateFloatAsState(if (showing) 1f else 0f, tween(300), label = "previewAlpha")

    val failed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { showing = true }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed.set(true) }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (v.height > 0 && v.width > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); LiveConn.drop(player); player.release() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { stopPreview(); LiveConn.drop(player) } else if (e == Lifecycle.Event.ON_START) resumed++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(ch?.key, enabled, resumed) {
        stopPreview()
        LiveConn.drop(player)
        if (ch == null || !enabled) return@LaunchedEffect
        delay(if (startedOnce) delayMs else 0L)
        startedOnce = true
        // Like the full-screen player: a stream that errors, or shows nothing new for about 6 seconds (stuck
        // buffering or black and silent), is swapped for the channel's next one. Each is tried once.
        for (url in LiveStore.previewUrls(ch)) {
            failed.set(false)
            LiveConn.take(player, stopPreview)
            val hls = url.contains(".m3u8")
            val bytesIn = java.util.concurrent.atomic.AtomicLong()
            player.setMediaSource(LiveMedia.source(url, LiveStore.headersFor(ch), hls = hls, bytesIn = bytesIn))
            player.prepare()
            player.playWhenReady = true
            var last = -1L
            var still = 0
            // Same no-data rule as the player: a provider that's down but still "playing" a frozen picture or a
            // holding slate brings in almost nothing (under 200 kbit/s over 6 s, or 10 s for HLS).
            val window = ArrayDeque<Pair<Long, Long>>()
            val span = if (hls) 10_000L else 6_000L
            while (true) {
                delay(2_000)
                if (failed.get()) break
                // Stopped by something else (the full-screen player took the stream, or the app went away): stop
                // here too, never take it back.
                if (player.playbackState == Player.STATE_IDLE) return@LaunchedEffect
                val drawn = (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0).toLong()
                if (drawn != last) { last = drawn; still = 0 } else if (++still >= 3) break
                if (player.playbackState != Player.STATE_READY) { window.clear(); continue }
                val t = android.os.SystemClock.elapsedRealtime()
                if (!player.isLoading) { window.clear(); continue }
                window.addLast(t to bytesIn.get())
                while (window.size > 1 && t - window.first().first > span + 1_000) window.removeFirst()
                if (t - window.first().first >= span - 500 && LiveMedia.starved(window)) break
            }
            // However it failed (error, frozen, or no data), it's skipped for the rest of the session, here and in
            // the full-screen player.
            com.reel.tv.player.LivePlayerActivity.deadStreams.add(url)
            player.stop()
            showing = false
        }
    }

    Box(modifier.background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
        if (ch != null && !showing && showLogo) ChannelLogo(ch, Modifier.size(140.dp, 80.dp))
        AndroidView(
            factory = { c -> TextureView(c).also { player.setVideoTextureView(it) } },
            modifier = Modifier.coverFill(ratio).alpha(alpha),
        )
    }
}

/** Favourite channel tile for the Home screen. */
@Composable
fun ChannelTile(app: AppState, screen: String, ch: Channel, clock: Long, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val now = Epg.now(ch, clock)
    Column(Modifier.width(208.dp)) {
        TvCard(app, screen, "ch:" + ch.key, width = 208.dp, height = 117.dp, onFocus = onFocus, onClick = onClick) {
            Box(Modifier.fillMaxSize().background(Surface2).padding(18.dp), contentAlignment = Alignment.Center) {
                ChannelLogo(ch, Modifier.fillMaxSize())
            }
            if (now != null) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()) { ProgressLine(now.progress(clock)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(ch.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(now?.title ?: "Live", color = TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LiveSetupPrompt(app: AppState) {
    val url = remember { ConfigServer.url() }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); if (!app.browsingNav) runCatching { fr.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(start = 120.dp, top = 80.dp, end = 80.dp)) {
        Text("Live TV", color = TextPrimary, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("Add your IPTV provider: an Xtream Codes login (server, username, password) or an M3U playlist link.", color = TextSecondary, fontSize = 16.sp)
        Spacer(Modifier.height(20.dp))
        if (url != null) {
            Text("Easiest: On Your Phone, Open", color = TextSecondary, fontSize = 15.sp)
            Text(url, color = Accent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(20.dp))
        }
        Row {
            TvButton("Open Settings", icon = Icons.Default.Settings, focusRequester = fr) { app.setRoot(Screen.Settings) }
        }
    }
}
