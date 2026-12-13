package com.grove.music

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit

private val W = Color.White
private val D = Color.White.copy(alpha = 0.55f)

private val thumbGate = kotlinx.coroutines.sync.Semaphore(3)

/** changes whenever a resume point is saved, so every progress line updates */
val WatchVersion = androidx.compose.runtime.mutableIntStateOf(0)

/** How far you've watched (resume point), like YouTube's red line: for every video, movie, episode and music video. */
@Composable
fun WatchBar(v: Video, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val ver = WatchVersion.intValue
    val pos = remember(v.id, ver) { ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).getLong(v.id.toString(), 0) }
    val done = remember(v.id, ver) { v.id.toString() in (ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getStringSet("watched_eps", emptySet()) ?: emptySet()) }
    val frac = when { pos > 5000 && v.duration > 0 -> (pos.toFloat() / v.duration).coerceIn(0.03f, 1f); done -> 1f; else -> return }
    val accent = remember { Color(Prefs(ctx).accent) }
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(accent))
    }
}

/**
 * A picture for a video with no poster: a frame from somewhere in the middle (not the usual black
 * first frame), picked the same way each time and saved. Music videos first try their official artwork online.
 */
object Thumbs {
    private fun file(ctx: Context, v: Video) = java.io.File(java.io.File(ctx.cacheDir, "vthumbs").apply { mkdirs() }, "${v.id}_${v.size}.jpg")

    fun get(ctx: Context, v: Video, mv: Boolean): Bitmap? {
        val f = file(ctx, v)
        if (f.exists() && f.length() > 0) return android.graphics.BitmapFactory.decodeFile(f.path)
        val bmp = (if (mv) online(v) else null) ?: frame(ctx, v) ?: system(ctx, v) ?: return null
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) } }
        return bmp
    }

    /** official music-video artwork from the iTunes catalogue */
    private fun online(v: Video): Bitmap? = runCatching {
        val (artist, song) = mvNames(v)
        val term = java.net.URLEncoder.encode("$artist $song".trim(), "UTF-8")
        val c = java.net.URL("https://itunes.apple.com/search?term=$term&entity=musicVideo&limit=1").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        val art = org.json.JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("results")?.optJSONObject(0)
            ?.optString("artworkUrl100")?.takeIf { it.isNotBlank() } ?: return@runCatching null
        java.net.URL(art.replace("100x100bb", "640x360bb")).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
    }.getOrNull()

    /** a bright-enough frame from 20–60% into the video */
    private fun frame(ctx: Context, v: Video): Bitmap? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            if (v.id < 0) r.setDataSource(v.path) else r.setDataSource(ctx, v.uri)
            val len = (v.duration.takeIf { it > 0 } ?: r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
            val rnd = kotlin.random.Random(v.id)
            var best: Bitmap? = null; var bestLum = -1.0
            repeat(3) {
                val t = (len * (0.2 + rnd.nextDouble() * 0.4)).toLong() * 1000
                val b = if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                    else r.getFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (b != null) {
                    val lum = lum(b)
                    if (lum > bestLum) { best = b; bestLum = lum }
                    if (lum > 45) return@runCatching b
                }
            }
            best
        } finally { r.release() }
    }.getOrNull()

    private fun lum(b: Bitmap): Double {
        var sum = 0.0; var n = 0
        for (x in 0 until b.width step (b.width / 12).coerceAtLeast(1)) for (y in 0 until b.height step (b.height / 8).coerceAtLeast(1)) {
            val c = b.getPixel(x, y); sum += 0.3 * (c shr 16 and 255) + 0.59 * (c shr 8 and 255) + 0.11 * (c and 255); n++
        }
        return if (n == 0) 0.0 else sum / n
    }

    private fun system(ctx: Context, v: Video): Bitmap? = runCatching {
        if (v.id < 0) android.media.ThumbnailUtils.createVideoThumbnail(java.io.File(v.path ?: ""), Size(480, 270), null)
        else if (Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(v.uri, Size(480, 270), null)
        else @Suppress("DEPRECATION") android.media.ThumbnailUtils.createVideoThumbnail(v.path ?: "", MediaStore.Video.Thumbnails.MINI_KIND)
    }.getOrNull()
}

/** A frame from the video itself, for videos without a poster, with the watched line. */
@Composable
fun VideoThumb(v: Video, modifier: Modifier, mv: Boolean = false) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, v.id) {
        value = withContext(Dispatchers.IO) { thumbGate.withPermit { Thumbs.get(ctx, v, mv) } }
    }
    Box(modifier.background(Color(0xFF1A1A1A)), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
            ?: Icon(Icons.Rounded.Movie, null, tint = D)
        WatchBar(v, Modifier.align(Alignment.BottomStart))
    }
}

private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "").trim()

/** rename files on the phone; asks Android once for permission (Android 11+) */
class Renamer(private val ctx: Context, private val onDone: (Int) -> Unit) {
    var pending: List<Pair<Video, String>> = emptyList()
    /** renaming hundreds of files takes a while: done in the background (on the main thread it froze the app) */
    fun runInBackground() {
        val list = pending
        android.widget.Toast.makeText(ctx, "renaming ${list.size} files…", android.widget.Toast.LENGTH_SHORT).show()
        Thread { val n = runCatching { run(list) }.getOrDefault(0)
            android.os.Handler(android.os.Looper.getMainLooper()).post { onDone(n) } }.start()
    }
    private fun run(list: List<Pair<Video, String>>): Int {
        var n = 0
        for ((v, name) in list) {
            if (name == v.name) continue
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    ctx.contentResolver.update(v.uri, ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, name) }, null, null) > 0
                } else {
                    val f = java.io.File(v.path ?: return@runCatching false); val t = java.io.File(f.parentFile, name)
                    f.renameTo(t).also { if (it) android.media.MediaScannerConnection.scanFile(ctx, arrayOf(t.path), null, null) }
                }
            }.getOrDefault(false)
            if (ok) n++
        }
        return n
    }
}

@Composable
fun rememberRenamer(onDone: (Int) -> Unit): Pair<Renamer, (List<Pair<Video, String>>) -> Unit> {
    val ctx = LocalContext.current
    val r = remember { Renamer(ctx, onDone) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) r.runInBackground()
    }
    return r to { list ->
        r.pending = list.filter { it.second != it.first.name }
        if (r.pending.isEmpty()) onDone(0)
        else if (Build.VERSION.SDK_INT >= 30) {
            // checking each file also happens in the background; only the permission prompt runs on screen
            Thread {
                val uris = r.pending.map { it.first.uri }.filter { u ->
                    runCatching { ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } == true }.getOrDefault(false) }
                val pi = runCatching { MediaStore.createWriteRequest(ctx.contentResolver, uris) }.getOrNull()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (pi == null) r.runInBackground() else runCatching { launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build()) }
                }
            }.start()
        } else r.runInBackground()
    }
}

/** Videos tab: TV shows (posters), movies (posters), everything else (frames). */
@Composable
fun VideosPage(vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    var sub by rememberTab("videos", "all")
    LaunchedEffect(Unit) { if (sub == "hidden") sub = "others" }
    LaunchedEffect(HomeNav.videoSub.value) { HomeNav.videoSub.value?.let { sub = it; HomeNav.videoSub.value = null } }
    Column(Modifier.fillMaxSize()) {
        androidx.compose.animation.Crossfade(sub, Modifier.weight(1f), animationSpec = androidx.compose.animation.core.tween(180), label = "videos") { sub -> Box(Modifier.fillMaxSize()) {
            when (sub) {
                "for you" -> ForYouFeed(vm, accent)
                "favourites" -> LikedVideos(vm, accent, open)
                "others" -> {
                    // other videos (not a movie, TV show or music video), with your hidden videos one tap away
                    var showHidden by remember { mutableStateOf(false) }
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(false to "other videos", true to "hidden · ${vm.hiddenItems.value.size}").forEach { (h, l) ->
                                Text(l, color = if (showHidden == h) Color.White else Color.White.copy(alpha = 0.6f), fontSize = 15.sp, fontWeight = FontWeight.Light,
                                    modifier = Modifier.background(if (showHidden == h) accent else Color.White.copy(alpha = 0.06f)).tilt { showHidden = h }
                                        .padding(horizontal = 12.dp, vertical = 6.dp))
                            }
                        }
                        Box(Modifier.weight(1f)) { if (showHidden) HiddenVideos(vm, accent) else OtherVideos(vm, accent) }
                    }
                }
                else -> AllVideos(vm, accent, open)
            }
        } }
        SubPivot(listOf("all", "for you", "favourites", "others"), sub, accent, { 0 }, compact = true) { sub = it }
    }
}

@Composable
private fun VideoCard(v: Video, sub: String, modifier: Modifier, badge: (@Composable BoxScope.() -> Unit)? = null) {
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            VideoThumb(v, Modifier.matchParentSize())
            Text(fmtDur(v.duration), color = W, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd)
                .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp, vertical = 1.dp))
            badge?.invoke(this)
        }
        Text(v.name.substringBeforeLast('.'), color = W, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Text(sub, color = D, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun FavVideos(vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    val favs = vm.videoFavs.value.mapNotNull { k ->
        if (k.startsWith("v:")) videos.firstOrNull { it.id.toString() == k.drop(2) }?.let { k to it }
        else videos.firstOrNull { it.parsed.isEpisode && it.parsed.title.equals(k.drop(5), true) }?.let { k to it }
    }
    if (favs.isEmpty()) { Text("tap the heart on a video or show to add it here", color = D, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        items(favs.chunked(2).size) { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                favs.chunked(2)[r].forEach { (k, v) ->
                    val show = k.startsWith("show:")
                    VideoCard(v, if (show) "tv show" else fmtDur(v.duration), Modifier.weight(1f)
                        .tilt(onLongClick = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, v.parsed.title) } }) { if (show) open(Screen.Show(v.parsed.title)) else open(Screen.VideoInfo(v.id)) }) {
                        Icon(Icons.Rounded.Favorite, null, tint = Color(0xFFFF4D6D), modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp))
                    }
                }
                repeat(2 - favs.chunked(2)[r].size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun HiddenVideos(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    val list = remember(vm.hiddenItems.value, vm.videos.value) { vm.hiddenList() }
    var pick by remember { mutableStateOf<Video?>(null) }
    pick?.let { v ->
        AlertDialog(onDismissRequest = { pick = null }, containerColor = lerp(accent, Color.Black, 0.6f),
            title = { Text(v.name, color = W, fontSize = 17.sp, maxLines = 2) },
            text = {
                Column {
                    listOf("play" to { VideoActivity.open(ctx, v, v.parsed.title) },
                        "unhide" to {
                            vm.hideVideo("v:${v.id}", false)
                            if (v.parsed.isEpisode) vm.hideVideo("show:${v.parsed.title.lowercase()}", false)
                        }).forEach { (l, act) ->
                        Text(l, color = W, fontSize = 22.sp, fontWeight = FontWeight.Light, modifier = Modifier.fillMaxWidth().tilt { pick = null; act() }.padding(vertical = 8.dp))
                    }
                }
            }, confirmButton = {})
    }
    val adultN = vm.adultCount.value
    Column(Modifier.fillMaxSize()) {
    if (adultN > 0) Text("$adultN ${if (adultN == 1) "video" else "videos"} · 18+ hidden", color = D, fontSize = 12.sp,
        modifier = Modifier.padding(start = 20.dp, top = 4.dp))
    if (list.isEmpty()) { Text("nothing hidden — videos you hide move here", color = D, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return@Column }
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        item { Text("only you see these · tap for play or unhide", color = D, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)) }
        items(list.chunked(2).size) { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                list.chunked(2)[r].forEach { v ->
                    VideoCard(v, if (v.parsed.isEpisode) "${v.parsed.title} · hidden show" else "hidden", Modifier.weight(1f).tilt { pick = v })
                }
                repeat(2 - list.chunked(2)[r].size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
}

@Composable
private fun AllVideos(vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    LaunchedEffect(Unit) { if (videos.isEmpty()) vm.loadVideos() }
    val tvVer = TvPick.version.intValue
    val shows = remember(videos, tvVer) { videos.filter { it.parsed.isEpisode }.groupBy { it.parsed.title.lowercase() }.values.sortedBy { it[0].parsed.title.lowercase() } }
    val all = remember(videos, tvVer) { videos.filter { !it.parsed.isEpisode } }
    // look every video up once (cached), then split into movies found online vs. everything else
    // kept while the app runs (and the movie list on disk), so the page opens as you left it instead of re-sorting
    var found by VideoTabCache.found
    var checked by VideoTabCache.checked
    val savedMovies = remember { VideoTabCache.saved(ctx) }
    LaunchedEffect(all) {
        val sig = all.size * 31 + vm.videos.value.size
        if (checked && VideoTabCache.sig == sig) return@LaunchedEffect
        // same videos as last time the app ran: reuse last time's sorting (posters come from the phone's cache), no re-checking
        if (!checked && VideoTabCache.savedSig(ctx) == sig) {
            val m = HashMap<Long, Title>()
            all.filter { it.id in savedMovies }.forEach { v -> VideoMeta.movieFor(ctx, v)?.let { m[v.id] = it } }
            found = m; checked = true; VideoTabCache.sig = sig
            return@LaunchedEffect
        }
        // first: videos that are really TV shows (searched online), so they never land in movies
        withContext(Dispatchers.IO) {
            val artists = MvPick.artists(vm.songs.value) // once, not once per video (that froze the app)
            runCatching { TvAuto.run(ctx, (all + vm.videos.value.filter { it.parsed.isEpisode }).distinctBy { it.id }.filter { !isMusicVideo(ctx, it, artists) }) }
        }
        val m = HashMap(found)
        all.filter { !it.parsed.isEpisode && it.id !in m }.forEach { v -> VideoMeta.movieFor(ctx, v)?.let { m[v.id] = it } ; if (m.size % 6 == 0) found = m.toMap() }
        m.keys.retainAll(all.mapTo(HashSet()) { it.id })
        found = m.toMap(); checked = true; VideoTabCache.sig = sig
        VideoTabCache.save(ctx, m.keys, sig)
    }
    // music videos (MTV): their own row, never mixed into movies or YouTube videos
    val artists = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val mvVer = MvPick.version.intValue
    val mtv = remember(all, artists, mvVer) { all.filter { isMusicVideo(ctx, it, artists) } }
    val mtvIds = remember(mtv) { mtv.mapTo(HashSet()) { it.id } }
    // until this run's lookups finish, last time's movies stay in movies (no jumping between rows)
    val kinds = remember(all, mvVer) { all.associate { it.id to KindPick.of(ctx, it.id) } }
    fun isMovie(v: Video) = v.id !in mtvIds && kinds[v.id] != "other" &&
        (kinds[v.id] == "movie" || v.id in found || (!checked && v.id in savedMovies))
    val movies = all.filter { isMovie(it) }
    val others = all.filter { it.id !in mtvIds && !isMovie(it) }
    val noKey = Prefs(ctx).tmdbKey.isBlank()
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
        if (videos.isEmpty()) item { Text("no videos found on your phone", color = D, fontSize = 16.sp) }
        item { AllFormatsBanner(vm, accent) }
        item { ContinueWatching(vm, accent) }
        if (noKey && movies.isNotEmpty()) item {
            Text("add a free TMDB key in settings to get movie posters, cast and info (TV shows work without it)",
                color = D, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        if (shows.isNotEmpty()) item {
            SectionLabel("tv shows", accent)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(shows) { _, eps ->
                    val name = eps[0].parsed.title
                    val t by produceState(VideoTabCache.shows[name], name) { value = VideoMeta.show(ctx, name)?.also { VideoTabCache.shows[name] = it } ?: value }
                    Column(Modifier.width(120.dp).tilt { open(Screen.Show(name)) }) {
                        Box(Modifier.width(120.dp).height(180.dp)) {
                            if (t?.poster != null) AsyncImage(t!!.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                            else VideoThumb(eps[0], Modifier.matchParentSize())
                        }
                        Text((t?.name ?: name).lowercase(), color = W, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        Text("${eps.size} episodes", color = D, fontSize = 11.sp)
                    }
                }
            }
        }
        if (movies.isNotEmpty()) item { SectionLabel("movies", accent, Modifier.padding(top = 8.dp)) }
        items(movies.chunked(3).size) { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                movies.chunked(3)[r].forEach { v ->
                    val t = found[v.id]
                    Column(Modifier.weight(1f).tilt(onLongClick = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, v.parsed.title) } }) { open(Screen.VideoInfo(v.id)) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                            if (t?.poster != null) { AsyncImage(t!!.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()); WatchBar(v, Modifier.align(Alignment.BottomStart)) }
                            else VideoThumb(v, Modifier.matchParentSize())
                        }
                        Text((t?.name ?: v.parsed.title).lowercase(), color = W, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        Text(listOfNotNull(t?.year ?: v.parsed.year, fmtDur(v.duration)).joinToString(" · "), color = D, fontSize = 11.sp)
                    }
                }
                repeat(3 - movies.chunked(3)[r].size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (mtv.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).tilt { open(Screen.Mtv) }, verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("mtv · ${mtv.size} music videos", accent, Modifier.weight(1f))
                Text("see all ›", color = W, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // newest 15 here; everything (by artist, searchable) in "see all"
                items(mtv.sortedByDescending { it.added }.take(15), key = { it.id }) { v ->
                    val (artist, song) = mvNames(v)
                    Column(Modifier.width(190.dp).tilt(onLongClick = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, v.parsed.title) } }) { open(Screen.VideoInfo(v.id)) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                            VideoThumb(v, Modifier.matchParentSize(), mv = true)
                            Text("MTV", color = W, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart)
                                .background(accent).padding(horizontal = 4.dp, vertical = 1.dp))
                            Text(fmtDur(v.duration), color = W, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd)
                                .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp, vertical = 1.dp))
                        }
                        Text(song, color = W, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        if (artist.isNotBlank()) Text(artist, color = D, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (others.isNotEmpty()) item {
            SectionLabel(if (checked) "other videos" else "other videos · checking…", accent, Modifier.padding(top = 8.dp))
        }
        items(others.chunked(2).size) { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                others.chunked(2)[r].forEach { v ->
                    Column(Modifier.weight(1f).tilt(onLongClick = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, v.parsed.title) } }) { open(Screen.VideoInfo(v.id)) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                            VideoThumb(v, Modifier.matchParentSize())
                            Text(fmtDur(v.duration), color = W, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd)
                                .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp, vertical = 1.dp))
                        }
                        Text(v.name.substringBeforeLast('.'), color = W, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                repeat(2 - others.chunked(2)[r].size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private val MV_WORDS = Regex("""(?i)(official\s*(music\s*)?video|music\s*video|\bm/?v\b|lyric\s*video|official\s*mv|\bvevo\b|live\s*performance|\bmtv\b)""")

/** your own choice of what is / isn't a music video (••• on a video, or long press → MTV) */
object MvPick {
    val version = androidx.compose.runtime.mutableIntStateOf(0)
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE)
    fun of(ctx: android.content.Context, id: Long): Boolean? = when {
        "$id" in (p(ctx).getStringSet("mv_yes", emptySet()) ?: emptySet()) -> true
        "$id" in (p(ctx).getStringSet("mv_no", emptySet()) ?: emptySet()) -> false
        else -> null
    }
    fun set(ctx: android.content.Context, id: Long, mv: Boolean) {
        val yes = (p(ctx).getStringSet("mv_yes", emptySet()) ?: emptySet()).toMutableSet()
        val no = (p(ctx).getStringSet("mv_no", emptySet()) ?: emptySet()).toMutableSet()
        if (mv) { yes += "$id"; no -= "$id" } else { no += "$id"; yes -= "$id" }
        p(ctx).edit().putStringSet("mv_yes", yes).putStringSet("mv_no", no).apply()
        // a music video is never a TV episode: take it out of TV shows (and let the name decide again when un-marked)
        VideoQueue.all.firstOrNull { it.id == id }?.let { v ->
            if (mv) TvPick.setNot(ctx, listOf(v)) else if (TvPick.choice(id) == "no") TvPick.clear(ctx, listOf(v))
        }
        version.intValue++
    }
    fun clearPick(ctx: android.content.Context, id: Long) {
        val yes = (p(ctx).getStringSet("mv_yes", emptySet()) ?: emptySet()) - "$id"
        val no = (p(ctx).getStringSet("mv_no", emptySet()) ?: emptySet()) - "$id"
        p(ctx).edit().putStringSet("mv_yes", yes).putStringSet("mv_no", no).apply(); version.intValue++
    }
    fun artists(songs: List<Song>) = songs.flatMap { ArtistRepository.split(it.artist) }.map { it.lowercase().trim() }.filter { it.length > 1 }.toHashSet()
}

/** a music video: your choice first; otherwise it says so in its name or folder, or is "Artist - Song" by an artist in your music */
fun isMusicVideo(ctx: android.content.Context, v: Video, artists: Set<String>): Boolean {
    MvPick.of(ctx, v.id)?.let { return it }
    if (v.parsed.isEpisode) return false
    val name = v.name.substringBeforeLast('.')
    if (MV_WORDS.containsMatchIn(name)) return true
    val folder = v.folder.trimEnd('/').substringAfterLast('/').lowercase()
    if (folder in setOf("mtv", "mv", "music video", "music videos", "musicvideos", "music_videos", "video klip", "klip")) return true
    val a = mvNamesOf(name).first.lowercase().trim()
    return a.isNotEmpty() && (a in artists || a.split(Regex("\\s*(,|&|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sx\\s)\\s*")).any { it.trim() in artists })
}

/** "Artist - Song (Official Video)" → artist, song. Also: "01. Artist – Song", "[MV] Artist - Song", "Artist 'Song' MV", "Song by Artist", "Artist - Song | Channel". */
fun mvNames(v: Video): Pair<String, String> = mvNamesOf(v.name.substringBeforeLast('.'))

private val MV_JUNK = Regex("""(?i)\s*[\[(【「][^\])】」]*(video|mv|m/v|audio|lyric|4k|hd|1080p|720p|official|visuali[sz]er|live|remaster|eng|sub)[^\])】」]*[\])】」]""")
private val MV_TAIL = Regex("""(?i)\s*(official\s*(music\s*)?video|official\s*mv|music\s*video|lyric\s*video|lyrics|\bm/?v\b|\bvevo\b|\b(4k|hd|1080p|720p)\b)\s*$""")
fun mvNamesOf(raw: String): Pair<String, String> {
    var n = raw.replace(" _ ", " - ").replace('_', ' ').replace(Regex("""\s+"""), " ").trim()
    n = n.replace(Regex("""^(?i)\s*([\[(【][^\])】]*[\])】]\s*)+"""), "")           // leading [MV] / (Official) tags
        .replace(Regex("""^\d{1,3}\s*[.)\-–]\s+"""), "")                           // leading track number
        .substringBefore(" | ").substringBefore(" ｜ ")                                   // " | channel"
    n = n.replace(MV_JUNK, "").trim()
    repeat(3) { n = n.replace(MV_TAIL, "").trim().trimEnd('-', '–', '—', ':').trim() }
    fun clean(a: String) = a.replace(Regex("""(?<=\S)\s*\([^)]*[^\x00-\x7F][^)]*\)"""), "").replace(MV_JUNK, "").replace(MV_TAIL, "").trim().trim('-', '–', '—', ':', '"', '\'', '‘', '’', '“', '”').trim()
    // Artist - Song (any dash with spaces)
    Regex("""^(.+?)\s+[-–—~]\s+(.+)$""").find(n)?.let { return clean(it.groupValues[1]) to clean(it.groupValues[2]).ifBlank { n } }
    // Artist 'Song' / Artist "Song" / Artist 「Song」
    Regex("""^(.+?)\s*['‘"“「『](.+?)['’"”」』]\s*(.*)$""").find(n)?.let { return clean(it.groupValues[1]) to clean(it.groupValues[2]) }
    // Song by Artist
    Regex("""^(.+?)\s+(?i:by)\s+(.+)$""").find(n)?.let { return clean(it.groupValues[2]) to clean(it.groupValues[1]) }
    // Artist-Song (no spaces), only when both sides look like words
    Regex("""^([^-]{2,})-([^-]{2,})$""").find(n)?.let { return clean(it.groupValues[1]) to clean(it.groupValues[2]) }
    return "" to clean(n).ifBlank { raw }
}

private fun fmtDur(ms: Long): String { val m = ms / 60000; return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" }

/** Type words, pick the right movie (TMDB) — or keep the YouTube match. Remembered for this file. */
@Composable
private fun OnlineSearch(v: Video, accent: Color, done: () -> Unit) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf(v.parsed.title) }
    var hits by remember { mutableStateOf<List<VideoMeta.Hit>?>(null) }
    val scope = rememberCoroutineScope()
    fun go() { scope.launch { hits = VideoMeta.searchMovies(ctx, q) } }
    LaunchedEffect(Unit) { go() }
    Column(Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.06f)).padding(10.dp)) {
        androidx.compose.material3.OutlinedTextField(q, { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            trailingIcon = { Icon(Icons.Rounded.Search, "search", tint = W, modifier = Modifier.tilt { go() }) },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { go() }),
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, cursorColor = W, focusedTextColor = W, unfocusedTextColor = W))
        if (Prefs(ctx).tmdbKey.isBlank()) Text("add a TMDB key in settings to search movies", color = D, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        hits?.forEach { h ->
            Row(Modifier.fillMaxWidth().tilt { VideoMeta.setPick(ctx, v, "tmdb:${h.id}"); done() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(46.dp).height(69.dp).background(Color(0xFF1A1A1A))) {
                    if (h.poster != null) AsyncImage(h.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                }
                Column(Modifier.padding(start = 10.dp)) {
                    Text(h.name + (h.year?.let { " ($it)" } ?: ""), color = W, fontSize = 15.sp)
                    Text(h.overview, color = D, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (VideoMeta.pick(ctx, v) != null) Text("forget my pick", color = D, fontSize = 13.sp,
            modifier = Modifier.tilt { VideoMeta.setPick(ctx, v, null); done() }.padding(top = 6.dp))
    }
}

/** "•••" with a small menu (hide, …) */
@Composable
fun MoreMenu(accent: Color, items: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text("•••", color = W, fontSize = 18.sp, modifier = Modifier.tilt { open = true }.padding(horizontal = 12.dp, vertical = 8.dp))
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = lerp(accent, Color.Black, 0.6f)) {
            items.forEach { (l, act) ->
                androidx.compose.material3.DropdownMenuItem(text = { Text(l, color = W, fontSize = 17.sp) }, onClick = { open = false; act() })
            }
        }
    }
}

@Composable
fun FavButton(vm: MusicViewModel, key: String) {
    val on = vm.isFav(key)
    Box(Modifier.size(44.dp).border(2.dp, W, CircleShape).clip(CircleShape).tilt { vm.toggleFav(key) }, contentAlignment = Alignment.Center) {
        Icon(if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (on) "remove favourite" else "favourite",
            tint = if (on) Color(0xFFFF4D6D) else W, modifier = Modifier.size(24.dp))
    }
}

/** "open network stream", like VLC: paste a link and play it; recent links are remembered */
@Composable
fun StreamBox(accent: Color) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(true) }
    var url by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf(Prefs(ctx).streamUrls) }
    fun play(u: String) {
        val x = u.trim(); if (x.isEmpty()) return
        val l = (listOf(x) + recent.filter { it != x }); Prefs(ctx).streamUrls = l; recent = l.take(10)
        VideoActivity.openUrl(ctx, x)
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth().background(lerp(accent, Color.Black, 0.5f)).tilt { open = !open }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Language, null, tint = W)
            Text("open network stream", color = W, fontSize = 18.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(start = 10.dp).weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = W)
        }
        if (open) {
            androidx.compose.material3.OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://…  .m3u8  rtsp://  rtmp://") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                trailingIcon = { Icon(Icons.Rounded.PlayArrow, "play", tint = W, modifier = Modifier.tilt { play(url) }) },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go,
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { play(url) }),
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, cursorColor = W, focusedTextColor = W, unfocusedTextColor = W))
            Text("plays links to video/audio files and live streams (HLS, DASH, RTSP, RTMP, IPTV)", color = D, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            recent.forEach { u ->
                Text(u, color = W, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().tilt { play(u) }.padding(vertical = 7.dp))
            }
        }
    }
}

@Composable
private fun Hero(img: String?, accent: Color, content: @Composable ColumnScope.() -> Unit) {
    val deep = lerp(accent, Color.Black, 0.78f)
    Box(Modifier.fillMaxWidth()) {
        if (img != null) {
            AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.4f), 0.5f to Color.Transparent, 1f to deep)))
        }
        // no picture of its own: the page's tinted poster shows through, with no band or edge
        Column(Modifier.align(Alignment.BottomStart).statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 150.dp), content = content)
    }
}

@Composable
private fun CastRow(cast: List<CastMember>, accent: Color, open: (Screen) -> Unit) {
    if (cast.isEmpty()) return
    SectionLabel("cast", accent, Modifier.padding(top = 14.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(cast) { _, c ->
            Column(Modifier.width(92.dp).tilt { open(Screen.PersonView(c.personId)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(84.dp).clip(CircleShape).background(lerp(accent, Color.Black, 0.4f)), contentAlignment = Alignment.Center) {
                    Text(c.name.take(1), color = W, fontSize = 28.sp, fontWeight = FontWeight.Light)
                    if (c.photo != null) AsyncImage(c.photo, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                }
                Text(c.name, color = W, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(c.role, color = D, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** One movie / video: poster, info, cast, play, rename file. */
@Composable
fun VideoInfoScreen(id: Long, vm: MusicViewModel, accent: Color, open: (Screen) -> Unit, gone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val v = vm.videos.value.firstOrNull { it.id == id } ?: run {
        // hidden (or removed) while this page was open: step back instead of staying blank
        LaunchedEffect(id) { gone() }
        return
    }
    var again by remember { mutableIntStateOf(0) }
    val t by produceState<Title?>(null, id, again) { value = VideoMeta.movieFor(ctx, v) }
    // TMDB marks it adult: hide it everywhere (the page then closes itself)
    LaunchedEffect(t) { if (t?.adult == true) vm.markAdult(v) }
    var searching by remember { mutableStateOf(false) }
    val (_, rename) = rememberRenamer { n -> android.widget.Toast.makeText(ctx, if (n > 0) "renamed" else "name already matches", android.widget.Toast.LENGTH_SHORT).show(); vm.loadVideos() }
    val epScope = rememberCoroutineScope()
    val deep = lerp(accent, Color.Black, 0.78f)
    Box(Modifier.fillMaxSize()) {
    TintPhoto(t?.poster ?: t?.backdrop, accent)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Hero(null, accent) {
                Text((t?.name ?: v.parsed.title).lowercase(), color = W, fontSize = 44.sp, fontWeight = FontWeight.Light, lineHeight = 46.sp)
                Text(listOfNotNull(t?.year?.toString(), t?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, fmtDur(v.duration),
                    t?.genres?.take(3)?.joinToString(", ")).joinToString(" · "), color = W.copy(alpha = 0.8f), fontSize = 14.sp)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("play", color = W, fontSize = 18.sp, modifier = Modifier.background(accent)
                        .tilt { VideoActivity.open(ctx, v, t?.name ?: v.parsed.title) }.padding(horizontal = 26.dp, vertical = 10.dp))
                    FavButton(vm, "v:${v.id}")
                    if (v.parsed.isEpisode) Text("rename file", color = W, fontSize = 16.sp, modifier = Modifier.border(2.dp, W)
                        .tilt {
                            // TV episode: "Show - S01E02 - Episode name" from TMDB (TVmaze if no key)
                            epScope.launch {
                                val show = VideoMeta.show(ctx, v.parsed.title)
                                val e = show?.let { s -> VideoMeta.episodes(ctx, s) }
                                    ?.firstOrNull { it.season == v.parsed.season && it.number == v.parsed.episode }
                                if (show == null || e == null || e.name.isBlank())
                                    android.widget.Toast.makeText(ctx, "couldn't find this episode online", android.widget.Toast.LENGTH_SHORT).show()
                                else rename(listOf(v to safe("${show.name} - S%02dE%02d - ${e.name}".format(e.season, e.number)) + ".${v.ext}"))
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp))
                    else if (t != null) Text("rename file", color = W, fontSize = 16.sp, modifier = Modifier.border(2.dp, W)
                        .tilt { rename(listOf(v to safe("${t!!.name}${t!!.year?.let { " ($it)" } ?: ""}") + ".${v.ext}")) }
                        .padding(horizontal = 16.dp, vertical = 9.dp))
                    val artistsSet = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
                    val isMv = MvPick.version.intValue.let { isMusicVideo(ctx, v, artistsSet) }
                    var tvOpen by remember { mutableStateOf(false) }
                    if (tvOpen) TvDialog(v, vm, accent) { tvOpen = false }
                    MoreMenu(accent, listOf((if (v.parsed.isEpisode) "TV show options" else "this is a TV show") to { tvOpen = true },
                        "this is a movie" to { markMovie(ctx, v); android.widget.Toast.makeText(ctx, "moved to movies", android.widget.Toast.LENGTH_SHORT).show() },
                        "other video (not movie / TV / MTV)" to { markOther(ctx, v); android.widget.Toast.makeText(ctx, "moved to other videos", android.widget.Toast.LENGTH_SHORT).show() },
                        "let the file name decide" to { KindPick.set(ctx, v.id, null); MvPick.clearPick(ctx, v.id); android.widget.Toast.makeText(ctx, "back to automatic", android.widget.Toast.LENGTH_SHORT).show() }, "hide video" to {
                        vm.hideVideo("v:${v.id}"); android.widget.Toast.makeText(ctx, "moved to hidden — find it in videos → hidden", android.widget.Toast.LENGTH_SHORT).show()
                    }, (if (isMv) "not a music video" else "this is a music video (MTV)") to {
                        MvPick.set(ctx, v.id, !isMv)
                        android.widget.Toast.makeText(ctx, if (isMv) "moved out of MTV" else "moved to MTV", android.widget.Toast.LENGTH_SHORT).show()
                    }))
                }
                Text(v.name, color = D, fontSize = 11.sp)
                Text(if (t == null) "search online for this video" else "wrong match? search again", color = accent, fontSize = 15.sp,
                    modifier = Modifier.tilt { searching = !searching }.padding(vertical = 8.dp))
                if (searching) OnlineSearch(v, accent) { searching = false; again++ }
                t?.overview?.takeIf { it.isNotBlank() }?.let { Text(it, color = W.copy(alpha = 0.9f), fontSize = 15.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(top = 10.dp)) }
                if (t == null) Text(if (Prefs(ctx).tmdbKey.isBlank()) "add a TMDB key in settings to find this movie online" else "not found online",
                    color = D, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                CastRow(t?.cast ?: emptyList(), accent, open)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    }
}

/** A TV show: info, cast and episodes in the official order (yours playable, missing ones dimmed). */
@Composable
fun ShowScreen(name: String, vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val mine = remember(vm.videos.value, name, TvPick.version.intValue) { vm.videos.value.filter { it.parsed.isEpisode && it.parsed.title.equals(name, true) } }
    val t by produceState<Title?>(null, name) { value = VideoMeta.show(ctx, name) }
    var eps by remember { mutableStateOf<List<Episode>>(emptyList()) }
    LaunchedEffect(t) { t?.let { eps = VideoMeta.episodes(ctx, it) } }
    var onlyMine by remember { mutableStateOf(true) }
    val (_, rename) = rememberRenamer { n -> android.widget.Toast.makeText(ctx, "renamed $n files", android.widget.Toast.LENGTH_SHORT).show(); vm.loadVideos() }
    val deep = lerp(accent, Color.Black, 0.78f)
    val have = mine.associateBy { (it.parsed.season ?: 1) * 1000 + (it.parsed.episode ?: 0) }
    val list: List<Pair<Episode, Video?>> = if (eps.isEmpty())
        mine.sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode })).map { Episode((it.parsed.season ?: 1), (it.parsed.episode ?: 0), "", "", null, "") to it }
    else eps.map { it to have[it.season * 1000 + it.number] }.filter { !onlyMine || it.second != null }
    Box(Modifier.fillMaxSize()) {
    TintPhoto(t?.poster ?: t?.backdrop, accent)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Hero(null, accent) {
                Text((t?.name ?: name).lowercase(), color = W, fontSize = 44.sp, fontWeight = FontWeight.Light, lineHeight = 46.sp)
                Text(listOfNotNull(t?.year?.toString(), t?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, "${mine.size} episodes on your phone")
                    .joinToString(" · "), color = W.copy(alpha = 0.8f), fontSize = 14.sp)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                t?.overview?.takeIf { it.isNotBlank() }?.let { Text(it, color = W.copy(alpha = 0.9f), fontSize = 15.sp, fontWeight = FontWeight.Light,
                    maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp)) }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FavButton(vm, "show:$name")
                    MoreMenu(accent, listOf("hide show" to {
                        vm.hideVideo("show:${name.lowercase()}"); android.widget.Toast.makeText(ctx, "moved to hidden — find it in videos → hidden", android.widget.Toast.LENGTH_SHORT).show()
                    }))
                }
                CastRow(t?.cast ?: emptyList(), accent, open)
                Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("episodes", accent, Modifier.weight(1f))
                    if (eps.isNotEmpty()) Text(if (onlyMine) "show all" else "only mine", color = W, fontSize = 14.sp, modifier = Modifier.tilt { onlyMine = !onlyMine }.padding(8.dp))
                }
                if (t != null && eps.isNotEmpty()) Text("rename my files to match", color = accent, fontSize = 15.sp, modifier = Modifier.tilt {
                    rename(mine.mapNotNull { v -> eps.firstOrNull { it.season == v.parsed.season && it.number == v.parsed.episode }?.let { e ->
                        v to safe("${t!!.name} - S%02dE%02d - ${e.name}".format(e.season, e.number)) + ".${v.ext}" } })
                }.padding(vertical = 6.dp))
            }
        }
        // each season is a row you swipe left/right through
        list.groupBy { it.first.season }.toSortedMap().forEach { (sn, row) ->
            item(key = "s$sn") {
                Column {
                    Text("season $sn · ${row.count { it.second != null }}/${row.size}", color = W, fontSize = 24.sp, fontWeight = FontWeight.Light,
                        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp))
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(row) { _, (e, v) ->
                            Column(Modifier.width(220.dp).graphicsLayer { alpha = if (v != null) 1f else 0.45f }.tilt(onLongClick = v?.let { vv -> { Peek.video(ctx, vv) { VideoActivity.open(ctx, vv, VideoQueue.label(vv)) } } }) {
                                if (v != null) VideoActivity.open(ctx, v, "${t?.name ?: name} · S${e.season}E${e.number}${if (e.name.isNotBlank()) " · ${e.name}" else ""}")
                            }) {
                                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                                    if (e.still != null) { AsyncImage(e.still, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()); v?.let { WatchBar(it, Modifier.align(Alignment.BottomStart)) } }
                                    else if (v != null) VideoThumb(v, Modifier.matchParentSize()) else Box(Modifier.matchParentSize().background(Color(0xFF1A1A1A)))
                                    Text("E${e.number}", color = W, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart)
                                        .background(if (v != null) accent else Color.Black.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                                Text(e.name.ifBlank { "episode ${e.number}" }, color = W, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                                Text(if (v == null) "not on your phone" else listOf(e.air, fmtDur(v.duration)).filter { it.isNotBlank() }.joinToString(" · "), color = D, fontSize = 11.sp)
                                if (e.overview.isNotBlank()) Text(e.overview, color = D, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    }
}

/** An actor: photo, bio and all their films and TV shows (the ones you have are marked). */
@Composable
fun PersonScreen(id: String, vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val p by produceState<Person?>(null, id) { value = VideoMeta.person(ctx, id) }
    val deep = lerp(accent, Color.Black, 0.78f)
    val mine = remember(vm.videos.value) { vm.videos.value.map { ArtistRepository.norm(it.parsed.title) }.toSet() }
    var bioOpen by remember { mutableStateOf(false) }
    val person = p
    LazyColumn(Modifier.fillMaxSize().background(deep)) {
        item {
            Hero(person?.photo, accent) {
                Text((person?.name ?: "loading…").lowercase(), color = W, fontSize = 44.sp, fontWeight = FontWeight.Light, lineHeight = 46.sp)
                person?.born?.takeIf { it.isNotBlank() }?.let { Text("born $it", color = W.copy(alpha = 0.8f), fontSize = 14.sp) }
            }
        }
        if (person != null) {
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    if (person.bio.isNotBlank()) Text(person.bio, color = W.copy(alpha = 0.9f), fontSize = 15.sp, fontWeight = FontWeight.Light,
                        maxLines = if (bioOpen) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp).tilt { bioOpen = !bioOpen })
                    SectionLabel("films & tv shows · ${person.credits.size}", accent, Modifier.padding(top = 14.dp))
                }
            }
            items(person.credits.chunked(3).size) { r ->
                Row(Modifier.padding(horizontal = 20.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    person.credits.chunked(3)[r].forEach { c ->
                        val have = ArtistRepository.norm(c.title) in mine
                        Column(Modifier.weight(1f).tilt {
                            if (c.tv) open(Screen.Show(vm.videos.value.firstOrNull { ArtistRepository.norm(it.parsed.title) == ArtistRepository.norm(c.title) }?.parsed?.title ?: c.title))
                            else vm.videos.value.firstOrNull { ArtistRepository.norm(it.parsed.title) == ArtistRepository.norm(c.title) }?.let { open(Screen.VideoInfo(it.id)) }
                        }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Color(0xFF1A1A1A))) {
                                if (c.poster != null) AsyncImage(c.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                                if (have) Text("ON PHONE", color = W, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.TopStart).background(accent).padding(horizontal = 4.dp, vertical = 1.dp))
                                if (c.tv) Text("TV", color = W, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                            Text(c.title, color = W, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                            Text(listOfNotNull(c.year?.toString(), c.role.takeIf { it.isNotBlank() }).joinToString(" · "), color = D, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    repeat(3 - person.credits.chunked(3)[r].size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}


/** One "continue watching" entry: what to play, and how to describe it. */
class Resume(val v: Video, val label: String, val sub: String, val at: Long)

/**
 * Last shows and videos you watched, newest first. A show you stopped in the middle resumes that
 * episode; a show whose episode you finished goes on to the next one (next season too).
 */
fun resumeList(ctx: Context, all: List<Video>): List<Resume> {
    val timed = ctx.getSharedPreferences("video_last", Context.MODE_PRIVATE).all.mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to ((v as? Number)?.toLong() ?: 0L) } }.toMap()
    val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
    // videos stopped half way before times were kept still show (after the timed ones)
    val last = pos.all.keys.mapNotNull { it.toLongOrNull() }.associateWith { 0L } + timed
    if (last.isEmpty()) return emptyList()
    val byId = all.associateBy { it.id }
    fun left(v: Video, p: Long) = ((v.duration - p) / 60000).coerceAtLeast(1).let { if (it >= 60) "${it / 60}h ${it % 60}m left" else "$it min left" }
    val out = ArrayList<Resume>(); val seenShows = HashSet<String>()
    for ((id, at) in last.entries.sortedByDescending { it.value }) {
        val v = byId[id] ?: continue
        val p = pos.getLong(id.toString(), 0)
        if (v.parsed.isEpisode) {
            val show = v.parsed.title.lowercase()
            if (!seenShows.add(show)) continue
            val label = v.parsed.title
            if (p > 5000) out += Resume(v, label, "S%02dE%02d · ${left(v, p)}".format(v.parsed.season ?: 0, v.parsed.episode ?: 0), at)
            else VideoQueue.next(v.id)?.let { n -> out += Resume(n, label, "next · S%02dE%02d".format(n.parsed.season ?: 0, n.parsed.episode ?: 0), at) }
        } else if (p > 5000) out += Resume(v, v.parsed.title.ifBlank { v.name }, left(v, p), at)
        if (out.size >= 12) break
    }
    return out
}

/** Row of shows / videos to pick up where you left off. */
@Composable
fun ContinueWatching(vm: MusicViewModel, accent: Color, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val ver = WatchVersion.intValue
    val all = vm.videos.value
    val list = remember(all, ver) { resumeList(ctx, all) }
    if (list.isEmpty()) return
    Column(modifier) {
        SectionLabel("continue watching", accent, Modifier.padding(top = 10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list, key = { it.v.id }) { r ->
                Column(Modifier.width(180.dp).tilt(onLongClick = { Peek.video(ctx, r.v) { VideoActivity.open(ctx, r.v, VideoQueue.label(r.v)) } }) {
                    VideoActivity.open(ctx, r.v, if (r.v.parsed.isEpisode) VideoQueue.label(r.v) else r.label)
                }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                        VideoThumb(r.v, Modifier.matchParentSize())
                        Icon(Icons.Rounded.PlayArrow, null, tint = W, modifier = Modifier.align(Alignment.Center).size(34.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape).padding(4.dp))
                    }
                    Text(r.label, color = W, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    Text(r.sub, color = D, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}


/** Android only lists some video types; with all-files access GroveMedia finds every format VLC plays (rmvb, vob, iso, flv, mxf, ts…). */
@Composable
fun AllFormatsBanner(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(android.os.Environment.isExternalStorageManager()) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = android.os.Environment.isExternalStorageManager()
                if (now && !ok) vm.loadVideos() // just allowed: look again for every format
                ok = now
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (ok) return
    Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().background(androidx.compose.ui.graphics.lerp(accent, Color.Black, 0.55f))
        .clickable { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            android.net.Uri.parse("package:${ctx.packageName}"))) } }.padding(12.dp)) {
        Text("find every video format", color = Color.White, fontSize = 16.sp)
        Text("Android only lists some videos. Tap and allow file access so mkv, avi, rmvb, flv, vob, iso, ts, wmv and every other format show up here.",
            color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
    }
}


/** TV show options for a video (like MTV): mark it as an episode of a show, the whole folder as a show, or not a TV show. */
@Composable
fun TvDialog(v: Video, vm: MusicViewModel, accent: Color, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val folderName = v.folder.trimEnd('/').substringAfterLast('/')
    val guess = TvPick.guessFolder(vm.videos.value.filter { it.folder == v.folder }, v.parsed.title, v.parsed.season ?: 1).firstOrNull { it.first.id == v.id }?.second
    var show by remember { mutableStateOf(if (v.parsed.isEpisode) v.parsed.title else folderName.ifBlank { v.parsed.title }) }
    var season by remember { mutableStateOf((v.parsed.season ?: 1).toString()) }
    var episode by remember { mutableStateOf((v.parsed.episode ?: guess?.third ?: 1).toString()) }
    fun toast(m: String) = android.widget.Toast.makeText(ctx, m, android.widget.Toast.LENGTH_SHORT).show()
    AlertDialog(onDismissRequest = onDone, containerColor = lerp(accent, Color.Black, 0.6f),
        title = { Text("TV show", color = W, fontWeight = FontWeight.Light) },
        text = {
            Column {
                Text(v.name, color = D, fontSize = 12.sp, maxLines = 2)
                val fc = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = W, unfocusedTextColor = W,
                    focusedBorderColor = W, unfocusedBorderColor = D, cursorColor = W, focusedLabelColor = W, unfocusedLabelColor = D)
                androidx.compose.material3.OutlinedTextField(show, { show = it }, label = { Text("show name") }, singleLine = true, colors = fc,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedTextField(season, { season = it.filter(Char::isDigit).take(3) }, label = { Text("season") }, singleLine = true, colors = fc,
                        modifier = Modifier.weight(1f).padding(top = 6.dp))
                    androidx.compose.material3.OutlinedTextField(episode, { episode = it.filter(Char::isDigit).take(4) }, label = { Text("episode") }, singleLine = true, colors = fc,
                        modifier = Modifier.weight(1f).padding(top = 6.dp))
                }
                Spacer(Modifier.height(10.dp))
                val s = season.toIntOrNull() ?: 1; val e = episode.toIntOrNull() ?: 1
                listOf(
                    "search online & combine" to { TvPick.ask.value = v },
                    "save for this video" to {
                        TvPick.setShow(ctx, listOf(v to Triple(show.trim().ifBlank { v.parsed.title }, s, e))); toast("saved as ${show.trim()} · S%02dE%02d".format(s, e))
                    },
                    "whole folder is this show (season $s)" to {
                        val list = TvPick.guessFolder(vm.videos.value.filter { it.folder == v.folder }, show.trim().ifBlank { v.parsed.title }, s)
                        TvPick.setShow(ctx, list); toast("${list.size} videos saved as ${show.trim()}")
                    },
                    "not a TV show" to { TvPick.setNot(ctx, listOf(v)); toast("moved out of TV shows") },
                    "let the file name decide" to { TvPick.clear(ctx, listOf(v)); toast("back to automatic") },
                ).forEach { (l, act) ->
                    Text(l, color = W, fontSize = 19.sp, fontWeight = FontWeight.Light, modifier = Modifier.fillMaxWidth().tilt { act(); onDone() }.padding(vertical = 7.dp))
                }
            }
        }, confirmButton = {})
}


/** Long press → "TV show…": type the show's name; it's searched online and every matching video is put together under it. */
@Composable
fun TvNameDialog(vm: MusicViewModel, accent: Color) {
    val v = TvPick.ask.value ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(v) { mutableStateOf(if (v.parsed.isEpisode) v.parsed.title else v.folder.trimEnd('/').substringAfterLast('/').let { ParsedName.of("$it.x").title }) }
    var busy by remember(v) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) TvPick.ask.value = null }, containerColor = lerp(accent, Color.Black, 0.6f),
        title = { Text("which TV show is this?", color = W, fontWeight = FontWeight.Light) },
        text = {
            Column {
                Text(v.name, color = D, fontSize = 12.sp, maxLines = 2)
                androidx.compose.material3.OutlinedTextField(name, { name = it }, label = { Text("show name") }, singleLine = true,
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = W, unfocusedTextColor = W,
                        focusedBorderColor = W, unfocusedBorderColor = D, cursorColor = W, focusedLabelColor = W, unfocusedLabelColor = D),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("searched online for its proper name; this video, its folder and every video named after the show are put together",
                    color = D, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text(if (busy) "searching…" else "search & combine", color = W, fontSize = 20.sp, fontWeight = FontWeight.Light,
                    modifier = Modifier.padding(top = 12.dp).border(2.dp, W).tilt {
                        if (busy || name.isBlank()) return@tilt
                        busy = true
                        scope.launch {
                            val (show, n) = TvAuto.combine(ctx, v, name, vm.videos.value)
                            busy = false; TvPick.ask.value = null
                            android.widget.Toast.makeText(ctx, "$n video${if (n == 1) "" else "s"} put together as $show", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }.padding(horizontal = 16.dp, vertical = 9.dp))
            }
        }, confirmButton = {})
}


/** your own movie / other-video choice: "movie" always in movies, "other" never */
object KindPick {
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE)
    fun of(ctx: android.content.Context, id: Long): String? = p(ctx).getString("kind_$id", null)
    fun set(ctx: android.content.Context, id: Long, k: String?) { p(ctx).edit().apply { if (k == null) remove("kind_$id") else putString("kind_$id", k) }.apply(); MvPick.version.intValue++ }
}

/** "this is a movie": not a TV episode, not a music video */
fun markMovie(ctx: android.content.Context, v: Video) {
    MvPick.set(ctx, v.id, false)
    TvPick.setNot(ctx, listOf(v))
    KindPick.set(ctx, v.id, "movie")
}

/** "other video": not a movie, TV episode or music video */
fun markOther(ctx: android.content.Context, v: Video) {
    MvPick.set(ctx, v.id, false)
    TvPick.setNot(ctx, listOf(v))
    KindPick.set(ctx, v.id, "other")
}


/** The videos tab's sorting, kept between visits so it doesn't refresh every time you open it. */
object VideoTabCache {
    val found = mutableStateOf<Map<Long, Title>>(emptyMap())
    val checked = mutableStateOf(false)
    val shows = java.util.concurrent.ConcurrentHashMap<String, Title>()
    var sig = -1
    fun saved(ctx: android.content.Context): Set<Long> =
        ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE).getStringSet("movie_ids", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    fun savedSig(ctx: android.content.Context) = ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE).getInt("movie_sig", -2)
    fun save(ctx: android.content.Context, ids: Set<Long>, sig: Int) =
        ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE).edit().putStringSet("movie_ids", ids.mapTo(HashSet()) { it.toString() }).putInt("movie_sig", sig).apply()
}


/** All music videos: search, sort, jump by letter, filter by artist; tap plays, play all / shuffle queue them. */
@Composable
fun MtvScreen(vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val artistsSet = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val all = remember(vm.videos.value, MvPick.version.intValue, TvPick.version.intValue) {
        vm.videos.value.filter { !it.parsed.isEpisode && isMusicVideo(ctx, it, artistsSet) }
    }
    var q by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf("artist") }
    var artistOnly by remember { mutableStateOf<String?>(null) }
    val named = remember(all) { all.map { v -> val (a, t) = mvNames(v); Triple(v, a.ifBlank { "unknown artist" }, t) } }
    val shown = remember(named, q, sort, artistOnly) {
        named.filter { (_, a, t) -> (artistOnly == null || a.equals(artistOnly, true)) && (q.isBlank() || a.contains(q, true) || t.contains(q, true)) }
            .let { l -> when (sort) {
                "newest" -> l.sortedByDescending { it.first.added }
                "song" -> l.sortedBy { it.third.lowercase() }
                else -> l.sortedWith(compareBy({ it.second.lowercase() }, { it.third.lowercase() }))
            } }
    }
    val topArtists = remember(named) { named.groupingBy { it.second }.eachCount().entries.sortedByDescending { it.value }.take(20) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun play(vs: List<Video>, start: Video) {
        VideoQueue.playlist = vs.map { it.id }
        VideoActivity.open(ctx, start, mvNames(start).second)
    }
    // first row of each letter, for the A–Z jump bar
    val letters = remember(shown, sort) {
        if (sort == "newest") emptyMap() else shown.withIndex().groupBy { (_, x) ->
            (if (sort == "song") x.third else x.second).firstOrNull()?.uppercaseChar()?.let { if (it.isLetter()) it else '#' } ?: '#'
        }.mapValues { it.value.first().index }
    }
    Box(Modifier.fillMaxSize().background(lerp(accent, Color.Black, 0.8f))) {
        LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 34.dp, bottom = 16.dp), modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            item {
                Text("mtv", color = W, fontSize = 56.sp, fontWeight = FontWeight.Light)
                Text("${all.size} music videos · ${named.map { it.second }.distinct().size} artists", color = D, fontSize = 13.sp)
                androidx.compose.material3.OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("search song or artist") },
                    shape = androidx.compose.ui.graphics.RectangleShape, modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, cursorColor = W, focusedTextColor = W, unfocusedTextColor = W))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("play all", color = W, fontSize = 16.sp, modifier = Modifier.background(accent).tilt { shown.firstOrNull()?.let { play(shown.map { it.first }, it.first) } }.padding(horizontal = 16.dp, vertical = 8.dp))
                    Text("shuffle", color = W, fontSize = 16.sp, modifier = Modifier.border(2.dp, W).tilt { val s = shown.map { it.first }.shuffled(); s.firstOrNull()?.let { play(s, it) } }.padding(horizontal = 16.dp, vertical = 6.dp))
                }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    listOf("artist" to "by artist", "song" to "by song", "newest" to "newest").forEach { (k, l) ->
                        Text(l, color = if (sort == k) W else D, fontSize = 16.sp, fontWeight = if (sort == k) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.tilt { sort = k })
                    }
                }
                LazyRow(Modifier.padding(top = 10.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(topArtists.size) { i ->
                        val (a, n) = topArtists[i].key to topArtists[i].value
                        val on = artistOnly == a
                        Text("$a · $n", color = W, fontSize = 13.sp, maxLines = 1, modifier = Modifier
                            .background(if (on) accent else Color.White.copy(alpha = 0.08f)).tilt { artistOnly = if (on) null else a }
                            .padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                }
            }
            items(shown.size, key = { shown[it].first.id }) { i ->
                val (v, a, t) = shown[i]
                val head = if (sort == "artist") a else if (sort == "song") t else null
                val prevHead = if (i > 0) (if (sort == "artist") shown[i - 1].second else if (sort == "song") shown[i - 1].third else null) else null
                if (sort == "artist" && (i == 0 || !a.equals(prevHead, true)))
                    Text(a.lowercase(), color = accent, fontSize = 22.sp, fontWeight = FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                Row(Modifier.fillMaxWidth().tilt(onLongClick = { Peek.video(ctx, v) { play(shown.map { it.first }, v) } }) { play(shown.map { it.first }, v) }
                    .padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(112.dp).aspectRatio(16f / 9f)) {
                        VideoThumb(v, Modifier.matchParentSize(), mv = true)
                        Text(fmtDur(v.duration), color = W, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomEnd)
                            .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 3.dp))
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(t, color = W, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (sort != "artist") Text(a, color = D, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (head == null) Unit
            }
        }
        // A–Z jump bar on the right edge: tap or drag
        if (letters.size > 3) {
            val keys = letters.keys.sorted()
            Column(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp).width(24.dp)
                .pointerInput(keys) {
                    fun jump(y: Float) {
                        val i = (y / size.height * keys.size).toInt().coerceIn(0, keys.size - 1)
                        letters[keys[i]]?.let { scope.launch { list.scrollToItem(it + 1) } }
                    }
                    detectVerticalDragGestures(onDragStart = { jump(it.y) }) { c, _ -> jump(c.position.y) }
                }.pointerInput(keys) {
                    detectTapGestures { o -> val i = (o.y / size.height * keys.size).toInt().coerceIn(0, keys.size - 1); letters[keys[i]]?.let { scope.launch { list.scrollToItem(it + 1) } } }
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                keys.forEach { Text(it.toString(), color = W.copy(alpha = 0.8f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}
