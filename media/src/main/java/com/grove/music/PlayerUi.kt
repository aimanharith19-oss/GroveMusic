package com.grove.music

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawWithContent
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private fun fmt(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** One fixed-size request for the big player cover: decoded once, kept in memory, shared with the preload. */
fun coverRequest(ctx: android.content.Context, uri: Uri) = coil.request.ImageRequest.Builder(ctx)
    .data(uri).size(1080, 1080).memoryCacheKey("cover:$uri").placeholderMemoryCacheKey("cover:$uri")
    .crossfade(false).allowHardware(true).build()

/** a cover filling the top of the player */
@Composable
fun Cover(model: Any?, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().background(BW.fill), contentAlignment = Alignment.Center) {
    Icon(Icons.Rounded.MusicNote, null, tint = BW.dim, modifier = Modifier.size(110.dp))
    if (model != null) coil.compose.AsyncImage(model, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
}

/** Now playing: cover (or lyrics), name, seek bar, buttons. Swipe the cover sideways to change song, down to close. */
@Composable
fun NowPlayingScreen(vm: MusicViewModel, conn: PlayerConnection, prefs: Prefs, open: (Screen) -> Unit) {
    val keep = LocalView.current
    DisposableEffect(Unit) { keep.keepScreenOn = true; onDispose { keep.keepScreenOn = false } }
    val ctx = LocalContext.current
    val back = LocalBack.current
    val item = conn.current.value
    if (item == null) { SubPage("") { Empty("Nothing is playing") }; return }
    val md = item.mediaMetadata
    val song = vm.song(item.mediaId)
    val artist = (song?.artist ?: md.artist ?: "unknown artist").toString()
    val album = (md.albumTitle ?: "").toString()

    // position lives in state objects that only the seek bar, clock and lyrics read, so the rest isn't redrawn every tick
    val posS = remember { mutableLongStateOf(0L) }
    val durS = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { posS.longValue = conn.position(); durS.longValue = conn.duration(); delay(100) } }

    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var lyrics by remember(item.mediaId) { mutableStateOf<Lyrics?>(null) }
    var lyricsLoading by remember(item.mediaId) { mutableStateOf(true) }
    LaunchedEffect(item.mediaId, reload) {
        lyricsLoading = true; lyrics = LyricsRepository.load(ctx, trackKey(item, song, conn.duration())); lyricsLoading = false }
    val pickLrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure { android.util.Log.w("Mosaic", "lyrics file permission", it) }
            prefs.setLyricsFor(item.mediaId, uri.toString()); reload++
        }
    }
    // A–B loop
    var loopOpen by remember { mutableStateOf(false) }
    var la by remember(item.mediaId) { mutableStateOf<Long?>(null) }
    var lb by remember(item.mediaId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(la, lb) { val x = la; val y = lb; if (x != null && y != null) while (true) { if (posS.longValue >= y) conn.seekTo(x); delay(60) } }

    var dir by remember { mutableIntStateOf(1) }
    LaunchedEffect(item.mediaId) { delay(700); dir = 1 } // the next song by itself always slides forward
    val goNext by rememberUpdatedState({ dir = 1; conn.next() })
    val goPrev by rememberUpdatedState({ dir = -1; conn.prev() })
    val drag = remember { Animatable(0f) }
    LaunchedEffect(item.mediaId) { drag.snapTo(0f) }
    val scope = rememberCoroutineScope()
    val curId by rememberUpdatedState(item.mediaId)
    val swipeMini = remember { prefs.swipeMini }
    // the next covers are decoded ahead of time, so the new cover is there the moment the song changes
    val ahead = conn.queue.value.take(2).mapNotNull { it.second.mediaMetadata.artworkUri }
    LaunchedEffect(item.mediaId, ahead) { ahead.forEach { ctx.imageLoader.enqueue(coverRequest(ctx, it)) } }
    val artists = remember(artist) { ArtistRepository.split(artist) }

    val color by rememberPageColor(md.artworkUri)
    var plays by remember(item.mediaId) { mutableIntStateOf(0) }
    LaunchedEffect(song?.id) { val s = song?.id; if (s != null) plays = withContext(Dispatchers.IO) { StatsLog.read(ctx).count { it.id == s && it.ms >= 30_000 } } }
    val album1 = song?.let { s -> vm.songs.value.filter { it.albumId == s.albumId }.takeIf { it.size > 1 } }
    val openAlbum: (() -> Unit)? = if (song != null && album1 != null) ({ open(Screen.Detail(song.album, song.artist, album1.sortedWith(compareBy({ it.track }, { it.title })))) }) else null

    PlayerPage(color, md.artworkUri, conn.isPlaying.value, showLyrics, back, swipeMini, picture = {
        AnimatedContent(item.mediaId to md.artworkUri, contentKey = { it.first }, transitionSpec = {
            (slideInHorizontally(tween(260)) { it * dir } + fadeIn(tween(160))) togetherWith (slideOutHorizontally(tween(220)) { -it * dir } + fadeOut(tween(200)))
        }, label = "cover") { (id, uri) -> Cover(uri?.let { coverRequest(ctx, it) }, Modifier.graphicsLayer { translationX = if (id == curId) drag.value else 0f }) }
    }, top = {
        TwoWay(Icons.Rounded.MusicNote, "Cover", Icons.Rounded.Lyrics, "Lyrics", showLyrics) { showLyrics = it }
        IconBtn(Icons.Rounded.MoreVert, "More") {
            Menu.show(null, buildList {
                if (song != null) add(Triple(Icons.Rounded.Radio, "Start radio from this song") { conn.startRadio(Radio.build(song, vm.songs.value)); toast(ctx, "Radio from ${song.title}") })
                artists.forEach { a -> add(Triple(Icons.Rounded.Person, "Go to $a") { open(Screen.Artist(a)) }) }
                if (openAlbum != null) add(Triple(Icons.Rounded.Album, "Go to album", openAlbum))
                add(Triple(Icons.Rounded.Repeat, "Repeat a part (A–B)") { loopOpen = true })
                add(Triple(Icons.Rounded.Lyrics, "Use my own .lrc lyrics file") { pickLrc.launch(arrayOf("*/*")) })
                if (song != null) add(Triple(Icons.Rounded.Edit, "Edit info and picture") { vm.editTags?.invoke(song.id) })
            })
        }
    }, middle = {
        if (showLyrics) LyricsView(lyrics, lyricsLoading, { posS.longValue }, conn::seekTo, { pickLrc.launch(arrayOf("*/*")) }, Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { showLyrics = true } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragEnd = {
                    val v = drag.value
                    scope.launch {
                        if (abs(v) > size.width * 0.22f) { val was = curId; if (v < 0) goNext() else goPrev(); delay(900); if (curId == was) drag.animateTo(0f, tween(220)) }
                        else drag.animateTo(0f, tween(220))
                    }
                }, onDragCancel = { scope.launch { drag.animateTo(0f, tween(220)) } }) { ch, d -> ch.consume(); scope.launch { drag.snapTo(drag.value + d) } }
            })
    }, controls = {
        BigTitle(md.title?.toString().orEmpty(), openAlbum)
        T(artist, Modifier.tap { open(Screen.Artist(artists.firstOrNull() ?: artist)) }.padding(top = 2.dp, bottom = 4.dp), 16, BW.fg.copy(alpha = 0.7f))
        LiveLyric(if (showLyrics) null else lyrics, { posS.longValue }) { showLyrics = true }
        Pills(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
            if (song != null) {
                PillBtn(Icons.Rounded.PlayArrow, "Times played", "$plays")
                val liked = vm.playlists.lists.value.let { l -> song.id in (l.firstOrNull { it.id == PlaylistStore.LIKED }?.ids ?: emptyList()) }
                PillBtn(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Unlike" else "Like", if (liked) "Liked" else "Like") { vm.playlists.toggleLike(song.id) }
            }
            PillBtn(Icons.Rounded.Lyrics, "Lyrics", "Lyrics") { showLyrics = !showLyrics }
            if (song != null) PillBtn(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist") { AddTo.target.value = listOf(song.id) }
        }
        SeekBar(posS, durS, off = BW.fg.copy(alpha = 0.25f), onSeek = conn::seekTo)
        TimeRow(posS, durS, listOf(song?.format ?: md.extras?.getString("fmt").orEmpty(), cap(AudioOut.status.value)).filter { it.isNotBlank() }.joinToString(" · "))
        if (loopOpen) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn(la?.let { "From ${fmt(it)}" } ?: "Start here", main = la != null) { la = posS.longValue; lb = null }
            Btn(lb?.let { "To ${fmt(it)}" } ?: "End here", main = lb != null) { val x = la; if (x == null) toast(ctx, "Set the start first") else if (posS.longValue > x + 500) lb = posS.longValue }
            Spacer(Modifier.weight(1f))
            IconBtn(Icons.Rounded.Close, "Stop repeating") { la = null; lb = null; loopOpen = false }
        }
        BigControls(conn.isPlaying.value, conn::playPause, goPrev, goNext,
            { IconBtn(Icons.Rounded.Shuffle, "Shuffle", tint = if (conn.shuffle.value) BW.fg else BW.fg.copy(alpha = 0.5f), size = 26) { conn.toggleShuffle() } },
            { IconBtn(if (conn.repeatMode.intValue == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat", size = 26,
                tint = if (conn.repeatMode.intValue != Player.REPEAT_MODE_OFF) BW.fg else BW.fg.copy(alpha = 0.5f)) { conn.cycleRepeat() } })
        val n = conn.upNext.value.firstOrNull()?.mediaMetadata
        NextUp(n?.title?.toString(), n?.artist?.toString(), n?.artworkUri) { showQueue = true }
    })
    Sheet(showQueue, { showQueue = false }) { Queue(conn) }
}

/** Up next: tap to play, slide sideways to remove, drag the handle to move. */
@Composable
private fun ColumnScope.Queue(conn: PlayerConnection) {
    val q = conn.queue.value
    // in shuffle the order is the shuffle's own, so songs can only be moved without it
    val canMove = !conn.shuffle.value
    T("Up next", size = 20, bold = true)
    Sub(if (q.isEmpty()) "Nothing after this song" else "${q.size} songs. Slide sideways to remove" + if (canMove) ", drag the handle to move." else ". Turn shuffle off to move songs.", Modifier.padding(bottom = 6.dp), max = 2)
    var from by remember { mutableStateOf<Int?>(null) }
    var to by remember { mutableIntStateOf(0) }
    var dy by remember { mutableFloatStateOf(0f) }
    var rowH by remember { mutableFloatStateOf(1f) }
    LazyColumn(Modifier.weight(1f, false)) {
        itemsIndexed(q, key = { pos, it -> "${it.second.mediaId}#${it.first}#$pos" }) { pos, (index, item) ->
            val f = from
            val shift = when { f == null -> 0f; pos == f -> dy; f < to && pos in (f + 1)..to -> -rowH; f > to && pos in to until f -> rowH; else -> 0f }
            val md = item.mediaMetadata
            SwipeToRemove((if (f == null) Modifier.animateItem() else Modifier).onSizeChanged { rowH = it.height.toFloat() }.zIndex(if (pos == f) 1f else 0f).graphicsLayer { translationY = shift }, { conn.removeAt(index) }) {
                Item(md.title?.toString().orEmpty(), md.artist?.toString(), Modifier.background(if (pos == f) BW.fill else Color.Transparent), lead = { Pic(md.artworkUri, Modifier.size(44.dp)) }, tail = {
                    if (canMove) Icon(Icons.Rounded.DragHandle, "Move", tint = BW.dim, modifier = Modifier.size(44.dp).pointerInput(pos, q.size) {
                        detectDragGestures(onDragStart = { from = pos; to = pos; dy = 0f }, onDragEnd = {
                            val a = from; if (a != null && to != a) conn.move(q[a].first, q[to].first); from = null; dy = 0f
                        }, onDragCancel = { from = null; dy = 0f }) { ch, d -> ch.consume(); dy += d.y; to = (pos + kotlin.math.round(dy / rowH).toInt()).coerceIn(0, q.size - 1) }
                    }.padding(10.dp))
                }) { conn.playAt(index) }
            }
        }
    }
}

/** words that shine: [glow] 0…1, [seen] how visible the words are */
@Composable
private fun GlowText(text: String, glow: Float, size: Int, modifier: Modifier = Modifier, seen: Float = 1f, max: Int = 1) =
    androidx.compose.material3.Text(text, modifier, color = BW.fg.copy(alpha = seen), fontSize = size.sp, lineHeight = (size * 1.35f).sp, fontWeight = FontWeight.Bold, maxLines = max, overflow = TextOverflow.Ellipsis,
        style = androidx.compose.ui.text.TextStyle(shadow = if (glow > 0.02f) androidx.compose.ui.graphics.Shadow(BW.fg.copy(alpha = (if (BW.light) 0.35f else 0.85f) * glow), Offset.Zero, 12f + 26f * glow) else null))

/** The line being sung right now; tap for all the lyrics. */
@Composable
fun LiveLyric(lyrics: Lyrics?, pos: () -> Long, onOpen: () -> Unit) {
    if (lyrics == null || !lyrics.synced || lyrics.lines.isEmpty()) return
    val cur by remember(lyrics) { derivedStateOf { lyrics.lines.indexOfLast { it.time <= pos() + 150 } } }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).tap(onOpen), verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(cur, Modifier.weight(1f), transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(350)) }, label = "live") { i ->
            GlowText(lyrics.lines.getOrNull(i)?.text?.takeIf { it.isNotBlank() } ?: "♪", 1f, 17, Modifier.fillMaxWidth(), max = 1)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = BW.fg, modifier = Modifier.size(24.dp))
    }
}

@Composable
fun TimeRow(posS: State<Long>, durS: State<Long>, middle: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val c = BW.fg.copy(alpha = 0.7f)
        T(fmt(posS.value), size = 12, color = c)
        T(middle, Modifier.weight(1f).padding(horizontal = 8.dp).wrapContentWidth(Alignment.CenterHorizontally), 11, c)
        T(fmt(durS.value), size = 12, color = c)
    }
}

@Composable
fun LyricsView(lyrics: Lyrics?, loading: Boolean, pos: () -> Long, onSeek: (Long) -> Unit, onPick: () -> Unit, modifier: Modifier) {
    Box(modifier) {
        if (loading) { Empty("Searching for lyrics…"); return@Box }
        if (lyrics == null) { Empty("No lyrics found. You can add a .lrc file, choose a lyrics folder, or turn on online lyrics in Settings.", "Choose a .lrc file", onPick); return@Box }
        val state = rememberLazyListState()
        val cur by remember(lyrics) { derivedStateOf { if (lyrics.synced) lyrics.lines.indexOfLast { it.time <= pos() + 150 } else -1 } }
        // the sung line stays a third down the page and shines; the lines before and after fade away the further they are
        LaunchedEffect(cur) { if (cur >= 0) state.animateScrollToItem(cur, -(state.layoutInfo.viewportSize.height * 0.32f).toInt()) }
        LazyColumn(state = state, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp), modifier = Modifier.fillMaxSize()
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Transparent, 0.12f to Color.Black, 0.8f to Color.Black, 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            }) {
            itemsIndexed(lyrics.lines) { i, l ->
                if (!lyrics.synced) { T(l.text.ifBlank { "♪" }, Modifier.fillMaxWidth().padding(vertical = 7.dp), 21, max = 6); return@itemsIndexed }
                val far = if (cur < 0) i + 1 else abs(i - cur)
                val on by animateFloatAsState(if (far == 0) 1f else 0f, tween(if (far == 0) 350 else 700), label = "glow")
                val seen by animateFloatAsState(when (far) { 0 -> 1f; 1 -> 0.5f; 2 -> 0.36f; 3 -> 0.27f; else -> 0.2f }, tween(600), label = "fade")
                GlowText(l.text.ifBlank { "♪" }, on, 24, Modifier.tap { onSeek(l.time) }.fillMaxWidth().padding(vertical = 9.dp)
                    .graphicsLayer { val z = 0.94f + 0.06f * on; scaleX = z; scaleY = z; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }, seen, 6)
            }
            item { Sub("Lyrics: ${lyrics.source}${if (!lyrics.synced) ", not synced" else ""}", Modifier.padding(top = 16.dp, bottom = 40.dp)) }
        }
    }
}

/** seek bar for music and video; tap or drag. [onDrag] reports where the finger is (null when lifted) */
@Composable
fun SeekBar(posS: State<Long>, durS: State<Long>, on: Color = BW.fg, off: Color = BW.line, onDrag: ((Long?, Float) -> Unit)? = null, onSeek: (Long) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val seek by rememberUpdatedState(onSeek)
    val dragCb by rememberUpdatedState(onDrag)
    val d by durS
    Canvas(Modifier.fillMaxWidth().height(32.dp).pointerInput(Unit) { detectTapGestures { o -> if (d > 0) seek((o.x / size.width * d).toLong()) } }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(onDragEnd = { drag?.let { if (d > 0) seek((it * d).toLong()) }; drag = null; dragCb?.invoke(null, 0f) },
                onDragCancel = { drag = null; dragCb?.invoke(null, 0f) }) { ch, _ ->
                ch.consume(); val f = (ch.position.x / size.width).coerceIn(0f, 1f); drag = f; if (d > 0) dragCb?.invoke((f * d).toLong(), f) }
        }) {
        val dur = durS.value
        val f = drag ?: if (dur > 0) (posS.value.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val h = 4.dp.toPx(); val y = size.height / 2; val r = CornerRadius(h, h)
        drawRoundRect(off, Offset(0f, y - h / 2), Size(size.width, h), r)
        drawRoundRect(on, Offset(0f, y - h / 2), Size(size.width * f, h), r)
        drawCircle(on, (if (drag != null) 9.dp else 6.dp).toPx(), Offset((size.width * f).coerceIn(6.dp.toPx(), size.width - 6.dp.toPx()), y))
    }
}
