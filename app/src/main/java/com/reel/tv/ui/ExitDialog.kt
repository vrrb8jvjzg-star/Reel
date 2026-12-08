package com.reel.tv.ui

import android.app.Activity
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Shared between the players and the main app so a quick second Back after leaving a player still counts. */
object ExitGate {
    const val WINDOW_MS = 2_000L
    @Volatile var lastPlayerBack = 0L
    fun recentPlayerBack() = System.currentTimeMillis() - lastPlayerBack < WINDOW_MS
}

/** The "Exit DebridReel?" card. [selected]: 0 = Exit, 1 = Cancel. Purely visual, so the players can drive it from their key handling. */
@Composable
fun ExitPrompt(selected: Int) {
    // Solid card straight over whatever is behind it: no glass, no see-through, no dimming.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(320.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF1C1C22))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp)).padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Exit DebridReel?", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ExitChoice("Exit", selected == 0)
                ExitChoice("Cancel", selected == 1)
            }
        }
    }
}

@Composable
private fun ExitChoice(label: String, on: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.width(128.dp).height(36.dp)
            .clip(shape).background(if (on) Color.White else Color(0xFF34343C)),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (on) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Back-twice-to-exit for the players. Call first in dispatchKeyEvent; returns true when the key was used.
 * A single Back still does its normal job; a second Back within 2 seconds opens the prompt instead.
 */
class PlayerExitGate(private val activity: Activity, private val state: androidx.compose.runtime.MutableState<Int?>) {
    private var lastBackUp = 0L
    private var swallowUp = false

    fun handle(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val sel = state.value
        if (sel != null) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down) state.value = 0
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) state.value = 1
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (up) { if (sel == 0) activity.finishAffinity() else state.value = null }
                KeyEvent.KEYCODE_BACK -> if (up) { if (swallowUp) swallowUp = false else state.value = null }
            }
            return true
        }
        if (code != KeyEvent.KEYCODE_BACK) return false
        val now = System.currentTimeMillis()
        if (down && event.repeatCount == 0 && now - lastBackUp < ExitGate.WINDOW_MS) {
            swallowUp = true
            state.value = 0
            return true
        }
        if (up) {
            lastBackUp = now
            ExitGate.lastPlayerBack = now
        }
        return false
    }
}
