package com.reel.tv.ui

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.BuildConfig

/** "What's New": shown once after each update, from assets/changelog.txt (## headings, - items). */
object Changelog {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("reel_changelog", Context.MODE_PRIVATE)

    fun pending(ctx: Context): Boolean = sp(ctx).getString("seen", null) != BuildConfig.VERSION_NAME

    fun markSeen(ctx: Context) { sp(ctx).edit().putString("seen", BuildConfig.VERSION_NAME).apply() }

    fun read(ctx: Context): List<Pair<String, List<String>>> = runCatching {
        val out = mutableListOf<Pair<String, MutableList<String>>>()
        ctx.assets.open("changelog.txt").bufferedReader().forEachLine { l ->
            val t = l.trim()
            when {
                t.startsWith("## ") -> out += t.removePrefix("## ") to mutableListOf()
                t.startsWith("- ") -> out.lastOrNull()?.second?.add(t.removePrefix("- "))
            }
        }
        out.map { it.first to it.second.toList() }
    }.getOrDefault(emptyList())
}

@Composable
fun ChangelogPanel(ctx: Context, onDismiss: () -> Unit) {
    val sections = androidx.compose.runtime.remember { Changelog.read(ctx) }
    SidePanel(onDismiss, width = 520) {
        Text("What's New", color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("DebridReel ${BuildConfig.VERSION_NAME}", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        val fr = rememberAutoFocus()
        LazyColumn(Modifier.weight(1f)) {
            sections.forEach { (head, lines) ->
                item { Text(head.uppercase(), color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                items(lines) { Text("•  $it", color = TextPrimary, fontSize = 14.sp, modifier = Modifier.padding(vertical = 3.dp)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        PanelButton("Got It", focusRequester = fr) { onDismiss() }
    }
}
