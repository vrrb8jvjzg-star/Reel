package com.reel.tv.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.reel.tv.data.Prefs

/** A built-in colour scheme: background, card surface and accent. */
data class ColourScheme(val name: String, val bg: Color, val surface: Color, val accent: Color)

object Schemes {
    val all = listOf(
        ColourScheme("Cinema", Color(0xFF0E0E12), Color(0xFF1B1B22), Color(0xFFE50914)),
        ColourScheme("Ocean", Color(0xFF0B1220), Color(0xFF16213A), Color(0xFF2F80ED)),
        ColourScheme("Emerald", Color(0xFF0B1410), Color(0xFF15241D), Color(0xFF1DB954)),
        ColourScheme("Amber", Color(0xFF14110B), Color(0xFF241F15), Color(0xFFF5A623)),
        ColourScheme("Violet", Color(0xFF110E18), Color(0xFF1F1A2C), Color(0xFF8B5CF6)),
        ColourScheme("Mono", Color(0xFF111111), Color(0xFF1E1E1E), Color(0xFFE6E6E6)),
    )

    /** Read by every screen; changing it recolours the whole app instantly. */
    var current by mutableStateOf(all.first())
        private set

    fun load() { current = all.firstOrNull { it.name == Prefs.colourScheme } ?: all.first() }

    fun select(s: ColourScheme) { current = s; Prefs.colourScheme = s.name }
}

val Bg: Color get() = Schemes.current.bg
val Surface2: Color get() = Schemes.current.surface
val Accent: Color get() = Schemes.current.accent
/** Text/icons drawn on top of the accent (dark on the light "Mono" accent). */
val OnAccent: Color get() = if (Schemes.current.accent.luminanceApprox() > 0.6f) Color.Black else Color.White
val TextPrimary = Color(0xFFF2F2F2)
val TextSecondary = Color(0xFFB0B0B8)
val Green = Color(0xFF1F8A3B)
val Purple = Color(0xFF6B3FA0)
val Gold = Color(0xFFB8860B)

private fun Color.luminanceApprox() = 0.2126f * red + 0.7152f * green + 0.0722f * blue

@Composable
fun ReelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = Bg,
            surface = Surface2,
            onPrimary = OnAccent,
            onBackground = TextPrimary,
            onSurface = TextPrimary,
        ),
        content = content,
    )
}
