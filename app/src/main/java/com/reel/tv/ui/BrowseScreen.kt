package com.reel.tv.ui

import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.data.MediaType
import com.reel.tv.data.Title
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import kotlinx.coroutines.delay

enum class BrowseKind { SEARCH, MOVIES, SHOWS }

/** A category on the left: a name and how to load a page of titles. */
class Category(val name: String, val load: suspend (page: Int) -> List<Title>)

private val movieGenres = listOf(
    "Action" to 28, "Adventure" to 12, "Animation" to 16, "Comedy" to 35, "Crime" to 80, "Documentary" to 99,
    "Drama" to 18, "Family" to 10751, "Fantasy" to 14, "History" to 36, "Horror" to 27, "Music" to 10402,
    "Mystery" to 9648, "Romance" to 10749, "Sci-Fi" to 878, "Thriller" to 53, "War" to 10752, "Western" to 37,
)
private val showGenres = listOf(
    "Action & Adventure" to 10759, "Animation" to 16, "Comedy" to 35, "Crime" to 80, "Documentary" to 99,
    "Drama" to 18, "Family" to 10751, "Kids" to 10762, "Mystery" to 9648, "Reality" to 10764,
    "Sci-Fi & Fantasy" to 10765, "War & Politics" to 10768, "Western" to 37,
)

/** Trakt when you've added a Trakt app (its lists are what DebridStream uses), TMDB otherwise. */
private fun traktOr(kind: String, type: MediaType, tmdbPath: String): suspend (Int) -> List<Title> = { page ->
    if (Trakt.hasApp) runCatching { Trakt.list(kind, type, page) }.getOrElse { Tmdb.list(tmdbPath, type, page = page) }
    else Tmdb.list(tmdbPath, type, page = page)
}

private fun categoriesFor(kind: BrowseKind): List<Category> {
    val movies = listOf(
        Category("Trending Movies", traktOr("trending", MediaType.MOVIE, "/trending/movie/week")),
        Category("Popular Movies", traktOr("popular", MediaType.MOVIE, "/movie/popular")),
        Category("Most Anticipated", traktOr("anticipated", MediaType.MOVIE, "/movie/upcoming")),
        Category("New Releases") { p -> Tmdb.list("/movie/now_playing", MediaType.MOVIE, page = p) },
        Category("Top Rated Movies") { p -> Tmdb.list("/movie/top_rated", MediaType.MOVIE, page = p) },
    ) + movieGenres.map { (name, id) ->
        Category("$name Movies") { p ->
            Tmdb.list("/discover/movie", MediaType.MOVIE, mapOf("with_genres" to "$id", "sort_by" to "popularity.desc", "vote_count.gte" to "50"), p)
        }
    }
    val shows = listOf(
        Category("Trending Shows", traktOr("trending", MediaType.TV, "/trending/tv/week")),
        Category("Popular Shows", traktOr("popular", MediaType.TV, "/tv/popular")),
        Category("Most Anticipated", traktOr("anticipated", MediaType.TV, "/tv/on_the_air")),
        Category("On TV This Week") { p -> Tmdb.list("/tv/on_the_air", MediaType.TV, page = p) },
        Category("Top Rated Shows") { p -> Tmdb.list("/tv/top_rated", MediaType.TV, page = p) },
    ) + showGenres.map { (name, id) ->
        Category("$name Shows".replace("Kids Shows", "Kids").replace("Reality Shows", "Reality")) { p ->
            Tmdb.list("/discover/tv", MediaType.TV, mapOf("with_genres" to "$id", "sort_by" to "popularity.desc", "vote_count.gte" to "20"), p)
        }
    }
    return when (kind) {
        BrowseKind.MOVIES -> movies
        BrowseKind.SHOWS -> shows
        BrowseKind.SEARCH -> listOf(movies[0], shows[0], movies[1], shows[1]) + movies.drop(5).take(6) + shows.drop(5).take(6)
    }
}

/**
 * Movies tab, TV Shows tab and Search: categories on the left (DebridStream), a crisp poster grid on
 * the right (Infuse). The highlighted poster lifts and shows its name underneath.
 */
@Composable
fun BrowseScreen(app: AppState, kind: BrowseKind) {
    val baseCats = remember(kind) { categoriesFor(kind) }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val searchCat = remember(query) {
        if (query.trim().length < 2) null else Category("Results for “${query.trim()}”") { p ->
            if (p == 1) Tmdb.search(query.trim()) else emptyList()
        }
    }
    val cats = listOfNotNull(searchCat) + baseCats
    var selected by rememberSaveable(kind) { mutableIntStateOf(0) }
    LaunchedEffect(searchCat) { if (searchCat != null) selected = 0 }
    val cat = cats.getOrNull(selected) ?: cats.first()
    // The same key the app uses for this tab, so coming back from a title's page puts you back on its poster.
    val screen = when (kind) { BrowseKind.SEARCH -> Screen.Search.stateKey; BrowseKind.MOVIES -> Screen.Movies.stateKey; BrowseKind.SHOWS -> Screen.Shows.stateKey }
    // One focus handle per category, so Down from the search bar and Left from the grid both land on the
    // category you're in (like DebridStream), never on whichever one happens to sit nearest on screen.
    val catFrs = remember { HashMap<String, FocusRequester>() }
    fun catFr(name: String) = catFrs.getOrPut(name) { FocusRequester() }
    val toCategory: () -> Boolean = { runCatching { catFr(cat.name).requestFocus() }.isSuccess }
    // Down from the top bar: the search box on Search, the category you're in on Movies / TV Shows
    // (otherwise it went to whichever poster sat nearest).
    if (kind != BrowseKind.SEARCH) {
        val entryFr = catFr(cat.name)
        DisposableEffect(entryFr) {
            app.contentEntry = entryFr
            onDispose { if (app.contentEntry === entryFr) app.contentEntry = null }
        }
    }

    // Every category's first page (and its first posters' pictures) is fetched in the background as soon as the
    // tab opens, so moving to one you haven't visited shows its posters straight away instead of after 1-3s.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(kind) {
        delay(500)
        val loader = coil.Coil.imageLoader(ctx)
        val w = with(density) { 128.dp.roundToPx() }; val h = with(density) { 192.dp.roundToPx() }
        baseCats.chunked(3).forEach { group ->
            kotlinx.coroutines.coroutineScope {
                group.forEach { c ->
                    launch(kotlinx.coroutines.Dispatchers.IO) {
                        val key = "$screen:${c.name}"
                        val list = GridCache.map[key] ?: runCatching { c.load(1) }.getOrNull()?.also { GridCache.map[key] = it } ?: return@launch
                        list.take(15).forEach { t ->
                            loader.enqueue(coil.request.ImageRequest.Builder(ctx).data(Tmdb.img(t.poster, "w342"))
                                .transformations(TrimPosterFrame).size(w, h).build())
                        }
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 8.dp)) {
        // Right from the category list always lands on the first tile of the top visible row.
        val gridEntry = remember { androidx.compose.ui.focus.FocusRequester() }
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.padding(top = 16.dp).width(210.dp).fillMaxHeight().onPreviewKeyEvent { e ->
                    if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionRight)
                        runCatching { gridEntry.requestFocus() }.isSuccess
                    else false
                },
                contentPadding = PaddingValues(bottom = 60.dp),
            ) {
                // Search: the first item in the list (the posters line up with it at the top).
                if (kind == BrowseKind.SEARCH) item(key = "search") {
                    SearchItem(app, screen, query, onQuery = { query = it })
                }
                itemsIndexed(cats, key = { _, c -> c.name }) { i, c ->
                    CategoryItem(app, screen, c.name, i == selected, isDefault = i == 0 && kind != BrowseKind.SEARCH, extra = catFr(c.name)) { selected = i }
                }
            }
            Spacer(Modifier.width(18.dp))
            PosterGrid(app, screen, cat, Modifier.weight(1f), cacheKey = "$screen:${cat.name}", entry = gridEntry, onLeftEdge = toCategory, onBack = toCategory)
        }
    }
}

/** "More like this" from the info page. */
@Composable
fun SimilarScreen(app: AppState, title: Title) {
    val cat = remember(title.key) {
        Category("More like ${title.name}") { p -> Tmdb.list("/${title.type.tmdb}/${title.tmdbId}/recommendations", title.type, page = p) }
    }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 32.dp, top = 28.dp)) {
        Text(cat.name, color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        PosterGrid(app, "similar:${title.key}", cat, Modifier.fillMaxSize(), defaultFirst = true, columns = 6)
    }
}

/** A compact search box styled like a category: OK to type, the TV's keyboard comes up. */
@Composable
private fun SearchItem(app: AppState, screen: String, query: String, onQuery: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val rest = remember { FocusRequester() }
    val typing = remember { FocusRequester() }
    val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // A fresh visit to Search starts here, ready to type.
    LaunchedEffect(Unit) { delay(120); if (!app.browsingNav && app.takeFreshStart(screen)) runCatching { rest.requestFocus() } }
    DisposableEffect(rest) {
        app.contentEntry = rest
        onDispose { if (app.contentEntry === rest) app.contentEntry = null }
    }
    // Opened from the top bar's search button: always straight to the search box.
    val ask = app.focusSearch
    // Only once per press (coming back from a title's page rebuilds this, and must stay on the poster).
    LaunchedEffect(ask) { if (ask > app.focusSearchDone) { app.focusSearchDone = ask; delay(200); runCatching { rest.requestFocus() } } }
    val lit = focused || editing
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .focusRequester(rest)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(20.dp))
            .background(if (lit) Color.White else Color.Transparent)
            .border(1.dp, if (lit) Color.White else Color.White.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .dpadClickable({ editing = true })
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(Icons.Default.Search, null, tint = if (lit) Color.Black else TextSecondary, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        if (editing) {
            LaunchedEffect(Unit) { runCatching { typing.requestFocus() }; delay(80); kb?.show() }
            var had by remember { mutableStateOf(false) }
            androidx.compose.foundation.text.BasicTextField(
                value = query, onValueChange = onQuery, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.Black),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { editing = false; runCatching { rest.requestFocus() } }),
                modifier = Modifier.weight(1f).focusRequester(typing).onFocusChanged {
                    if (it.isFocused) had = true else if (had) editing = false
                },
            )
        } else {
            Text(
                query.ifBlank { "Search" }, color = if (lit) Color.Black else TextSecondary, fontSize = 15.sp,
                fontWeight = if (lit) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CategoryItem(app: AppState, screen: String, name: String, selected: Boolean, isDefault: Boolean, extra: FocusRequester, onSelect: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fr = rememberRestoringFocus(app, screen, "cat:$name", isDefault)
    Text(
        name,
        color = if (focused) Color.Black else if (selected) TextPrimary else TextSecondary,
        fontSize = 15.sp,
        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .focusRequester(fr)
            .focusRequester(extra)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) { app.rememberFocus(screen, "cat:$name"); onSelect() }
            }
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) Color.White else if (selected) Color.White.copy(alpha = 0.1f) else Color.Transparent)
            .dpadClickable(onSelect)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    )
}

/** Pages already loaded, so going back to a category is instant. */
private object GridCache { val map = HashMap<String, List<Title>>() }

@Composable
private fun PosterGrid(
    app: AppState, screen: String, cat: Category, modifier: Modifier, defaultFirst: Boolean = false, cacheKey: String = screen,
    entry: FocusRequester? = null, onLeftEdge: (() -> Boolean)? = null, onBack: (() -> Boolean)? = null, columns: Int = 5,
) {
    var items by remember(cat.name) { mutableStateOf(GridCache.map[cacheKey] ?: emptyList()) }
    var page by remember(cat.name) { mutableIntStateOf(if (items.isEmpty()) 1 else (items.size + 19) / 20) }
    var loading by remember(cat.name) { mutableStateOf(items.isEmpty()) }
    var error by remember(cat.name) { mutableStateOf<String?>(null) }
    var endReached by remember(cat.name) { mutableStateOf(false) }
    // The last posters shown stay up (dimmed) while the next category loads, instead of a blank "Loading…".
    var previous by remember { mutableStateOf<List<Title>>(emptyList()) }
    LaunchedEffect(items) { if (items.isNotEmpty()) previous = items }
    LaunchedEffect(cat.name, page) {
        if (!loading && page == 1) return@LaunchedEffect
        loading = true
        if (page == 1) delay(250) // let focus settle when scrolling through categories
        runCatching { cat.load(page) }
            .onSuccess { new ->
                val merged = (items + new).distinctBy { it.key }
                if (merged.size == items.size) endReached = true
                items = merged
                GridCache.map[cacheKey] = merged
            }
            .onFailure { error = it.message; endReached = true }
        loading = false
    }
    val state = rememberLazyGridState() // saved with the tab, so the wall is still scrolled to where you were
    // Switching category always starts the wall back at the top (coming back from a title's page doesn't).
    var shownCat by rememberSaveable { mutableStateOf(cat.name) }
    LaunchedEffect(cat.name) { if (shownCat != cat.name) { shownCat = cat.name; state.scrollToItem(0) } }
    val showing = items.ifEmpty { if (loading) previous else emptyList() }
    val dim = items.isEmpty() && showing.isNotEmpty()
    Box(modifier) {
        if (showing.isEmpty()) {
            Text(
                when { loading -> "Loading…"; error != null -> "Couldn't Load: $error"; else -> "Nothing Here" },
                color = TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        // A full poster wall, like DebridStream: no names under the posters, small even gaps.
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed(columns),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            // Room round the edge for the selected poster's lift and outline, so the top row isn't cut off.
            contentPadding = PaddingValues(top = 16.dp, bottom = 80.dp, start = 12.dp, end = 12.dp),
            modifier = Modifier.fillMaxSize().alpha(if (dim) 0.35f else 1f),
        ) {
            itemsIndexed(showing, key = { _, t -> t.key }) { i, t ->
                if (!dim && i >= items.size - 6 && !loading && !endReached) LaunchedEffect(items.size) { page++ }
                val entryIndex = state.firstVisibleItemIndex / columns * columns
                // The poster keeps its own 2:3 size in the middle of its cell (a wide cell was stretching it).
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    GridPoster(
                        app, screen, t, isDefault = defaultFirst && i == 0,
                        focusRequester = if (i == entryIndex && !dim) entry else null,
                        onLeft = if (i % columns == 0) onLeftEdge else null, onBack = onBack,
                    )
                }
            }
        }
    }
}

@Composable
private fun GridPoster(
    app: AppState, screen: String, t: Title, isDefault: Boolean,
    focusRequester: FocusRequester? = null, onLeft: (() -> Boolean)? = null, onBack: (() -> Boolean)? = null,
) {
    TvCard(
        app, screen, focusKey = t.key, width = 128.dp, height = 192.dp,
        // Landing on a poster gets its page's details (and a show's progress) ready, so opening it is instant.
        onFocus = { warmDetails(t) },
        modifier = Modifier.onPreviewKeyEvent { e ->
            val down = e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown
            when {
                // Back on a poster: to the category you're browsing (Back again from there goes up to the top bar).
                onBack != null && e.key == androidx.compose.ui.input.key.Key.Back -> { if (!down) onBack(); true }
                onLeft != null && down && e.key == androidx.compose.ui.input.key.Key.DirectionLeft -> onLeft()
                else -> false
            }
        },
        isDefault = isDefault, shape = RoundedCornerShape(10.dp), focusRequester = focusRequester,
        onClick = { app.openDetails(t) },
    ) {
        AsyncImage(
            model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                .data(Tmdb.img(t.poster, "w342")).transformations(TrimPosterFrame).build(),
            contentDescription = t.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}


private val warmScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
private var warmJob: kotlinx.coroutines.Job? = null
/** Fetched shortly after you settle on a poster (not for every poster you pass). */
internal fun warmDetails(t: Title) {
    warmJob?.cancel()
    warmJob = warmScope.launch {
        kotlinx.coroutines.delay(250)
        if (Tmdb.cachedDetails(t.tmdbId, t.type) == null) runCatching { Tmdb.details(t.tmdbId, t.type) }
        if (t.type == com.reel.tv.data.MediaType.TV) ShowWarm.warm(t)
    }
}
