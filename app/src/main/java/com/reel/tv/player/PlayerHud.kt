package com.reel.tv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
) {
    val visible get() = zone != HudZone.HIDDEN || panel != null
}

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
fun PlayerHud(h: HudState) {
    AnimatedVisibility(h.visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { Controls(h) }
                if (h.panel != null) SidePanel(h)
            }
        }
    }
}

@Composable
private fun Controls(h: HudState) {
    Box(Modifier.fillMaxSize()) {
        // Scrims so text reads on any picture
        Box(Modifier.fillMaxWidth().height(150.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent))))
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
        )

        // Top-left: title, episode, badges
        Column(Modifier.align(Alignment.TopStart).padding(start = 40.dp, top = 28.dp)) {
            Text(h.title, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (h.subtitle.isNotBlank()) Text(h.subtitle, color = Color(0xFFB9C7FF), fontSize = 14.sp, maxLines = 1)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                h.badges.forEachIndexed { i, b ->
                    Text(
                        b, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = if (i == 0) Modifier.clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.2f)).padding(horizontal = 6.dp, vertical = 1.dp) else Modifier,
                    )
                }
                h.provider?.let { Text(it, color = TextSecondary.copy(alpha = 0.7f), fontSize = 11.sp) }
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
            Row(verticalAlignment = Alignment.CenterVertically) {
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
    LaunchedEffect(h.panelIndex, h.items.size) { state.animateScrollToItem((h.panelIndex - if (panel == HudPanel.EPISODES) 1 else 3).coerceAtLeast(0)) }
    Column(
        Modifier.width(420.dp).fillMaxHeight().background(Color(0xF20E0E14)).padding(start = 20.dp, end = 20.dp, top = 26.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(panel.title, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (panel == HudPanel.LINKS) Text("   ${h.items.count { !it.header }} Sources", color = TextSecondary, fontSize = 12.sp)
        }
        if (panel == HudPanel.EPISODES && h.season != null) {
            // ◀ ▶ still change season; no prompt on screen.
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Season ${h.season}", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (h.items.isNotEmpty()) Text("${h.items.size} Episodes", color = TextSecondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(h.items) { i, item ->
                if (item.header) {
                    Text(item.label, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 6.dp))
                } else if (panel == HudPanel.EPISODES) {
                    EpisodeRow(item, i == h.panelIndex)
                } else {
                    PanelRow(item, i == h.panelIndex)
                }
            }
        }
    }
}

/** Episodes: the selected one opens into a card with a big still; the rest are a single tidy line. */
@Composable
private fun EpisodeRow(item: PanelItem, focused: Boolean) {
    if (focused) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .border(2.dp, Color.White, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C2330)),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF2A3342))) {
                item.image?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Text(item.label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
                item.sub?.let { Text(it, color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)) }
            }
        }
    } else {
        val runtime = item.sub?.substringBefore(" · ")?.takeIf { it.endsWith("m") }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(item.label, color = TextPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            runtime?.let { Text("  ·  $it", color = TextSecondary, fontSize = 12.sp) }
            if (item.checked) Text("  ·  Now Playing", color = TextSecondary, fontSize = 12.sp)
        }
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
