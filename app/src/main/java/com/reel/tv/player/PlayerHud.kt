package com.reel.tv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.ui.Accent
import com.reel.tv.ui.PauseIcon
import com.reel.tv.ui.TextPrimary
import com.reel.tv.ui.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HudZone { HIDDEN, SEEK, BUTTONS, NEXT }

enum class HudPanel(val title: String) {
    SUBTITLES("Subtitles"), AUDIO("Audio"), EPISODES("Episodes"), LINKS("Links"), OPTIONS("Player Options")
}

/** One row in a side panel. Headers can't be selected; [toggle] shows a switch; [checked] a tick. */
data class PanelItem(
    val label: String,
    val sub: String? = null,
    val checked: Boolean = false,
    val header: Boolean = false,
    val image: String? = null,
    val toggle: Boolean? = null,
    val tag: String? = null,
    val watched: Boolean = false,
    val chips: List<String> = emptyList(),
    val size: String? = null,
    val bolt: String? = null,
    val source: String? = null,
    val action: (() -> Unit)? = null,
)

data class HudButton(val id: String, val label: String?, val icon: ImageVector)

data class HudState(
    val zone: HudZone = HudZone.HIDDEN,
    val button: Int = 0,
    val buttons: List<HudButton> = emptyList(),
    val panel: HudPanel? = null,
    val panelIndex: Int = 0,
    val items: List<PanelItem> = emptyList(),
    val seasons: List<Int> = emptyList(),
    val season: Int? = null,
    val title: String = "",
    val subtitle: String = "",
    val badges: List<String> = emptyList(),
    val provider: String? = null,
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val buffered: Long = 0,
    val scrubTo: Long? = null,
    val clock: Long = System.currentTimeMillis(),
    val showTimeLeft: Boolean = true,
    val nextLabel: String? = null,
    val tags: List<HudTag> = emptyList(),
    val info: PausedInfo? = null,
) {
    val visible get() = zone != HudZone.HIDDEN || panel != null
}

/** A tag in the info line: kind = res (boxed), dolby (Dolby + caption), hdr (bold text), size (green), plain. */
data class HudTag(val kind: String, val text: String, val caption: String? = null)

data class PausedInfo(
    val logo: String?, val name: String, val rating: Int?, val genres: List<String>, val cert: String?,
    val code: String?, val episodeName: String?, val overview: String?,
)

/** Proportional digits, so "S1:E1" doesn't look like "S1 :E1". */
internal val PNUM = TextStyle(fontFeatureSettings = "pnum")

private val clockFmt = SimpleDateFormat("HH:mm", Locale.UK)

fun formatTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.UK, "%d:%02d:%02d", h, m, sec) else String.format(Locale.UK, "%d:%02d", m, sec)
}

/** DebridStream-style controls: info top-left, clock top-right, seek bar and buttons at the bottom, panels on the right. */
@Composable
fun PlayerHud(h: HudState, /* where the middle of the seek bar is, in pixels from the top */ onBar: (Float) -> Unit = {}) {
    AnimatedVisibility(h.visible, enter = fadeIn(tween(120)), exit = fadeOut(tween(220))) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { Controls(h, onBar) }
                if (h.panel != null) SidePanel(h)
            }
        }
    }
}

@Composable
private fun Controls(h: HudState, onBar: (Float) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        // Scrims so text reads on any picture
        Box(Modifier.fillMaxWidth().height(150.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent))))
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
        )

        // Paused for a moment: the title's logo fades in with its details (like DebridStream).
        var showInfo by remember { mutableStateOf(false) }
        LaunchedEffect(h.playing, h.info != null) {
            showInfo = false
            if (!h.playing && h.info != null) { delay(450); showInfo = true }
        }
        AnimatedVisibility(showInfo, enter = fadeIn(tween(280)), exit = fadeOut(tween(200))) {
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent))))
        }
        AnimatedVisibility(!showInfo, Modifier.align(Alignment.TopStart), enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) {
            // Top-left: title, episode, tags
            Column(Modifier.padding(start = 40.dp, top = 28.dp)) {
                Text(h.title, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Episodes: "S3:E1" in a thin white outline, then the episode name in white. Films: the year.
                val code = Regex("^S\\d+:E\\d+").find(h.subtitle)?.value
                if (code != null) {
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(code, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = PNUM,
                            modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.65f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
                        val name = h.subtitle.removePrefix(code).removePrefix(" - ").trim()
                        if (name.isNotEmpty()) Text(name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 9.dp))
                    }
                } else if (h.subtitle.isNotBlank()) Text(h.subtitle, color = Color(0xFFD5D8DE), fontSize = 14.sp, maxLines = 1, style = PNUM)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    h.tags.forEach { TagView(it) }
                    h.provider?.let { Text(it, color = Color(0xFF9AA0AA), fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                }
            }
        }
        h.info?.let { info ->
            AnimatedVisibility(showInfo, Modifier.align(Alignment.CenterStart), enter = fadeIn(tween(280)), exit = fadeOut(tween(200))) {
                Column(Modifier.padding(start = 48.dp, bottom = 40.dp).width(520.dp)) {
                    if (info.logo != null) {
                        AsyncImage(model = info.logo, contentDescription = info.name, alignment = Alignment.CenterStart,
                            modifier = Modifier.heightIn(max = 110.dp).width(380.dp))
                    } else Text(info.name, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        info.rating?.let {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(androidx.compose.ui.res.painterResource(com.reel.tv.R.drawable.ic_thumb_up), null, tint = Color(0xFF4CD964), modifier = Modifier.size(15.dp))
                                Text(" $it%", color = Color(0xFF4CD964), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        info.genres.forEach { Text(it, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                        info.cert?.let {
                            Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f)).padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                    info.code?.let { Text(it, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, style = PNUM, modifier = Modifier.padding(top = 8.dp)) }
                    info.episodeName?.let { Text(it, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                    info.overview?.let { Text(it, color = Color.White, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
        }

        // Top-right: clock + when it ends
        if (h.panel == null) {
            Column(Modifier.align(Alignment.TopEnd).padding(end = 40.dp, top = 28.dp), horizontalAlignment = Alignment.End) {
                Text(clockFmt.format(Date(h.clock)), color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (h.duration > 0) {
                    Text("Ends At " + clockFmt.format(Date(h.clock + (h.duration - h.position))), color = TextPrimary.copy(alpha = 0.85f), fontSize = 13.sp)
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 40.dp, end = 40.dp, bottom = 20.dp)) {
            // Next episode
            h.nextLabel?.let { label ->
                val focused = h.zone == HudZone.NEXT
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        "›  $label",
                        color = if (focused) Color.Black else TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (focused) Color.White else Color.Transparent)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            // Seek bar
            val seekFocused = h.zone == HudZone.SEEK
            val shown = h.scrubTo ?: h.position
            Row(
                Modifier.onGloballyPositioned { c -> onBar(c.positionInRoot().y + c.size.height / 2f) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (h.playing) PauseIcon else Icons.Default.PlayArrow, contentDescription = if (h.playing) "Pause" else "Play",
                    tint = if (seekFocused) Color.White else TextSecondary, modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(14.dp))
                Text(formatTime(shown), color = TextPrimary, fontSize = 13.sp, modifier = Modifier.width(64.dp))
                Box(Modifier.weight(1f).height(if (seekFocused) 6.dp else 4.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.2f))) {
                    val d = h.duration.coerceAtLeast(1)
                    Box(Modifier.fillMaxHeight().fillMaxWidth((h.buffered.toFloat() / d).coerceIn(0f, 1f)).background(Color.White.copy(alpha = 0.25f)))
                    Box(Modifier.fillMaxHeight().fillMaxWidth((shown.toFloat() / d).coerceIn(0f, 1f)).background(if (seekFocused) Color.White else Accent))
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    if (h.showTimeLeft) "-" + formatTime(h.duration - shown) else formatTime(h.duration),
                    color = TextPrimary, fontSize = 13.sp, modifier = Modifier.width(70.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            // Buttons
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                h.buttons.forEachIndexed { i, b ->
                    val focused = h.zone == HudZone.BUTTONS && h.button == i
                    val open = h.panel != null && h.buttons.getOrNull(h.button)?.id == b.id
                    Row(
                        Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(18.dp))
                            .background(if (focused || open) Color.White else Color.Transparent)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val c = if (focused || open) Color.Black else TextPrimary
                        Icon(b.icon, contentDescription = b.label ?: b.id, tint = c, modifier = Modifier.size(18.dp))
                        b.label?.let { Text(it, color = c, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidePanel(h: HudState) {
    val panel = h.panel ?: return
    val state = rememberLazyListState()
    LaunchedEffect(h.panelIndex, h.items.size) { state.animateScrollToItem((h.panelIndex - if (panel == HudPanel.EPISODES) 2 else 3).coerceAtLeast(0)) }
    Column(
        Modifier.width(if (panel == HudPanel.EPISODES) 470.dp else 420.dp).fillMaxHeight().background(Color(0xF20E111A)).padding(start = 20.dp, end = 20.dp, top = 26.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(panel.title, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (panel == HudPanel.LINKS) Text("   ${h.items.count { !it.header }} Sources", color = TextSecondary, fontSize = 12.sp)
        }
        if (panel == HudPanel.EPISODES && h.seasons.isNotEmpty()) {
            // ◀ ▶ change season; no prompt on screen.
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                h.seasons.forEach { s ->
                    val sel = s == h.season
                    Text(
                        if (sel) "Season $s" else "$s",
                        color = if (sel) Color(0xFF1A2340) else TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        modifier = if (sel) Modifier.border(2.dp, Color.White, RoundedCornerShape(16.dp)).padding(2.dp)
                            .clip(RoundedCornerShape(14.dp)).background(Color(0xFFEDEFF5)).padding(horizontal = 14.dp, vertical = 4.dp)
                        else Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(h.items) { i, item ->
                if (item.header) {
                    Text(item.label, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 6.dp))
                } else if (panel == HudPanel.LINKS) {
                    LinkRow(item, i == h.panelIndex)
                } else if (panel == HudPanel.EPISODES) {
                    EpisodeRow(item, i == h.panelIndex)
                } else {
                    PanelRow(item, i == h.panelIndex)
                }
            }
        }
    }
}

/** Episodes, laid out like DebridStream: still on the left, title and "runtime · date" beside it. */
@Composable
private fun EpisodeRow(item: PanelItem, focused: Boolean) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color.White else Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(150.dp, 84.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A3342))) {
            item.image?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f)) {
            Text(item.label, color = if (focused) Color(0xFF111111) else TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 19.sp)
            val meta = item.sub?.substringBefore("\n")
            val plot = item.sub?.substringAfter("\n", "")?.ifBlank { null }
            meta?.let {
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, color = if (focused) Color(0xFF444444) else Color(0xFFD5D8DE), fontSize = 13.sp, style = PNUM)
                    if (item.watched) {
                        // Watched: a small solid circle with a tick (black on the white selected row, white otherwise).
                        Box(
                            Modifier.padding(start = 7.dp).size(15.dp).clip(RoundedCornerShape(50)).background(if (focused) Color(0xFF111111) else Color.White),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Default.Check, "Watched", tint = if (focused) Color.White else Color(0xFF10162A), modifier = Modifier.size(11.dp)) }
                    }
                }
            }
            plot?.let { Text(it, color = if (focused) Color(0xFF333333) else Color(0xFFE6E8EC), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp)) }
        }
    }
}

/** Links: "NOW · WEB-DL" with ⚡ Premiumize on the right, then chips and size. Full file name only on the selected one. */
@Composable
private fun LinkRow(item: PanelItem, focused: Boolean) {
    val fg = if (focused) Color(0xFF111111) else Color.White
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (focused) Color.White else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            item.bolt?.let {
                Text("⚡ $it", color = if (focused) Color(0xFFB7791F) else Color(0xFFF5C542), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            } ?: item.source?.let { Text(it, color = if (focused) Color(0xFF555555) else Color(0xFF9AA0AA), fontSize = 12.sp) }
        }
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item.chips.forEach {
                Text(it, color = if (focused) Color(0xFF222222) else Color(0xFFDFE2E8), fontSize = 11.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.border(1.dp, if (focused) Color(0xFF9A9A9A) else Color.White.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp))
            }
            item.size?.let { Text(it, color = if (focused) Color(0xFF3D7A2A) else Color(0xFFA9D18E), fontSize = 12.sp, fontWeight = FontWeight.Medium) }
            Spacer(Modifier.weight(1f))
            if (item.checked) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Check, null, tint = fg, modifier = Modifier.size(14.dp))
                Text(" Playing", color = fg, fontSize = 12.sp)
            }
        }
        if (focused) item.sub?.let {
            Text(it, color = Color(0xFF555555), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun TagView(t: HudTag) {
    when (t.kind) {
        "res" -> Text(t.text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Color.White.copy(alpha = 0.28f)).padding(horizontal = 7.dp, vertical = 2.dp))
        "dolby" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(t.text, color = Color(0xFFE6E8EC), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 14.sp)
            t.caption?.let { Text(it, color = Color(0xFFB8BCC4), fontSize = 7.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, lineHeight = 8.sp) }
        }
        "hdr" -> Text(t.text, color = Color(0xFFE6E8EC), fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
        "size" -> Text(t.text, color = Color(0xFFA9D18E), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        else -> Text(t.text, color = Color(0xFF9AA0AA), fontSize = 12.sp)
    }
}

@Composable
private fun PanelRow(item: PanelItem, focused: Boolean) {
    val fg = if (focused) Color.Black else TextPrimary
    val sub = if (focused) Color.DarkGray else TextSecondary
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color(0xFFDDE3FF) else Color.Transparent)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item.image?.let {
            AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(104.dp, 58.dp).clip(RoundedCornerShape(6.dp)))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                item.tag?.let { Text("$it  ", color = fg, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold) }
                Text(item.label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            item.sub?.let { Text(it, color = sub, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        when {
            item.toggle != null -> Box(
                Modifier.size(36.dp, 20.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (item.toggle) Accent else Color.White.copy(alpha = 0.25f)).padding(3.dp),
                contentAlignment = if (item.toggle) Alignment.CenterEnd else Alignment.CenterStart,
            ) { Box(Modifier.size(14.dp).clip(RoundedCornerShape(7.dp)).background(Color.White)) }
            item.checked -> Icon(Icons.Default.Check, contentDescription = "Selected", tint = fg, modifier = Modifier.size(18.dp))
            item.action != null && item.sub != null && item.label.endsWith("Options") -> Text("›", color = fg, fontSize = 18.sp)
        }
    }
}
