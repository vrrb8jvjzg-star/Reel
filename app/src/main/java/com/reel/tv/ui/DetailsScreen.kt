package com.reel.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.data.Episode
import com.reel.tv.data.Launcher
import com.reel.tv.data.Library
import com.reel.tv.data.MediaType
import com.reel.tv.data.Person
import com.reel.tv.data.Prefs
import com.reel.tv.data.Title
import com.reel.tv.data.TitleDetails
import com.reel.tv.data.Tmdb
import com.reel.tv.data.Trakt
import kotlinx.coroutines.delay

private data class EpTarget(val season: Int, val episode: Int, val name: String?)

@Composable
fun DetailsScreen(app: AppState, title: Title) {
    val screen = "details:${title.key}"
    var details by remember { mutableStateOf<TitleDetails?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val watchlist by Library.watchlist.collectAsState()
    val cwList by Library.continueWatching.collectAsState()
    val traktWatched by Library.traktWatched.collectAsState()
    val cw = cwList.firstOrNull { it.title.key == title.key }
    val inList = watchlist.any { it.key == title.key }
    val isTv = title.type == MediaType.TV

    LaunchedEffect(title.key) {
        runCatching { Tmdb.details(title.tmdbId, title.type) }
            .onSuccess { details = it }
            .onFailure { error = it.message }
    }

    // Trakt's watched episodes + its idea of the next episode (from any device).
    var traktNext by remember { mutableStateOf<EpTarget?>(null) }
    LaunchedEffect(details?.imdbId) {
        val imdb = details?.imdbId ?: return@LaunchedEffect
        if (!isTv || !Prefs.traktLinked) return@LaunchedEffect
        Trakt.showProgress(imdb)?.let { p ->
            Library.setTraktWatched(title, p.watched)
            traktNext = p.next?.let { EpTarget(it.first, it.second, it.third) }
        }
    }

    // Where "Resume / Play" goes when no episode is highlighted.
    val resumeTarget: EpTarget? = when {
        !isTv -> null
        cw?.season != null && cw.episode != null -> EpTarget(cw.season, cw.episode, cw.episodeName)
        traktNext != null -> traktNext
        else -> EpTarget(details?.seasons?.firstOrNull()?.number ?: 1, 1, null)
    }
    val isResume = cw != null && !cw.upNext && (cw.durationMs > 0 || cw.traktFraction > 0f)

    var season by rememberSaveable(title.key) { mutableIntStateOf(-1) }
    LaunchedEffect(details, resumeTarget?.season) {
        val d = details ?: return@LaunchedEffect
        if (season == -1) season = resumeTarget?.season ?: d.seasons.firstOrNull()?.number ?: 1
    }
    var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
    LaunchedEffect(season) {
        if (!isTv || season < 0) return@LaunchedEffect
        episodes = runCatching { Tmdb.season(title.tmdbId, season) }.getOrDefault(emptyList())
    }

    // The highlighted episode drives the big button ("Play S2:E5" vs "Resume S2:E4").
    var hovered by remember { mutableStateOf<EpTarget?>(null) }
    val target = hovered ?: resumeTarget
    val atResumePoint = target != null && resumeTarget != null &&
        target.season == resumeTarget.season && target.episode == resumeTarget.episode
    val playLabel = when {
        !isTv -> if (Library.resumePosition(title, null, null) > 0 || Library.resumeFraction(title, null, null) > 0f) "Resume" else "Play"
        target == null -> "Play"
        atResumePoint && isResume -> "Resume S${target.season}:E${target.episode}"
        else -> "Play S${target.season}:E${target.episode}"
    }
    fun play(choose: Boolean) {
        val t = target
        if (isTv && t != null) app.play(title, t.season, t.episode, t.name, choose) else app.play(title, null, null, null, choose)
    }

    var best by remember { mutableStateOf<com.reel.tv.data.Source?>(null) }
    LaunchedEffect(target?.season, target?.episode, details?.imdbId) {
        if (details?.imdbId == null) return@LaunchedEffect
        delay(900) // only once you've settled on an episode
        best = null
        val s = if (isTv) target?.season else null
        val e = if (isTv) target?.episode else null
        best = runCatching { Launcher.cached(title, s, e) ?: Launcher.find(title, s, e) }.getOrNull()?.sources?.firstOrNull()
    }

    val playFocus = remember { FocusRequesterHolder() }.requester
    LaunchedEffect(Unit) { delay(120); runCatching { playFocus.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        HeroBackground(title, details, trailerDelayMs = 2500)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 56.dp, top = 40.dp, end = 32.dp, bottom = 60.dp)
        ) {
            val logo = details?.logo
            if (logo != null) {
                AsyncImage(
                    model = Tmdb.img(logo, "w500"),
                    contentDescription = title.name,
                    modifier = Modifier.heightIn(max = 90.dp).width(360.dp),
                    alignment = Alignment.CenterStart,
                )
            } else {
                Text(title.name, color = TextPrimary, fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            }
            Spacer(Modifier.height(10.dp))
            MetaLine(title, details)
            Spacer(Modifier.height(8.dp))
            Text(
                title.overview, color = TextSecondary, fontSize = 14.sp,
                maxLines = if (isTv) 3 else 5, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.55f),
            )
            error?.let { Text(it, color = Accent, fontSize = 13.sp) }
            Spacer(Modifier.height(18.dp))

            details?.cast?.filter { it.role !in crewRoles }?.take(3)?.takeIf { it.isNotEmpty() }?.let { c ->
                Text("Cast: " + c.joinToString(", ") { it.name }, color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(16.dp))

            // Row 1: Resume / Play + Trailer.  Row 2: icon buttons.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(playLabel, icon = Icons.Default.PlayArrow, focusRequester = playFocus, onLongClick = { play(true) }) { play(false) }
                details?.trailerKeys?.firstOrNull()?.let { key ->
                    TvButton("Trailer", icon = TrailerIcon) { Launcher.playTrailer(app.ctx, key, title.name) }
                }
            }
            Spacer(Modifier.height(10.dp))
            var rating by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton("", icon = if (inList) BookmarkIcon else BookmarkBorderIcon, iconTint = if (inList) Accent else null) {
                    Library.toggleWatchlist(title)
                    app.showToast(if (inList) "Removed from your watchlist" else "Added to your watchlist")
                }
                TvButton("", icon = GridIcon) { app.push(Screen.Similar(title)) }
                TvButton("", icon = ThumbIcon) {
                    if (!Prefs.traktLinked) app.showToast("Connect Trakt in Settings to rate") else rating = !rating
                }
                if (cw != null) TvButton("", icon = Icons.Default.Close) {
                    Library.removeContinue(title); app.showToast("Removed from Continue Watching")
                }
                if (rating) {
                    listOf(3 to "Didn't like it", 7 to "Liked it", 10 to "Loved it").forEach { (r, label) ->
                        TvButton(label) { Trakt.rate(title, r); rating = false; app.showToast("Rated on Trakt: $label") }
                    }
                }
            }

            // What Play will use (looked up in advance, so Play starts instantly).
            best?.let { b ->
                Text(
                    listOf(b.sizeText, b.tags.filter { it in setOf("HEVC", "AV1") }.joinToString(" "),
                        when (b.resolution) { 2160 -> "2160p"; 0 -> ""; else -> "${b.resolution}p" } +
                            listOf("DV", "HDR10+", "HDR").firstOrNull { it in b.tags }?.let { " $it" }.orEmpty(),
                        b.tags.filter { it in setOf("ATMOS", "TRUEHD", "DTS-HD", "DD+", "DD", "7.1", "5.1") }.joinToString(" "),
                        if (b.cached == true) "${Prefs.debridProvider.label} ⚡" else b.addon,
                    ).filter { it.isNotBlank() }.joinToString("  ·  "),
                    color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp),
                )
            }
            Text(
                "OK: play the best link  ·  Hold OK: choose a source (debrid first, then IPTV)",
                color = TextSecondary.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
            )

            if (isTv && details != null) {
                Spacer(Modifier.height(20.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(end = 40.dp)) {
                    items(details!!.seasons, key = { it.number }) { s ->
                        TvButton(s.name.ifBlank { "Season ${s.number}" }, selected = s.number == season) { season = s.number }
                    }
                }
                Spacer(Modifier.height(14.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 6.dp, end = 40.dp, start = 4.dp),
                ) {
                    items(episodes, key = { "${it.season}:${it.number}" }) { ep ->
                        val isNext = resumeTarget?.season == ep.season && resumeTarget.episode == ep.number
                        val watched = Library.isWatched(title, ep.season, ep.number) ||
                            traktWatched[title.key]?.contains(ep.season to ep.number) == true
                        WideCard(
                            app, screen, focusKey = "ep:${ep.season}:${ep.number}",
                            // Crisp scene stills from TMDB, falling back to the show's backdrop.
                            image = Tmdb.img(ep.still, "w780") ?: Tmdb.img(title.backdrop, "w780"),
                            label = "${ep.number}. ${ep.name}",
                            sublabel = listOfNotNull(ep.runtime?.let { "${it}m" }, ep.airDate, if (isNext) "Up next" else null).joinToString(" · "),
                            progress = Library.fraction(title, ep.season, ep.number),
                            watched = watched,
                            width = 250.dp,
                            onFocus = { hovered = EpTarget(ep.season, ep.number, ep.name) },
                            onLongClick = { app.play(title, ep.season, ep.number, ep.name, chooseSource = true) },
                            onClick = { app.play(title, ep.season, ep.number, ep.name) },
                        )
                    }
                }
            }

            val cast = details?.cast.orEmpty()
            if (cast.isNotEmpty()) {
                Spacer(Modifier.height(26.dp))
                SectionTitle("Cast & Crew", Modifier.padding(bottom = 12.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 6.dp, end = 40.dp, start = 4.dp),
                ) {
                    itemsIndexed(cast, key = { i, p -> "$i:${p.name}" }) { i, p ->
                        PersonCard(app, screen, p, "cast:$i") { hovered = null }
                    }
                }
            }
        }
    }
}

/** Keeps a FocusRequester stable across recompositions without an extra import at call sites. */
private val crewRoles = setOf("Creator", "Director", "Screenplay", "Writer", "Novel", "Original Music Composer")

private class FocusRequesterHolder { val requester = androidx.compose.ui.focus.FocusRequester() }

@Composable
private fun PersonCard(app: AppState, screen: String, p: Person, key: String, onFocus: () -> Unit) {
    Column(Modifier.width(110.dp), horizontalAlignment = Alignment.Start) {
        TvCard(
            app, screen, key, width = 104.dp, height = 104.dp,
            shape = RoundedCornerShape(14.dp), onFocus = onFocus, onClick = {},
        ) {
            if (p.photo != null) {
                AsyncImage(model = Tmdb.img(p.photo, "w185"), contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    p.name.split(" ").mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString(""),
                    color = TextSecondary, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(p.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (p.role.isNotBlank()) Text(p.role, color = TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
