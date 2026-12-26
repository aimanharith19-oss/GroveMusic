package com.grove.music

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The playing video's moving picture, inside whichever screen of Mosaic is in front. */
@Composable
fun MiniPicture(modifier: Modifier = Modifier, floating: Boolean = false) {
    Box(modifier.background(Color.Black).onGloballyPositioned { if (!floating) VideoNow.slot = it.boundsInWindow() }) {
        VideoNow.cover.value?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        // while the full player is still on its way down, the picture is there
        if (VideoNow.audio.value) LivePicture()
    }
}

@Composable
private fun LivePicture() {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val view = remember { arrayOfNulls<VideoActivity.PictureBox>(1) }
    AndroidView({ c -> VideoActivity.PictureBox(c, false).also { view[0] = it } }, Modifier.fillMaxSize())
    // a screen that is covered or left gives the picture back; the one in front takes it
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            val v = view[0] ?: return@LifecycleEventObserver
            if (e == Lifecycle.Event.ON_START) VideoActivity.current?.showIn(v)
            if (e == Lifecycle.Event.ON_STOP) VideoActivity.current?.releaseFrom(v)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); view[0]?.let { VideoActivity.current?.releaseFrom(it) } }
    }
}

/** the video, above the bottom icons: it keeps playing right there; tap for the full player */
@Composable
fun VideoBar() {
    val ctx = LocalContext.current
    val id = VideoNow.id.longValue
    val v = remember(id) { VideoQueue.all.firstOrNull { it.id == id } }
    val prog = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(id) { while (true) { prog.floatValue = withContext(Dispatchers.Default) { VideoActivity.current?.fraction() ?: 0f }; delay(1000) } }
    val ep = v?.parsed?.isEpisode == true
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.bg).border(1.dp, BW.line, R12)) {
        Row(Modifier.fillMaxWidth().tap {
            // back to the same player (it keeps its place); if it was closed meanwhile, open the video again
            if (VideoActivity.current != null) VideoActivity.resume(ctx)
            else { VideoNow.audio.value = false; v?.let { VideoActivity.open(ctx, it, VideoQueue.label(it), if (it.id in VideoQueue.playlist) VideoQueue.Then.LIST else VideoQueue.Then.MIX) } }
        }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.height(63.dp).aspectRatio(VideoNow.ratio.floatValue.coerceIn(1f, 2f)).background(Color.Black)) {
                if (VideoNow.picture.value && !VideoNow.floating.value) MiniPicture(Modifier.fillMaxSize())
                else if (v != null) VideoThumb(v, Modifier.matchParentSize())
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                T(if (ep) v!!.parsed.title else VideoNow.title.value, bold = true)
                val sub = listOfNotNull(if (ep) "S%02d E%02d".format(v!!.parsed.season ?: 0, v.parsed.episode ?: 0) else null, if (!VideoNow.picture.value) "Sound only" else null).joinToString(" · ")
                if (sub.isNotEmpty()) Sub(sub, size = 12)
            }
            IconBtn(if (VideoNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", Modifier.width(40.dp)) { VideoNow.send(ctx, VideoService.ACT_TOGGLE) }
            IconBtn(Icons.Rounded.SkipNext, "Next", Modifier.width(40.dp)) { VideoNow.send(ctx, VideoActivity.ACT_NEXT) }
            IconBtn(Icons.Rounded.Close, "Stop", Modifier.width(44.dp)) { VideoNow.send(ctx, VideoActivity.ACT_STOP) }
        }
        ProgressStrip { prog.floatValue }
    }
}

object VideoMini {
    /** the video goes on in a small window on top of another screen too (comic and book readers) */
    fun attachTo(a: ComponentActivity) {
        a.lifecycle.addObserver(LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) VideoNow.under.incrementAndGet()
            if (e == Lifecycle.Event.ON_STOP) VideoNow.under.decrementAndGet()
        })
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        root.addView(ComposeView(a).apply { setContent { Box(Modifier.fillMaxSize()) { VideoMiniOverlay(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 96.dp)) } } },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}

/** the small video window over a comic or book; drag it anywhere, tap for the full player */
@Composable
private fun VideoMiniOverlay(modifier: Modifier = Modifier) {
    if (!(VideoNow.audio.value || VideoNow.bar.value) || !VideoNow.picture.value) return
    val ctx = LocalContext.current
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    Column(modifier.offset { IntOffset(ox.roundToInt(), oy.roundToInt()) }.width(200.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF111111))
        .pointerInput(Unit) { detectDragGestures { ch, d -> ch.consume(); ox += d.x; oy += d.y } }) {
        MiniPicture(Modifier.fillMaxWidth().aspectRatio(VideoNow.ratio.floatValue).pointerInput(Unit) { detectTapGestures { VideoActivity.resume(ctx) } })
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(cap(VideoNow.title.value), color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            @Composable fun b(icon: ImageVector, name: String, go: () -> Unit) = Box(Modifier.size(40.dp).pointerInput(Unit) { detectTapGestures { go() } }, contentAlignment = Alignment.Center) {
                Icon(icon, name, tint = Color.White, modifier = Modifier.size(22.dp)) }
            b(if (VideoNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause") { VideoNow.send(ctx, VideoService.ACT_TOGGLE) }
            b(Icons.Rounded.Close, "Stop") { VideoNow.send(ctx, VideoActivity.ACT_STOP) }
        }
    }
}

/** Frames for the seek preview (like YouTube's thumbnails over the bar). */
class FramePreview(private val ctx: Context, private val uri: Uri) {
    private var r: MediaMetadataRetriever? = null
    private val lock = Mutex()
    private val cache = object : LinkedHashMap<Long, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, Bitmap>?) = size > 40
    }

    suspend fun at(ms: Long): Bitmap? = lock.withLock {
        val key = ms / 2000 // one frame every 2 seconds is plenty while scrubbing
        cache[key]?.let { return@withLock it }
        runCatching {
            val rr = r ?: MediaMetadataRetriever().also { it.setDataSource(ctx, uri); r = it }
            val us = key * 2_000_000L
            (if (android.os.Build.VERSION.SDK_INT >= 27) rr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
            else rr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        }.getOrNull()?.also { cache[key] = it }
    }

    fun close() { runCatching { r?.release() }; r = null }
}
