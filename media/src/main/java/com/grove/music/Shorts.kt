package com.grove.music

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/** Shorts: your short and portrait clips full screen, swipe up for the next one (like YouTube Shorts). */
class ShortsActivity : ComponentActivity() {
    companion object {
        private var list: List<Video> = emptyList()
        private var start = 0
        fun open(ctx: Context, l: List<Video>, i: Int) {
            list = l; start = i
            ctx.startActivity(Intent(ctx, ShortsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private lateinit var player: ExoPlayer

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val items = list.ifEmpty { finish(); return }
        player = ExoPlayer.Builder(this).build().apply { repeatMode = Player.REPEAT_MODE_ONE }
        setContent {
            val pager = rememberPagerState(start.coerceIn(0, items.size - 1)) { items.size }
            var paused by remember { mutableStateOf(false) }
            LaunchedEffect(pager.settledPage) {
                val v = items[pager.settledPage]
                player.setMediaItem(MediaItem.fromUri(v.uri)); player.prepare(); player.play(); paused = false
            }
            VerticalPager(pager, Modifier.fillMaxSize().background(Color.Black), beyondViewportPageCount = 1) { p ->
                val v = items[p]
                                Box(Modifier.fillMaxSize().pointerInput(p) { detectTapGestures {
                    if (player.isPlaying) { player.pause(); paused = true } else { player.play(); paused = false } } }) {
                    if (p == pager.settledPage) AndroidView({ c ->
                        PlayerView(c).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM; this.player = this@ShortsActivity.player }
                    }, Modifier.fillMaxSize(), onRelease = { it.player = null })
                    else VideoPoster(v, Modifier.fillMaxSize())
                    if (paused && p == pager.settledPage) Icon(Icons.Rounded.PlayArrow, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.align(Alignment.Center).size(80.dp))
                    // like / share on the right, title at the bottom (like Shorts)
                    var liked by remember(v.id) { mutableStateOf("v:${v.id}" in Prefs(this@ShortsActivity).videoFavs) }
                    Column(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "like", tint = if (liked) Color(0xFFFF4D6D) else Color.White,
                            modifier = Modifier.size(34.dp).pointerInput(v.id) { detectTapGestures { liked = toggleVideoFav(this@ShortsActivity, "v:${v.id}") } })
                        Text("like", color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.height(18.dp))
                        Icon(Icons.Rounded.Share, "share", tint = Color.White, modifier = Modifier.size(32.dp).pointerInput(v.id) { detectTapGestures {
                            runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/*")
                                .putExtra(Intent.EXTRA_STREAM, v.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "share")) } } })
                        Text("share", color = Color.White, fontSize = 12.sp)
                    }
                    Text(v.name.substringBeforeLast('.'), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 2,
                        modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 14.dp, end = 70.dp, bottom = 36.dp))
                }
            }
        }
    }

    override fun onPause() { super.onPause(); player.pause() }
    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
