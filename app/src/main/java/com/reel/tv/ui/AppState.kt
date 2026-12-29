package com.reel.tv.ui

import android.content.Context
import android.content.Intent
import com.reel.tv.data.live.Channel
import com.reel.tv.data.live.LiveStore
import com.reel.tv.data.live.Programme
import com.reel.tv.player.LivePlayerActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import com.reel.tv.data.ContinueItem
import com.reel.tv.data.Launcher
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One long-lived scope for small app-wide jobs (short delays, focus moves), instead of a new one each time. */
internal val AppScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

sealed interface Screen {
    val stateKey: String
    val isRoot: Boolean get() = false

    data object Home : Screen { override val stateKey = "home"; override val isRoot = true }
    data object Search : Screen { override val stateKey = "search"; override val isRoot = true }
    data object Shows : Screen { override val stateKey = "shows"; override val isRoot = true }
    data object Movies : Screen { override val stateKey = "movies"; override val isRoot = true }
    data class Similar(val title: Title) : Screen { override val stateKey get() = "similar:${title.key}" }
    data object Watchlist : Screen { override val stateKey = "watchlist"; override val isRoot = true }
    data object Settings : Screen { override val stateKey = "settings"; override val isRoot = true }
    data object Live : Screen { override val stateKey = "live"; override val isRoot = true }
    data class Guide(val group: String) : Screen { override val stateKey get() = "guide:$group" }
    data class Details(val title: Title) : Screen { override val stateKey get() = "details:${title.key}" }
    data class Sources(
        val title: Title,
        val found: Launcher.Found,
        val season: Int?,
        val episode: Int?,
        val episodeName: String?,
    ) : Screen { override val stateKey get() = "sources:${title.key}:$season:$episode" }
}

/** Navigation, the "finding sources" flow, toasts and focus memory, shared by every screen. */
class AppState(val ctx: Context, private val scope: CoroutineScope) {
    val stack = mutableStateListOf<Screen>(if (Prefs.startOnLive) Screen.Live else Screen.Home)
    /** Where ▼ from the top bar should land on the current screen (e.g. Home's hero). */
    var contentEntry: androidx.compose.ui.focus.FocusRequester? = null

    /** The open page's tab in the top bar (so a screen can start with focus up there). */
    var navFocus: androidx.compose.ui.focus.FocusRequester? = null
    var settingsNavFocus: androidx.compose.ui.focus.FocusRequester? = null
    var settingsPillFocused = false

    /** True once, when [screen] is opened with no remembered position: the screen chooses where focus starts. */
    fun takeFreshStart(screen: String): Boolean {
        if (screen !in pendingRestore || lastFocus[screen] != null) return false
        pendingRestore -= screen
        return true
    }

    /** 0 = top bar shown, 1 = hidden (Home's full-screen Live TV preview). */
    var navHidden by mutableStateOf(0f)
    /** Set once Home's first hero picture and logo are ready, so the splash can hand over without anything popping in. */
    var homeReady by mutableStateOf(false)

    var loading by mutableStateOf<String?>(null)
        private set
    var toast by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null
    private val lastFocus = HashMap<String, String>()
    private val pendingRestore = HashSet<String>().apply { add(Screen.Home.stateKey); add(Screen.Live.stateKey) }

    val top: Screen get() = stack.last()

    private var pushing = false
    fun push(s: Screen) {
        if (pushing) return // a second OK while the picture is being taken
        pushing = true
        val go: () -> Unit = { pushing = false; OkHold.screenChanged(); pendingRestore += s.stateKey; stack.add(s) }
        if (HomeSnap.covers(top)) HomeSnap.take(ctx, top.stateKey, go) else go()
    }

    fun pop() {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            OkHold.screenChanged()
            pendingRestore += top.stateKey
            if (HomeSnap.covers(top)) HomeSnap.cover(top.stateKey, nav = false) else HomeSnap.drop()
        }
    }

    /** A tab to open fresh at its top (its saved scroll/row is dropped before it's shown). */
    var resetKey by mutableStateOf<String?>(null)

    /**
     * Switching tabs: the new tab starts at its top (Home on the hero, Watchlist on its first row, the others
     * scrolled to the top). Returns whether it was already there (then its last picture can cover the build).
     */
    private fun resetTab(s: Screen): Boolean {
        val wasTop = when (s) {
            Screen.Home -> HomeMemory.slot == -1 && HeroMemory.index == 0
            Screen.Watchlist -> WatchMemory.slot == 0
            Screen.Shows -> ShowsMemory.slot == -1 && ShowsMemory.heroIndex == 0
            Screen.Movies -> MoviesMemory.slot == -1 && MoviesMemory.heroIndex == 0
            else -> false
        }
        when (s) {
            Screen.Home -> { HomeMemory.slot = -1; HomeMemory.targets.clear(); HeroMemory.index = 0 }
            Screen.Watchlist -> { WatchMemory.slot = 0; WatchMemory.targets.clear() }
            Screen.Shows -> { ShowsMemory.slot = -1; ShowsMemory.targets.clear(); ShowsMemory.heroIndex = 0 }
            Screen.Movies -> { MoviesMemory.slot = -1; MoviesMemory.targets.clear(); MoviesMemory.heroIndex = 0 }
            else -> {}
        }
        if (s != Screen.Settings) resetKey = s.stateKey
        return wasTop
    }

    /** Set by Home while it's open: puts it back on the hero at once. */
    var homeToTop: (() -> Unit)? = null
    /** When the remote was last pressed. */
    var lastKeyAt = 0L

    /** A profile has been picked: Home, on the hero, whatever was open before. Returns whether Home has to be built. */
    fun homeForProfile(): Boolean {
        navPending?.let { navHandler.removeCallbacks(it) }; navPending = null
        browsingNav = false
        HomeSnap.forget()
        val here = stack.size == 1 && top == Screen.Home
        if (here) { homeToTop?.invoke(); return false }
        resetTab(Screen.Home)
        pendingRestore += Screen.Home.stateKey
        stack.clear(); stack.add(Screen.Home)
        return true
    }

    fun setRoot(s: Screen) {
        navPending?.let { navHandler.removeCallbacks(it) }; navPending = null
        browsingNav = false
        if (stack.size == 1 && top == s) return
        val go: () -> Unit = {
            stack.clear()
            HomeSnap.drop()
            val wasTop = resetTab(s)
            pendingRestore += s.stateKey
            stack.add(s)
            // Arriving on Home or Watchlist: show how it last looked while it builds (no blank moment) — only if
            // that was its top, since it now always opens at the top.
            if (HomeSnap.covers(s) && wasTop) HomeSnap.cover(s.stateKey, nav = true)
        }
        if (HomeSnap.covers(top)) HomeSnap.take(ctx, top.stateKey, go) else go()
    }

    /** Who's Watching: shown every time the app opens, over Home (which builds behind it). */
    var pickerOpen by mutableStateOf(true)
    val profileUi by lazy { ProfileUi(this).also { it.open() } }

    /** True while focus is on the open page's own tab (not just somewhere on the bar, such as the profile icon). */
    var openTabFocused = false

    /** True while focus is on the top bar. */
    var navFocused by mutableStateOf(false)

    /**
     * Opens a tab from the top bar (OK pressed) and puts focus on its first thing: the hero on Home, the first
     * row/card elsewhere (pages focus their own first item when opened this way).
     */
    /** Bumped each time Search is opened from the top bar: the search box takes focus. */
    var focusSearch by mutableStateOf(0)
    var focusSearchDone = 0

    fun openTab(s: Screen) {
        if (s == Screen.Search) focusSearch++
        val same = stack.size == 1 && top == s
        setRoot(s)
        if (s == Screen.Home || same) {
            AppScope.launch {
                kotlinx.coroutines.delay(if (same) 30 else 180)
                runCatching { contentEntry?.requestFocus() }
            }
        }
    }

    /** True while you're moving along the top bar: pages open as you pass them but don't take focus. */
    var browsingNav by mutableStateOf(false)

    /** Opens a page from the top bar as you move onto its tab (no press needed), leaving focus on the bar. */
    /**
     * Moving along the top bar swaps the page underneath, but only once you pause on a tab (~0.3 s). Passing over
     * Live TV / TV Shows / Movies on the way to another tab no longer builds each of those pages, which is what made
     * the top bar feel sluggish.
     */
    private val navHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var navPending: Runnable? = null
    fun setRootFromNav(s: Screen) {
        browsingNav = true
        navPending?.let { navHandler.removeCallbacks(it) }
        if (stack.size == 1 && top == s) return
        val r = Runnable {
            navPending = null
            if (!(stack.size == 1 && top == s)) {
                val go: () -> Unit = {
                    if (navPending == null && !(stack.size == 1 && top == s)) {
                        stack.clear(); HomeSnap.drop()
                        val wasTop = resetTab(s)
                        stack.add(s)
                        // Arriving on Home or Watchlist: its last picture covers the build, if that was its top.
                        if (HomeSnap.covers(s) && wasTop) HomeSnap.cover(s.stateKey, nav = true)
                    }
                }
                if (HomeSnap.covers(top)) HomeSnap.take(ctx, top.stateKey, go) else go()
            }
        }
        navPending = r
        navHandler.postDelayed(r, 300)
    }

    fun openDetails(t: Title) = push(Screen.Details(t))

    // ---- focus memory: when you come back to a screen, focus returns to the card you left ----
    fun rememberFocus(screen: String, key: String) { lastFocus[screen] = key }

    suspend fun maybeRestore(screen: String, key: String, isDefault: Boolean, fr: FocusRequester) {
        if (screen !in pendingRestore) return
        val wanted = lastFocus[screen]
        if (wanted == key || (wanted == null && isDefault)) {
            pendingRestore -= screen
            delay(80)
            runCatching { fr.requestFocus() }
        }
    }

    // ---- playback ----
    fun play(t: Title, s: Int?, e: Int?, episodeName: String?, chooseSource: Boolean = false) {
        job?.cancel()
        com.reel.tv.Perf.playStart()
        if (Prefs.autoplay && !chooseSource) {
            // Straight into the player (DebridStream-style); it finds the link behind its own spinner.
            Launcher.playBest(ctx, t, s, e, episodeName)
            return
        }
        loading = ""
        job = scope.launch {
            try {
                val found = Launcher.get(t, s, e)
                com.reel.tv.Perf.step("links")
                loading = null
                if (Prefs.autoplay && !chooseSource) Launcher.play(ctx, t, found, 0, s, e, episodeName)
                else push(Screen.Sources(t, found, s, e, episodeName))
            } catch (c: CancellationException) {
                throw c
            } catch (ex: Exception) {
                loading = null
                showToast(ex.message ?: "Something Went Wrong")
            }
        }
    }

    fun playContinue(item: ContinueItem, chooseSource: Boolean = false) =
        play(item.title, item.season, item.episode, item.episodeName, chooseSource)

    // ---- live TV ----
    fun playLive(ch: Channel, group: String) {
        // The preview lets go of the stream now, before the player opens (one connection at a time).
        com.reel.tv.data.live.LiveConn.stopAll()
        ctx.startActivity(
            Intent(ctx, LivePlayerActivity::class.java)
                .putExtra(LivePlayerActivity.EXTRA_CHANNEL, ch.key)
                .putExtra(LivePlayerActivity.EXTRA_GROUP, group)
        )
    }

    fun playCatchup(ch: Channel, p: Programme) {
        val url = LiveStore.catchupUrl(ch, p) ?: return showToast("Catch-up Isn't Available For This Channel")
        com.reel.tv.data.live.LiveConn.stopAll()
        ctx.startActivity(
            Intent(ctx, LivePlayerActivity::class.java)
                .putExtra(LivePlayerActivity.EXTRA_CHANNEL, ch.key)
                .putExtra(LivePlayerActivity.EXTRA_CATCHUP_URL, url)
                .putExtra(LivePlayerActivity.EXTRA_CATCHUP_TITLE, p.title)
        )
    }

    fun cancelLoading() { job?.cancel(); loading = null }

    fun showToast(msg: String) {
        toast = msg
        scope.launch { delay(4000); if (toast == msg) toast = null }
    }
}
