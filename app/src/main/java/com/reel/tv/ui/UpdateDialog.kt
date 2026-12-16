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

/** "Update available" prompt shown on start-up when GitHub has a newer build. */
@Composable
fun UpdateDialog(u: Updater.Update) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by Updater.progress.collectAsState()
    val status by Updater.status.collectAsState()
    val fr = remember { FocusRequester() }
    // Take the focus, and take it back if the page underneath grabs it while it settles (e.g. just after
    // choosing a profile), so OK always lands on Update Now.
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(u.code) {
        for (wait in listOf(150L, 250L, 400L, 600L)) {
            delay(wait)
            if (!hasFocus) runCatching { fr.requestFocus() }
        }
    }
    BackHandler { Updater.dismiss() }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.onFocusChanged { hasFocus = it.hasFocus }.width(440.dp).clip(RoundedCornerShape(18.dp)).background(Surface2)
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
            if (status == null || status?.contains("again") == true || status?.startsWith("Download failed") == true) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton("Update Now", focusRequester = fr) { scope.launch { Updater.downloadAndInstall(ctx) } }
                    TvButton("Later") { Updater.dismiss() }
                }
            }
            Text("Installs Over This Version. Your Settings Are Kept.", color = TextSecondary, fontSize = 11.sp)
        }
    }
}
