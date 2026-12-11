package com.reel.tv.ui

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
    val screen = "browse:${kind.name}"

    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 8.dp)) {
        if (kind == BrowseKind.SEARCH) {
            val fr = remember { FocusRequester() }
            LaunchedEffect(Unit) { delay(120); if (!app.browsingNav) runCatching { fr.requestFocus() } }
            TvTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search films and shows",
                shape = RoundedCornerShape(24.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                modifier = Modifier.fillMaxWidth().focusRequester(fr),
            )
            Spacer(Modifier.height(12.dp))
        }
        // Right from the category list always lands on the first tile of the top visible row.
        val gridEntry = remember { androidx.compose.ui.focus.FocusRequester() }
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.width(210.dp).fillMaxHeight().onPreviewKeyEvent { e ->
                    if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionRight)
                        runCatching { gridEntry.requestFocus() }.isSuccess
                    else false
                },
                contentPadding = PaddingValues(bottom = 60.dp),
            ) {
                itemsIndexed(cats, key = { _, c -> c.name }) { i, c ->
                    CategoryItem(app, screen, c.name, i == selected, isDefault = i == 0 && kind != BrowseKind.SEARCH) { selected = i }
                }
            }
            Spacer(Modifier.width(18.dp))
            PosterGrid(app, "$screen:${cat.name}", cat, Modifier.weight(1f), entry = gridEntry)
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
        PosterGrid(app, "similar:${title.key}", cat, Modifier.fillMaxSize(), defaultFirst = true)
    }
}

@Composable
private fun CategoryItem(app: AppState, screen: String, name: String, selected: Boolean, isDefault: Boolean, onSelect: () -> Unit) {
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

@Composable
private fun PosterGrid(app: AppState, screen: String, cat: Category, modifier: Modifier, defaultFirst: Boolean = false, entry: androidx.compose.ui.focus.FocusRequester? = null) {
    var items by remember(cat) { mutableStateOf<List<Title>>(emptyList()) }
    var page by remember(cat) { mutableIntStateOf(1) }
    var loading by remember(cat) { mutableStateOf(true) }
    var error by remember(cat) { mutableStateOf<String?>(null) }
    var endReached by remember(cat) { mutableStateOf(false) }
    LaunchedEffect(cat, page) {
        loading = true
        if (page == 1) delay(250) // let focus settle when scrolling through categories
        runCatching { cat.load(page) }
            .onSuccess { new ->
                val merged = (items + new).distinctBy { it.key }
                if (merged.size == items.size) endReached = true
                items = merged
            }
            .onFailure { error = it.message; endReached = true }
        loading = false
    }
    val state = rememberLazyGridState()
    Box(modifier) {
        if (items.isEmpty()) {
            Text(
                when { loading -> "Loading…"; error != null -> "Couldn't load: $error"; else -> "Nothing here" },
                color = TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed(5),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 80.dp, start = 6.dp, end = 6.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(items, key = { _, t -> t.key }) { i, t ->
                if (i >= items.size - 6 && !loading && !endReached) LaunchedEffect(items.size) { page++ }
                val entryIndex = state.firstVisibleItemIndex / 5 * 5
                GridPoster(app, screen, t, isDefault = defaultFirst && i == 0, focusRequester = if (i == entryIndex) entry else null)
            }
        }
    }
}

@Composable
private fun GridPoster(app: AppState, screen: String, t: Title, isDefault: Boolean, focusRequester: androidx.compose.ui.focus.FocusRequester? = null) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().onFocusChanged { focused = it.hasFocus }, horizontalAlignment = Alignment.CenterHorizontally) {
        TvCard(
            app, screen, focusKey = t.key, width = 124.dp, height = 186.dp,
            isDefault = isDefault, shape = RoundedCornerShape(12.dp), focusRequester = focusRequester,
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
        Column(Modifier.height(40.dp).padding(top = 8.dp).alpha(if (focused) 1f else 0f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(t.name, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(
                listOfNotNull(t.year.ifBlank { null }, if (t.type == MediaType.MOVIE) "Movie" else "Series").joinToString(" · "),
                color = TextSecondary, fontSize = 11.sp, maxLines = 1,
            )
        }
    }
}
