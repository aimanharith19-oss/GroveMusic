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
private val D get() = BW.dim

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
    Box(modifier.fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.5f))) {
        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(Color.White))
    }
}

/**
 * A picture for a video with no poster: a frame from somewhere in the middle (not the usual black
 * first frame), picked the same way each time and saved. Music videos first try their official artwork online.
 */
object Thumbs {
    private fun file(ctx: Context, v: Video) = java.io.File(java.io.File(ctx.cacheDir, "vthumbs").ensureDir(), "${v.id}_${v.size}.jpg")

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
    Box(modifier.background(BW.fill), contentAlignment = Alignment.Center) {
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
        android.widget.Toast.makeText(ctx, "Renaming ${list.size} files…", android.widget.Toast.LENGTH_SHORT).show()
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
    GroveFolders.kindOf(v)?.let { return it == "mtv" }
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

fun fmtDur(ms: Long): String { val m = ms / 60000; return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" }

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
            if (p > 5000) out += Resume(v, label, "S%02dE%02d · %s".format(v.parsed.season ?: 0, v.parsed.episode ?: 0, left(v, p)), at)
            else VideoQueue.nextEpisode(v)?.let { n -> out += Resume(n, label, "next · S%02dE%02d".format(n.parsed.season ?: 0, n.parsed.episode ?: 0), at) }
        } else if (p > 5000) out += Resume(v, v.parsed.title.ifBlank { v.name }, left(v, p), at)
        if (out.size >= 12) break
    }
    return out
}

/** your own movie / other-video choice: "movie" always in movies, "other" never */
object KindPick {
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE)
    fun of(ctx: android.content.Context, id: Long): String? = p(ctx).getString("kind_$id", null)
    fun set(ctx: android.content.Context, id: Long, k: String?) { p(ctx).edit().apply { if (k == null) remove("kind_$id") else putString("kind_$id", k) }.apply(); MvPick.version.intValue++ }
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


