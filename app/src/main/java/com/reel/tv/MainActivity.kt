package com.reel.tv

import androidx.compose.foundation.border
import kotlinx.coroutines.delay
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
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
import com.reel.tv.ui.ShowsHome
import com.reel.tv.ui.MoviesHome
import com.reel.tv.ui.SimilarScreen
import com.reel.tv.ui.UpdateDialog
import com.reel.tv.data.Updater
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.font.FontWeight
import com.reel.tv.ui.dpadClickable
import com.reel.tv.ui.SettingsScreen
import com.reel.tv.ui.SourcesScreen
import com.reel.tv.ui.Surface2
import com.reel.tv.ui.TextPrimary
import com.reel.tv.ui.WatchlistScreen

class ReelApp : Application(), coil.ImageLoaderFactory {
    /**
     * One image loader for the whole app, sized for a TV's limited memory: pictures without transparency use the
     * half-size colour format, and only a modest slice of memory is kept for pictures (the rest stay on disk).
     */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .allowRgb565(true)
        // The app's own connection pool, so pictures reuse the connections warmed at start.
        .okHttpClient { com.reel.tv.data.Http.pictures }
        .crossfade(false)
        .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(0.16).build() }
        .diskCache { coil.disk.DiskCache.Builder().directory(cacheDir.resolve("image_cache")).maxSizeBytes(250L * 1024 * 1024).build() }
        .build()

    /** When the TV says memory is getting short, let go of pictures held in memory (they reload from storage). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // (Running a little low: the loader itself lets go of half. Emptying it completely each time meant the pictures
        // you were looking at had to be loaded again.)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The screen's own thread gets the same high priority Android gives its drawing thread.
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
        // Keep the last crash so it can be shown (and sent to Claude) next time the app opens.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { java.io.File(filesDir, "last_crash.txt").writeText("${java.util.Date()}\n${android.util.Log.getStackTraceString(e)}") }
            previous?.uncaughtException(t, e)
        }
        com.reel.tv.data.Http.init(cacheDir)
        Prefs.init(this)
        Thread { com.reel.tv.ui.HeroPreload.load(this) }.start()
        Schemes.load()
        com.reel.tv.data.Profiles.init(this)
        Library.init(this)
        DeviceCaps.init(this)
        LiveStore.init(this)
        Scrapers.init(this)
        com.reel.tv.data.SavedLinks.init(filesDir)
        if (Prefs.trailerAutoplay) com.reel.tv.data.Trailers.warmUp()
        com.reel.tv.data.Http.warmConnections()
        // The TV's list of video and audio decoders is slow to read the first time: read it now, in the
        // background, so the first film or channel starts sooner.
        Thread({
            listOf("video/hevc", "video/avc", "video/dolby-vision", "audio/eac3", "audio/ac3").forEach { m ->
                runCatching { androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(m, false, false) }
            }
        }, "warm-decoders").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Home's trailers are shown by the video hardware behind the window, so the window is see-through-capable
        // from the start (otherwise it switches the first time a trailer appears, which can flash).
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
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
        Library.flush()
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
    var navBottom by remember { mutableStateOf(0f) }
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

    // Back on any main tab (or twice quickly from a player) asks "Exit DebridReel?".
    // The prompt takes keys without taking focus, so Cancel leaves you exactly where you were.
    var exitSel by remember { mutableStateOf<Int?>(null) }
    val activity = ctx as? android.app.Activity
    BackHandler(enabled = exitSel == null) {
        when {
            app.loading != null -> app.cancelLoading()
            com.reel.tv.ui.ExitGate.recentPlayerBack() -> { com.reel.tv.ui.ExitGate.lastPlayerBack = 0L; exitSel = 0 }
            app.stack.size > 1 -> app.pop()
            // Settings: Back from anywhere on the page goes to the Settings button; only Back there asks to exit.
            app.top == Screen.Settings && !app.settingsPillFocused && app.settingsNavFocus != null ->
                runCatching { app.settingsNavFocus?.requestFocus() }
            // Back on a tab's page goes up to the top bar first; Back on the bar asks to exit.
            // (On Settings, that's the Settings button itself.)
            !app.navFocused && app.navFocus != null -> runCatching {
                (if (app.top == Screen.Settings) app.settingsNavFocus ?: app.navFocus else app.navFocus)?.requestFocus()
            }
            else -> exitSel = 0
        }
    }

    Box(Modifier.fillMaxSize().background(Bg).onPreviewKeyEvent { ev ->
        if (ev.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) app.lastKeyAt = android.os.SystemClock.uptimeMillis()
        if (com.reel.tv.ui.HomeSnap.shown != null && ev.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) com.reel.tv.ui.HomeSnap.drop()
        run {
            val k = ev.nativeKeyEvent
            if (k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k.keyCode == android.view.KeyEvent.KEYCODE_ENTER || k.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
                com.reel.tv.ui.OkHold.down = k.action == android.view.KeyEvent.ACTION_DOWN
        }
        if (com.reel.tv.ui.OkHold.held) {
            val k = ev.nativeKeyEvent
            if (k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k.keyCode == android.view.KeyEvent.KEYCODE_ENTER || k.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (k.action == android.view.KeyEvent.ACTION_UP) com.reel.tv.ui.OkHold.held = false
                return@onPreviewKeyEvent true
            }
        }
        // Who's Watching takes the remote while it's up (Home builds underneath with its own focus).
        if (exitSel == null && app.pickerOpen) return@onPreviewKeyEvent app.profileUi.onKey(ev.nativeKeyEvent)
        // So does the update pop-up.
        if (exitSel == null && update != null) {
            com.reel.tv.ui.UpdateKeys.onKey(ev.nativeKeyEvent) { scope.launch { Updater.downloadAndInstall(ctx) } }
            return@onPreviewKeyEvent true
        }
        val sel = exitSel ?: return@onPreviewKeyEvent false
        val e = ev.nativeKeyEvent
        val up = e.action == android.view.KeyEvent.ACTION_UP
        when (e.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> if (!up) exitSel = 0
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (!up) exitSel = 1
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (up) { if (sel == 0) activity?.finishAffinity() else exitSel = null }
            android.view.KeyEvent.KEYCODE_BACK -> if (up) exitSel = null
        }
        true
    }) {
        Column(Modifier.fillMaxSize()) {
            if (top.isRoot && top != Screen.Home && top != Screen.Shows && top != Screen.Movies) Box(Modifier.onGloballyPositioned { navBottom = it.boundsInRoot().bottom }) { TopNav(app, top) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // A tab opened from the top bar starts fresh at its top.
                if (app.resetKey == top.stateKey) { holder.removeState(top.stateKey); app.resetKey = null }
                holder.SaveableStateProvider(top.stateKey) {
                    when (top) {
                        Screen.Home -> HomeScreen(app)
                        Screen.Live -> LiveScreen(app)
                        Screen.Shows -> ShowsHome(app)
                        Screen.Movies -> MoviesHome(app)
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
        if (top == Screen.Home || top == Screen.Shows || top == Screen.Movies) {
            // Home (and TV Shows, which has the same hero): the bar floats over the page (like DebridStream) so the hero and rows get the full height.
            // Slides up and fades while Home's Live TV preview is full screen.
            val hide = app.navHidden
            Box(
                Modifier.graphicsLayer { alpha = 1f - hide; translationY = -hide * 60.dp.toPx() }
                    .onGloballyPositioned { navBottom = it.boundsInRoot().bottom }
            ) {
                // No strip of its own behind the bar: Home's backdrop runs right up behind the bar and the logo.
                TopNav(app, top)
            }
        }
        com.reel.tv.ui.HomeSnap.shown?.let { snap ->
            if (top.stateKey == com.reel.tv.ui.HomeSnap.shownKey) {
                val a by androidx.compose.animation.core.animateFloatAsState(if (com.reel.tv.ui.HomeSnap.fading) 0f else 1f,
                    androidx.compose.animation.core.tween(200), label = "snap")
                val clipTop = if (com.reel.tv.ui.HomeSnap.underNav) navBottom else 0f
                androidx.compose.foundation.Image(snap, null,
                    Modifier.fillMaxSize().graphicsLayer(alpha = a).drawWithContent {
                        clipRect(top = clipTop) { this@drawWithContent.drawContent() }
                    },
                    contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
                LaunchedEffect(snap) { kotlinx.coroutines.delay(450); com.reel.tv.ui.HomeSnap.reveal() }
            }
        }
        if (app.pickerOpen) {
            LaunchedEffect(Unit) { app.profileUi.onExit = { exitSel = 0 } }
            com.reel.tv.ui.ProfileGateScreen(app)
        }
        // Live TV's channels, guide and logos load in the background once Home has finished building (it builds
        // behind Who's Watching), so the two never compete and the Live TV tab opens with everything ready.
        LaunchedEffect(Unit) {
            kotlinx.coroutines.withTimeoutOrNull(6_000) { androidx.compose.runtime.snapshotFlow { app.homeReady }.first { it } }
            kotlinx.coroutines.delay(1_200)
            com.reel.tv.data.PlayFirst.wait()
            LiveStore.ensureLoaded()
        }
        // What's New: once after each update, when you're past Who's Watching.
        val actx = androidx.compose.ui.platform.LocalContext.current
        var changelog by remember { mutableStateOf(com.reel.tv.ui.Changelog.pending(actx)) }
        if (changelog && !app.pickerOpen) com.reel.tv.ui.ChangelogPanel(actx) { com.reel.tv.ui.Changelog.markSeen(actx); changelog = false }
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
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(10.dp)) // subtle edge, like the other pop-ups
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        // Shown once Who's Watching is closed, so it isn't hidden behind it and gets the focus straight away.
        if (!app.pickerOpen) update?.let { UpdateDialog(it) }
        exitSel?.let { com.reel.tv.ui.ExitPrompt(it) }
        if (Prefs.perfOverlayState.value) PerfMeter(Modifier.align(Alignment.BottomEnd))
        // The update prompt comes first; any "closed unexpectedly" note waits until it's gone.
        if (update == null) CrashNotice()
        StartupSplash(app, top)
    }
}

/**
 * The logo and name for a moment on launch. It's the exact same picture, size and position as the window background
 * the system shows the instant the app opens, so there's no jump between the two, then it fades quickly into Home.
 */
@Composable
private fun StartupSplash(app: AppState, top: Screen) {
    var show by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        if (!show) return@LaunchedEffect
        kotlinx.coroutines.delay(700)
        // Hold until Home's first picture is ready (it signals within 2.5s at most), so nothing pops in after.
        androidx.compose.runtime.snapshotFlow { app.homeReady || top != Screen.Home }.first { it }
        while (!com.reel.tv.ui.HeroPreload.loaded) kotlinx.coroutines.delay(20)
        show = false
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = show,
        enter = androidx.compose.animation.fadeIn(initialAlpha = 1f),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(R.drawable.splash_full),
                contentDescription = "DebridReel",
                modifier = Modifier.size(350.dp, 80.dp),
            )
        }
    }
}

/** Pill navigation across the top: Home · Live TV · TV Shows · Movies · Watchlist, with Search and Settings. */
@Composable
private fun TopNav(app: AppState, current: Screen, modifier: Modifier = Modifier) {
    // 50dp tall = the gap above the hero, so the bar sits exactly halfway between the screen top and the hero.
    Box(
        modifier.fillMaxWidth().height(50.dp).onFocusChanged { app.navFocused = it.hasFocus; if (!it.hasFocus) app.browsingNav = false }
            .padding(horizontal = 40.dp),
    ) {
        // Who's watching: their icon, top left. OK on it switches profile.
        val profiles by com.reel.tv.data.Profiles.list.collectAsState()
        val pv by com.reel.tv.data.Profiles.version.collectAsState()
        val me = remember(profiles, pv) { com.reel.tv.data.Profiles.current }
        var avatarFocused by remember { mutableStateOf(false) }
        Box(
            Modifier.align(Alignment.CenterStart).size(30.dp)
                .onFocusChanged { avatarFocused = it.isFocused }
                .clip(androidx.compose.foundation.shape.CircleShape)
                .border(2.dp, if (avatarFocused) Color.White else Color.White.copy(alpha = 0.25f), androidx.compose.foundation.shape.CircleShape)
                .dpadClickable({ app.profileUi.open(fromMenu = true) }),
            contentAlignment = Alignment.Center,
        ) {
            // The icon fills the circle (its own rounded corners fall outside it).
            com.reel.tv.ui.AvatarImage(me?.icon ?: "orange1", 30.dp, Modifier.scale(1.3f))
        }
        val tabs = listOf(
            NavItem(null, Icons.Default.Search, Screen.Search),
            NavItem("Home", null, Screen.Home),
            NavItem("Live TV", null, Screen.Live),
            NavItem("TV Shows", null, Screen.Shows),
            NavItem("Movies", null, Screen.Movies),
            NavItem("Watchlist", null, Screen.Watchlist),
        )
        val down = { app.contentEntry?.let { runCatching { it.requestFocus() }.isSuccess } ?: false }
        // Tabs and Settings sit together on the right, in line with the hero's right edge.
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            NavPill(
                tabs, selected = tabs.indexOfFirst { it.screen == current }, onDown = down, onRequesters = { app.navFocus = it },
                onOpenTab = { app.openTabFocused = it },
                onBrowse = { app.setRootFromNav(it.screen) },
            ) { app.openTab(it.screen) }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.onFocusChanged { app.settingsPillFocused = it.hasFocus }) { NavPill(
                listOf(NavItem(null, Icons.Default.Settings, Screen.Settings)), selected = if (current == Screen.Settings) 0 else -1, onDown = down,
                onRequesters = { app.settingsNavFocus = it },
                onBrowse = { app.setRootFromNav(it.screen) },
            ) {
                app.openTab(Screen.Settings)
            } }
        }
    }
}

/** True when the last remote press in the top bar was ◀/▶, so moving between the two pills isn't redirected. */
private var navSideways = false

private data class NavItem(val label: String?, val icon: ImageVector?, val screen: Screen)

/**
 * Glass pill whose white highlight glides to whichever tab you're on, and back to the open page's tab
 * when you leave the bar.
 */
@Composable
private fun NavPill(
    items: List<NavItem>,
    selected: Int,
    onDown: () -> Boolean,
    onRequesters: (FocusRequester?) -> Unit = {},
    onOpenTab: (Boolean) -> Unit = {},
    onBrowse: (NavItem) -> Unit = {},
    onPick: (NavItem) -> Unit,
) {
    var focusedIndex by remember { mutableIntStateOf(-1) }
    // Moving along the bar only moves the highlight; a tab opens when you press OK on it.
    val requesters = remember(items.size) { List(items.size) { FocusRequester() } }
    androidx.compose.runtime.SideEffect { onRequesters(requesters.getOrNull(selected)); onOpenTab(selected >= 0 && focusedIndex == selected) }
    val bounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    // White = where you are on the bar (only while the bar is selected); grey = the tab that's open.
    val target = focusedIndex
    val b = bounds[target]
    val anim = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.86f, stiffness = 520f)
    // Glides between neighbouring tabs; when the highlight (re)appears, e.g. coming across from Settings, it starts
    // where it should be instead of sweeping in from an old spot.
    val ax = remember { androidx.compose.animation.core.Animatable(0f) }
    val aw = remember { androidx.compose.animation.core.Animatable(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(target, b) {
        if (b == null || target < 0) { shown = false; return@LaunchedEffect }
        if (!shown) { ax.snapTo(b.first); aw.snapTo(b.second); shown = true }
        else { kotlinx.coroutines.coroutineScope { launch { ax.animateTo(b.first, anim) }; aw.animateTo(b.second, anim) } }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(Modifier.glass(RoundedCornerShape(50)).padding(3.dp)) {
        bounds[selected]?.let { sb ->
            if (selected >= 0) Box(
                Modifier
                    .offset { androidx.compose.ui.unit.IntOffset(sb.first.toInt(), 0) }
                    .width(with(density) { sb.second.toDp() })
                    .height(24.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.22f))
            )
        }
        if (b != null && target >= 0 && shown) {
            // The white highlight is only redrawn as it glides (read while drawing), so moving along the bar
            // doesn't rebuild the bar on every frame.
            Box(
                Modifier.matchParentSize().drawBehind {
                    val h = 24.dp.toPx()
                    drawRoundRect(
                        Color.White,
                        topLeft = androidx.compose.ui.geometry.Offset(ax.value, (size.height - h) / 2f),
                        size = androidx.compose.ui.geometry.Size(aw.value, h),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2f, h / 2f),
                    )
                }
            )
        }
        Row(
            Modifier.onPreviewKeyEvent { ev ->
                ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN &&
                    ev.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN && onDown()
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { i, item ->
                val lit = i == target
                Box(
                    Modifier
                        .onGloballyPositioned {
                            val v = it.positionInParent().x to it.size.width.toFloat()
                            if (bounds[i] != v) bounds[i] = v
                        }
                        .focusRequester(requesters[i])
                        .onFocusChanged {
                            if (it.isFocused) {
                                // Coming up into the bar from the page: start on the open page's tab, not on Search.
                                if (focusedIndex == -1 && selected >= 0 && i != selected && !navSideways) {
                                    runCatching { requesters[selected].requestFocus() }
                                } else focusedIndex = i
                                navSideways = false
                            } else if (focusedIndex == i) focusedIndex = -1
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN &&
                                (ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT || ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                            ) navSideways = true
                            false
                        }
                        .clip(RoundedCornerShape(50))
                        .dpadClickable({ onPick(item) })
                        .height(24.dp)
                        .then(if (item.label == null) Modifier.width(24.dp) else Modifier.padding(horizontal = 11.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val fg = if (lit) Color(0xFF111111) else TextPrimary.copy(alpha = 0.88f)
                    if (item.icon != null) Icon(item.icon, contentDescription = item.screen.toString(), tint = fg, modifier = Modifier.size(12.dp))
                    if (item.label != null) Text(item.label, color = fg, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}


/** If DebridReel crashed last time, shows the error once so it can be photographed and shared. OK/Back closes it. */
/**
 * Closes the app can't catch itself (the TV shutting it for memory, a freeze, a crash in the video decoder):
 * Android keeps a note of why, which is shown once on the next start. Android 11+ only.
 */
private fun lastExitReason(ctx: android.content.Context): String? {
    if (android.os.Build.VERSION.SDK_INT < 30) return null
    val am = ctx.getSystemService(android.app.ActivityManager::class.java) ?: return null
    val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() ?: return null
    // Only when it was on screen at the time: the TV tidying the app away in the background is normal.
    if (info.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return null
    val sp = ctx.getSharedPreferences("exit_seen", android.content.Context.MODE_PRIVATE)
    if (info.timestamp <= sp.getLong("t", 0L)) return null
    sp.edit().putLong("t", info.timestamp).apply()
    val why = when (info.reason) {
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "The TV closed DebridReel because it ran out of memory."
        android.app.ApplicationExitInfo.REASON_ANR -> "DebridReel froze and the TV closed it (not responding)."
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "DebridReel crashed in a system part (video/picture decoder)."
        android.app.ApplicationExitInfo.REASON_CRASH -> "DebridReel crashed."
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "The TV stopped DebridReel (signal ${info.status}) — usually to free memory."
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "The TV closed DebridReel for using too much of the processor."
        else -> return null
    }
    val mem = "Memory when it closed: ${info.pss / 1024}MB (RSS ${info.rss / 1024}MB)"
    val trace = runCatching {
        // For a freeze: the main thread's stack from the TV's report (where it was stuck), app lines first.
        info.traceInputStream?.bufferedReader()?.useLines { seq ->
            val lines = seq.toList()
            val start = lines.indexOfFirst { it.startsWith("\"main\"") }
            if (start < 0) lines.filter { it.isNotBlank() }.take(14).joinToString("\n")
            else {
                val block = lines.drop(start).takeWhile { it.isNotBlank() }
                val state = block.take(1) + block.filter { it.contains("- waiting") || it.contains("- locked") || it.contains("- sleeping") }.take(3)
                val frames = block.filter { it.trimStart().startsWith("at ") }
                val ours = frames.filter { "com.reel" in it }.take(10)
                (state + listOf("Main thread:") + frames.take(8) + listOf("App code:") + ours).joinToString("\n") { it.trim().take(140) }
            }
        }
    }.getOrNull()
    return listOfNotNull(java.util.Date(info.timestamp).toString(), why, info.description, mem, trace).joinToString("\n")
}

@Composable
private fun CrashNotice() {
    val ctx = LocalContext.current
    var text by remember {
        mutableStateOf(runCatching {
            val f = java.io.File(ctx.filesDir, "last_crash.txt")
            if (f.exists()) f.readText().also { f.delete() } else lastExitReason(ctx)
        }.getOrNull())
    }
    val t = text ?: return
    val fr = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(1_200); runCatching { fr.requestFocus() } }
    BackHandler { text = null }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(720.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(Color(0xFF1C1C22)).padding(22.dp)
        ) {
            Text("DebridReel Closed Unexpectedly Last Time", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Take a photo of this and send it to Claude.", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Text(t.lines().take(18).joinToString("\n"), color = Color.White.copy(alpha = 0.85f), fontSize = 8.sp, lineHeight = 10.sp)
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.focusRequester(fr).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(Color.White)
                    .clickable { text = null }.padding(horizontal = 26.dp, vertical = 8.dp)
            ) { Text("OK", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
    }
}


/**
 * Smoothness meter: frames per second, and the slowest frames in the last couple of seconds. At 60fps every frame
 * should take about 17ms; anything over ~34ms is a visible stutter.
 */
@Composable
private fun PerfMeter(modifier: Modifier) {
    var text by remember { mutableStateOf("…") }
    DisposableEffect(Unit) { com.reel.tv.Perf.startWatchdog(); onDispose { com.reel.tv.Perf.stopWatchdog() } }
    LaunchedEffect(Unit) {
        var last = 0L
        var windowStart = 0L
        var frames = 0
        var slow = 0
        var worst = 0L
        var blame = ""
        var lastGc = android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
        var lastGcBlock = android.os.Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull() ?: 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { t ->
                if (last != 0L) {
                    val ms = (t - last) / 1_000_000
                    frames++
                    if (ms > 34) slow++
                    if (ms > worst) {
                        worst = ms
                        val since = android.os.SystemClock.uptimeMillis() - com.reel.tv.Perf.lastMarkAt
                        blame = if (ms > 60 && com.reel.tv.Perf.lastMark.isNotBlank() && since < 3000) " (${com.reel.tv.Perf.lastMark} +${since}ms)" else ""
                    }
                }
                last = t
                if (windowStart == 0L) windowStart = t
                if (t - windowStart >= 2_000_000_000L) {
                    val rt = Runtime.getRuntime()
                    val heap = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
                    val native = android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576
                    // Memory clean-ups in the last 2s, and how long they froze the app (blocking).
                    val gcCount = android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
                    val gcBlock = android.os.Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull() ?: 0L
                    val gcText = " · gc ${gcCount - lastGc}" + if (gcBlock > lastGcBlock) " (${gcBlock - lastGcBlock}ms frozen)" else ""
                    lastGc = gcCount; lastGcBlock = gcBlock
                    val stall = com.reel.tv.Perf.lastStall
                    text = (if (stall.isNotBlank()) "$stall\n" else "") + "${frames / 2} fps · ${slow} stutters · worst ${worst}ms$blame · mem ${heap}+${native}MB$gcText"
                    frames = 0; slow = 0; worst = 0; blame = ""; windowStart = t
                }
            }
        }
    }
    Text(
        text, color = Color.White, fontSize = 10.sp,
        modifier = modifier.padding(10.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 8.dp, vertical = 4.dp),
    )
}
