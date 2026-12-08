@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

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
        // Text sits exactly in the middle of pills and buttons (no extra font padding above/below).
        typography = androidx.compose.material3.Typography(
            bodyLarge = androidx.compose.ui.text.TextStyle(
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                    alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                    trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                ),
            ),
        ),
    ) {
        // Smooth, bounce-free scrolling when the remote moves focus: glide (no spring) and keep a margin.
        val d = androidx.compose.ui.platform.LocalDensity.current
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rememberMarginScrollSpec(),
            // All text in the app 10% larger, so it reads comfortably from the sofa.
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, d.fontScale * 1.1f),
            content = content,
        )
    }
}

/** Scrolls just enough to keep the focused item [marginDp] from the edge, with an ease-out glide. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun rememberMarginScrollSpec(marginDp: Float = 40f): androidx.compose.foundation.gestures.BringIntoViewSpec {
    val margin = with(androidx.compose.ui.platform.LocalDensity.current) { marginDp * density }
    return androidx.compose.runtime.remember(margin) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            @Deprecated("kept for older Compose")
            override val scrollAnimationSpec: androidx.compose.animation.core.AnimationSpec<Float> =
                androidx.compose.animation.core.tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing)

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val end = offset + size
                return when {
                    offset < margin -> offset - margin
                    end > containerSize - margin -> minOf(end - (containerSize - margin), offset - margin)
                    else -> 0f
                }
            }
        }
    }
}

/** Keeps the focused item at a fixed spot from the start (TV "pivot" rows, like UHF and DebridStream). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun rememberPivotScrollSpec(startDp: Float): androidx.compose.foundation.gestures.BringIntoViewSpec {
    val start = with(androidx.compose.ui.platform.LocalDensity.current) { startDp * density }
    return androidx.compose.runtime.remember(start) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            @Deprecated("kept for older Compose")
            override val scrollAnimationSpec: androidx.compose.animation.core.AnimationSpec<Float> =
                androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing)

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - start
        }
    }
}

/** Never scrolls on focus; the screen scrolls itself (used for Home's page, which snaps row by row). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
val NoAutoScroll = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}
