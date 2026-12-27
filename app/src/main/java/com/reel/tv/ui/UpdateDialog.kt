package com.reel.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.data.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The remote belongs to the pop-up while it's up: ◀ ▶ choose, OK confirms, Back is Later, and nothing reaches the page
 * behind it. (It used to rely on having the focus, which Down could take back to the page.)
 */
object UpdateKeys {
    var sel by mutableStateOf(0)
    private var okDown = false

    fun reset() { sel = 0; okDown = false }

    fun choosing(status: String?) = status == null || status.contains("again") || status.startsWith("Download failed")

    fun onKey(e: android.view.KeyEvent, update: () -> Unit) {
        val down = e.action == android.view.KeyEvent.ACTION_DOWN
        val up = e.action == android.view.KeyEvent.ACTION_UP
        when (e.keyCode) {
            android.view.KeyEvent.KEYCODE_BACK -> if (up) Updater.dismiss()
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> if (down) sel = 0
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) sel = 1
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // Only a press that began here: letting go of the OK that chose a profile doesn't start an update.
                if (down && e.repeatCount == 0) okDown = true
                if (up && okDown) {
                    okDown = false
                    if (choosing(Updater.status.value)) { if (sel == 0) update() else Updater.dismiss() }
                }
            }
        }
    }
}

@Composable
private fun Choice(text: String, on: Boolean) {
    Text(
        text, color = if (on) Color.Black else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(if (on) Color.White else Color.White.copy(alpha = 0.14f))
            .padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

/** "Update available" prompt shown on start-up when GitHub has a newer build. */
@Composable
fun UpdateDialog(u: Updater.Update) {
    val progress by Updater.progress.collectAsState()
    val status by Updater.status.collectAsState()
    LaunchedEffect(u.code) { UpdateKeys.reset() }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(440.dp).clip(RoundedCornerShape(18.dp)).background(Surface2)
                .border(1.5.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(18.dp)).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("UPDATE AVAILABLE", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("DebridReel ${u.version}", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "You have ${Updater.currentVersion}" + if (u.sizeBytes > 0) " · ${u.sizeBytes / 1_000_000} MB" else "",
                color = TextSecondary, fontSize = 13.sp,
            )
            if (u.notes.isNotBlank()) Text(u.notes, color = TextPrimary.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 8)
            progress?.let {
                LinearProgressIndicator(progress = { it }, color = Accent, trackColor = Color.White.copy(alpha = 0.15f), modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            }
            status?.let { Text(it, color = TextSecondary, fontSize = 12.sp) }
            Spacer(Modifier.height(6.dp))
            // Once the download starts the buttons fall away; they come back only if it needs pressing again.
            if (UpdateKeys.choosing(status)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("Update Now", UpdateKeys.sel == 0)
                    Choice("Later", UpdateKeys.sel == 1)
                }
            }
            Text("Installs Over This Version. Your Settings Are Kept.", color = TextSecondary, fontSize = 11.sp)
        }
    }
}
