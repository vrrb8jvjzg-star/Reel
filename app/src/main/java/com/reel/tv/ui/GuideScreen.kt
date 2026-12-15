package com.reel.tv.ui

import android.view.KeyEvent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import com.reel.tv.data.Prefs
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.Epg
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.Programme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SLOT = 30 * 60_000L
private const val SPAN_MIN = 150
private const val SPAN = SPAN_MIN * 60_000L

/**
 * EPG grid: channels down the side, 2½ hours across. Move right/left past the edge to page through time;
 * OK on a live programme watches it, on a past one plays catch-up (where the provider offers it).
 */
@Composable
fun GuideScreen(app: AppState, group: String) {
    LaunchedEffect(Unit) { LiveStore.ensureLoaded() }
    val screen = "guide:$group"
    val channels by LiveStore.channels.collectAsState()
    val favs by LiveStore.favourites.collectAsState()
    val epgVersion by Epg.version.collectAsState()
    // The clock is read only where it's needed (the now line, and each row when what's on changes), so the
    // whole guide isn't redrawn every minute.
    val clockState = rememberClockState(60_000)
    // Always every channel (not Favourites / Recently Watched).
    val list = remember(channels, favs) { LiveStore.channelsIn(LiveStore.GROUP_ALL) }
    // What's focused, for the preview and details at the top.
    // Held in state objects read only by the top panel, so moving around redraws just that panel, not every row.
    val focusCh = remember { mutableStateOf<Channel?>(null) }
    val focusProg = remember { mutableStateOf<Programme?>(null) }
    // The preview stays on the top channel (or the one picked with OK) while moving around.
    val previewCh = remember { mutableStateOf(LiveStore.lastPreview.value?.let { k -> list.firstOrNull { it.key == k } }) }
    val firstCh = list.firstOrNull()
    // Each row's "on now" cell, so ▲ ▼ land on what's showing rather than the first programme.
    val liveFocus = remember { HashMap<String, FocusRequester>() }

    val base by remember { derivedStateOf { clockState.value - clockState.value % SLOT } }
    val maxCatchup = remember(list) { list.maxOfOrNull { it.catchupDays } ?: 0 }
    val minStart = if (maxCatchup > 0) base - maxCatchup * 24 * 3600_000L else base - SLOT
    val maxStart = base + 30 * 3600_000L
    var windowStart by rememberSaveable { mutableLongStateOf(base) }
    val day = remember(windowStart) { SimpleDateFormat("EEE d MMM", Locale.UK).format(Date(windowStart)) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Bg).padding(start = 24.dp, top = 20.dp, end = 16.dp)) {
        val nameW = 200.dp
        val gridW = maxWidth - nameW
        val minuteW = gridW / SPAN_MIN.toFloat()

        Column(Modifier.fillMaxSize()) {
            // ---- preview and details of the focused channel
            // One subtle bordered box around the preview and programme details.
            val previewing = previewCh.value ?: firstCh
            LaunchedEffect(previewing?.key) { previewing?.let { LiveStore.lastPreview.value = it.key } }
            GuideTopPanel(previewing, focusCh, focusProg, list)
            Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(nameW)) {
                    Text("All Channels", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(day, color = TextSecondary, fontSize = 11.sp)
                }
                Box(Modifier.width(gridW).fillMaxHeight()) {
                    for (i in 0 until SPAN_MIN / 30) {
                        Text(
                            timeOf(windowStart + i * SLOT),
                            color = TextSecondary, fontSize = 12.sp,
                            modifier = Modifier.offset(x = minuteW * (i * 30f)).align(Alignment.CenterStart).padding(start = 4.dp),
                        )
                    }
                }
            }
            if (list.isEmpty()) Text("No Channels In This Group.", color = TextSecondary)
            LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
                itemsIndexed(list, key = { _, c -> c.key }) { i, ch ->
                    // epgVersion is read so rows refresh when the guide finishes loading.
                    val progs = remember(ch.key, windowStart, epgVersion) { Epg.between(ch, windowStart, windowStart + SPAN) }
                    GuideRow(
                        app, screen, ch, group, progs, windowStart, clockState, nameW, gridW, minuteW,
                        isFirst = i == 0, isFav = ch.key in favs,
                        canGoBack = windowStart > minStart,
                        onShift = { delta -> windowStart = (windowStart + delta).coerceIn(minStart, maxStart) },
                        liveRequester = liveFocus.getOrPut(ch.key) { FocusRequester() },
                        onVertical = { dir ->
                            // ▲ ▼ go to the programme on now in the next row (if now is on screen).
                            if (clockState.value !in windowStart until windowStart + SPAN) false
                            else list.getOrNull(i + dir)?.let { n -> runCatching { liveFocus[n.key]?.requestFocus() }.isSuccess && liveFocus[n.key] != null } ?: false
                        },
                        onFocusCell = { p -> focusCh.value = ch; focusProg.value = p },
                        onWatch = { if (ch.key == (previewCh.value ?: firstCh)?.key) app.playLive(ch, group) else previewCh.value = ch },
                    )
                }
            }
        }
        NowLine(clockState, windowStart, nameW, minuteW, maxHeight)
    }
}

@Composable
private fun GuideTopPanel(previewing: Channel?, focusCh: State<Channel?>, focusProg: State<Programme?>, channels: List<Channel>) {
    // The Now/Next side is exactly as wide as your longest channel's label; the description gets the rest.
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    val leftW = remember(channels) {
        val px = channels.maxOfOrNull { c -> measurer.measure("EARLIER  ·  ${c.number} ${c.name}".uppercase(), labelStyle).size.width } ?: 0
        with(density) { px.toDp() }.coerceIn(200.dp, 380.dp) + 4.dp
    }
    val ch = focusCh.value
    val prog = focusProg.value
    val now = System.currentTimeMillis()
    // Preview, then a glass card: Now (channel, title, time, progress) and Next on the left, the description on the right.
    Row(Modifier.height(150.dp).padding(bottom = 10.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LivePreview(previewing, enabled = Prefs.livePreview, modifier = Modifier.width(220.dp).height(124.dp).clip(RoundedCornerShape(6.dp)), delayMs = 700)
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier.weight(1f).height(124.dp)
                .clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.width(leftW), verticalArrangement = Arrangement.Center) {
                val tag = when {
                    prog == null -> ""
                    prog.isLive(now) -> "NOW"
                    prog.stop <= now -> "EARLIER"
                    else -> "LATER"
                }
                ch?.let {
                    Text(
                        listOf(tag, "${it.number} ${it.name}".uppercase()).filter { t -> t.isNotBlank() }.joinToString("  ·  "),
                        color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(prog?.title ?: ch?.name ?: "", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                prog?.let { p ->
                    Text(timeRange(p), color = Color(0xFFC9CFDB), fontSize = 13.sp)
                    if (p.isLive(now)) {
                        val f = ((now - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                        Box(Modifier.padding(top = 5.dp).width(120.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF3A4156))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(Gold))
                        }
                    }
                }
                val nx = if (ch != null && prog != null) Epg.next(ch, prog.stop) else null
                if (nx != null) {
                    Box(Modifier.padding(vertical = 7.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f)))
                    Text(
                        androidx.compose.ui.text.buildAnnotatedString {
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = TextSecondary, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)); append("NEXT  "); pop()
                            append("${timeOf(nx.start)} · ${nx.title}")
                        },
                        color = Color(0xFFC9CFDB), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Box(Modifier.fillMaxHeight().width(1.dp).background(Color.White.copy(alpha = 0.10f)))
            Spacer(Modifier.width(14.dp))
            Text(
                prog?.desc.orEmpty(), color = Color(0xFFAEB6C6), fontSize = 12.sp, lineHeight = 17.sp,
                maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
    }
}

/** The yellow "now" line: the only part of the guide that moves each minute. Starts level with the top of the times. */
@Composable
private fun NowLine(clock: State<Long>, windowStart: Long, nameW: Dp, minuteW: Dp, maxHeight: Dp) {
    val t = clock.value
    if (t !in windowStart until windowStart + SPAN) return
    val lineTop = 161.dp
    Box(
        Modifier
            .offset(x = nameW + minuteW * ((t - windowStart) / 60_000f), y = lineTop)
            .width(2.dp)
            .height(maxHeight - lineTop)
            .background(Accent)
    )
}

@Composable
private fun GuideRow(
    app: AppState,
    screen: String,
    ch: Channel,
    group: String,
    progs: List<Programme>,
    windowStart: Long,
    clock: State<Long>,
    nameW: Dp,
    gridW: Dp,
    minuteW: Dp,
    isFirst: Boolean,
    isFav: Boolean,
    canGoBack: Boolean,
    onShift: (Long) -> Unit,
    liveRequester: FocusRequester,
    onVertical: (Int) -> Boolean,
    onFocusCell: (Programme?) -> Unit,
    onWatch: () -> Unit,
) {
    val windowEnd = windowStart + SPAN
    // This row redraws only when its programme on now changes, not every minute.
    val phase by remember(progs) { derivedStateOf { val t = clock.value; progs.firstOrNull { it.isLive(t) }?.start ?: (t / 600_000L) } }
    val now = remember(phase) { androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { clock.value } }
    Row(Modifier.height(56.dp).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(nameW).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((if (isFav) "★" else "") + ch.number, color = TextSecondary, fontSize = 12.sp, modifier = Modifier.width(26.dp))
            ChannelLogo(ch, Modifier.width(52.dp).height(32.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF161A24)).padding(2.dp))
            Spacer(Modifier.width(8.dp))
            Text(ch.name, color = TextPrimary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(gridW).fillMaxHeight()) {
            if (progs.isEmpty()) {
                GuideCell(
                    app, screen, focusKey = "${ch.key}:none", title = "No Guide Information", sub = ch.name,
                    x = 0.dp, w = gridW - 2.dp, live = true, past = false, catchup = false,
                    atLeft = true, atRight = true, canGoBack = canGoBack, isDefault = isFirst, onShift = onShift,
                    requester = liveRequester, onVertical = onVertical, onFocused = { onFocusCell(null) },
                ) { onWatch() }
            } else {
                progs.forEach { p ->
                    key(p.start) {
                        val s = maxOf(p.start, windowStart)
                        val e = minOf(p.stop, windowEnd)
                        val live = p.isLive(now)
                        val catchup = LiveStore.canCatchUp(ch, p, now)
                        GuideCell(
                            app, screen, focusKey = "${ch.key}:${p.start}",
                            title = p.title, sub = timeRange(p),
                            x = minuteW * ((s - windowStart) / 60_000f),
                            w = (minuteW * ((e - s) / 60_000f) - 2.dp).coerceAtLeast(4.dp),
                            live = live, past = p.stop <= now, catchup = catchup,
                            atLeft = p.start <= windowStart, atRight = p.stop >= windowEnd,
                            canGoBack = canGoBack, isDefault = isFirst && live, onShift = onShift,
                            requester = if (live) liveRequester else null, onVertical = onVertical, onFocused = { onFocusCell(p) },
                        ) {
                            when {
                                p.isLive(clock.value) -> onWatch()
                                LiveStore.canCatchUp(ch, p, clock.value) -> app.playCatchup(ch, p)
                                p.start > clock.value -> app.showToast("${p.title} Starts At ${timeOf(p.start)}")
                                else -> app.showToast("Catch-up Isn't Available For This Channel")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideCell(
    app: AppState,
    screen: String,
    focusKey: String,
    title: String,
    sub: String,
    x: Dp,
    w: Dp,
    live: Boolean,
    past: Boolean,
    catchup: Boolean,
    atLeft: Boolean,
    atRight: Boolean,
    canGoBack: Boolean,
    isDefault: Boolean,
    onShift: (Long) -> Unit,
    requester: FocusRequester? = null,
    onVertical: (Int) -> Boolean = { false },
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fr0 = rememberRestoringFocus(app, screen, focusKey, isDefault)
    val bg = when {
        focused -> Color.White
        live -> Color(0xFF2A2A35)
        past -> Color(0xFF15151B)
        else -> Surface2
    }
    Column(
        Modifier
            .offset(x = x)
            .width(w)
            .fillMaxHeight()
            .onPreviewKeyEvent { ev ->
                if (ev.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (atRight) { onShift(SLOT); true } else false
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (atLeft && canGoBack) { onShift(-SLOT); true } else false
                    KeyEvent.KEYCODE_DPAD_DOWN -> onVertical(1)
                    KeyEvent.KEYCODE_DPAD_UP -> onVertical(-1)
                    else -> false
                }
            }
            .focusRequester(fr0)
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) { app.rememberFocus(screen, focusKey); onFocused() } }
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        val fg = when { focused -> Color.Black; past && !catchup -> TextSecondary; else -> TextPrimary }
        Text(
            (if (catchup) "↺ " else "") + title,
            color = fg, fontSize = 13.sp, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(sub, color = if (focused) Color.DarkGray else TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Clip)
    }
}
