package com.grove.music

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.Calendar
import androidx.compose.runtime.saveable.rememberSaveable

private val White = Color.White
private val Dim = Color(0xFF8A8A8A)

/** one picture on the phone */
data class Photo(val id: Long, val name: String, val album: String, val taken: Long, val w: Int, val h: Int, val size: Long,
                 val fav: Boolean, val rel: String, val trashed: Boolean = false) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    val isScreenshot get() = album.contains("screenshot", true) || rel.contains("screenshot", true)
}

object PhotoRepo {
    val all = mutableStateOf<List<Photo>>(emptyList())
    val bin = mutableStateOf<List<Photo>>(emptyList())
    val version = mutableIntStateOf(0)

    fun query(ctx: Context, trashed: Boolean = false): List<Photo> {
        val out = ArrayList<Photo>()
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE, MediaStore.MediaColumns.IS_FAVORITE, MediaStore.MediaColumns.RELATIVE_PATH)
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Images.Media.DATE_ADDED} DESC")
            if (trashed) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        runCatching {
            ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val taken = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                    out += Photo(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), taken, c.getInt(5), c.getInt(6), c.getLong(7),
                        c.getInt(8) == 1, c.getString(9).orEmpty(), trashed)
                }
            }
        }
        return out.sortedByDescending { it.taken }
    }

    /** everything on the phone, before your folder choice */
    val everything = mutableStateOf<List<Photo>>(emptyList())
    fun folderOf(p: Photo) = p.rel.trimEnd('/').ifBlank { p.album }
    fun hidden(ctx: Context): Set<String> = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getStringSet("photo_hidden", emptySet()) ?: emptySet()
    fun setHidden(ctx: Context, h: Set<String>) {
        ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).edit().putStringSet("photo_hidden", h).apply()
        all.value = everything.value.filter { folderOf(it) !in h }; version.intValue++
    }

    suspend fun load(ctx: Context) = withContext(Dispatchers.IO) {
        val e = query(ctx); val h = hidden(ctx)
        everything.value = e; all.value = e.filter { folderOf(it) !in h }; bin.value = query(ctx, true); version.intValue++
    }

    fun dayKey(ms: Long): Long { val c = Calendar.getInstance().apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }; return c.timeInMillis }
    fun dayLabel(day: Long): String {
        val today = dayKey(System.currentTimeMillis())
        val d = (today - day) / 86_400_000L
        return when {
            d == 0L -> "today"; d == 1L -> "yesterday"; d < 7 -> java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault()).format(day).lowercase()
            else -> java.text.SimpleDateFormat(if (d < 300) "d MMMM" else "d MMMM yyyy", java.util.Locale.getDefault()).format(day).lowercase()
        }
    }
}

/** the photos tab: timeline, albums, memories, more (favourites, clean-up, bin, search) */
@Composable
fun PhotosPage(accent: Color) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { PhotoRepo.load(ctx) }
    // refresh when pictures change on the phone (new screenshot, camera, edits)
    DisposableEffect(Unit) {
        val obs = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { kotlinx.coroutines.MainScope().launchLoad(ctx) }
        }
        ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
        onDispose { ctx.contentResolver.unregisterContentObserver(obs) }
    }
    var sub by rememberTab("photos", "photos")
    Column(Modifier.fillMaxSize()) {
        // Material You: the section tabs sit at the top as chips (M3TOP)
        if (Look.style.value == "material") SubPivot(listOf("photos", "albums", "memories", "clean up", "more"), sub, accent, compact = true) { sub = it }
        androidx.compose.animation.Crossfade(sub, Modifier.weight(1f), label = "photos") { s ->
            when (s) {
                "albums" -> PhotoAlbums(accent)
                "memories" -> PhotoMemories(accent)
                "more" -> PhotoMore(accent)
                "clean up" -> PhotoCleanUp(accent)
                else -> PhotoTimeline(PhotoRepo.all.value, accent)
            }
        }
        if (Look.style.value != "material") SubPivot(listOf("photos", "albums", "memories", "clean up", "more"), sub, accent, compact = true) { sub = it }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchLoad(ctx: Context) { launch { PhotoRepo.load(ctx) } }

/** grid of pictures by day; pinch with two fingers to change the size; long-press to select */
@Composable
fun PhotoTimeline(photos: List<Photo>, accent: Color, header: (@Composable () -> Unit)? = null) {
    val ctx = LocalContext.current
    var cols by rememberSaveable { mutableIntStateOf(4) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    val days = remember(photos) { photos.groupBy { PhotoRepo.dayKey(it.taken) }.toList() }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { selected = emptySet() }
    val favL = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { selected = emptySet() }
    if (photos.isEmpty() && header == null) { Text("No photos found (allow access to photos in Android settings)", color = Dim, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    Column(Modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) Row(Modifier.fillMaxWidth().background(accent.copy(alpha = 0.5f)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val uris = photos.filter { it.id in selected }.map { it.uri }
            Text("${selected.size} selected", color = White, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Text("Share", color = White, modifier = Modifier.tilt {
                runCatching { ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType("image/*")
                    .putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris)).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), "share")) } })
            Text("♥", color = White, fontSize = 18.sp, modifier = Modifier.tilt {
                runCatching { favL.launch(IntentSenderRequest.Builder(MediaStore.createFavoriteRequest(ctx.contentResolver, uris, true).intentSender).build()) } })
            var warn by remember { mutableStateOf(false) }
            Text("Delete", color = White, modifier = Modifier.tilt { warn = true })
            if (warn) androidx.compose.material3.AlertDialog(onDismissRequest = { warn = false }, containerColor = Color(0xFF1E2228),
                title = { Text("Delete ${uris.size} photo${if (uris.size > 1) "s" else ""}?", color = White) },
                text = { Text("They go to recently deleted (in more) for 30 days, then they're gone for good.", color = Dim) },
                confirmButton = { Text("Delete", color = Color(0xFFFF6B6B), modifier = Modifier.tilt { warn = false
                    runCatching { trash.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(ctx.contentResolver, uris, true).intentSender).build()) } }.padding(10.dp)) },
                dismissButton = { Text("Cancel", color = White, modifier = Modifier.tilt { warn = false }.padding(10.dp)) })
            Text("✕", color = White, modifier = Modifier.tilt { selected = emptySet() })
        }
        LazyVerticalGrid(GridCells.Fixed(cols), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                // two-finger pinch: bigger or smaller pictures (one finger still scrolls)
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var startD = 0f
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val down = ev.changes.filter { it.pressed }
                        if (down.isEmpty()) break
                        if (down.size >= 2) {
                            val d = (down[0].position - down[1].position).getDistance()
                            if (startD == 0f) startD = d
                            val r = d / startD
                            if (r > 1.35f && cols > 2) { cols--; startD = d } else if (r < 0.72f && cols < 7) { cols++; startD = d }
                            ev.changes.forEach { it.consume() }
                        }
                    }
                }
            }) {
            if (header != null) item(span = { GridItemSpan(maxLineSpan) }) { header() }
            days.forEach { (day, list) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "d$day") {
                    Text(PhotoRepo.dayLabel(day), color = White, fontSize = 17.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 6.dp))
                }
                items(list, key = { it.id }) { p ->
                    val on = p.id in selected
                    Box(Modifier.aspectRatio(1f).tilt(onLongClick = { selected = selected + p.id }) {
                        if (selected.isNotEmpty()) selected = if (on) selected - p.id else selected + p.id
                        else PhotoActivity.open(ctx, photos, photos.indexOf(p))
                    }) {
                        AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Color(0xFF1A1F24)))
                        if (p.fav) Icon(Icons.Rounded.Favorite, null, tint = White, modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(14.dp))
                        if (on) Box(Modifier.fillMaxSize().border(3.dp, accent).background(accent.copy(alpha = 0.25f))) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = White, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoAlbums(accent: Color) {
    val photos = PhotoRepo.all.value
    var open by remember { mutableStateOf<String?>(null) }
    val albums = remember(photos) { photos.groupBy { it.album.ifBlank { "other" } }.toList().sortedByDescending { it.second.size } }
    androidx.activity.compose.BackHandler(open != null) { open = null }
    open?.let { a -> PhotoTimeline(photos.filter { it.album.ifBlank { "other" } == a }, accent, header = {
        Text(Look.case(a), color = White, fontSize = 34.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(10.dp).tilt { open = null }) }); return }
    LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(albums, key = { it.first }) { (name, list) ->
            Column(Modifier.tilt { open = name }) {
                AsyncImage(list.first().uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(Look.shape).background(Color(0xFF1A1F24)))
                Text(Look.case(name), color = White, fontSize = 16.sp, fontWeight = FontWeight.Light, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                Text("${list.size}", color = Dim, fontSize = 12.sp)
            }
        }
    }
}

/** memories: on this day in earlier years, this month last year, and big days (lots of photos — trips, parties) */
@Composable
private fun PhotoMemories(accent: Color) {
    val ctx = LocalContext.current
    val photos = PhotoRepo.all.value
    // random memories change every day, or straight away with the shuffle button
    var seed by rememberSaveable { mutableLongStateOf(PhotoRepo.dayKey(System.currentTimeMillis())) }
    val mem = remember(photos, seed) {
        val now = Calendar.getInstance()
        val out = ArrayList<Pair<String, List<Photo>>>()
        val cal = Calendar.getInstance()
        val onDay = photos.filter { cal.timeInMillis = it.taken
            cal.get(Calendar.MONTH) == now.get(Calendar.MONTH) && cal.get(Calendar.DAY_OF_MONTH) == now.get(Calendar.DAY_OF_MONTH) && cal.get(Calendar.YEAR) < now.get(Calendar.YEAR) }
        onDay.groupBy { cal.timeInMillis = it.taken; cal.get(Calendar.YEAR) }.toSortedMap(compareByDescending { it }).forEach { (y, l) ->
            out += "on this day · ${now.get(Calendar.YEAR) - y} year${if (now.get(Calendar.YEAR) - y > 1) "s" else ""} ago" to l }
        val lastYearMonth = photos.filter { cal.timeInMillis = it.taken; cal.get(Calendar.MONTH) == now.get(Calendar.MONTH) && cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) - 1 }
        if (lastYearMonth.size >= 6) out += "this month last year" to lastYearMonth
        // busy days (12+ photos, not screenshots): trips, weddings, outings
        photos.filterNot { it.isScreenshot }.groupBy { PhotoRepo.dayKey(it.taken) }.filter { it.value.size >= 12 }.toList().sortedByDescending { it.first }.take(10).forEach { (d, l) ->
            out += PhotoRepo.dayLabel(d) to l }
        out.addAll(0, randomMemories(photos, seed))
        out.distinctBy { it.first }
    }
    if (mem.isEmpty()) { Text("Memories show up here as your photos grow", color = Dim, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("New memories every day", color = Dim, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text("Shuffle", color = White, fontSize = 15.sp, modifier = Modifier.mbg(accent).tilt { seed = System.nanoTime() }.padding(horizontal = 14.dp, vertical = 7.dp))
            }
        }
        items(mem, key = { it.first + it.second.size }) { (title, list) ->
            Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(Look.shape).tilt { PhotoActivity.open(ctx, list, 0, slideshow = true) }) {
                AsyncImage(list[list.size / 2].uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Color(0xFF1A1F24)))
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                    Text(title, color = White, fontSize = 22.sp, fontWeight = FontWeight.Light)
                    Text("${list.size} photos · tap to play", color = Dim, fontSize = 13.sp)
                }
            }
        }
    }
}

/** favourites, search, clean-up (duplicates, screenshots, big files) and the bin */
@Composable
private fun PhotoMore(accent: Color) {
    val ctx = LocalContext.current
    val photos = PhotoRepo.all.value
    var view by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    androidx.activity.compose.BackHandler(view != null) { view = null }
    val del = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { kotlinx.coroutines.MainScope().launchLoad(ctx) }
    val dupes = remember(photos) { photos.groupBy { "${it.size}:${it.w}x${it.h}" }.values.filter { it.size > 1 }.flatMap { it.drop(1) } }
    when (view) {
        "folders" -> {
            // tick the folders the photos tab should show
            val every = PhotoRepo.everything.value
            val folders = remember(every) { every.groupingBy { PhotoRepo.folderOf(it) }.eachCount().toList().sortedBy { it.first.lowercase() } }
            var hid by remember { mutableStateOf(PhotoRepo.hidden(ctx)) }
            LazyColumn(contentPadding = PaddingValues(16.dp)) {
                item { Text("Tick the folders to show in photos", color = Dim, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                items(folders, key = { it.first }) { (f, n) ->
                    val on = f !in hid
                    Row(Modifier.fillMaxWidth().tilt { hid = if (on) hid + f else hid - f; PhotoRepo.setHidden(ctx, hid) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(22.dp).border(2.dp, White).background(if (on) accent else Color.Transparent))
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(f.substringAfterLast('/'), color = White, fontSize = 18.sp, fontWeight = FontWeight.Light)
                            Text("$f · $n", color = Dim, fontSize = 12.sp)
                        }
                    }
                }
            }
            return
        }
        "favourites" -> { PhotoTimeline(photos.filter { it.fav }, accent); return }
        "screenshots" -> { PhotoTimeline(photos.filter { it.isScreenshot }, accent); return }
        "duplicates" -> { PhotoTimeline(dupes, accent, header = {
            Text("Extra copies (the first of each stays) — long-press, select, delete", color = Dim, fontSize = 14.sp, modifier = Modifier.padding(10.dp)) }); return }
        "big" -> { PhotoTimeline(photos.sortedByDescending { it.size }.take(200), accent); return }
        "bin" -> {
            val b = PhotoRepo.bin.value
            Column {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Restore all", color = White, modifier = Modifier.mbg(accent).tilt {
                        runCatching { del.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(ctx.contentResolver, b.map { it.uri }, false).intentSender).build()) } }.padding(12.dp, 8.dp))
                    Text("Empty bin", color = White, modifier = Modifier.background(Color(0xFF8A2020)).tilt {
                        runCatching { del.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, b.map { it.uri }).intentSender).build()) } }.padding(12.dp, 8.dp))
                }
                Text("Deleted photos stay here for 30 days", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp))
                LazyVerticalGrid(GridCells.Fixed(4), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(b, key = { it.id }) { p -> AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.aspectRatio(1f).background(Color(0xFF1A1F24))) }
                }
            }
            return
        }
        "search" -> {
            val words = q.lowercase().split(' ').filter { it.isNotBlank() }
            val fmt = java.text.SimpleDateFormat("d MMMM yyyy EEEE", java.util.Locale.getDefault())
            val res = remember(q, photos) { if (words.isEmpty()) emptyList() else photos.filter { p ->
                val hay = (p.name + " " + p.album + " " + fmt.format(p.taken)).lowercase(); words.all { hay.contains(it) } } }
            PhotoTimeline(res, accent, header = {
                Row(Modifier.fillMaxWidth().padding(10.dp).mbg(White.copy(alpha = 0.1f)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = Dim)
                    BasicTextField(q, { q = it }, singleLine = true, textStyle = TextStyle(color = White, fontSize = 17.sp), cursorBrush = SolidColor(White),
                        modifier = Modifier.padding(start = 8.dp).fillMaxWidth(), decorationBox = { inner -> if (q.isEmpty()) Text("Album, month, year, day…", color = Dim, fontSize = 17.sp); inner() })
                }
            })
            return
        }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp)) {
        val rows = listOf("folders" to "choose folders", "search" to "search", "favourites" to "favourites · ${photos.count { it.fav }}", "screenshots" to "screenshots · ${photos.count { it.isScreenshot }}",
            "duplicates" to "duplicates · ${dupes.size}", "big" to "biggest photos", "bin" to "recently deleted · ${PhotoRepo.bin.value.size}")
        items(rows) { (k, l) -> Text(l, color = White, fontSize = 26.sp, fontWeight = FontWeight.Light, modifier = Modifier.fillMaxWidth().tilt { view = k }.padding(vertical = 10.dp)) }
        item { Text("Edited photos are saved as copies in Pictures/Mosaic Edits", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)) }
    }
}

/** memories made at random from your photos: a month, a day, a season, a year's best, a mix of favourites */
fun randomMemories(photos: List<Photo>, seed: Long): List<Pair<String, List<Photo>>> {
    val real = photos.filterNot { it.isScreenshot }
    if (real.size < 8) return emptyList()
    val rnd = java.util.Random(seed)
    val cal = Calendar.getInstance()
    val out = ArrayList<Pair<String, List<Photo>>>()
    val monthFmt = java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault())
    // a random month
    real.groupBy { cal.timeInMillis = it.taken; cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH) }.filter { it.value.size >= 8 }.values
        .shuffled(rnd).take(2).forEach { l -> out += "remember ${monthFmt.format(l.first().taken).lowercase()}" to l.sortedBy { it.taken } }
    // a random day with a few photos
    real.groupBy { PhotoRepo.dayKey(it.taken) }.filter { it.value.size in 4..60 }.toList().shuffled(rnd).firstOrNull()?.let { (d, l) ->
        out += "a day to remember · ${PhotoRepo.dayLabel(d)}" to l.sortedBy { it.taken } }
    // a season of a random year
    val seasons = listOf("winter" to listOf(11, 0, 1), "spring" to listOf(2, 3, 4), "summer" to listOf(5, 6, 7), "autumn" to listOf(8, 9, 10))
    real.groupBy { cal.timeInMillis = it.taken; val m = cal.get(Calendar.MONTH)
        val y = if (m == 11) cal.get(Calendar.YEAR) + 1 else cal.get(Calendar.YEAR); y to seasons.first { m in it.second }.first }
        .filter { it.value.size >= 12 }.toList().shuffled(rnd).firstOrNull()?.let { (k, l) -> out += "${k.second} ${k.first}" to l.sortedBy { it.taken } }
    // a random year's highlights (a spread across the year)
    real.groupBy { cal.timeInMillis = it.taken; cal.get(Calendar.YEAR) }.filter { it.value.size >= 20 }.toList().shuffled(rnd).firstOrNull()?.let { (y, l) ->
        out += "best of $y" to l.sortedBy { it.taken }.let { s -> s.indices.step(maxOf(1, s.size / 40)).map { s[it] } } }
    // favourites mixed up
    real.filter { it.fav }.takeIf { it.size >= 5 }?.let { out += "your favourites, mixed" to it.shuffled(rnd).take(60) }
    // a random handful from everything
    out += "throwback mix" to real.shuffled(rnd).take(40).sortedBy { it.taken }
    return out.shuffled(rnd)
}

/** clean up: suggestions to delete — extra copies of the same photo and screenshots (older ones ticked for you) */
@Composable
private fun PhotoCleanUp(accent: Color) {
    val ctx = LocalContext.current
    val photos = PhotoRepo.all.value
    val dupes = remember(photos) { photos.groupBy { "${it.size}:${it.w}x${it.h}" }.values.filter { it.size > 1 }.map { g -> g.sortedBy { it.taken } } }
    val shots = remember(photos) { photos.filter { it.isScreenshot }.sortedBy { it.taken } }
    val monthAgo = System.currentTimeMillis() - 30L * 86_400_000L
    // ticked to start with: every copy after the first, and screenshots older than a month
    var sel by remember(photos) { mutableStateOf(dupes.flatMap { it.drop(1) }.map { it.id }.toSet() + shots.filter { it.taken < monthAgo }.map { it.id }) }
    var warn by remember { mutableStateOf(false) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { kotlinx.coroutines.MainScope().launchLoad(ctx) }
    val byId = remember(photos) { photos.associateBy { it.id } }
    val bytes = sel.sumOf { byId[it]?.size ?: 0L }
    if (dupes.isEmpty() && shots.isEmpty()) { Text("Nothing to clean up — no duplicates or screenshots", color = Dim, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    @Composable fun Tile(p: Photo, all: List<Photo>, modifier: Modifier = Modifier) {
        val on = p.id in sel
        Box(modifier.aspectRatio(1f).tilt(onLongClick = { PhotoActivity.open(ctx, all, all.indexOf(p)) }) { sel = if (on) sel - p.id else sel + p.id }) {
            AsyncImage(p.uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Color(0xFF1A1F24)))
            if (on) Box(Modifier.fillMaxSize().border(3.dp, Color(0xFFFF6B6B)).background(Color.Black.copy(alpha = 0.35f))) {
                Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFFFF6B6B), modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp))
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Fixed(4), Modifier.weight(1f), contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Tap to tick or untick · hold to look closer", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
            }
            if (dupes.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("Duplicates · ${dupes.sumOf { it.size - 1 }} extra copies", color = White, fontSize = 22.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(4.dp, 12.dp, 4.dp, 4.dp))
                }
                dupes.forEach { g ->
                    // each group on its own row(s): the first one is the one to keep
                    item(span = { GridItemSpan(maxLineSpan) }, key = "g${g.first().id}") {
                        Text("${g.size} copies · keep the first", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(4.dp, 8.dp, 4.dp, 2.dp))
                    }
                    items(g, key = { "d${it.id}" }) { p -> Tile(p, g) }
                }
            }
            if (shots.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.padding(4.dp, 16.dp, 4.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Screenshots · ${shots.size}", color = White, fontSize = 22.sp, fontWeight = FontWeight.Light, modifier = Modifier.weight(1f))
                        val allOn = shots.all { it.id in sel }
                        Text(if (allOn) "untick all" else "tick all", color = White, fontSize = 14.sp, modifier = Modifier.mbg(White.copy(alpha = 0.12f))
                            .tilt { sel = if (allOn) sel - shots.map { it.id }.toSet() else sel + shots.map { it.id } }.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Text("Older than a month are ticked for you", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
                items(shots.reversed(), key = { "s${it.id}" }) { p -> Tile(p, shots) }
            }
        }
        if (sel.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Color(0xFF8A2020)).tilt { warn = true }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Delete ${sel.size} · free ${android.text.format.Formatter.formatShortFileSize(ctx, bytes)}", color = White, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text("✕", color = White, fontSize = 17.sp, modifier = Modifier.tilt { sel = emptySet() })
        }
    }
    if (warn) androidx.compose.material3.AlertDialog(onDismissRequest = { warn = false }, containerColor = Color(0xFF1E2228),
        title = { Text("Delete ${sel.size} photo${if (sel.size > 1) "s" else ""}?", color = White) },
        text = { Text("They go to recently deleted (in more) for 30 days, then they're gone for good.", color = Dim) },
        confirmButton = { Text("Delete", color = Color(0xFFFF6B6B), modifier = Modifier.tilt { warn = false
            val uris = sel.mapNotNull { byId[it]?.uri }
            runCatching { trash.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(ctx.contentResolver, uris, true).intentSender).build()) }
                .onFailure { android.widget.Toast.makeText(ctx, "couldn't delete: ${it.message}", android.widget.Toast.LENGTH_LONG).show() } }.padding(10.dp)) },
        dismissButton = { Text("Cancel", color = White, modifier = Modifier.tilt { warn = false }.padding(10.dp)) })
}
