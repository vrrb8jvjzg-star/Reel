package com.reel.tv.ui

import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.reel.tv.data.Profiles
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState

// ------------------------------------------------------------------ icons

/** The profile icons (original artwork, drawn by tools/make_avatars.py), grouped as the chooser shows them. */
object Avatars {
    data class Group(val title: String, val ids: List<String>, val tint: Color)

    private val colours = listOf(
        "Yellow" to Color(0xFFF2B21B), "Green" to Color(0xFF25B858), "Pink" to Color(0xFFE0339F), "Purple" to Color(0xFF7C48E8),
        "Blue" to Color(0xFF2C8BE8), "Orange" to Color(0xFFF2741C), "Red" to Color(0xFFE5414B), "Teal" to Color(0xFF1EB3AA),
    )

    val groups: List<Group> = colours.map { (name, tint) -> Group(name, (1..8).map { "${name.lowercase()}$it" }, tint) } + listOf(
        Group("Animals", (1..8).map { "animal$it" }, Color(0xFF3EA6E0)),
        Group("Vehicles", (1..8).map { "vehicle$it" }, Color(0xFF43B97A)),
        Group("Sport", (1..8).map { "sport$it" }, Color(0xFFF2674C)),
    )

    fun groupOf(id: String): Int = groups.indexOfFirst { id in it.ids }.coerceAtLeast(0)
    fun url(id: String) = "file:///android_asset/avatars/$id.png"
}

@Composable
fun AvatarImage(id: String, size: Dp, modifier: Modifier = Modifier) {
    AsyncImage(
        model = Avatars.url(id), contentDescription = null, contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

// ------------------------------------------------------------------ state (driven by the remote, not by focus)

/**
 * Who's Watching and its editor are driven straight from the remote's keys (like the exit prompt), so Home can build
 * underneath with its own focus, ready the moment a profile is picked.
 */
class ProfileUi(private val app: AppState) {
    enum class Mode { PICK, EDIT, NAME, ICONS }

    var mode by mutableStateOf(Mode.PICK)
    var sel by mutableIntStateOf(0)
    /** 0 = the pencil beside a profile, 1 = the profile itself. */
    var col by mutableIntStateOf(1)
    var onExit: () -> Unit = {}

    // Profile being made or edited
    var draftId by mutableStateOf<String?>(null)
    var draftName by mutableStateOf("")
    var draftIcon by mutableStateOf("orange1")
    var isNew by mutableStateOf(true)
    var editSel by mutableIntStateOf(0)
    var confirmDelete by mutableStateOf(false)
    var iconRow by mutableIntStateOf(0)
    var iconCol by mutableIntStateOf(0)

    /** Opened from the profile icon in the top bar (Back returns to the app rather than offering to exit). */
    var fromMenu = false

    fun open(fromMenu: Boolean = false) {
        this.fromMenu = fromMenu
        mode = Mode.PICK
        val list = Profiles.list.value
        sel = list.indexOfFirst { it.id == Profiles.currentId }.coerceAtLeast(0).coerceAtMost(list.size)
        col = 1
        if (list.isEmpty()) startNew()
        app.pickerOpen = true
    }

    private fun editItems(): List<String> = buildList {
        add("name"); add("icon"); add("trakt"); add("save")
        if (!isNew && Profiles.list.value.size > 1) add("delete")
    }

    fun startNew() {
        isNew = true; draftId = null; draftName = ""
        draftIcon = Avatars.groups[Profiles.list.value.size % 8].ids.first()
        editSel = 0; confirmDelete = false
        mode = Mode.NAME
    }

    private fun startEdit(p: Profiles.Profile) {
        isNew = false; draftId = p.id; draftName = p.name; draftIcon = p.icon
        editSel = 0; confirmDelete = false
        mode = Mode.EDIT
    }

    /** Picked, and on the way out: more presses are ignored. */
    private var picking = false
    private fun pick(p: Profiles.Profile) {
        if (picking) return
        picking = true
        Profiles.choose(p.id)
        // Home on the hero, whichever page or row the last person left it on. (Opening on Live TV is left alone.)
        val building = (fromMenu || app.top == Screen.Home) && app.homeForProfile()
        AppScope.launch {
            // Home built from nothing: Who's Watching stays up over it for the moment that takes.
            delay(if (building) 500 else 60)
            app.pickerOpen = false
            picking = false
            val shownAt = android.os.SystemClock.uptimeMillis() // presses made before it could be seen don't count
            // Then the page's tab in the top bar (▼ goes to the hero). On a busy TV one request can come before the bar
            // is ready for it, and Home can lose it again while it's still being put together, so it's checked for a
            // couple of seconds. The profile icon is on the bar too: being there doesn't count. Never once you've
            // pressed something yourself.
            for (wait in listOf(30L, 60L, 90L, 150L, 250L, 400L, 600L, 600L)) {
                delay(wait)
                if (app.pickerOpen || app.lastKeyAt > shownAt) break
                if (app.openTabFocused) continue
                runCatching { (app.navFocus ?: app.contentEntry)?.requestFocus() }
            }
        }
        // The thing you're most likely to play: the top of Continue Watching. Its links are found and the best one
        // readied in the background once Home has settled, so Play on it starts almost at once.
        AppScope.launch {
            // First the links already known for them (a quick request each), then a fresh search for each.
            delay(700)
            com.reel.tv.data.Library.continueWatching.value.take(4).forEach { c ->
                com.reel.tv.data.PlayFirst.wait()
                com.reel.tv.data.Launcher.ready(c.title, c.season, c.episode)
                delay(400)
            }
            delay(1_500)
            com.reel.tv.data.Library.continueWatching.value.take(4).forEach { c ->
                while (com.reel.tv.ui.TrailerPlayers.filmPlaying || com.reel.tv.data.PlayFirst.on || com.reel.tv.data.Launcher.busy) delay(1_000)
                com.reel.tv.data.Launcher.prefetch(c.title, c.season, c.episode)
                delay(5_000) // one after another, so Home stays smooth
            }
        }
    }

    /** Moving along the picker loads that profile's lists straight away, so Home is right by the time OK is pressed. */
    private var warmJob: kotlinx.coroutines.Job? = null
    private fun warm() {
        val p = Profiles.list.value.getOrNull(sel) ?: return
        warmJob?.cancel()
        warmJob = AppScope.launch { delay(250); Profiles.activate(p.id) }
    }

    private fun saveDraft() {
        val name = draftName.trim()
        if (name.isBlank()) { app.showToast("Enter A Name"); mode = Mode.NAME; return }
        val id = draftId ?: Profiles.newId()
        Profiles.save(Profiles.Profile(id, name, draftIcon))
        mode = Mode.PICK
        sel = Profiles.list.value.indexOfFirst { it.id == id }.coerceAtLeast(0)
        col = 1
        warm()
    }

    /** Returns true when the key was used here. */
    fun onKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val up = e.action == KeyEvent.ACTION_UP
        val code = e.keyCode
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE
        when (mode) {
            Mode.NAME -> {
                // Typing: the text box has the keys. Back leaves (or, before a name exists, goes back to the list).
                if (back) {
                    if (up) mode = if (isNew && draftName.isBlank()) { if (Profiles.list.value.isEmpty()) Mode.NAME else Mode.PICK } else Mode.EDIT
                    return true
                }
                return false
            }
            Mode.PICK -> {
                val list = Profiles.list.value
                val n = list.size
                if (down) when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> if (sel > 0) { sel--; if (sel == n) col = 1; warm() }
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (sel < n) { sel++; if (sel == n) col = 1; warm() }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (sel < n) col = 0
                    KeyEvent.KEYCODE_DPAD_RIGHT -> col = 1
                }
                if (up && ok) {
                    if (sel >= n) startNew() else if (col == 0) startEdit(list[sel]) else pick(list[sel])
                }
                if (up && back) {
                    if (fromMenu) {
                        app.pickerOpen = false
                        AppScope.launch { delay(30); runCatching { app.navFocus?.requestFocus() } }
                    } else onExit()
                }
                return true
            }
            Mode.EDIT -> {
                val items = editItems()
                if (down) when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> { if (editSel > 0) editSel--; confirmDelete = false }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (editSel < items.size - 1) editSel++; confirmDelete = false }
                }
                if (up && ok) when (items.getOrNull(editSel)) {
                    "name" -> mode = Mode.NAME
                    "icon" -> {
                        iconRow = Avatars.groupOf(draftIcon)
                        iconCol = Avatars.groups[iconRow].ids.indexOf(draftIcon).coerceAtLeast(0)
                        mode = Mode.ICONS
                    }
                    "trakt" -> app.showToast(
                        if (draftId?.let { Profiles.traktUserOf(it) } != null) "To Disconnect, Choose This Profile, Then Settings › Trakt"
                        else "To Connect Trakt, Choose This Profile, Then Settings › Trakt"
                    )
                    "save" -> saveDraft()
                    "delete" -> if (!confirmDelete) confirmDelete = true else {
                        draftId?.let { Profiles.delete(it) }
                        mode = Mode.PICK; sel = 0; col = 1; warm()
                    }
                }
                if (up && back) { mode = Mode.PICK; col = 1 }
                return true
            }
            Mode.ICONS -> {
                val g = Avatars.groups
                if (down) when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> if (iconRow > 0) { iconRow--; iconCol = iconCol.coerceAtMost(g[iconRow].ids.size - 1) }
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (iconRow < g.size - 1) { iconRow++; iconCol = iconCol.coerceAtMost(g[iconRow].ids.size - 1) }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (iconCol > 0) iconCol--
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (iconCol < g[iconRow].ids.size - 1) iconCol++
                }
                if (up && ok) { draftIcon = g[iconRow].ids[iconCol]; mode = Mode.EDIT; editSel = 1 }
                if (up && back) mode = Mode.EDIT
                return true
            }
        }
    }
}

// ------------------------------------------------------------------ screens

@Composable
fun ProfileGateScreen(app: AppState) {
    val ui = app.profileUi
    // Something on this screen holds focus so the remote's keys arrive (they're handled by ProfileUi.onKey).
    val holder = remember { FocusRequester() }
    LaunchedEffect(ui.mode) { if (ui.mode != ProfileUi.Mode.NAME) { delay(50); runCatching { holder.requestFocus() } } }
    Box(Modifier.size(1.dp).focusRequester(holder).focusable())
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0E17))) {
        when (ui.mode) {
            ProfileUi.Mode.PICK -> WhoIsWatching(ui)
            ProfileUi.Mode.EDIT, ProfileUi.Mode.NAME -> ProfileEditor(ui)
            ProfileUi.Mode.ICONS -> IconChooser(ui)
        }
    }
}

@Composable
private fun WhoIsWatching(ui: ProfileUi) {
    val profiles by Profiles.list.collectAsState()
    Box(Modifier.fillMaxSize()) {
        // Today's hero behind it (already loaded for Home).
        HeroPreload.backdropFor(HeroPreload.key)?.let { bd ->
            Image(bd, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xFF0B0E17), 0.34f to Color(0xF00B0E17), 0.62f to Color(0x000B0E17))))
        Column(Modifier.padding(start = 64.dp, top = 44.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(androidx.compose.ui.res.painterResource(com.reel.tv.R.drawable.splash_mark), null, Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    androidx.compose.ui.text.buildAnnotatedString { append("Debrid"); pushStyle(androidx.compose.ui.text.SpanStyle(color = Color(0xFFFF3B3B))); append("Reel"); pop() },
                    color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold,
                )
            }
            Spacer(Modifier.height(14.dp))
            Text("Who's Watching?", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(18.dp))
            profiles.forEachIndexed { i, p ->
                val here = ui.sel == i
                Row(Modifier.height(96.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                        if (here) {
                            val on = ui.col == 0
                            Box(
                                Modifier.size(32.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Color.White else Color.Transparent),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Default.Edit, "Edit", tint = if (on) Color.Black else TextSecondary, modifier = Modifier.size(18.dp)) }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    val big = here && ui.col == 1
                    Box(
                        Modifier.scale(if (here) 1f else 0.78f).size(84.dp).clip(RoundedCornerShape(20.dp))
                            .border(if (big) 3.dp else 0.dp, if (big) Color.White else Color.Transparent, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) { AvatarImage(p.icon, 84.dp) }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(p.name, color = if (here) TextPrimary else TextSecondary, fontSize = if (here) 22.sp else 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            val addHere = ui.sel >= profiles.size
            Row(Modifier.height(80.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(48.dp))
                Box(
                    Modifier.scale(if (addHere) 0.9f else 0.7f).size(84.dp).clip(RoundedCornerShape(20.dp))
                        .background(if (addHere) Color.White else Color(0xFF3A4156)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Add, null, tint = if (addHere) Color.Black else TextPrimary, modifier = Modifier.size(36.dp)) }
                Spacer(Modifier.width(16.dp))
                Text("Add Profile", color = if (addHere) TextPrimary else TextSecondary, fontSize = if (addHere) 20.sp else 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            "◀ To Edit  ·  OK To Choose",
            color = TextSecondary, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = 28.dp),
        )
    }
}

@Composable
private fun ProfileEditor(ui: ProfileUi) {
    val tint = Avatars.groups[Avatars.groupOf(ui.draftIcon)].tint
    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(tint.copy(alpha = 0.30f), Color(0xFF0B0E17)), radius = 1400f))) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // Big preview of the profile
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(210.dp).clip(RoundedCornerShape(46.dp))) { AvatarImage(ui.draftIcon, 210.dp) }
                Spacer(Modifier.height(18.dp))
                Text(ui.draftName.ifBlank { "New Profile" }, color = TextPrimary, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Column(Modifier.weight(1f).padding(end = 72.dp)) {
                if (ui.mode == ProfileUi.Mode.NAME) {
                    NameEntry(ui)
                } else {
                    Text(if (ui.isNew) "New Profile" else "Edit Profile", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Give It A Name And An Icon. You Can Change These Anytime.", color = TextSecondary, fontSize = 13.sp)
                    Spacer(Modifier.height(18.dp))
                    val trakt = ui.draftId?.let { Profiles.traktUserOf(it) }
                    val rows = buildList {
                        add(Triple(Icons.Default.Person, "Name", ui.draftName.ifBlank { "Enter A Name" }))
                        add(Triple(Icons.Default.Face, "Icon", "Choose"))
                        add(Triple(Icons.Default.Refresh, "Trakt", if (trakt != null) "Connected" else "Local Only"))
                    }
                    rows.forEachIndexed { i, (icon, label, value) -> EditorRow(icon, label, value, ui.editSel == i) }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(if (ui.isNew) "Create Profile" else "Save", ui.editSel == 3)
                        if (!ui.isNew && Profiles.list.value.size > 1) {
                            PillButton(if (ui.confirmDelete) "Press OK Again To Delete" else "Delete Profile", ui.editSel == 4, danger = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorRow(icon: ImageVector, label: String, value: String, on: Boolean) {
    val bg by animateColorAsState(if (on) Color.White else Color.White.copy(alpha = 0.10f), tween(120), label = "row")
    val fg = if (on) Color.Black else TextPrimary
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp).height(56.dp).clip(RoundedCornerShape(16.dp)).background(bg).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(15.dp)).background(if (on) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(14.dp))
        Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(value, color = if (on) Color.DarkGray else TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Default.KeyboardArrowRight, null, tint = if (on) Color.DarkGray else TextSecondary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun PillButton(label: String, on: Boolean, danger: Boolean = false) {
    Box(
        Modifier.height(46.dp).clip(RoundedCornerShape(23.dp))
            .background(if (on) (if (danger) Color(0xFFE5414B) else Color.White) else Color.White.copy(alpha = 0.14f))
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (on) (if (danger) Color.White else Color.Black) else TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun NameEntry(ui: ProfileUi) {
    val fr = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() }; kb?.show() }
    Text(if (ui.isNew) "NEW PROFILE" else "EDIT PROFILE", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
    Spacer(Modifier.height(6.dp))
    Text("Profile Name", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text("This Is The Name Shown When Choosing Who's Watching.", color = TextSecondary, fontSize = 13.sp)
    Spacer(Modifier.height(18.dp))
    BasicTextField(
        value = ui.draftName,
        onValueChange = { ui.draftName = it.take(20) },
        singleLine = true,
        textStyle = TextStyle(color = Color.Black, fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
        cursorBrush = SolidColor(Color.Black),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            kb?.hide()
            if (ui.draftName.isNotBlank()) { ui.mode = ProfileUi.Mode.EDIT; ui.editSel = if (ui.isNew) 1 else 0 }
        }),
        modifier = Modifier.fillMaxWidth().focusRequester(fr),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(18.dp)).background(Color.White).padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (ui.draftName.isEmpty()) Text("Enter A Name", color = Color.Gray, fontSize = 20.sp)
                inner()
            }
        },
    )
    Spacer(Modifier.height(12.dp))
    Text("Press Done On The Keyboard To Continue", color = TextSecondary, fontSize = 12.sp)
}

@Composable
private fun IconChooser(ui: ProfileUi) {
    val groups = Avatars.groups
    val g = groups[ui.iconRow]
    val hovered = g.ids[ui.iconCol.coerceIn(0, g.ids.size - 1)]
    val tint by animateColorAsState(g.tint, tween(250), label = "tint")
    val state = rememberLazyListState()
    LaunchedEffect(ui.iconRow) { state.animateScrollToItem(ui.iconRow) }
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(tint.copy(alpha = 0.55f), Color(0xFF0B0E17), Color(0xFF141A3A))))) {
        Column(Modifier.fillMaxSize().padding(start = 64.dp, top = 36.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(15.dp))) { AvatarImage(hovered, 64.dp) }
                Spacer(Modifier.width(18.dp))
                Column {
                    Text("Choose An Icon", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("${ui.draftName.ifBlank { "New Profile" }}  ·  ${g.title}", color = TextSecondary, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(state = state, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 300.dp), userScrollEnabled = false) {
                itemsIndexed(groups) { r, grp ->
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Text(grp.title.uppercase(), color = TextPrimary.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            grp.ids.forEachIndexed { c, id ->
                                val on = r == ui.iconRow && c == ui.iconCol
                                Box(
                                    Modifier.scale(if (on) 1.1f else 1f).size(86.dp).clip(RoundedCornerShape(20.dp))
                                        .border(if (on) 3.dp else 0.dp, if (on) Color.White else Color.Transparent, RoundedCornerShape(20.dp)),
                                ) { AvatarImage(id, 86.dp) }
                            }
                        }
                    }
                }
            }
        }
    }
}

