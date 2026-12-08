package com.reel.tv

import androidx.compose.foundation.layout.height
import com.reel.tv.ui.glass
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.tv.data.ConfigServer
import com.reel.tv.data.DeviceCaps
import com.reel.tv.data.Library
import com.reel.tv.data.Prefs
import com.reel.tv.data.Scrapers
import com.reel.tv.data.Trakt
import com.reel.tv.ui.BookmarkBorderIcon
import com.reel.tv.ui.Schemes
import com.reel.tv.data.live.LiveStore
import com.reel.tv.ui.GuideScreen
import com.reel.tv.ui.LiveScreen
import com.reel.tv.ui.TvIcon
import com.reel.tv.ui.Accent
import com.reel.tv.ui.AppState
import com.reel.tv.ui.Bg
import com.reel.tv.ui.DetailsScreen
import com.reel.tv.ui.HomeScreen
import com.reel.tv.ui.LoadingOverlay
import com.reel.tv.ui.ReelTheme
import com.reel.tv.ui.Screen
import com.reel.tv.ui.Accent
import com.reel.tv.ui.BrowseKind
import com.reel.tv.ui.BrowseScreen
import com.reel.tv.ui.SimilarScreen
import com.reel.tv.ui.UpdateDialog
import com.reel.tv.data.Updater
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.font.FontWeight
import com.reel.tv.ui.dpadClickable
import com.reel.tv.ui.SettingsScreen
import com.reel.tv.ui.SourcesScreen
import com.reel.tv.ui.Surface2
import com.reel.tv.ui.TextPrimary
import com.reel.tv.ui.WatchlistScreen

class ReelApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Schemes.load()
        Library.init(this)
        DeviceCaps.init(this)
        LiveStore.init(this)
        Scrapers.init(this)
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelTheme { App() } }
    }

    override fun onStart() {
        super.onStart()
        ConfigServer.start()
    }

    private var lastTraktSync = 0L

    override fun onResume() {
        super.onResume()
        // Pull Trakt changes (other devices, the player just closing) at most every 2 minutes.
        if (System.currentTimeMillis() - lastTraktSync > 120_000) {
            lastTraktSync = System.currentTimeMillis()
            Trakt.syncNow()
        }
    }

    override fun onStop() {
        ConfigServer.stop()
        super.onStop()
    }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = remember { AppState(ctx, scope) }
    val holder = rememberSaveableStateHolder()
    val top = app.top
    val startScreen = remember { if (Prefs.startOnLive) Screen.Live else Screen.Home }
    val update by Updater.available.collectAsState()

    LaunchedEffect(Unit) { Updater.checkOnStart() }
    val guideFor by LiveStore.guideRequest.collectAsState()
    LaunchedEffect(guideFor) {
        guideFor?.let { g ->
            LiveStore.guideRequest.value = null
            if ((app.top as? Screen.Guide)?.group != g) app.push(Screen.Guide(g))
        }
    }

    BackHandler(enabled = app.loading != null || app.stack.size > 1 || top != startScreen) {
        when {
            app.loading != null -> app.cancelLoading()
            app.stack.size > 1 -> app.pop()
            else -> app.setRoot(startScreen)
        }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize()) {
            if (top.isRoot) TopNav(app, top)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                holder.SaveableStateProvider(top.stateKey) {
                    when (top) {
                        Screen.Home -> HomeScreen(app)
                        Screen.Live -> LiveScreen(app)
                        Screen.Shows -> BrowseScreen(app, BrowseKind.SHOWS)
                        Screen.Movies -> BrowseScreen(app, BrowseKind.MOVIES)
                        Screen.Search -> BrowseScreen(app, BrowseKind.SEARCH)
                        Screen.Watchlist -> WatchlistScreen(app)
                        Screen.Settings -> SettingsScreen(app)
                        is Screen.Guide -> GuideScreen(app, top.group)
                        is Screen.Details -> DetailsScreen(app, top.title)
                        is Screen.Similar -> SimilarScreen(app, top.title)
                        is Screen.Sources -> SourcesScreen(app, top)
                    }
                }
            }
        }
        app.loading?.let { LoadingOverlay(it) }
        app.toast?.let { msg ->
            Text(
                msg,
                color = TextPrimary,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface2)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        update?.let { UpdateDialog(it) }
        StartupSplash()
    }
}

/** Reel logo for a moment on launch, then fades into Home (the same logo the system shows the instant the app opens). */
@Composable
private fun StartupSplash() {
    var show by rememberSaveable { mutableStateOf(true) }
    val scale = remember { androidx.compose.animation.core.Animatable(0.86f) }
    LaunchedEffect(Unit) {
        if (!show) return@LaunchedEffect
        scale.animateTo(1f, androidx.compose.animation.core.tween(700))
        kotlinx.coroutines.delay(450)
        show = false
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = show,
        enter = androidx.compose.animation.fadeIn(initialAlpha = 1f),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(450)),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
            ) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.splash_mark),
                    contentDescription = "Reel",
                    modifier = Modifier.size(144.dp),
                )
                Spacer(Modifier.width(28.dp))
                Text("Reel", color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

/** Pill navigation across the top: Home · Live TV · TV Shows · Movies · Watchlist, with Search and Settings. */
@Composable
private fun TopNav(app: AppState, current: Screen) {
    // Small, glossy glass pill like DebridStream's (sizes are half what they were).
    Row(
        Modifier.fillMaxWidth().padding(start = 40.dp, end = 40.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.splash_mark),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text("Reel", color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.glass(RoundedCornerShape(50)).padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            NavIcon(Icons.Default.Search, "Search", current == Screen.Search) { app.setRoot(Screen.Search) }
            NavTab("Home", current == Screen.Home) { app.setRoot(Screen.Home) }
            NavTab("Live TV", current == Screen.Live) { app.setRoot(Screen.Live) }
            NavTab("TV Shows", current == Screen.Shows) { app.setRoot(Screen.Shows) }
            NavTab("Movies", current == Screen.Movies) { app.setRoot(Screen.Movies) }
            NavTab("Watchlist", current == Screen.Watchlist) { app.setRoot(Screen.Watchlist) }
        }
        Spacer(Modifier.width(5.dp))
        Box(Modifier.glass(RoundedCornerShape(50)).padding(2.dp)) {
            NavIcon(Icons.Default.Settings, "Settings", current == Screen.Settings) { app.setRoot(Screen.Settings) }
        }
    }
}

@Composable
private fun NavTab(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(
                when {
                    focused -> Color.White
                    selected -> Color.White.copy(alpha = 0.9f)
                    else -> Color.Transparent
                }
            )
            .dpadClickable(onClick)
            .height(18.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (focused || selected) Color(0xFF111111) else TextPrimary.copy(alpha = 0.85f),
            fontSize = 7.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun NavIcon(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .size(18.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else if (selected) Color.White.copy(alpha = 0.9f) else Color.Transparent)
            .dpadClickable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (focused || selected) Color(0xFF111111) else TextPrimary, modifier = Modifier.size(10.dp))
    }
}
