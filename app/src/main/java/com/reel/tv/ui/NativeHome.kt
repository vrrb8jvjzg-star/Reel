package com.reel.tv.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import coil.load
import com.reel.tv.Perf
import com.reel.tv.R
import com.reel.tv.data.ContinueItem
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.MediaType
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import com.reel.tv.data.TitleDetails
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trailers
import com.reel.tv.player.TrailerMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor

/*
 * The new Home, built with Android's own views (the same toolkit smooth TV apps like DebridStream use) instead of
 * Compose. Same look and behaviour as before (see the project's "Home rebuild checklist"), but moving the page is
 * just the graphics chip shifting ready-made layers: nothing is rebuilt per frame.
 */

// Sizes (dp), identical to the Compose Home.
private const val N_PAGE_TOP = 50f
private const val N_HERO_H = 430f
private const val N_HERO_SLOT = 440f
private const val N_ROW_SLOT = 378f
private const val N_SHELF_H = 250f
private const val N_WIDE = 490f
private const val N_POSTER = 167f
private const val N_GAP = 6f
private const val TEXT_SCALE = 1.1f // the rest of the app shows text 10% larger

private fun View.dp(v: Float): Float = v * resources.displayMetrics.density
private fun View.dpi(v: Float): Int = (v * resources.displayMetrics.density).toInt()
private val EASE = PathInterpolator(0.42f, 0f, 0.58f, 1f)
private val SHELF_EASE = PathInterpolator(0.4f, 0f, 0.2f, 1f) // FastOutSlowIn

private fun TextView.style(sp: Float, color: Int, bold: Boolean = false, lines: Int = 1) {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * TEXT_SCALE)
    setTextColor(color)
    typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    includeFontPadding = false
    fontFeatureSettings = "pnum" // so "S1:E1" doesn't read as "S1 :E1"
    maxLines = lines
    ellipsize = TextUtils.TruncateAt.END
    // Simple, greedy line breaking: Android's default "high quality" breaking (and hyphenation) was showing up as
    // 200-300ms freezes the first time a row's description changed.
    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
}

/** Compose entry point: hands the lists to the view-based Home and wires focus to the top bar. */
@Composable
fun NativeHome(app: AppState, trendingMovies: List<Title>, trendingShows: List<Title>, cw: List<ContinueItem>, rotation: List<Title>, more: List<Pair<String, List<Title>>> = emptyList()) {
    val ctx = LocalContext.current
    val view = remember { NativeHomeView(ctx, app) }
    val fr = remember { FocusRequester() }
    DisposableEffect(Unit) {
        app.contentEntry = fr
        val toTop = { view.toTop() }
        app.homeToTop = toTop
        onDispose {
            if (app.homeToTop === toTop) app.homeToTop = null
            if (app.contentEntry === fr) app.contentEntry = null
            view.release()
        }
    }
    LaunchedEffect(trendingMovies, trendingShows, cw, rotation, more) { view.setData(trendingMovies, trendingShows, cw, rotation, more) }
    // Straight from the library as well: this keeps running while a film covers Home, so Continue Watching is already
    // in its new order when you come back.
    LaunchedEffect(Unit) { Library.continueWatching.collect { view.setContinue(it) } }
    // Built behind Who's Watching, but no trailer or rotation until it's actually shown.
    LaunchedEffect(app.pickerOpen) { view.setCovered(app.pickerOpen) }
    LaunchedEffect(Unit) {
        if (HomeSnap.shown == null) return@LaunchedEffect
        var n = 0
        while (n < 20 && (view.width == 0 || view.childCount == 0)) { delay(50); n++ }
        delay(350) // tiles and pictures (from memory) in place
        HomeSnap.reveal()
    }
    // Opening the app (or coming back to Home) starts on the hero / where you were.
    LaunchedEffect(Unit) {
        // Behind Who's Watching, focus is left to it (picking a profile puts focus on the hero).
        if (app.pickerOpen) return@LaunchedEffect
        var tries = 0
        while (tries < 30 && !view.hasFocus()) {
            if (!app.navFocused || tries == 0) runCatching { fr.requestFocus() }
            delay(100); tries++
            if (app.navFocused && tries > 3) break
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().focusRequester(fr))
}

/** Watchlist: a Watchlist Movies row and a Watchlist Series row, laid out and moving exactly like Home. */
/** A hero plus named rows, on its own memory (the TV Shows tab). */
@Composable
internal fun NativeRowsPage(app: AppState, memory: RowMemory, rotation: List<Title>, rows: List<Pair<String, List<Title>>>) {
    val ctx = LocalContext.current
    val view = remember { NativeHomeView(ctx, app, memory = memory) }
    val fr = remember { FocusRequester() }
    DisposableEffect(Unit) {
        app.contentEntry = fr
        onDispose {
            if (app.contentEntry === fr) app.contentEntry = null
            view.release()
        }
    }
    LaunchedEffect(rotation, rows) { view.setData(emptyList(), emptyList(), emptyList(), rotation, rows) }
    // Like Home: opening the tab lands on the hero.
    LaunchedEffect(Unit) {
        var tries = 0
        while (tries < 30 && !view.hasFocus()) {
            if (!app.navFocused || tries == 0) runCatching { fr.requestFocus() }
            delay(100); tries++
            if (app.navFocused && tries > 3) break
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().focusRequester(fr))
}

@Composable
fun NativeWatchlist(app: AppState, movies: List<Title>, shows: List<Title>) {
    val ctx = LocalContext.current
    val view = remember { NativeHomeView(ctx, app, watch = true) }
    val fr = remember { FocusRequester() }
    DisposableEffect(Unit) {
        app.contentEntry = fr
        onDispose {
            if (app.contentEntry === fr) app.contentEntry = null
            view.release()
        }
    }
    LaunchedEffect(movies, shows) { view.setData(movies, shows, emptyList(), emptyList()) }
    LaunchedEffect(Unit) {
        delay(120)
        if (!app.browsingNav && !app.navFocused) runCatching { fr.requestFocus() }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().focusRequester(fr))
}

// ------------------------------------------------------------------------------------------------ the page

@SuppressLint("ViewConstructor")
internal class NativeHomeView(
    ctx: Context, private val app: AppState, private val watch: Boolean = false, memory: RowMemory? = null,
) : FrameLayout(ctx) {
    /** Watchlist uses the same rows as Home (like DebridStream), without the hero. The TV Shows tab has its own. */
    private val mem: RowMemory = memory ?: if (watch) WatchMemory else HomeMemory
    /** Extra named rows after the built-in ones (Most Anticipated…, the TV Shows tab's rows). */
    private var extra: List<Pair<String, List<Title>>> = emptyList()
    private val scope = MainScope()
    private var movies: List<Title> = emptyList()
    private var shows: List<Title> = emptyList()
    private var cw: List<ContinueItem> = emptyList()
    private var rotation: List<Title> = emptyList()
    private var rows: List<String> = emptyList()

    private var slot = if (watch) mem.slot.coerceAtLeast(0) else mem.slot
    private var keptSlot = slot
    private var pos = slot.toFloat()
    private var slotAnim: ValueAnimator? = null
    private var keepJob: Job? = null
    private var pageFocused = false

    private val page = FrameLayout(ctx).apply { clipChildren = true; clipToPadding = true }
    private var hero: HeroView? = null
    private val rowViews = HashMap<Int, RowView>()
    private val sigs = HashMap<String, String>()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        clipChildren = true
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { topMargin = dpi(N_PAGE_TOP) })
        // The splash hands over once the first hero picture is up, or after 2.5s at the latest.
        scope.launch { delay(2_500); app.homeReady = true }
    }

    /*
     * Any text or card change inside Home used to ask the whole Compose screen to re-measure (that's the
     * "LayoutModifierNodeCoordinator" freeze). Home is always full-screen and fixed in size, so it now re-lays
     * itself out at the start of the next frame and Compose never hears about it.
     */
    private var selfLayoutPosted = false
    override fun requestLayout() {
        if (!isLaidOut || width == 0 || height == 0 || isInLayout) { super.requestLayout(); return }
        if (selfLayoutPosted) return
        selfLayoutPosted = true
        postOnAnimation {
            selfLayoutPosted = false
            forceLayout()
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(left, top, right, bottom)
        }
    }

    /** When a key was last pressed: fresh lists wait until you pause, so rows never change mid-move. */
    private var lastKeyAt = 0L

    private class Data(val m: List<Title>, val s: List<Title>, val c: List<ContinueItem>, val rot: List<Title>, val more: List<Pair<String, List<Title>>>)
    private var shownData: Data? = null
    private var pendingData: Data? = null
    private var prepJob: Job? = null
    /** Set when you've just removed something yourself: the row updates at once instead of waiting for a pause. */
    private var urgent = false
    private var released = false

    /** Nothing of this page can be seen right now (a film is playing on top, or Who's Watching covers it). */
    private val unseen get() = covered || windowVisibility != View.VISIBLE || !isAttachedToWindow

    fun setData(m: List<Title>, s: List<Title>, c: List<ContinueItem>, rot: List<Title>, more: List<Pair<String, List<Title>>> = emptyList()) =
        submit(Data(m, s, c, rot, more))

    private var continueAt = 0L

    /** Continue Watching on its own, straight from the library, so it's brought up to date while a film covers Home. */
    fun setContinue(c: List<ContinueItem>) {
        val base = pendingData ?: shownData ?: return
        if (c == base.c) return
        // Behind a playing film only the progress moves on, every few seconds: once a minute is plenty (and once more
        // as the film closes).
        val now = SystemClock.uptimeMillis()
        if (TrailerPlayers.filmPlaying && now - continueAt < 60_000 && c.size == base.c.size &&
            c.indices.all { c[it].title.key == base.c[it].title.key && c[it].season == base.c[it].season && c[it].episode == base.c[it].episode }) return
        continueAt = now
        submit(Data(base.m, base.s, c, base.rot, base.more))
    }

    /**
     * New lists. Out of sight, they're applied straight away. On view, the new row's pictures are fetched and decoded
     * first and the page waits until you've paused, so nothing is ever seen filling in.
     */
    private fun submit(d: Data) {
        prepJob?.cancel()
        if (rows.isEmpty() || unseen) { pendingData = null; urgent = false; applyData(d); return }
        pendingData = d
        prepJob = scope.launch {
            preload(d)
            while (!urgent && SystemClock.uptimeMillis() - lastKeyAt < 1_200) delay(150)
            urgent = false
            pendingData = null
            applyData(d)
        }
    }

    private fun rowsOf(d: Data) = buildList {
        if (d.c.isNotEmpty()) add("cw"); if (d.m.isNotEmpty()) add("tm"); if (d.s.isNotEmpty()) add("ts")
        d.more.forEach { if (it.second.isNotEmpty()) add("x:" + it.first) }
    }

    private fun titlesOf(d: Data, kind: String): List<Title> = when (kind) {
        "cw" -> d.c.map { it.title }; "tm" -> d.m.take(30); "ts" -> d.s.take(30)
        else -> d.more.firstOrNull { "x:" + it.first == kind }?.second.orEmpty().take(30)
    }

    /** What each row holds, to tell whether a row on the page is up to date. */
    private fun sigOf(d: Data, kind: String): String =
        if (kind == "cw") d.c.joinToString { "${it.title.key}:${it.season}:${it.episode}:${(it.fraction * 100).toInt()}" }
        else titlesOf(d, kind).joinToString { it.key }

    /** Rows that can be seen where the page is resting: the current one and the top of the next. */
    private val inView get() = maxOf(slot, 0)..(slot + 1)

    /** Rows whose change is shown while you're looking at them; the others are swapped once they're out of sight. */
    private fun updatesInView(kind: String?) = watch || kind == "cw"

    private suspend fun preload(d: Data) {
        val r = rowsOf(d)
        if (r.isEmpty()) return
        for (j in inView) {
            val kind = r[j % r.size]
            val rv = rowViews[j] ?: continue
            if (rv.kind == kind && (rv.sig == sigOf(d, kind) || !updatesInView(kind))) continue
            // Only episode numbers or progress moved on: updated in place, no pictures needed.
            if (kind == "cw" && rv.kind == "cw" && rv.keys == d.c.map { it.title.key }) continue
            val items = titlesOf(d, kind)
            PicWarm.rowReady(context, items, (mem.targets[j] ?: 0).coerceIn(0, maxOf(0, items.size - 1)), 2_500)
        }
    }

    private fun applyData(d: Data) {
        shownData = d
        val m = d.m; val s = d.s; val c = d.c
        extra = d.more.filter { it.second.isNotEmpty() }
        if (extra.isNotEmpty()) post { warmExtra() }
        fun first(l: List<ContinueItem>) = l.firstOrNull()?.let { "${it.title.key}:${it.season}:${it.episode}" }
        val cwChanged = first(c) != first(cw)
        movies = m; shows = s; cw = c
        if (rotation.isEmpty() && d.rot.isNotEmpty()) rotation = d.rot
        rows = rowsOf(d)
        if (cwChanged && cw.isNotEmpty() && !keepCwPlace) mem.targets.keys.toList().forEach { j -> if (j >= 0 && kindAt(j) == "cw") mem.targets[j] = 0 }
        keepCwPlace = false
        if (hero == null && !watch) {
            hero = HeroView(context, app, scope, mem) { app.homeReady = true }.also {
                if (covered) it.setScreenShown(false)
                page.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, dpi(N_HERO_SLOT)))
            }
        }
        hero?.setRotation(rotation)
        sigs.clear(); rows.forEach { sigs[it] = sigOf(d, it) }
        // Back from watching: usually the same shows, only an episode number / progress moved on. Those tiles are
        // updated where they are.
        val cwKeys = cw.map { it.title.key }
        rowViews.forEach { (j, rv) -> if (rv.kind == "cw" && kindAt(j) == "cw" && rv.keys == cwKeys && rv.sig != sigs["cw"]) { rv.updateCw(cw); rv.sig = sigs["cw"] } }
        refreshRows(everything = unseen)
        applyPositions()
        updateStates()
        if (rows.isNotEmpty()) prefetch()
    }

    private fun upToDate(j: Int, rv: RowView) = rv.kind == kindAt(j) && rv.sig == sigs[rv.kind]

    /**
     * Brings rows up to date. Each row is judged on its own, so one list changing never rebuilds the rest. Rows out of
     * sight are simply rebuilt. A row you can see either waits until it has left the screen, or (Continue Watching,
     * Watchlist, or a row that has changed place) is built complete underneath and the old one fades off it.
     */
    private fun refreshRows(everything: Boolean) {
        dropGhosts()
        rowViews.entries.filter { (j, rv) -> !upToDate(j, rv) }.map { it.key }.forEach { j ->
            val rv = rowViews[j] ?: return@forEach
            val seen = !everything && j in inView
            if (seen && rv.kind == kindAt(j) && !updatesInView(rv.kind)) return@forEach
            rowViews.remove(j)
            if (!seen) { page.removeView(rv); rv.release(); return@forEach }
            rv.translationZ = 1f
            val g = Ghost(rv, j)
            ghosts += g
            rv.animate().alpha(0f).setStartDelay(60).setDuration(200).withEndAction { if (ghosts.remove(g)) { page.removeView(rv); rv.release() } }.start()
        }
        syncSlots()
    }

    /** Old rows fading off their replacements. They keep their place, and go at once if you move. */
    private class Ghost(val view: RowView, val j: Int)
    private val ghosts = ArrayList<Ghost>()
    private fun dropGhosts() {
        val g = ghosts.toList(); ghosts.clear()
        g.forEach { it.view.animate().cancel(); page.removeView(it.view); it.view.release() }
    }
    private var keepCwPlace = false

    private fun extraList(kind: String) = extra.firstOrNull { "x:" + it.first == kind }?.second.orEmpty()

    private val n get() = rows.size
    private fun kindAt(j: Int) = if (j < 0 || n == 0) null else rows[j % n]

    private fun countFor(kind: String?) = when (kind) {
        "cw" -> cw.size
        "tm" -> movies.size.coerceAtMost(30)
        "ts" -> shows.size.coerceAtMost(30)
        null -> 0
        else -> extraList(kind).size.coerceAtMost(30)
    }

    private fun slotY(j: Float): Float =
        if (watch) j * N_ROW_SLOT else if (j <= 0f) (j + 1f) * N_HERO_SLOT else N_HERO_SLOT + j * N_ROW_SLOT

    /** Rows built when you press (before the slide), removed after it has settled — never mid-slide. */
    private fun syncSlots(onlyVisible: Boolean = false) {
        if (n == 0) return
        val p = floor(pos).toInt()
        // While moving, only what can be seen during the slide is built; the rest waits until it has settled.
        val wanted = (if (onlyVisible) (((slot - 1)..(slot + 1)) + ((p - 1)..(p + 1)))
            else (((slot - 1)..(slot + 2)) + ((keptSlot - 1)..(keptSlot + 2)) + ((p - 1)..(p + 2))))
            .filter { it >= 0 }.toSet()
        if (onlyVisible) {
            for (j in wanted) if (!rowViews.containsKey(j)) addRow(j)
            applyPositions()
            return
        }
        rowViews.keys.filter { it !in wanted }.forEach { j -> rowViews.remove(j)?.let { page.removeView(it); it.release() } }
        for (j in wanted) if (!rowViews.containsKey(j)) addRow(j)
        // Every new row is put in its place straight away (otherwise it showed for a frame at the top, over the hero).
        applyPositions()
    }

    private fun addRow(j: Int) {
        run {
            val kind = kindAt(j) ?: return
            val title = when (kind) {
                "cw" -> "Continue Watching"
                "tm" -> if (watch) "Watchlist Movies" else "Trending Movies"
                "ts" -> if (watch) "Watchlist Series" else "Trending TV Shows"
                else -> kind.removePrefix("x:")
            }
            val rv = RowView(context, kind, title, scope, app,
                movies = when (kind) { "tm" -> movies.take(30); "ts" -> shows.take(30); "cw" -> emptyList(); else -> extraList(kind).take(30) },
                cw = if (kind == "cw") cw else emptyList(),
                target = (mem.targets[j] ?: 0).coerceIn(0, maxOf(0, countFor(kind) - 1)),
            )
            rv.sig = sigs[kind]
            rowViews[j] = rv
            if (unseen) rv.setScreenShown(false) // quiet until it's on view
            rv.translationY = dp(slotY(j.toFloat()) - slotY(pos))
            page.addView(rv, LayoutParams(LayoutParams.MATCH_PARENT, dpi(N_ROW_SLOT)))
        }
    }

    private fun applyPositions() {
        val base = slotY(pos)
        hero?.translationY = dp(slotY(-1f) - base)
        hero?.visibility = if (pos < 0.999f) View.VISIBLE else View.INVISIBLE
        for ((j, rv) in rowViews) rv.translationY = dp(slotY(j.toFloat()) - base)
        for (g in ghosts) g.view.translationY = dp(slotY(g.j.toFloat()) - base)
    }

    private fun moveTo(newSlot: Int) {
        dropGhosts()
        slot = newSlot
        mem.slot = slot
        syncSlots(onlyVisible = true)
        updateStates()
        slotAnim?.cancel()
        keepJob?.cancel()
        val from = pos
        // Start the slide on the next frame, so the work of building a new row lands before it, not during it.
        post {
            slotAnim = ValueAnimator.ofFloat(from, slot.toFloat()).apply {
                duration = 300
                interpolator = EASE
                addUpdateListener { pos = it.animatedValue as Float; applyPositions() }
                start()
            }
            keepJob = scope.launch {
                delay(300 + 250)
                if (slot >= 0) hero?.parked()
                keptSlot = slot
                refreshRows(everything = false) // rows waiting for fresh content are swapped now they're out of sight
                applyPositions(); updateStates()
                // Rows that have left the screen go back to their first card.
                mem.targets.keys.filter { it < slot - 1 || it > slot + 2 }.forEach { mem.targets.remove(it) }
            }
        }
    }

    /**
     * On the first row of a later lap of the loop: the same rows are re-numbered as the first lap (nothing on screen
     * changes, nothing is rebuilt), so the hero is directly above again.
     */
    private fun backToFirstLap() {
        slotAnim?.cancel(); keepJob?.cancel(); dropGhosts()
        val by = slot
        val moved = rowViews.toList(); rowViews.clear()
        moved.forEach { (j, rv) -> if (j >= by) rowViews[j - by] = rv else { page.removeView(rv); rv.release() } }
        val t = mem.targets.toMap(); mem.targets.clear()
        t.forEach { (j, v) -> if (j >= by) mem.targets[j - by] = v }
        slot = 0; keptSlot = 0; pos = (pos - by).coerceAtLeast(0f)
        applyPositions()
    }

    /** Straight to the hero, every row back on its first card (done while Who's Watching covers the page). */
    fun toTop() {
        // Already there (the usual case when the app opens): nothing to rebuild.
        if (slot == -1 && pos <= -0.999f && keptSlot == -1 && mem.targets.values.all { it == 0 }) { closeMenu(); updateStates(); return }
        slotAnim?.cancel(); slotAnim = null; keepJob?.cancel(); dropGhosts(); closeMenu()
        slot = -1; keptSlot = -1; mem.slot = -1; mem.targets.clear(); pos = -1f
        rowViews.values.forEach { page.removeView(it); it.release() }
        rowViews.clear()
        syncSlots(); applyPositions(); updateStates()
    }

    private fun updateStates() {
        val heroSelected = pageFocused && slot == -1
        hero?.setSelected(heroSelected, heroUp = slot == -1)
        // Watchlist: the current row keeps its info showing even while you're up on the top bar.
        for ((j, rv) in rowViews) rv.setActive(pageFocused && j == slot, info = (pageFocused || watch) && j == slot)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        pageFocused = gainFocus
        if (gainFocus && !watch) app.rememberFocus((if (mem === ShowsMemory) Screen.Shows else if (mem === MoviesMemory) Screen.Movies else Screen.Home).stateKey, "hero")
        updateStates()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val shown = visibility == View.VISIBLE
        if (!shown) TrailerPlayers.idle() // leaving Home (e.g. to play something): free every trailer decoder
        // Covered by a film (not just being closed): anything waiting to change does so unseen, once the film has
        // had a few seconds to get going undisturbed.
        if (!shown) postDelayed({
            if (!released && isAttachedToWindow && windowVisibility != View.VISIBLE && shownData != null) {
                pendingData?.let { prepJob?.cancel(); pendingData = null; applyData(it) } ?: refreshRows(everything = true)
                applyPositions(); updateStates()
            }
        }, 4_000)
        hero?.setScreenShown(shown && !covered)
        rowViews.values.forEach { it.setScreenShown(shown && !covered) }
    }

    /** Hidden behind Who's Watching: built and ready, but quiet. */
    private var covered = false
    fun setCovered(c: Boolean) {
        if (covered == c) return
        covered = c
        val shown = !c && windowVisibility == View.VISIBLE
        hero?.setScreenShown(shown)
        rowViews.values.forEach { it.setScreenShown(shown) }
    }

    private var okDownSeen = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastKeyAt = android.os.SystemClock.uptimeMillis()
        val code = event.keyCode
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        menu?.let { m ->
            // While the menu is open it takes every key; Back closes it.
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) { if (event.action == KeyEvent.ACTION_UP) closeMenu(); return true }
            if (ok && event.action == KeyEvent.ACTION_UP && okSwallowUp) { okSwallowUp = false; return true }
            if (event.action == KeyEvent.ACTION_DOWN) when {
                code == KeyEvent.KEYCODE_DPAD_UP -> m.move(-1)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> m.move(1)
                ok && event.repeatCount == 0 -> m.pick()
            }
            return true
        }
        if (ok) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) { okDownAt = SystemClock.uptimeMillis(); longFired = false; okDownSeen = true }
            // A release whose press happened elsewhere (a hold on another screen) does nothing here.
            if (event.action == KeyEvent.ACTION_UP && !okDownSeen) return true
            // A long hold fires while still held (like DebridStream), so the menu appears without letting go.
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 && !longFired && SystemClock.uptimeMillis() - okDownAt > 600) {
                longFired = true; pressOk(true)
            }
            if (event.action == KeyEvent.ACTION_UP) { if (!longFired) pressOk(SystemClock.uptimeMillis() - okDownAt > 600); longFired = false; okDownSeen = false }
            return true
        }
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN &&
            code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // Speed limit (like DebridStream): presses or a held button can't queue moves faster than the page can show
        // them, so it never gets swamped. Along a row: one card per 170ms; between rows: one row per 300ms.
        val now = SystemClock.uptimeMillis()
        TrailerReaper.lastKeyAt = now
        val vertical = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
        if (now - lastMoveAt < if (vertical) 300 else 170) return true
        lastMoveAt = now
        Perf.mark(when (code) { KeyEvent.KEYCODE_DPAD_UP -> "UP"; KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"; KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"; else -> "RIGHT" })
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.repeatCount > 0) return true
                when {
                    slot < 0 -> { runCatching { app.navFocus?.requestFocus() } }
                    watch && (n == 0 || slot % n == 0) -> {
                        // Watchlist: up from the first row goes to the top bar.
                        if (slot != 0) { backToFirstLap(); moveTo(0) }
                        runCatching { app.navFocus?.requestFocus() }
                    }
                    n == 0 || slot % n == 0 -> {
                        // Up from the first row (on any lap of the loop) brings the hero back.
                        if (slot != 0) backToFirstLap()
                        moveTo(-1)
                    }
                    else -> moveTo(slot - 1)
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (n > 0) moveTo(slot + 1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val step = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                if (slot < 0) hero?.rotate(step)
                else rowViews[slot]?.let { rv ->
                    dropGhosts()
                    val t = (rv.target + step).coerceIn(0, maxOf(0, rv.count - 1))
                    if (t != rv.target) { rv.moveTo(t); mem.targets[slot] = t }
                }
            }
        }
        return true
    }

    private var okDownAt = 0L
    private var lastMoveAt = 0L
    private var longFired = false

    // ---- Continue Watching menu (hold OK): View Details · Remove · Close
    private var menu: CwMenuView? = null
    private var okSwallowUp = false

    private fun showCwMenu(i: Int, item: ContinueItem) {
        closeMenu()
        okSwallowUp = true // the release of the hold that opened it mustn't pick an option
        val row = slot
        val m = CwMenuView(context, listOf("View Details", "Remove", "Close")) { pick ->
            closeMenu()
            when (pick) {
                // Opened a couple of frames later, once the menu has gone from the screen: the picture of Home
                // taken for the way back mustn't include it (it lingered there on returning).
                0 -> postOnAnimation { postOnAnimation { postDelayed({ app.openDetails(item.title) }, 16) } }
                1 -> {
                    // Stay on the neighbouring card; the row rebuilds without this one.
                    mem.targets[row] = i.coerceAtMost(cw.size - 2).coerceAtLeast(0)
                    keepCwPlace = true; urgent = true
                    Library.forget(item.title)
                }
            }
        }
        menu = m
        val w = dpi(280f)
        addView(m, LayoutParams(w, -2).apply {
            // Centred on the screen itself (this view can be taller than the screen and scrolled).
            val loc = IntArray(2); getLocationOnScreen(loc)
            val dm = resources.displayMetrics
            leftMargin = (dm.widthPixels - w) / 2 - loc[0]
            topMargin = (dm.heightPixels - dpi(3 * 52f + 2 * 4f + 20f)) / 2 - loc[1] - scrollY
        })
        m.alpha = 0f
        // Home's content moves as you scroll, so centre it on the actual screen once it's laid out.
        m.post {
            if (menu !== m) return@post
            val loc = IntArray(2); m.getLocationOnScreen(loc)
            val root = m.rootView
            m.translationX += (root.width - m.width) / 2f - loc[0]
            m.translationY += (root.height - m.height) / 2f - loc[1]
            m.animate().alpha(1f).setDuration(120).start()
        }
    }

    private fun closeMenu() {
        menu?.let { removeView(it) }
        menu = null
    }

    private fun pressOk(long: Boolean) {
        if (slot < 0) { if (!long) hero?.current()?.let { app.openDetails(it) }; return }
        val rv = rowViews[slot] ?: return
        val i = rv.target
        when (rv.kind) {
            "cw" -> rv.cwAt(i)?.let { if (long) showCwMenu(i, it) else app.playContinue(it) }
            else -> rv.titleAt(i)?.let { app.openDetails(it) }
        }
    }

    /** Once the first hero is up: the first tiles of the first rows into memory, the ones after them onto storage. */
    private var prefetched = false
    private fun prefetch() {
        if (prefetched) return
        prefetched = true
        scope.launch {
            while (!app.homeReady) delay(100)
            delay(600)
            val lists = listOf(cw.map { it.title }, movies, shows).filter { it.isNotEmpty() } + extra.map { it.second }
            lists.take(2).forEach { l -> l.take(2).forEach { PicWarm.toMemory(context, PicWarm.wideRequest(context, it)) } }
            lists.take(3).forEach { l -> l.take(8).forEach { t ->
                PicWarm.toDisk(context, Tmdb.img(t.poster, "w500")); PicWarm.toDisk(context, Tmdb.img(t.backdrop, "w1280"))
            } }
        }
    }

    /**
     * The extra rows' first tiles, a row at a time: posters, wide pictures and logos saved to storage, so moving down
     * to a row finds everything there. A title's details are only looked up here if its logo isn't known yet.
     */
    private val warmedRows = HashSet<String>()
    private fun warmExtra() {
        val todo = extra.filter { it.first !in warmedRows }
        if (todo.isEmpty()) return
        todo.forEach { warmedRows += it.first }
        scope.launch {
            while (!app.homeReady) delay(100)
            delay(1_500)
            for ((_, list) in todo) {
                for (t in list.take(6)) PicWarm.toDisk(context, Tmdb.img(t.poster, "w500"))
                for (t in list.take(5)) {
                    PicWarm.toDisk(context, Tmdb.img(t.backdrop, "w1280"))
                    val logo = LogoCache.get(t.key) ?: runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()?.logo?.also { LogoCache.put(t.key, it) }
                    PicWarm.toDisk(context, Tmdb.img(logo, "w500"))
                }
            }
        }
    }

    fun release() {
        released = true
        slotAnim?.cancel()
        dropGhosts()
        hero?.release()
        rowViews.values.forEach { it.release() }
        scope.cancel()
    }
}

internal val POSTER_SIZE = coil.size.Size(360, 540)
internal val WIDE_SIZE = coil.size.Size(1000, 563)

// ------------------------------------------------------------------------------------------------ meta line

/** Rating thumb + %, year, genres, then (full) age badge and runtime / seasons. */
private class MetaLineView(ctx: Context, private val sizeSp: Float, private val full: Boolean = true) : LinearLayout(ctx) {
    init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    // The pieces are made once and re-used: making new text views on every hero/row move was costing up to
    // three-quarters of a second on this TV (the "TextPaint.<init>" freezes).
    private val textPx = sizeSp * TEXT_SCALE
    private val gap = dpi(sizeSp * 0.75f)
    private val thumb = ImageView(ctx).apply { setImageResource(R.drawable.ic_thumb_up) }
    private val pctView = TextView(ctx).apply { style(sizeSp, 0xFFFFFFFF.toInt(), bold = true) }
    private val yearView = TextView(ctx).apply { style(sizeSp, TextPrimary.toArgb()) }
    private val genreView = TextView(ctx).apply { style(sizeSp, TextPrimary.toArgb()) }
    private val lengthView = TextView(ctx).apply { style(sizeSp, TextPrimary.toArgb()) }
    private var badge: View? = null
    private var badgeCert: String? = null
    private var thumbColour = 0

    init {
        addView(thumb, LayoutParams(dpi(textPx * 1.05f), dpi(textPx * 1.05f)).apply { marginEnd = dpi(4f) })
        addView(pctView, LayoutParams(-2, -2).apply { marginEnd = gap })
        addView(yearView, LayoutParams(-2, -2).apply { marginEnd = gap })
        addView(genreView, LayoutParams(-2, -2).apply { marginEnd = gap })
        addView(lengthView, LayoutParams(-2, -2))
    }

    private fun TextView.set(v: String?) {
        if (v.isNullOrBlank()) { visibility = View.GONE } else { if (text?.toString() != v) text = v; visibility = View.VISIBLE }
    }

    fun bind(t: Title?, d: TitleDetails?) {
        if (t == null) { for (i in 0 until childCount) getChildAt(i).visibility = View.GONE; return }
        if (t.rating > 0) {
            val pct = (t.rating * 10).toInt()
            val c = when { pct <= 40 -> 0xFFE5484D.toInt(); pct < 60 -> 0xFFF5A623.toInt(); else -> 0xFF3DDC84.toInt() }
            // Only re-tint when the colour actually changes: re-tinting makes the TV redraw the icon from scratch.
            if (c != thumbColour) { thumb.setColorFilter(c); thumbColour = c }
            thumb.visibility = View.VISIBLE
            pctView.setTextColor(c); pctView.set("$pct%")
        } else { thumb.visibility = View.GONE; pctView.visibility = View.GONE }
        yearView.set(t.year)
        genreView.set(d?.genres?.let { g -> g.take(3).joinToString(" · ").takeIf { it.length <= 30 } ?: g.take(2).joinToString(" · ") })
        val cert = if (full) d?.certification else null
        if (cert != badgeCert) {
            badge?.let { removeView(it) }
            badge = cert?.let { ageBadge(it, textPx) }?.also { addView(it, indexOfChild(lengthView), LayoutParams(-2, -2).apply { marginEnd = gap }) }
            badgeCert = cert
        }
        lengthView.set(if (!full) null else if (t.type == MediaType.MOVIE) d?.runtime?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" }
            else d?.seasons?.size?.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" })
    }

    private fun ageBadge(cert: String, textPx: Float): View {
        val c = cert.trim().uppercase()
        val bbfc = when (c) {
            "U" -> 0xFF00A651; "PG" -> 0xFFF2B705; "12", "12A" -> 0xFFF58025
            "15" -> 0xFFE5007E; "18" -> 0xFFD6001C; "R18" -> 0xFF6A2C91
            else -> null
        }?.toInt()
        return TextView(context).apply {
            text = c
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.DEFAULT_BOLD
            if (bbfc != null) {
                val d = dpi(textPx * 1.55f)
                width = d; height = d
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textPx * (if (c.length > 2) 0.5f else 0.68f))
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bbfc); setStroke(dpi(1.5f), 0xE6FFFFFF.toInt()) }
            } else {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textPx * 0.8f)
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(dpi(5f), dpi(1.5f), dpi(5f), dpi(1.5f))
                background = GradientDrawable().apply { cornerRadius = dp(3f); setStroke(dpi(1f), 0xB3FFFFFF.toInt()) }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ title art

/** The title's logo (instantly if remembered), or its name in bold if there's no logo. */
private class TitleArtView(ctx: Context, private val maxW: Float, private val maxH: Float, private val fallbackSp: Float) : FrameLayout(ctx) {
    private val logo = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; maxWidth = dpi(maxW); maxHeight = dpi(maxH) }
    private val name = TextView(ctx).apply { style(fallbackSp, 0xFFFFFFFF.toInt(), bold = true, lines = 2); visibility = View.GONE }
    private var key: String? = null

    init {
        addView(logo, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        addView(name, LayoutParams(dpi(maxW), -2, Gravity.BOTTOM or Gravity.START))
    }

    /** Details never came: at least the name, never an empty corner. */
    fun showName(t: Title) {
        if (logo.drawable != null && key == t.key) return
        key = t.key; logo.visibility = View.GONE; name.text = t.name; name.visibility = View.VISIBLE
    }

    fun bind(t: Title?, d: TitleDetails?) {
        if (t == null) { logo.setImageDrawable(null); name.visibility = View.GONE; key = null; return }
        val sameTitle = key == t.key
        key = t.key
        d?.logo?.let { LogoCache.put(t.key, it) }
        HeroPreload.logoFor(t.key)?.let { pre ->
            logo.setImageBitmap(pre.asAndroidBitmap()); logo.visibility = View.VISIBLE; name.visibility = View.GONE; return
        }
        val path = d?.logo ?: LogoCache.get(t.key)
        if (path != null) {
            name.visibility = View.GONE
            logo.visibility = View.VISIBLE
            if (!sameTitle || logo.drawable == null) {
                logo.load(Tmdb.img(path, "w500")) {
                    crossfade(160) // a logo that arrives late fades in instead of popping
                    listener(onError = { _, _ -> if (key == t.key) { logo.visibility = View.GONE; name.text = t.name; name.visibility = View.VISIBLE } })
                }
            }
        } else if (d != null) {
            logo.setImageDrawable(null); logo.visibility = View.GONE
            name.text = t.name; name.visibility = View.VISIBLE
        } else if (!sameTitle) {
            logo.setImageDrawable(null)
            name.visibility = View.GONE
        }
    }
}

// ------------------------------------------------------------------------------------------------ trailer

/** One trailer, filling its box like the artwork does (black bars trimmed). */
@SuppressLint("ViewConstructor")
private class TrailerView(ctx: Context, private val startDelayMs: Long, private val light: Boolean = false, private val onShowing: (Boolean) -> Unit = {}) : ViewGroup(ctx) {
    /*
     * The picture is a SurfaceView: the TV's video hardware lays it straight onto the screen, so the graphics chip
     * never has to copy each video frame (which TextureView did, and which was the main cause of stutters while a
     * trailer played). The surface sits *behind* the app and is only seen where [sv] punches a hole. To fade the
     * trailer in and out we fade the artwork above it ([cover]) instead of the video itself. When the trailer
     * freezes (moving away), its frame is copied into [still], an ordinary picture, and the hole is closed, so it
     * shrinks/slides away with the tile like anything else.
     */
    var cover: View? = null
    private val scope = MainScope()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val sv = HoleSurface(ctx)
    private val still = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
    private var handle: TrailerHandle? = null
    private var listener: Player.Listener? = null
    private var key: String? = null
    private var job: Job? = null
    private var ratio = 16f / 9f
    private var barTop = 0f
    private var barBottom = 0f
    private var measuredBars = false
    private var failed = 0
    private var released = false
    private var vw = 0; private var vh = 0; private var ox = 0; private var oy = 0
    /** The video is on view (hole open, cover faded away). */
    var showing = false; private set
    private var frozen = false
    private var stillBmp: Bitmap? = null

    private var awaitingFirst = false
    @Volatile private var freshFrames = false

    init {
        clipChildren = true
        addView(sv)
        addView(still)
        ensurePlayer()
        LiveTrailers.add(this)
    }

    private fun ensurePlayer(): TrailerHandle {
        handle?.let { return it }
        val h = TrailerPlayers.acquire(context)
        h.attach(sv)
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!freshFrames) return
                freshFrames = false
                post { if (!released && awaitingFirst) { awaitingFirst = false; measureThenShow() } }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) post { if (!released) hide(900) }
            }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (v.width > 0 && v.height > 0) post { ratio = v.width * v.pixelWidthHeightRatio / v.height; requestLayout() }
            }
            override fun onPlayerError(error: PlaybackException) {
                h.run {
                    val at = currentPosition.coerceAtLeast(0)
                    this@TrailerView.post {
                        if (released) return@post
                        val k = key ?: return@post
                        // New links, carrying on from where it stopped.
                        if (failed < 2) { failed++; Trailers.invalidate(k); restart(k, 300, if (showing) at else 0L) }
                        else if (showing) hide(500)
                    }
                }
            }
        }
        listener = l
        h.run { addListener(l) }
        handle = h
        return h
    }

    fun play(k: String?) {
        if (k == key || released) return
        stop()
        key = k
        failed = 0
        if (k != null) restart(k, startDelayMs)
    }

    private fun restart(k: String, wait: Long, at: Long = 0L) {
        job?.cancel()
        job = scope.launch {
            delay(wait)
            TrailerGate.await()
            val st = Trailers.resolve(k)
            if (key != k || released) return@launch
            if (st == null) { if (showing) hide(500); return@launch }
            measuredBars = false
            awaitingFirst = true
            val h = ensurePlayer()
            h.run {
                volume = 0f
                setMediaSource(TrailerMedia.source(if (light) st.forHome() else st, withAudio = true), at)
                freshFrames = true // only frames from here on are this trailer (a reused player may show its last one)
                prepare()
                playWhenReady = true
            }
        }
    }

    /** Copies what the video surface is showing right now (async; null if it can't). */
    private fun grab(w: Int, h: Int, done: (Bitmap?) -> Unit) {
        if (!sv.holder.surface.isValid || w <= 0 || h <= 0) { done(null); return }
        val b = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: run { done(null); return }
        runCatching {
            android.view.PixelCopy.request(sv, b, { r -> done(if (r == android.view.PixelCopy.SUCCESS) b else null) }, main)
        }.onFailure { done(null) }
    }

    private fun measureThenShow() {
        val k = key ?: return
        if (measuredBars) return
        measuredBars = true
        scope.launch {
            // Many trailers open on black (or a fade up from black): fading the box to that looked like a black
            // flash. Wait (up to ~2.5s) until the picture has something in it before showing the trailer.
            for (i in 0 until 10) {
                val f = kotlinx.coroutines.suspendCancellableCoroutine<Bitmap?> { c -> grab(24, 14) { b -> if (c.isActive) c.resumeWith(Result.success(b)) } }
                if (key != k) return@launch
                if (f == null || brightness(f) > 12) break
                delay(250)
            }
            BarCache.get(k)?.let { (t, b) -> barTop = t; barBottom = b; requestLayout(); show(); return@launch }
            fun pad(b: Float) = if (b > 0.02f) b + 0.012f else b
            var last: Pair<Float, Float>? = null
            var found: Pair<Float, Float>? = null
            for (attempt in 0 until 4) {
                delay(if (attempt == 0) 250L else 450L)
                if (key != k) return@launch
                val bmp = kotlinx.coroutines.suspendCancellableCoroutine<Bitmap?> { c -> grab(32, 120) { b -> if (c.isActive) c.resumeWith(Result.success(b)) } } ?: continue
                val bars = letterbox(bmp) ?: continue
                val prev = last
                if ((prev != null && abs(prev.first - bars.first) < 0.03f && abs(prev.second - bars.second) < 0.03f) || attempt == 3) {
                    found = pad(minOf(prev?.first ?: bars.first, bars.first)) to pad(minOf(prev?.second ?: bars.second, bars.second))
                    break
                }
                last = bars
            }
            if (key != k) return@launch
            val res = found ?: last?.let { pad(it.first) to pad(it.second) } ?: (0f to 0f)
            BarCache.put(k, res)
            barTop = res.first; barBottom = res.second
            requestLayout()
            show()
        }
    }

    /** Average brightness (0-255) of a small copy of the picture. */
    private fun brightness(b: Bitmap): Int {
        var sum = 0L; val n = b.width * b.height
        val px = IntArray(n); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (p in px) sum += ((p shr 16 and 0xFF) * 3 + (p shr 8 and 0xFF) * 6 + (p and 0xFF)) / 10
        return (sum / n.coerceAtLeast(1)).toInt()
    }

    /** The brightest spot (0-255) in a small copy of the picture. */
    private fun brightest(b: Bitmap): Int {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px.maxOfOrNull { p -> maxOf(p shr 16 and 0xFF, p shr 8 and 0xFF, p and 0xFF) } ?: 0
    }

    private var watchJob: Job? = null

    /**
     * Trailers usually end on black (credits card, fade out). DebridStream never shows that: once the picture goes
     * dark near the end (or is completely black for 6 seconds anywhere), the artwork fades back in as if it had ended.
     */
    private fun watchForDarkEnding() {
        watchJob?.cancel()
        val k = key
        watchJob = scope.launch {
            var dark = 0
            var black = 0
            while (showing && key == k && !released) {
                delay(500)
                if (!showing || frozen || key != k) return@launch
                val f = kotlinx.coroutines.suspendCancellableCoroutine<Bitmap?> { c -> grab(24, 14) { b -> if (c.isActive) c.resumeWith(Result.success(b)) } } ?: continue
                if (brightness(f) > 24) { dark = 0; black = 0; continue }
                dark++
                // A dim scene still has something lit in it. Only a screen with nothing on it at all counts as over partway through.
                if (brightest(f) <= 28) black++ else black = 0
                val left = kotlinx.coroutines.suspendCancellableCoroutine<Long> { c ->
                    val h = handle ?: run { c.resumeWith(Result.success(Long.MAX_VALUE)); return@suspendCancellableCoroutine }
                    h.run { val d = duration; val p = currentPosition; val r = if (d > 0) d - p else Long.MAX_VALUE; main.post { if (c.isActive) c.resumeWith(Result.success(r)) } }
                }
                if ((left < 25_000 && dark >= 2) || black >= 12) {
                    if (showing && key == k) { pause(); hide(500) }
                    return@launch
                }
            }
        }
    }

    private fun show() {
        unfreezeView()
        showing = true
        sv.setHole(true)
        cover?.let { c -> c.animate().cancel(); c.animate().alpha(0f).setDuration(700).start() }
        handle?.run { volume = if (Prefs.trailerSound) 1f else 0f }
        onShowing(true)
        watchForDarkEnding()
    }

    private fun hide(ms: Long) {
        showing = false
        handle?.run { volume = 0f }
        cover?.let { c ->
            c.animate().cancel()
            c.animate().alpha(1f).setDuration(ms).withEndAction { if (!showing) { sv.setHole(false); unfreezeView() } }.start()
        } ?: run { sv.setHole(false); unfreezeView() }
        onShowing(false)
    }

    private fun hideNowInternal() {
        showing = false
        cover?.animate()?.cancel(); cover?.alpha = 1f
        sv.setHole(false); unfreezeView()
    }

    private fun unfreezeView() {
        frozen = false
        still.visibility = View.GONE
        still.setImageDrawable(null)
    }

    fun pause() { handle?.run { playWhenReady = false; volume = 0f } }
    fun cancelPending() { job?.cancel(); awaitingFirst = false }
    fun fadeOut() { if (showing) hide(150) }
    /** Gone at once (no fade), e.g. when a newer trailer is about to show in the same tile. */
    fun hideNow() { hideNowInternal() }

    /**
     * Pauses and swaps the live video for a copy of its current frame, so it moves and fades with the tile/hero as
     * an ordinary picture.
     */
    fun freeze() {
        pause()
        if (!showing || frozen) return
        frozen = true
        val w = (vw / 2).coerceAtLeast(1); val h = (vh / 2).coerceAtLeast(1)
        grab(w, h) { b ->
            if (!frozen || released) return@grab
            if (b == null) { hideNowInternal(); return@grab }
            stillBmp = b
            still.setImageBitmap(b)
            still.visibility = View.VISIBLE
            sv.setHole(false)
        }
    }

    fun resume() {
        if (!showing) return
        if (frozen) { unfreezeView(); sv.setHole(true) }
        handle?.run { playWhenReady = true; volume = if (Prefs.trailerSound) 1f else 0f }
    }

    fun stop() {
        job?.cancel()
        awaitingFirst = false
        if (showing) hide(150) else if (frozen) hideNowInternal()
        handle?.run { stop(); clearMediaItems() }
        key = null
        measuredBars = false
    }

    fun release() {
        if (released) return
        stop()
        hideNowInternal()
        released = true
        LiveTrailers.remove(this)
        handle?.let { h -> listener?.let { TrailerPlayers.recycle(h, it) } }
        handle = null
        scope.cancel()
    }

    /** For Home's snapshot: draws the live video frame (if on view) into [c] at this view's place in the window. */
    fun capture(done: (((android.graphics.Canvas) -> Unit)?) -> Unit) {
        if (!showing || frozen || released || !isAttachedToWindow) { done(null); return }
        val loc = IntArray(2); sv.getLocationInWindow(loc)
        val clip = android.graphics.Rect(); if (!getGlobalVisibleRect(clip)) { done(null); return }
        val wl = IntArray(2); rootView.getLocationOnScreen(wl)
        clip.offset(-wl[0], -wl[1])
        val dst = android.graphics.Rect(loc[0], loc[1], loc[0] + vw, loc[1] + vh)
        grab((vw / 2).coerceAtLeast(1), (vh / 2).coerceAtLeast(1)) { b ->
            done(b?.let { bmp -> { c: android.graphics.Canvas ->
                c.save(); c.clipRect(clip)
                c.drawBitmap(bmp, null, dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                c.restore()
            } })
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val keep = (1f - barTop - barBottom).coerceIn(0.5f, 1f)
        val inner = ratio / keep
        var cw = w.toFloat()
        var ph = cw / inner
        if (ph < h) { ph = h.toFloat(); cw = ph * inner }
        val ch = ph / keep
        vw = cw.toInt(); vh = ch.toInt()
        ox = ((w - cw) / 2).toInt(); oy = ((h - ph) / 2 - barTop * ch).toInt()
        val ms = MeasureSpec.makeMeasureSpec(vw, MeasureSpec.EXACTLY); val hs = MeasureSpec.makeMeasureSpec(vh, MeasureSpec.EXACTLY)
        sv.measure(ms, hs); still.measure(ms, hs)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        sv.layout(ox, oy, ox + vw, oy + vh); still.layout(ox, oy, ox + vw, oy + vh)
    }
}

/** A SurfaceView whose see-through hole can be opened and closed without destroying its surface. */
private class HoleSurface(ctx: Context) : android.view.SurfaceView(ctx) {
    private var hole = false
    fun setHole(on: Boolean) { if (on != hole) { hole = on; invalidate() } }
    override fun draw(canvas: android.graphics.Canvas) { if (hole) super.draw(canvas) }
    override fun dispatchDraw(canvas: android.graphics.Canvas) { if (hole) super.dispatchDraw(canvas) }
}

/** Trailers currently on Home (so the return-from-details snapshot can include their video). */
private object LiveTrailers {
    private val set = java.util.Collections.newSetFromMap(java.util.WeakHashMap<TrailerView, Boolean>())
    fun add(t: TrailerView) { set.add(t) }
    fun remove(t: TrailerView) { set.remove(t) }
    fun captureAll(done: (List<(android.graphics.Canvas) -> Unit>) -> Unit) {
        val list = set.toList().filter { it.showing }
        if (list.isEmpty()) { done(emptyList()); return }
        val out = ArrayList<(android.graphics.Canvas) -> Unit>()
        var left = list.size
        list.forEach { it.capture { d -> d?.let { out += it }; if (--left == 0) done(out) } }
    }
}
/** The video frames on view right now, as drawing steps (the snapshot of Home can't see video on its own). */
internal fun captureLiveTrailers(done: (List<(android.graphics.Canvas) -> Unit>) -> Unit) = LiveTrailers.captureAll(done)


// ------------------------------------------------------------------------------------------------ hero

@SuppressLint("ViewConstructor")
private class HeroView(ctx: Context, private val app: AppState, private val scope: CoroutineScope, private val hm: RowMemory, private val onFirstPicture: () -> Unit) : FrameLayout(ctx) {
    private val box = FrameLayout(ctx)
    private val backdrops = object : FrameLayout(ctx) { override fun hasOverlappingRendering() = false } // also the trailer's cover
    private val shade = ShadeView(ctx)
    private var trailer: TrailerView? = null
    private val copy = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL } // no LayoutTransition: it animates by reflection (the PropertyValuesHolder freezes)
    private val art = TitleArtView(ctx, 320f, 76f, 32f)
    private val meta = MetaLineView(ctx, 11.5f)
    private val overview = TextView(ctx).apply { style(11f, TextSecondary.toArgb(), lines = 3); setLineSpacing(0f, 1.25f) }
    private val pill = TextView(ctx)
    private val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val border = GradientDrawable()

    private var rotation: List<Title> = emptyList()
    private var index = 0
    private var details: TitleDetails? = null
    private var selected = false
    private var heroUp = true
    private var screenShown = true
    private var trailerShowing = false
    private var rotateJob: Job? = null
    private var detailsJob: Job? = null
    private var firstShown = false

    init {
        clipChildren = false
        val r = dp(16f)
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, r) }
        }
        box.clipToOutline = true
        box.setBackgroundColor(Surface2.toArgb())
        border.cornerRadius = r
        border.setColor(0)
        box.foreground = border
        addView(box, LayoutParams(LayoutParams.MATCH_PARENT, dpi(N_HERO_H)).apply { marginStart = dpi(40f); marginEnd = dpi(40f) })
        box.addView(backdrops, LayoutParams(-1, -1))
        box.addView(shade, LayoutParams(-1, -1))
        pill.apply {
            text = "View Details"
            style(11f, 0xFF111111.toInt(), bold = true)
            gravity = Gravity.CENTER
            setPadding(dpi(22f), 0, dpi(22f), 0)
            background = GradientDrawable().apply { cornerRadius = dp(15f); setColor(0xFFFFFFFF.toInt()) }
            alpha = 0f
        }
        copy.addView(art, LinearLayout.LayoutParams(dpi(460f), -2))
        copy.addView(meta, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(9f) })
        copy.addView(overview, LinearLayout.LayoutParams(dpi(460f), -2).apply { topMargin = dpi(7f) })
        copy.addView(pill, LinearLayout.LayoutParams(-2, dpi(30f)).apply { topMargin = dpi(13f) })
        box.addView(copy, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { marginStart = dpi(36f); bottomMargin = dpi(34f) })
        box.addView(dots, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { marginEnd = dpi(24f); bottomMargin = dpi(18f) })
        updateBorder()
    }

    fun current(): Title? = rotation.getOrNull(index % maxOf(1, rotation.size))

    fun setRotation(r: List<Title>) {
        if (r.isEmpty() || rotation.isNotEmpty()) return
        rotation = r
        // Back from a details page: the same title as before (it resets to the first once the hero leaves view).
        index = hm.heroIndex.coerceIn(0, r.size - 1)
        showTitle(animate = false)
        // Get the first couple of hero trailers ready before they're needed.
        if (Prefs.trailerAutoplay) r.take(2).forEach { t -> scope.launch { runCatching { Tmdb.details(t.tmdbId, t.type).trailerKeys.firstOrNull()?.let { Trailers.resolve(it) } } } }
    }

    fun rotate(step: Int) {
        if (rotation.size < 2) return
        index = ((index + step) % rotation.size + rotation.size) % rotation.size
        showTitle(animate = true)
    }

    private fun showTitle(animate: Boolean) {
        val t = current() ?: return
        hm.heroIndex = index
        if (t.type == MediaType.TV) ShowWarm.warm(t)
        details = Tmdb.cachedDetails(t.tmdbId, t.type)
        val tv = trailer
        if (tv != null && tv.showing) {
            // A clean cut from the trailer to the next title's picture, in the same frame: the new picture goes up
            // fully, then the video is closed behind it. (No crossfade from the trailer: that read as the old
            // picture bleeding through, and the video going black while stopping showed as a flash.)
            setBackdrop(t, animate = false)
            tv.hideNow()
            tv.stop()
            setTrailerShowing(false)
            trailerShowing = false
        } else {
            trailer?.stop()
            trailerShowing = false
            setBackdrop(t, animate)
        }
        bindCopy()
        bindDots()
        detailsJob?.cancel()
        detailsJob = scope.launch {
            if (details == null) details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
            if (current()?.key != t.key) return@launch
            bindCopy()
            updateTrailer()
            // No colour wash behind the hero any more: the page keeps its one fixed background colour.
        }
        updateTrailer()
        restartRotation()
        prefetchNeighbours()
    }

    /**
     * The titles either side are decoded into memory now, so moving to them shows their picture instantly; the next
     * few are saved to storage. The sharpest version of the next one is readied last.
     */
    private var aheadJob: Job? = null
    private fun prefetchNeighbours() {
        if (rotation.size < 2) return
        fun at(d: Int) = rotation[((index + d) % rotation.size + rotation.size) % rotation.size]
        aheadJob?.cancel()
        aheadJob = scope.launch {
            for (d in intArrayOf(1, -1)) PicWarm.toMemory(context, coil.request.ImageRequest.Builder(context).data(Tmdb.img(at(d).backdrop, "w1280")).size(1280, 720).build())
            for (d in intArrayOf(1, -1, 2)) PicWarm.toDisk(context, Tmdb.img(LogoCache.get(at(d).key), "w500"))
            for (d in 2..minOf(4, rotation.size - 1)) PicWarm.toDisk(context, Tmdb.img(at(d).backdrop, "w1280"))
            PicWarm.toDisk(context, Tmdb.img(at(1).backdrop, "original"))
        }
    }

    private fun setBackdrop(t: Title, animate: Boolean) {
        var ready = false
        var onReady: (() -> Unit)? = null
        val pre = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val iv = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val big = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val layer = FrameLayout(context).apply {
            addView(pre, LayoutParams(-1, -1)); addView(iv, LayoutParams(-1, -1)); addView(big, LayoutParams(-1, -1))
        }
        // Last session's saved picture first (shown on frame one), then the w1280, then full size once that's up.
        fun usePreload(): Boolean = HeroPreload.backdropFor(t.key)?.let { pre.setImageBitmap(it.asAndroidBitmap()); markFirst(); true } ?: false
        if (usePreload()) ready = true
        else if (!HeroPreload.loaded) scope.launch { while (!HeroPreload.loaded) delay(40); usePreload() }
        iv.load(Tmdb.img(t.backdrop, "w1280")) {
            size(1280, 720)
            crossfade(false)
            listener(onSuccess = { _, _ ->
                markFirst()
                ready = true; onReady?.invoke()
                big.load(Tmdb.img(t.backdrop, "original")) { size(1720, 860); crossfade(200) }
            })
        }
        // One still waiting for its picture has been passed by: it never gets shown.
        waiting?.let { backdrops.removeView(it) }; waiting = null
        val old = (0 until backdrops.childCount).map { backdrops.getChildAt(it) }
        backdrops.addView(layer, LayoutParams(-1, -1))
        if (!animate || old.isEmpty()) { old.forEach { backdrops.removeView(it) }; return }
        // The picture on screen stays until the next one is really there, then they cross over. (It used to go after a
        // fixed moment, leaving the box empty if the next picture was still on its way.)
        layer.alpha = 0f
        waiting = layer
        layer.postDelayed({ reveal(layer) }, 2_500)
        if (ready) reveal(layer) else onReady = { reveal(layer) }
    }

    /** The next picture, in place but not loaded yet. */
    private var waiting: View? = null
    private fun reveal(layer: View) {
        if (waiting !== layer) return
        waiting = null
        val old = (0 until backdrops.childCount).map { backdrops.getChildAt(it) }.filter { it !== layer }
        layer.animate().alpha(1f).setDuration(300).withEndAction { old.forEach { backdrops.removeView(it) } }.start()
    }

    private fun markFirst() { if (!firstShown) { firstShown = true; onFirstPicture() } }

    private fun bindCopy() {
        val t = current()
        val d = details?.takeIf { it.title.key == t?.key }
        art.bind(t, d)
        meta.bind(t, d)
        overview.text = t?.let { shortText(it.overview) } ?: ""
        val compact = trailerShowing
        meta.visibility = if (compact) View.GONE else View.VISIBLE
        overview.visibility = if (compact) View.GONE else View.VISIBLE
    }

    private fun bindDots() {
        dots.removeAllViews()
        if (rotation.size < 2) return
        rotation.indices.forEach { i ->
            val on = i == index % rotation.size
            dots.addView(View(context).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2f); setColor(if (on) 0xFFFFFFFF.toInt() else 0x59FFFFFF) }
            }, LinearLayout.LayoutParams(dpi(if (on) 11f else 3.5f), dpi(3.5f)).apply { marginEnd = dpi(3f) })
        }
    }

    fun setSelected(sel: Boolean, heroUp: Boolean) {
        val upChanged = this.heroUp != heroUp
        val selChanged = selected != sel
        selected = sel
        this.heroUp = heroUp
        pill.animate().cancel()
        pill.animate().alpha(if (sel) 1f else 0f).setDuration(200).start()
        updateBorder()
        if (upChanged) {
            if (!heroUp) {
                // Leaving the hero: freeze it exactly as it looks (trailer paused on its frame, text unchanged), so
                // nothing on it changes while it slides away. It's tidied up once it's off screen.
                trailer?.freeze()
            } else if (trailer != null) {
                trailer?.resume() // back up before it was tidied: carry on where it was
            } else {
                bindCopy(); updateTrailer()
            }
        } else if (heroUp && selChanged) {
            // Up to the top bar: the trailer fades out (like DebridStream); back down onto the hero, it plays again.
            updateTrailer()
        }
        restartRotation()
    }

    /** Called once the hero has slid fully out of view. */
    fun parked() {
        if (heroUp) return
        trailer?.release(); trailer?.let { box.removeView(it) }; trailer = null
        trailerShowing = false
        shade.setPlaying(false)
        // Out of view: back to the first title for next time.
        if (index != 0 && rotation.isNotEmpty()) { index = 0; showTitle(animate = false) } else bindCopy()
    }

    fun setScreenShown(shown: Boolean) {
        screenShown = shown
        updateTrailer()
        restartRotation()
    }

    private fun updateBorder() {
        border.setStroke(dpi(if (selected) 1.25f else 0.5f), if (selected) 0xE6FFFFFF.toInt() else 0x14FFFFFF)
    }

    /** Plays while you're on the hero; fades out on the top bar and stops the moment you move into the rows. */
    private fun updateTrailer() {
        val want = Prefs.trailerAutoplay && heroUp && screenShown && selected
        val key = details?.takeIf { it.title.key == current()?.key }?.trailerKeys?.firstOrNull()
        if (heroUp && screenShown && !selected) { trailer?.stop(); return } // on the top bar: quiet fade, player kept
        if (!want) {
            if (!heroUp && screenShown) return // sliding away: parked() tidies up once it's off screen
            trailer?.release(); trailer?.let { box.removeView(it) }; trailer = null; setTrailerShowing(false); return
        }
        val tv = trailer ?: TrailerView(context, 600) { s -> setTrailerShowing(s) }.also {
            trailer = it
            it.cover = backdrops
            box.addView(it, 0, LayoutParams(-1, -1)) // under the artwork: the video shows as the artwork fades
        }
        tv.play(key)
    }

    private fun setTrailerShowing(s: Boolean) {
        if (s == trailerShowing) return
        trailerShowing = s
        shade.setPlaying(s)
        bindCopy()
    }

    /** Each title plays its trailer and moves on when it ends; titles without one stay ~9s. Paused unless selected. */
    private fun restartRotation() {
        rotateJob?.cancel()
        if (!(selected && heroUp && screenShown) || rotation.size < 2) return
        rotateJob = scope.launch {
            delay(4_000)
            var waited = 0L
            while (!trailerShowing && waited < 10_000) { delay(250); waited += 250 }
            if (trailerShowing) {
                var played = 0L
                while (trailerShowing && played < 150_000) { delay(500); played += 500 }
            }
            rotate(1)
        }
    }

    fun release() {
        rotateJob?.cancel(); aheadJob?.cancel()
        trailer?.release()
    }
}

/** Shade for the hero text; lighter while a trailer plays so the video stays bright. */
private class ShadeView(ctx: Context) : View(ctx) {
    private var k = 0f // 0 = picture, 1 = trailer playing
    private var anim: ValueAnimator? = null
    private val hPaint = Paint()
    private val vPaint = Paint()
    private val bg = Bg.toArgb()

    fun setPlaying(p: Boolean) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(k, if (p) 1f else 0f).apply {
            duration = 600
            addUpdateListener { k = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun a(alpha: Float) = (((alpha.coerceIn(0f, 1f)) * 255).toInt() shl 24) or (bg and 0xFFFFFF)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val edge = 0.97f + (0.55f - 0.97f) * k
        val mid = 0.55f + (0.12f - 0.55f) * k
        val bottom = 1f + (0.45f - 1f) * k
        hPaint.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(a(edge), a(mid), 0), floatArrayOf(0f, 0.45f, 0.75f), Shader.TileMode.CLAMP)
        vPaint.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0, 0, a(bottom)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, hPaint)
        canvas.drawRect(0f, 0f, w, h, vPaint)
    }
}

// ------------------------------------------------------------------------------------------------ rows

@SuppressLint("ViewConstructor")
private class RowView(
    ctx: Context,
    val kind: String,
    title: String,
    private val scope: CoroutineScope,
    private val app: AppState,
    private val movies: List<Title>,
    private var cw: List<ContinueItem>,
    target: Int,
) : FrameLayout(ctx) {
    /** What this row was built from (see sigOf). */
    var sig: String? = null
    val keys: List<String> = if (kind == "cw") cw.map { it.title.key } else emptyList()
    fun cwAt(i: Int): ContinueItem? = cw.getOrNull(i)

    /** Continue Watching changed but holds the same shows in the same order: update the tiles in place. */
    fun updateCw(newCw: List<ContinueItem>) {
        cw = newCw
        cards.forEach { (i, c) -> newCw.getOrNull(i)?.let { c.updateCw(it) } }
    }
    val count = if (kind == "cw") cw.size else movies.size
    var target = target; private set
    private var pos = target.toFloat()
    private var anim: ValueAnimator? = null
    private var active = false
    private var screenShown = true
    private val cards = HashMap<Int, CardView>()
    private val strip = Strip(ctx)
    private val ring = RingView(ctx)
    private val info = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; alpha = 0f }
    private val infoMeta = MetaLineView(ctx, 11.5f)
    private val infoText = TextView(ctx).apply { style(10.5f, TextSecondary.toArgb(), lines = 3); setLineSpacing(0f, 1.2f) }
    private var infoJob: Job? = null
    private var settleJob: Job? = null

    private var aheadJob: Job? = null
    /** Runs once you've paused: readies the tiles either side (declared before the row is first built, which uses it). */
    private val buildAhead = Runnable {
        cards.forEach { (i, c) -> if (abs(i - target) <= 2) c.setNear(true) }
        // The tiles beyond those: saved to storage now, so moving on along the row never waits for the internet.
        if (active) {
            aheadJob?.cancel()
            aheadJob = scope.launch {
                for (i in (target + 3)..(target + 8)) {
                    val t = titleAt(i) ?: break
                    PicWarm.toDisk(context, Tmdb.img(t.backdrop, "w1280")); PicWarm.toDisk(context, Tmdb.img(t.poster, "w500"))
                    PicWarm.toDisk(context, Tmdb.img(LogoCache.get(t.key), "w500"))
                }
            }
        }
    }

    fun titleAt(i: Int): Title? = if (kind == "cw") cw.getOrNull(i)?.title else movies.getOrNull(i)

    init {
        clipChildren = false
        val head = TextView(ctx).apply { style(15f, TextPrimary.toArgb(), bold = true); text = title }
        addView(head, LayoutParams(-2, -2).apply { marginStart = dpi(24f) })
        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, dpi(N_SHELF_H)).apply { marginStart = dpi(24f); topMargin = dpi(20f + 5f) })
        strip.addView(ring)
        info.addView(infoMeta)
        info.addView(infoText, LinearLayout.LayoutParams(dpi(N_WIDE), -2).apply { topMargin = dpi(4f) })
        addView(info, LayoutParams(dpi(N_WIDE), dpi(72f)).apply { marginStart = dpi(24f); topMargin = dpi(20f + 10f + N_SHELF_H + 6f) })
        syncCards()
        layoutCards()
        bindInfo()
    }

    private fun xAt(i: Int, s: Int): Float = when {
        i == s -> 0f
        i > s -> N_WIDE + N_GAP + (i - s - 1) * (N_POSTER + N_GAP)
        else -> -(s - i) * (N_POSTER + N_GAP)
    }

    private fun geo(i: Int): Pair<Float, Float> {
        val s0 = floor(pos).toInt().coerceIn(0, maxOf(0, count - 1))
        val s1 = (s0 + 1).coerceAtMost(maxOf(0, count - 1))
        val f = (pos - s0).coerceIn(0f, 1f)
        val w0 = if (i == s0) N_WIDE else N_POSTER
        val w1 = if (i == s1) N_WIDE else N_POSTER
        return (xAt(i, s0) + (xAt(i, s1) - xAt(i, s0)) * f) to (w0 + (w1 - w0) * f)
    }

    /** Only the cards that can be on screen exist (about three posters past the wide one). */
    private fun syncCards() {
        if (count == 0) return
        val base = floor(pos).toInt().coerceIn(0, count - 1)
        val lo = minOf(base, target) - 1
        val hi = maxOf(base, target) + 4
        val want = (lo..hi).filter { it in 0 until count }.toSet()
        cards.keys.filter { it !in want }.forEach { i -> cards.remove(i)?.let { strip.removeView(it); it.release() } }
        for (i in want) {
            if (cards.containsKey(i)) continue
            val t = titleAt(i) ?: continue
            val c = CardView(context, t, if (kind == "cw") cw.getOrNull(i) else null, scope)
            cards[i] = c
            strip.addView(c, strip.childCount - 1) // ring stays on top
            c.wantW = dpi(geo(i).second)
        }
        cards.forEach { (i, c) -> c.setNear(abs(i - target) <= 1) }
        // The next tile's picture layer is built while nothing is moving, not during the press that reaches it
        // (that was the small catch on the first moves along a row).
        removeCallbacks(buildAhead)
        postDelayed(buildAhead, 300)
    }


    private fun layoutCards() {
        val h = dpi(N_SHELF_H)
        for ((i, c) in cards) {
            val (x, w) = geo(i)
            val wpx = dpi(w)
            c.wantW = wpx
            if (c.width != wpx || c.height != h) {
                c.measure(MeasureSpec.makeMeasureSpec(wpx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                c.layout(0, 0, wpx, h)
            }
            c.translationX = dp(x)
            c.alpha = if (x < 0f) (1f + x / 70f).coerceIn(0f, 1f) else 1f
            c.setWideness(((w - N_POSTER) / (N_WIDE - N_POSTER)).coerceIn(0f, 1f))
        }
        val sel = cards[target]
        ring.setTarget(sel)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        layoutCards()
    }

    fun moveTo(t: Int) {
        target = t
        syncCards()
        bindInfo()
        updateArmed()
        anim?.cancel()
        val from = pos
        anim = ValueAnimator.ofFloat(from, t.toFloat()).apply {
            duration = 280
            interpolator = SHELF_EASE
            addUpdateListener { pos = it.animatedValue as Float; layoutCards() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { syncCards(); layoutCards(); updateArmed() }
            })
            start()
        }
    }

    fun setActive(a: Boolean, info: Boolean = a) {
        this.info.alpha = if (info) 1f else 0f
        if (a == active) return
        active = a
        ring.setShown(a)
        if (a) { removeCallbacks(buildAhead); postDelayed(buildAhead, 400) } else aheadJob?.cancel()
        updateArmed()
    }

    fun setScreenShown(shown: Boolean) { screenShown = shown; updateArmed() }

    /** The selected card's trailer starts ~450ms after you settle on it; Continue Watching looks its link up too. */
    private fun updateArmed() {
        settleJob?.cancel()
        cards.forEach { (i, c) -> if (i != target || !active || !screenShown) c.setArmed(false) }
        if (!active || !screenShown) return
        val c = cards[target] ?: return
        val i = target
        settleJob = scope.launch {
            while (anim?.isRunning == true) delay(30)
            delay(450)
            if (i != target || !active) return@launch
            c.setArmed(Prefs.trailerAutoplay)
            if (kind == "cw") cw.getOrNull(i)?.let { delay(50); Launcher.prefetch(it.title, it.season, it.episode) }
        }
    }

    private fun bindInfo() {
        val t = titleAt(target)
        infoJob?.cancel()
        infoMeta.bind(t, t?.let { Tmdb.cachedDetails(it.tmdbId, it.type) })
        infoText.text = t?.let { shortText(it.overview) } ?: ""
        if (t != null && Tmdb.cachedDetails(t.tmdbId, t.type) == null) {
            infoJob = scope.launch {
                val d = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
                if (titleAt(target)?.key == t.key) infoMeta.bind(t, d)
            }
        }
    }

    fun release() {
        anim?.cancel()
        settleJob?.cancel(); infoJob?.cancel(); aheadJob?.cancel()
        removeCallbacks(buildAhead)
        cards.values.forEach { it.release() }
    }
}

/**
 * Holds a row's cards. Cards are placed by hand (moved as GPU layers, resized only when their width changes), so
 * the normal layout pass leaves them where they are.
 */
private class Strip(ctx: Context) : ViewGroup(ctx) {
    init { clipChildren = false }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val h = b - t
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c is CardView) {
                val w = c.wantW.takeIf { it > 0 } ?: c.width
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                c.layout(0, 0, w, h)
            } else {
                c.measure(MeasureSpec.makeMeasureSpec(r - l, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                c.layout(0, 0, r - l, h)
            }
        }
    }
}

/** White ring around the selected card, while its row is the one you're on. */
private class RingView(ctx: Context) : View(ctx) {
    private var target: View? = null
    private var shown = false
    private var a = 0f
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt() }
    private val rect = RectF()

    init { paint.strokeWidth = dp(2f) }

    fun setTarget(v: View?) { target = v; invalidate() }

    fun setShown(s: Boolean) {
        if (s == shown) return
        shown = s
        anim?.cancel()
        anim = ValueAnimator.ofFloat(a, if (s) 1f else 0f).apply {
            duration = 160
            addUpdateListener { a = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val v = target ?: return
        if (a <= 0f) return
        val gap = dp(3.5f)
        val r = dp(10f) + gap
        rect.set(v.translationX - gap, -gap, v.translationX + v.width + gap, v.height + gap)
        paint.alpha = (a * 255).toInt()
        canvas.drawRoundRect(rect, r, r, paint)
    }
}

/** One tile: a poster, opening out to the wide picture with logo (and trailer) when selected. */
@SuppressLint("ViewConstructor")
private class CardView(ctx: Context, private val t: Title, private var cwItem: ContinueItem?, private val scope: CoroutineScope) : FrameLayout(ctx) {
    override fun hasOverlappingRendering() = false
    private val poster = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private var wide: FrameLayout? = null
    private var art: TitleArtView? = null
    private var trailer: TrailerView? = null
    private var leaving: TrailerView? = null
    private var backdrop: ImageView? = null
    private var details: TitleDetails? = Tmdb.cachedDetails(t.tmdbId, t.type)
    private var flag: TextView? = null
    private var progressBar: FrameLayout? = null
    private var job: Job? = null
    private var tickJob: Job? = null

    /** Same show, new episode or progress (back from watching): change the label and bar, nothing reloads. */
    fun updateCw(item: ContinueItem) {
        cwItem = item
        flag?.text = "S${item.season}:E${item.episode}"
        progressBar?.let { it.visibility = if (item.fraction > 0.01f) View.VISIBLE else View.GONE; it.requestLayout() }
    }
    private var wideness = 0f
    var wantW = 0

    init {
        val r = dp(10f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, r) }
        }
        clipToOutline = true
        setBackgroundColor(Surface2.toArgb())
        addView(poster, LayoutParams(-1, -1))
        // From memory they show at once; only one that has to be fetched fades in, rather than popping.
        poster.load(Tmdb.img(t.poster, "w500")) { size(POSTER_SIZE); crossfade(140); transformations(TrimPosterFrame) }
        cwItem?.let { item ->
            if (item.season != null) {
                flag = TextView(ctx).apply {
                    text = "S${item.season}:E${item.episode}"
                    style(10f, 0xFFFFFFFF.toInt(), bold = true)
                    setPadding(dpi(6f), dpi(3f), dpi(6f), dpi(3f))
                    background = GradientDrawable().apply { cornerRadius = dp(5f); setColor(0x99000000.toInt()) }
                    alpha = 0f
                }
            }
        }
        // Films this profile has watched: a green tick. Not in Continue Watching, where it's being watched again.
        if (t.type == MediaType.MOVIE && cwItem == null) {
            val tick = TickView(ctx)
            fun show(ids: Set<Int>) { tick.visibility = if (t.tmdbId in ids) View.VISIBLE else View.GONE }
            show(com.reel.tv.data.Library.watchedFilms.value)
            addView(tick, LayoutParams(dpi(22f), dpi(22f), Gravity.TOP or Gravity.END).apply { val m = dpi(8f); setMargins(m, m, m, m) })
            tickJob = scope.launch { com.reel.tv.data.Library.watchedFilms.collect { show(it) } }
        }
    }

    fun setNear(near: Boolean) {
        if (!near || wide != null) return
        // Fading the wide picture in doesn't need an off-screen copy of it each frame (that's costly on this TV).
        val w = object : FrameLayout(context) { override fun hasOverlappingRendering() = false }
        val bd = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        backdrop = bd
        bd.load(Tmdb.img(t.backdrop ?: t.poster, "w1280")) { size(WIDE_SIZE); crossfade(140) }
        w.addView(bd, LayoutParams(-1, -1))
        w.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0, 0, 0xB3000000.toInt()))
        }, LayoutParams(-1, -1))
        val a = TitleArtView(context, 200f, 60f, 24f)
        w.addView(a, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { val m = dpi(14f); setMargins(m, m, m, m) })
        art = a
        a.alpha = artAlpha(wideness)
        w.alpha = wideness
        addView(w, 1, LayoutParams(-1, -1))
        wide = w
        flag?.let { addView(it, LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { val m = dpi(10f); setMargins(m, m, m, m) }) }
        if (cwItem != null) {
            val bar = object : FrameLayout(context) {
                override fun onLayout(changed: Boolean, l: Int, tp: Int, r: Int, b: Int) {
                    super.onLayout(changed, l, tp, r, b)
                    getChildAt(0)?.layout(0, 0, ((r - l) * (cwItem?.fraction ?: 0f)).toInt(), b - tp)
                }
            }.apply { setBackgroundColor(0x40FFFFFF); addView(View(context).apply { setBackgroundColor(Accent.toArgb()) }) }
            bar.visibility = if ((cwItem?.fraction ?: 0f) > 0.01f) View.VISIBLE else View.GONE
            progressBar = bar
            addView(bar, LayoutParams(-1, dpi(4f), Gravity.BOTTOM))
        }
        art?.bind(t, details)
        if (details == null) {
            job = scope.launch {
                details = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
                    ?: run { delay(1_500); runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull() }
                if (details != null) art?.bind(t, details) else art?.showName(t)
                // Look the trailer up in advance so it's ready to start when you land.
                if (Prefs.trailerAutoplay) details?.trailerKeys?.firstOrNull()?.let { runCatching { Trailers.resolve(it) } }
            }
        } else if (Prefs.trailerAutoplay) {
            job = scope.launch { details?.trailerKeys?.firstOrNull()?.let { runCatching { Trailers.resolve(it) } } }
        }
    }

    // The title art only comes in once the tile has (nearly) finished widening, so it doesn't appear mid-way and
    // then jump into the corner as the tile grows.
    private fun artAlpha(f: Float) = ((f - 0.8f) / 0.2f).coerceIn(0f, 1f)

    fun setWideness(f: Float) {
        // Landed on (fully widened): get the show's state ready now, so its page opens without a wait.
        if (f >= 1f && wideness < 1f && t.type == MediaType.TV) ShowWarm.warm(t)
        wideness = f
        art?.alpha = artAlpha(f)
        wide?.alpha = f
        flag?.alpha = f
    }

    fun setArmed(armed: Boolean) {
        if (armed && t.type == MediaType.TV) ShowWarm.warm(t)
        if (!armed) {
            // Moving on: just pause and fade the old trailer now. Tearing it down (which makes the TV's video
            // decoder stall the screen for a frame or two) waits until you've stopped moving.
            // The trailer freezes on its current frame and shrinks away with the tile (like DebridStream) instead of
            // fading to the still picture first.
            trailer?.let { tv -> tv.cancelPending(); tv.freeze(); leaving = tv; val parent = wide; TrailerReaper.later { tv.release(); parent?.removeView(tv); if (leaving === tv) leaving = null } }
            trailer = null
            return
        }
        val w = wide ?: return
        leaving?.hideNow() // back on this tile before the old trailer was cleared: never show its frozen frame
        val tv = trailer ?: TrailerView(context, 150, light = true).also { trailer = it; it.cover = backdrop; w.addView(it, 0, LayoutParams(-1, -1)) }
        val key = details?.trailerKeys?.firstOrNull()
        if (key != null) tv.play(key)
        else scope.launch {
            val d = runCatching { Tmdb.details(t.tmdbId, t.type) }.getOrNull()
            details = d
            if (trailer === tv) tv.play(d?.trailerKeys?.firstOrNull())
        }
    }

    fun release() {
        job?.cancel()
        tickJob?.cancel()
        trailer?.release()
        trailer = null
    }
}

/** The green "watched" tick, drawn straight onto the poster. */
private class TickView(ctx: Context) : View(ctx) {
    private val disc = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    private val path = android.graphics.Path()
    override fun hasOverlappingRendering() = false
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val d = minOf(w, h).toFloat()
        line.strokeWidth = d * 0.095f
        path.reset(); path.moveTo(d * 0.29f, d * 0.52f); path.lineTo(d * 0.44f, d * 0.66f); path.lineTo(d * 0.71f, d * 0.36f)
    }
    override fun onDraw(canvas: android.graphics.Canvas) {
        val d = minOf(width, height).toFloat()
        disc.color = 0x59000000; canvas.drawCircle(d / 2, d / 2, d / 2, disc)
        disc.color = 0xFF2F9E55.toInt(); canvas.drawCircle(d / 2, d / 2, d * 0.46f, disc)
        canvas.drawPath(path, line)
    }
}

/** DebridStream-style pop-up: a soft rounded panel with stacked options; the chosen one has a white outline. */
@SuppressLint("ViewConstructor")
private class CwMenuView(ctx: Context, labels: List<String>, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    private val items = ArrayList<TextView>()
    private var sel = 0

    init {
        orientation = VERTICAL
        setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(16f)
            setColor(0xF2262B40.toInt()) // dark slate, a little see-through
            setStroke(dpi(1.5f), 0x40FFFFFF)
        }
        elevation = dp(12f)
        labels.forEach { l ->
            val tv = TextView(ctx).apply {
                style(15f, 0xFFFFFFFF.toInt(), bold = true)
                text = l
                gravity = android.view.Gravity.CENTER
            }
            items += tv
            addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, dpi(52f)).apply { topMargin = if (items.size > 1) dpi(4f) else 0 })
        }
        paint()
    }

    fun move(step: Int) {
        val n = (sel + step).coerceIn(0, items.size - 1)
        if (n != sel) { sel = n; paint() }
    }

    fun pick() = onPick(sel)

    private fun paint() {
        items.forEachIndexed { i, tv ->
            tv.background = if (i == sel) android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12f)
                setColor(0x22FFFFFF)
                setStroke(dpi(2.5f), 0xFFFFFFFF.toInt())
            } else null
        }
    }
}


/** Finished-with trailers are torn down only once the remote has been still for a moment, so it never lands mid-move. */
internal object TrailerReaper {
    @Volatile var lastKeyAt = 0L
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val queue = ArrayList<() -> Unit>()
    private val tick = object : Runnable {
        override fun run() {
            if (SystemClock.uptimeMillis() - lastKeyAt < 1_200) { main.postDelayed(this, 300); return }
            val jobs = queue.toList(); queue.clear()
            jobs.forEachIndexed { i, j -> main.postDelayed({ j() }, i * 120L) } // one at a time
            main.postDelayed({ if (SystemClock.uptimeMillis() - lastKeyAt >= 1_200) TrailerPlayers.idle() }, 600)
        }
    }
    fun later(job: () -> Unit) {
        // Never hold more than one finished trailer: each one keeps a whole video player (and its memory) alive.
        // Holding several while you scrolled along a row is what ran the TV out of memory.
        while (queue.isNotEmpty()) queue.removeAt(0)()
        queue += job
        main.removeCallbacks(tick)
        main.postDelayed(tick, 300)
    }
}


/**
 * A picture of Home taken the moment you open a details page. Coming back, it covers the screen while Home rebuilds
 * underneath (a few frames of tiles and pictures arriving), then fades away — so the return looks instant.
 */
object HomeSnap {
    /** Pictures of Home and Watchlist, as they last looked. */
    private val bmps = HashMap<String, android.graphics.Bitmap>()
    private val valid = HashSet<String>()
    var shown by androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
        private set
    /** Which screen the picture is of. */
    var shownKey by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set
    /** Switching tabs: the picture sits under the top bar (whose highlight has moved since). */
    var underNav by androidx.compose.runtime.mutableStateOf(false)
        private set
    var fading by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun covers(s: Screen) = s == Screen.Home || s == Screen.Watchlist || s == Screen.Shows || s == Screen.Movies

    /**
     * Takes the picture, then calls [then] (which changes screen). The screen must not change before the copy is
     * made, or the picture can catch the next, half-built screen (the blank cover seen on 1.1.19).
     */
    fun take(ctx: Context, key: String, then: () -> Unit) {
        var called = false
        val go = { if (!called) { called = true; then() } }
        main.postDelayed({ go() }, 160) // never hold the switch up for long
        val win = (ctx as? android.app.Activity)?.window ?: return go()
        val dv = win.decorView
        if (dv.width <= 0 || dv.height <= 0) return go()
        if (shown != null && shownKey == key) return go() // still covering with it: don't draw over it
        val b = bmps[key]?.takeIf { it.width == dv.width && it.height == dv.height }
            ?: runCatching { android.graphics.Bitmap.createBitmap(dv.width, dv.height, android.graphics.Bitmap.Config.RGB_565) }.getOrNull() ?: return go()
        bmps[key] = b
        valid -= key
        var winOk: Boolean? = null
        var frames: List<(android.graphics.Canvas) -> Unit>? = null
        fun finish() {
            val ok = winOk ?: return; val f = frames ?: return
            if (ok && !called) {
                runCatching { val c = android.graphics.Canvas(b); f.forEach { it(c) } }
                valid += key
            }
            go()
        }
        captureLiveTrailers { f -> frames = f; finish() }
        runCatching {
            android.view.PixelCopy.request(win, b, { r -> winOk = r == android.view.PixelCopy.SUCCESS; finish() }, main)
        }.onFailure { go() }
    }

    fun cover(key: String, nav: Boolean) {
        val b = bmps[key] ?: return
        if (key !in valid) return
        fading = false
        underNav = nav
        shownKey = key
        shown = b.asImageBitmap()
        main.removeCallbacksAndMessages(null)
        // Safety net: never left up for long.
        main.postDelayed({ reveal() }, 900)
    }

    /** The screen has drawn underneath: fade the picture away. */
    fun reveal() {
        if (shown == null || fading) return
        fading = true
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ shown = null; shownKey = null; fading = false }, 220)
    }

    fun drop() { main.removeCallbacksAndMessages(null); shown = null; shownKey = null; fading = false }

    /** Someone else is watching now: pictures of the last person's pages must never be shown. */
    fun forget() { drop(); valid.clear() }
}


/** Which hero title was showing (kept while Home is rebuilt behind a details page). */
internal object HeroMemory { var index: Int get() = HomeMemory.heroIndex; set(v) { HomeMemory.heroIndex = v } }
