package com.grove.music

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.util.Calendar

private val Pad = Modifier.padding(horizontal = Edge)
private fun reload(ctx: Context) { kotlinx.coroutines.MainScope().launch { PhotoRepo.load(ctx) } }
private fun extras(l: List<Photo>) = l.groupBy { "${it.size}:${it.w}x${it.h}" }.values.filter { it.size > 1 }.map { g -> g.sortedBy { it.taken } }

/** Photos: all by day, albums, memories, liked, clean up; the rest behind ⋯ */
@Composable
fun PhotosPage() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { PhotoRepo.load(ctx) }
    // refresh when pictures change on the phone (new screenshot, camera, edits)
    DisposableEffect(Unit) {
        val obs = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) = reload(ctx) }
        ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
        onDispose { ctx.contentResolver.unregisterContentObserver(obs) }
    }
    val photos = PhotoRepo.all.value
    var sub by rememberTab("photos", "photos")
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    val more = mapOf("search" to "Search photos", "screenshots" to "Screenshots", "big" to "Biggest photos", "bin" to "Recently deleted", "folders" to "Choose folders")
    val back = { if (album != null) album = null else sub = "photos" }
    BackHandler(album != null || sub in more) { back() }
    val tabs = listOf("photos" to "All", "albums" to "Albums", "memories" to "Memories", "liked" to "Liked", "clean up" to "Clean up")
    Column(Modifier.fillMaxSize()) {
        if (album != null || sub in more) PageHeader(album?.let(::cap) ?: more.getValue(sub), back)
        else {
            PageHeader("Photos") {
                IconBtn(Icons.Rounded.Search, "Search") { sub = "search" }
                IconBtn(Icons.Rounded.MoreHoriz, "More") { Menu.show(null, listOf(
                    Triple(Icons.Rounded.Screenshot, "Screenshots, ${photos.count { it.isScreenshot }}") { sub = "screenshots" },
                    Triple(Icons.Rounded.DataUsage, "Biggest photos") { sub = "big" },
                    Triple(Icons.Rounded.Delete, "Recently deleted, ${PhotoRepo.bin.value.size}") { sub = "bin" },
                    Triple(Icons.Rounded.Folder, "Choose folders to show") { sub = "folders" })) }
            }
            TextTabs(tabs, sub) { sub = it }
        }
        val a = album
        if (a != null || sub in more) Box(Modifier.weight(1f)) {
            if (a != null) Timeline(remember(photos, a) { photos.filter { it.album.ifBlank { "other" } == a } })
            else when (sub) {
                "search" -> Search(photos)
                "screenshots" -> Timeline(remember(photos) { photos.filter { it.isScreenshot } }, "No screenshots")
                "big" -> Timeline(remember(photos) { photos.sortedByDescending { it.size }.take(200) }, byDay = false)
                "bin" -> Bin()
                else -> Folders()
            }
        } else SwipeTabs(tabs.map { it.first }, sub, { sub = it }, Modifier.weight(1f)) { s ->
            when (s) {
                "albums" -> Albums(photos) { album = it }
                "memories" -> Memories(photos)
                "liked" -> Timeline(remember(photos) { photos.filter { it.fav } }, "Tap the heart on a photo to keep it here")
                "clean up" -> CleanUp(photos)
                else -> Timeline(photos, "No photos found. Allow access to photos in Android's settings")
            }
        }
    }
}

/** pictures by day; pinch with two fingers to change the size; hold one to select several */
@Composable
private fun Timeline(photos: List<Photo>, none: String = "Nothing here", byDay: Boolean = true, top: (@Composable () -> Unit)? = null) {
    val ctx = LocalContext.current
    var cols by rememberSaveable { mutableIntStateOf(3) }
    var sel by remember { mutableStateOf(setOf<Long>()) }
    var warn by remember { mutableStateOf(false) }
    BackHandler(sel.isNotEmpty()) { sel = emptySet() }
    val days = remember(photos) { if (byDay) photos.groupBy { PhotoRepo.dayKey(it.taken) }.toList() else listOf(0L to photos) }
    val done = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { sel = emptySet() }
    val uris = photos.filter { it.id in sel }.map { it.uri }
    fun ask(what: () -> android.app.PendingIntent) = runCatching { done.launch(IntentSenderRequest.Builder(what().intentSender).build()) }.onFailure { toast(ctx, "Couldn't do that: ${it.message}", true) }
    if (warn) Ask("Delete ${uris.size} ${if (uris.size == 1) "photo" else "photos"}?", "They stay in Recently deleted for 30 days, then they're gone for good.", "Delete", onNo = { warn = false }, onYes = {
        warn = false; ask { MediaStore.createTrashRequest(ctx.contentResolver, uris, true) } })
    Column(Modifier.fillMaxSize()) {
        top?.invoke()
        if (photos.isEmpty()) { Empty(none); return@Column }
        LazyVerticalGrid(GridCells.Fixed(cols), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f).pointerInput(Unit) {
            // two-finger pinch: bigger or smaller pictures (one finger still scrolls)
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var start = 0f
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial); val down = ev.changes.filter { it.pressed }
                    if (down.isEmpty()) break
                    if (down.size >= 2) {
                        val d = (down[0].position - down[1].position).getDistance(); if (start == 0f) start = d
                        val r = d / start
                        if (r > 1.35f && cols > 2) { cols--; start = d } else if (r < 0.72f && cols < 7) { cols++; start = d }
                        ev.changes.forEach { it.consume() }
                    }
                }
            }
        }) {
            days.forEach { (day, list) ->
                if (byDay) item(span = { GridItemSpan(maxLineSpan) }, key = "d$day") { T(cap(PhotoRepo.dayLabel(day)), Modifier.padding(start = Edge, top = 16.dp, bottom = 8.dp), bold = true) }
                items(list, key = { it.id }) { p ->
                    val on = p.id in sel
                    Box(Modifier.aspectRatio(1f).tap({ sel = sel + p.id }) { if (sel.isNotEmpty()) sel = if (on) sel - p.id else sel + p.id else PhotoActivity.open(ctx, photos, photos.indexOf(p)) }) {
                        AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(BW.fill))
                        if (p.fav) Icon(Icons.Rounded.Favorite, "Liked", tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).size(14.dp))
                        if (on) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).border(3.dp, Color.White)) { Icon(Icons.Rounded.CheckCircle, "Selected", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)) }
                    }
                }
            }
        }
        if (sel.isNotEmpty()) Row(Modifier.fillMaxWidth().height(56.dp).padding(start = Edge, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            T("${sel.size} selected", Modifier.weight(1f), bold = true)
            IconBtn(Icons.Rounded.Share, "Share") { runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share")) }.onFailure { toast(ctx, "Couldn't share") } }
            IconBtn(Icons.Rounded.FavoriteBorder, "Like") { ask { MediaStore.createFavoriteRequest(ctx.contentResolver, uris, true) } }
            IconBtn(Icons.Rounded.Delete, "Delete") { warn = true }
            IconBtn(Icons.Rounded.Close, "Cancel") { sel = emptySet() }
        }
    }
}

@Composable
private fun Albums(photos: List<Photo>, open: (String) -> Unit) {
    val albums = remember(photos) { photos.groupBy { it.album.ifBlank { "other" } }.toList().sortedByDescending { it.second.size } }
    if (albums.isEmpty()) { Empty("No albums yet"); return }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) { grid(albums, 2) { (n, l), m -> Card(cap(n), "${l.size} ${if (l.size == 1) "photo" else "photos"}", m, onClick = { open(n) }) { Pic(l.first().uri, Modifier.matchParentSize(), Icons.Rounded.Photo) } } }
}

/** on this day in earlier years, this month last year, busy days, and random ones that change daily */
@Composable
private fun Memories(photos: List<Photo>) {
    val ctx = LocalContext.current
    var seed by rememberSaveable { mutableLongStateOf(PhotoRepo.dayKey(System.currentTimeMillis())) }
    val mem = remember(photos, seed) {
        val now = Calendar.getInstance(); val cal = Calendar.getInstance(); val out = ArrayList<Pair<String, List<Photo>>>()
        photos.filter { cal.timeInMillis = it.taken; cal.get(Calendar.MONTH) == now.get(Calendar.MONTH) && cal.get(Calendar.DAY_OF_MONTH) == now.get(Calendar.DAY_OF_MONTH) && cal.get(Calendar.YEAR) < now.get(Calendar.YEAR) }
            .groupBy { cal.timeInMillis = it.taken; cal.get(Calendar.YEAR) }.toSortedMap(compareByDescending { it }).forEach { (y, l) -> val n = now.get(Calendar.YEAR) - y; out += "on this day, $n ${if (n == 1) "year" else "years"} ago" to l }
        photos.filter { cal.timeInMillis = it.taken; cal.get(Calendar.MONTH) == now.get(Calendar.MONTH) && cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) - 1 }.takeIf { it.size >= 6 }?.let { out += "this month last year" to it }
        // busy days (12+ photos, not screenshots): trips, weddings, outings
        photos.filterNot { it.isScreenshot }.groupBy { PhotoRepo.dayKey(it.taken) }.filter { it.value.size >= 12 }.toList().sortedByDescending { it.first }.take(10).forEach { (d, l) -> out += PhotoRepo.dayLabel(d) to l }
        out.addAll(0, randomMemories(photos, seed)); out.distinctBy { it.first }
    }
    if (mem.isEmpty()) { Empty("Memories show up here as your photos grow"); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(Pad.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Sub("New memories every day", Modifier.weight(1f)); Btn("Shuffle", icon = Icons.Rounded.Shuffle, main = false) { seed = System.nanoTime() } } }
        itemsIndexed(mem, key = { _, m -> m.first + m.second.size }) { _, (t, l) ->
            Box(Pad.fillMaxWidth().aspectRatio(4f / 3f).tap { PhotoActivity.open(ctx, l, 0, slideshow = true) }.clip(R12)) {
                AsyncImage(l[l.size / 2].uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(BW.fill))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) { T(cap(t), size = 20, color = Color.White, bold = true, max = 2); T("${l.size} photos, tap to play", size = 13, color = Color.White.copy(alpha = 0.8f)) }
            }
        }
    }
}

@Composable
private fun Search(photos: List<Photo>) {
    var q by rememberSaveable { mutableStateOf("") }
    val res = remember(q, photos) {
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }; val fmt = java.text.SimpleDateFormat("d MMMM yyyy EEEE", java.util.Locale.getDefault())
        if (words.isEmpty()) emptyList() else photos.filter { p -> val hay = (p.name + " " + p.album + " " + fmt.format(p.taken)).lowercase(); words.all { hay.contains(it) } } }
    Timeline(res, if (q.isBlank()) "Try an album, a month, a year or a day of the week" else "Nothing found") { Field(q, { q = it }, "Album, month, year, day", Pad.padding(bottom = 8.dp), icon = Icons.Rounded.Search, clear = true) }
}

/** tick the folders the Photos tab should show */
@Composable
private fun Folders() {
    val ctx = LocalContext.current
    val every = PhotoRepo.everything.value
    val folders = remember(every) { every.groupingBy { PhotoRepo.folderOf(it) }.eachCount().toList().sortedBy { it.first.lowercase() } }
    var hid by remember { mutableStateOf(PhotoRepo.hidden(ctx)) }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Sub("Untick a folder to leave its photos out", Pad.padding(bottom = 6.dp)) }
        itemsIndexed(folders, key = { _, f -> f.first }) { _, (f, n) -> val on = f !in hid
            Item(f.substringAfterLast('/'), "$n photos · $f", Pad, lead = { Tick(on) }) { hid = if (on) hid + f else hid - f; PhotoRepo.setHidden(ctx, hid) } }
    }
}

@Composable
private fun Bin() {
    val ctx = LocalContext.current
    val b = PhotoRepo.bin.value
    var warn by remember { mutableStateOf(false) }
    val done = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { reload(ctx) }
    fun ask(what: () -> android.app.PendingIntent) = runCatching { done.launch(IntentSenderRequest.Builder(what().intentSender).build()) }.onFailure { toast(ctx, "Couldn't do that: ${it.message}", true) }
    if (b.isEmpty()) { Empty("Nothing here. Deleted photos stay for 30 days"); return }
    if (warn) Ask("Delete ${b.size} photos for good?", "This can't be undone.", "Delete", onNo = { warn = false }, onYes = { warn = false; ask { MediaStore.createDeleteRequest(ctx.contentResolver, b.map { it.uri }) } })
    Column {
        Sub("Deleted photos stay here for 30 days", Pad)
        Row(Pad.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Restore all", Modifier.weight(1f)) { ask { MediaStore.createTrashRequest(ctx.contentResolver, b.map { it.uri }, false) } }
            Btn("Empty bin", Modifier.weight(1f), main = false) { warn = true }
        }
        LazyVerticalGrid(GridCells.Fixed(3), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(b, key = { it.id }) { p -> AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.aspectRatio(1f).background(BW.fill)) } }
    }
}

/** what can go: extra copies of the same photo, and screenshots (older ones ticked for you) */
@Composable
private fun CleanUp(photos: List<Photo>) {
    val ctx = LocalContext.current
    val dupes = remember(photos) { extras(photos) }
    val shots = remember(photos) { photos.filter { it.isScreenshot }.sortedBy { it.taken } }
    val monthAgo = remember { System.currentTimeMillis() - 30L * 86_400_000L }
    // ticked to start with: every copy after the first, and screenshots older than a month
    var sel by remember(photos) { mutableStateOf(dupes.flatMap { it.drop(1) }.map { it.id }.toSet() + shots.filter { it.taken < monthAgo }.map { it.id }) }
    var warn by remember { mutableStateOf(false) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { reload(ctx) }
    val byId = remember(photos) { photos.associateBy { it.id } }
    if (dupes.isEmpty() && shots.isEmpty()) { Empty("Nothing to clean up. No duplicates or screenshots"); return }
    if (warn) Ask("Delete ${sel.size} ${if (sel.size == 1) "photo" else "photos"}?", "They stay in Recently deleted for 30 days, then they're gone for good.", "Delete", onNo = { warn = false }, onYes = {
        warn = false; runCatching { trash.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(ctx.contentResolver, sel.mapNotNull { byId[it]?.uri }, true).intentSender).build()) }.onFailure { toast(ctx, "Couldn't delete: ${it.message}", true) } })
    @Composable fun Tile(p: Photo, all: List<Photo>) {
        val on = p.id in sel
        Box(Modifier.aspectRatio(1f).tap({ PhotoActivity.open(ctx, all, all.indexOf(p)) }) { sel = if (on) sel - p.id else sel + p.id }) {
            AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(BW.fill))
            if (on) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).border(3.dp, Color.White)) { Icon(Icons.Rounded.CheckCircle, "Ticked", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Fixed(4), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { Sub("Tap to tick or untick, hold to look closer", Pad) }
            if (dupes.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Section("Duplicates, ${dupes.sumOf { it.size - 1 }} extra", Pad) }
                dupes.forEach { g ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "g${g.first().id}") { Sub("${g.size} copies, the first one stays", Pad.padding(vertical = 4.dp), size = 12) }
                    items(g, key = { "d${it.id}" }) { p -> Tile(p, g) }
                }
            }
            if (shots.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val allOn = shots.all { it.id in sel }
                    Column { Section("Screenshots, ${shots.size}", Pad, if (allOn) "Untick all" else "Tick all") { sel = if (allOn) sel - shots.map { it.id }.toSet() else sel + shots.map { it.id } }
                        Sub("Older than a month are ticked for you", Pad.padding(bottom = 6.dp), size = 12) }
                }
                items(shots.reversed(), key = { "s${it.id}" }) { p -> Tile(p, shots) }
            }
        }
        if (sel.isNotEmpty()) Btn("Delete ${sel.size}, free ${android.text.format.Formatter.formatShortFileSize(ctx, sel.sumOf { byId[it]?.size ?: 0L })}", Pad.fillMaxWidth().padding(vertical = 10.dp), Icons.Rounded.Delete) { warn = true }
    }
}
