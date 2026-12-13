package com.grove.music

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* Offline YouTube: a "for you" feed of your own videos, YouTube-style liked videos and the "up next" list under the player. */

private val W = Color.White
private val D = Color.White.copy(alpha = 0.6f)

/** favourites changed in the player (another screen): the videos tab reloads them */
object VideoFavBus { val tick = mutableIntStateOf(0) }

fun toggleVideoFav(ctx: Context, key: String): Boolean {
    val p = Prefs(ctx); val l = p.videoFavs
    val on = key !in l
    p.videoFavs = if (on) listOf(key) + l else l - key
    VideoFavBus.tick.intValue++
    return on
}

object VideoKinds {
    /** "tv", "mtv", "movie" or "other" */
    fun of(ctx: Context, v: Video, artists: Set<String>, movies: Set<Long>): String = when {
        KindPick.of(ctx, v.id) == "other" -> "other"
        KindPick.of(ctx, v.id) == "movie" -> "movie"
        v.parsed.isEpisode -> "tv"
        isMusicVideo(ctx, v, artists) -> "mtv"
        v.id in movies -> "movie"
        else -> "other"
    }
    fun label(k: String) = when (k) { "tv" -> "TV show"; "mtv" -> "MTV"; "movie" -> "movie"; else -> "video" }
    fun color(k: String) = when (k) { "tv" -> Color(0xFF2F7BDF); "mtv" -> Color(0xFFE8503A); "movie" -> Color(0xFFF5B400); else -> Color(0xFF22B46E) }
    fun movieIds(ctx: Context): Set<Long> = VideoTabCache.found.value.keys.ifEmpty { VideoTabCache.saved(ctx) }
}

/** title / channel line for a card, like YouTube */
fun videoLines(v: Video, kind: String): Pair<String, String> = when (kind) {
    "mtv" -> mvNames(v).let { (a, s) -> s to a.ifBlank { "music video" } }
    "tv" -> "${v.parsed.title} · S%02dE%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0) to v.parsed.title
    "movie" -> (v.parsed.title.ifBlank { v.name.substringBeforeLast('.') } + (v.parsed.year?.let { " ($it)" } ?: "")) to "movie"
    else -> v.name.substringBeforeLast('.') to v.folder.substringAfterLast('/')
}

fun videoAgo(ms: Long): String {
    if (ms <= 0) return ""
    val d = (System.currentTimeMillis() - ms) / 86_400_000L
    return when { d < 1 -> "today"; d < 2 -> "yesterday"; d < 30 -> "$d days ago"; d < 365 -> "${d / 30} months ago"; else -> "${d / 365} years ago" }
}

/** random mix of everything; half-watched videos come up more; one episode per TV show (the next unwatched one) */
fun forYouMix(ctx: Context, all: List<Video>, seed: Long): List<Video> {
    val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
    val watched = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getStringSet("watched_eps", emptySet()) ?: emptySet()
    val (eps, rest) = all.partition { it.parsed.isEpisode }
    val rnd = java.util.Random(seed)
    // TV shows: the next unwatched episode plus a few random ones from anywhere in the show (new picks each shuffle)
    val shows = eps.groupBy { it.parsed.title.lowercase() }.values.flatMap { l ->
        val sorted = l.sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode }))
        val next = sorted.firstOrNull { it.id.toString() !in watched } ?: sorted.first()
        val n = (l.size * 0.25).toInt().coerceIn(2, 6)
        (listOf(next) + l.shuffled(rnd).take(n)).distinctBy { it.id }
    }
    // random score; started-but-not-finished videos get a head start
    return (rest + shows).map { v -> v to rnd.nextDouble() + if (pos.getLong(v.id.toString(), 0) > 5000) 0.6 else 0.0 }
        .sortedByDescending { it.second }.map { it.first }
}

/** what plays after [cur] and fills the list under the player */
fun upNextFor(ctx: Context, cur: Video): List<Video> {
    val all = VideoQueue.all.filter { it.id != cur.id }
    val movies = VideoKinds.movieIds(ctx)
    val kind = VideoKinds.of(ctx, cur, emptySet(), movies)
    val rnd = java.util.Random(cur.id * 31 + System.currentTimeMillis() / 3_600_000L)
    val same = all.filter { VideoKinds.of(ctx, it, emptySet(), movies) == kind && !it.parsed.isEpisode }.shuffled(rnd)
    val first = when (kind) {
        "mtv" -> { val a = mvNames(cur).first.lowercase(); same.filter { a.isNotBlank() && mvNames(it).first.lowercase() == a } }
        "other" -> same.filter { it.folder == cur.folder }
        else -> emptyList()
    }
    val others = forYouMix(ctx, all, rnd.nextLong())
    return (first + same + others).distinctBy { it.id }.take(30)
}

/** the round picture by a video: the singer's photo for MTV, the poster for movies and TV shows, otherwise a letter */
@Composable
fun VideoAvatar(v: Video, kind: String, text: String, size: Int = 34) {
    val ctx = LocalContext.current
    val pic = rememberVideoPic(v, kind)
    Box(Modifier.size(size.dp).clip(CircleShape).background(VideoKinds.color(kind)), contentAlignment = Alignment.Center) {
        Text(text.trim().take(1).uppercase().ifBlank { "•" }, color = W, fontSize = (size * 0.45f).sp, fontWeight = FontWeight.SemiBold)
        if (pic != null) coil.compose.AsyncImage(pic, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/** the video's own picture from its info: singer's photo (MTV), poster (movie / TV show); null when there is none */
@Composable
fun rememberVideoPic(v: Video, kind: String): String? {
    val ctx = LocalContext.current
    val pic by produceState<String?>(avatarCache[v.id], v.id, kind) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (kind) {
                    "mtv" -> mvNames(v).first.takeIf { it.isNotBlank() }?.let { ArtistRepository.cached(ctx, ArtistRepository.primary(it))?.image }
                    "movie" -> VideoTabCache.found.value[v.id]?.poster ?: VideoMeta.movieFor(ctx, v)?.poster
                    "tv" -> VideoTabCache.shows[v.parsed.title]?.poster ?: VideoMeta.show(ctx, v.parsed.title)?.poster
                    else -> null
                }
            }.getOrNull()
        }?.also { avatarCache[v.id] = it }
    }
    return pic
}

/** square picture for lists (stats): the info picture when there is one, otherwise a frame from the video */
@Composable
fun VideoPoster(v: Video, modifier: Modifier) {
    val ctx = LocalContext.current
    val kind = remember(v.id) { VideoKinds.of(ctx, v, emptySet(), VideoKinds.movieIds(ctx)) }
    val pic = rememberVideoPic(v, kind)
    Box(modifier.background(Color.Black)) {
        VideoThumb(v, Modifier.matchParentSize(), mv = kind == "mtv")
        if (pic != null) coil.compose.AsyncImage(pic, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}
private val avatarCache = java.util.concurrent.ConcurrentHashMap<Long, String>()

/** big YouTube card: picture, then avatar + title + channel · type · when added */
@Composable
fun YtCard(v: Video, kind: String, onLong: () -> Unit, onClick: () -> Unit) {
    val (t, ch) = videoLines(v, kind)
    Column(Modifier.fillMaxWidth().tilt(onLong, onClick).padding(bottom = 10.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            VideoThumb(v, Modifier.matchParentSize(), mv = kind == "mtv")
            Text(fmtTime(v.duration), color = W, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                .background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 4.dp, vertical = 1.dp))
            WatchBar(v, Modifier.align(Alignment.BottomStart))
        }
        Row(Modifier.padding(top = 7.dp, start = 2.dp, end = 2.dp)) {
            VideoAvatar(v, kind, ch)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(t.lowercase(), color = W, fontSize = 17.sp, fontWeight = FontWeight.Light, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(ch, VideoKinds.label(kind), videoAgo(v.added * 1000)).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    color = D, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

fun fmtTime(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** "for you": the whole collection as a random YouTube-style feed */
@Composable
fun ForYouFeed(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    LaunchedEffect(Unit) { if (videos.isEmpty()) vm.loadVideos() }
    var seed by rememberSaveable { mutableLongStateOf(System.nanoTime()) }
    var chip by rememberSaveable { mutableStateOf("all") }
    val artists = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val ver = MvPick.version.intValue + TvPick.version.intValue
    val movies = remember(videos, ver) { VideoKinds.movieIds(ctx) }
    val kinds = remember(videos, artists, ver) { videos.associate { it.id to VideoKinds.of(ctx, it, artists, movies) } }
    val mix = remember(videos, seed) { forYouMix(ctx, videos, seed) }
    val shown = remember(mix, chip, kinds) { if (chip == "all") mix else mix.filter { kinds[it.id] == chip } }
    val list = rememberLazyListState()
    LaunchedEffect(seed, chip) { list.scrollToItem(0) }
    LazyColumn(state = list, contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 16.dp)) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                item {
                    Box(Modifier.background(W.copy(alpha = 0.1f)).tilt { seed = System.nanoTime() }
                        .padding(horizontal = 10.dp, vertical = 7.dp)) { Icon(Icons.Rounded.Shuffle, "shuffle", tint = W, modifier = Modifier.size(18.dp)) }
                }
                items(listOf("all" to "all", "mtv" to "mtv", "movie" to "movies", "tv" to "tv shows", "other" to "other")) { (k, l) ->
                    val on = chip == k
                    Text(l, color = if (on) W else D, fontSize = 15.sp, fontWeight = FontWeight.Light,
                        modifier = Modifier.background(if (on) accent else W.copy(alpha = 0.06f))
                            .tilt { chip = k }.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
        }
        if (shown.isEmpty()) item { Text(if (videos.isEmpty()) "no videos found on your phone" else "nothing here yet", color = D, fontSize = 15.sp, modifier = Modifier.padding(8.dp)) }
        items(shown, key = { it.id }) { v ->
            val k = kinds[v.id] ?: "other"
            YtCard(v, k, onLong = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } }) {
                VideoQueue.playlist = emptyList(); VideoActivity.open(ctx, v, VideoQueue.label(v))
            }
        }
    }
}

/** favourites like YouTube's "liked videos": header with play all / shuffle, then a list */
@Composable
fun LikedVideos(vm: MusicViewModel, accent: Color, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    LaunchedEffect(VideoFavBus.tick.intValue) { vm.videoFavs.value = Prefs(ctx).videoFavs }
    val favs = vm.videoFavs.value.mapNotNull { k ->
        if (k.startsWith("v:")) videos.firstOrNull { it.id.toString() == k.drop(2) }?.let { k to it }
        else videos.firstOrNull { it.parsed.isEpisode && it.parsed.title.equals(k.drop(5), true) }?.let { k to it }
    }
    if (favs.isEmpty()) { Text("tap the heart on a video (under the player) to add it here", color = D, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    val movies = remember(videos) { VideoKinds.movieIds(ctx) }
    fun playAll(shuffle: Boolean) {
        val l = favs.filter { it.first.startsWith("v:") }.map { it.second }.let { if (shuffle) it.shuffled() else it }
        if (l.isEmpty()) return
        VideoQueue.playlist = l.map { it.id }
        VideoActivity.open(ctx, l[0], VideoQueue.label(l[0]))
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        item {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                VideoThumb(favs[0].second, Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)))
                Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                    Text("liked videos", color = W, fontSize = 34.sp, fontWeight = FontWeight.Light)
                    Text("${favs.size} videos", color = D, fontSize = 13.sp)
                }
            }
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(false to "play all", true to "shuffle").forEach { (sh, l) ->
                    Row(Modifier.weight(1f).background(if (sh) W.copy(alpha = 0.14f) else accent).tilt { playAll(sh) }
                        .padding(vertical = 9.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (sh) Icons.Rounded.Shuffle else Icons.Rounded.PlayArrow, null, tint = W, modifier = Modifier.size(20.dp))
                        Text(l, color = W, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        items(favs, key = { it.first }) { (k, v) ->
            val show = k.startsWith("show:")
            val kind = if (show) "tv" else VideoKinds.of(ctx, v, emptySet(), movies)
            val (t, ch) = if (show) v.parsed.title to "TV show" else videoLines(v, kind)
            Row(Modifier.fillMaxWidth().tilt(onLongClick = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } }) {
                if (show) open(Screen.Show(v.parsed.title)) else { VideoQueue.playlist = emptyList(); VideoActivity.open(ctx, v, VideoQueue.label(v)) }
            }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(150.dp).aspectRatio(16f / 9f)) {
                    VideoThumb(v, Modifier.matchParentSize(), mv = kind == "mtv")
                    if (!show) Text(fmtTime(v.duration), color = W, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 3.dp))
                    WatchBar(v, Modifier.align(Alignment.BottomStart))
                }
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(t.lowercase(), color = W, fontSize = 15.sp, fontWeight = FontWeight.Light, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("$ch · ${VideoKinds.label(kind)}", color = D, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Rounded.Favorite, "unlike", tint = Color(0xFFFF4D6D), modifier = Modifier.size(22.dp).tilt { toggleVideoFav(ctx, k) })
            }
        }
    }
}


/** "others" tab: videos that aren't a movie, TV show or music video */
@Composable
fun OtherVideos(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    val artists = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val ver = MvPick.version.intValue + TvPick.version.intValue
    val movies = remember(videos, ver) { VideoKinds.movieIds(ctx) }
    val list = remember(videos, artists, ver) { videos.filter { VideoKinds.of(ctx, it, artists, movies) == "other" }.sortedByDescending { it.added } }
    if (list.isEmpty()) { Text("no other videos — everything is sorted into movies, TV shows or MTV", color = D, fontSize = 15.sp, modifier = Modifier.padding(20.dp)); return }
    LazyColumn(contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 16.dp)) {
        items(list, key = { it.id }) { v ->
            YtCard(v, "other", onLong = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } }) {
                VideoQueue.playlist = emptyList(); VideoActivity.open(ctx, v, VideoQueue.label(v))
            }
        }
    }
}
