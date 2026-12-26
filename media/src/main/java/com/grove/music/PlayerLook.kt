package com.grove.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── the look shared by the music, website and video players: the picture fades into a page in its own colour ──

/** the picture's main colour as a page background: very dark, or very light with the white background */
fun pageColor(b: Bitmap): Color {
    val s = Bitmap.createScaledBitmap(b, 20, 20, true).let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    var r = 0f; var g = 0f; var bl = 0f; var n = 0f
    val hsv = FloatArray(3)
    for (y in 0 until 20) for (x in 0 until 20) {
        val p = s.getPixel(x, y)
        android.graphics.Color.colorToHSV(p, hsv)
        val w = (0.08f + hsv[1] * hsv[2]) * if (y >= 12) 2f else 1f // strong colours and the lower part, where the picture meets the page
        r += android.graphics.Color.red(p) * w; g += android.graphics.Color.green(p) * w; bl += android.graphics.Color.blue(p) * w; n += w
    }
    android.graphics.Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
    return if (BW.light) Color.hsv(hsv[0], hsv[1].coerceAtMost(0.7f) * 0.22f, 0.95f) else Color.hsv(hsv[0], hsv[1].coerceAtMost(0.75f), 0.15f)
}

private suspend fun colorOf(ctx: Context, model: Any): Color? {
    val d = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(model).size(96).allowHardware(false).build()).drawable
    return (d as? BitmapDrawable)?.bitmap?.let { b -> withContext(Dispatchers.Default) { pageColor(b) } }
}

/** page colour of a cover, sliding over to the next one when the song changes */
@Composable
fun rememberPageColor(model: Any?): State<Color> {
    val ctx = LocalContext.current
    var c by remember { mutableStateOf(BW.card) }
    LaunchedEffect(model, BW.light) { c = model?.let { colorOf(ctx, it) } ?: BW.card }
    return animateColorAsState(c, tween(500), label = "page colour")
}

/** the light of a cover ([Ambient]) gliding over when the song changes, and a slow clock that moves it while music plays */
@Composable
private fun rememberCoverLight(art: Any?, playing: Boolean): Pair<State<androidx.compose.ui.graphics.ImageBitmap?>, FloatState> {
    val ctx = LocalContext.current
    val glow = remember { Ambient(even = true) }
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(art, BW.light) {
        val b = art?.let { (ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(it).size(128).allowHardware(false).build()).drawable as? BitmapDrawable)?.bitmap }
        withContext(Dispatchers.Default) {
            if (b != null) glow.feed(Bitmap.createScaledBitmap(b, Ambient.SW, Ambient.SH, true)) else glow.dark()
            while (glow.step(BW.light)) kotlinx.coroutines.delay(50)
        }
    }
    LaunchedEffect(playing) { while (playing) { kotlinx.coroutines.delay(50); t.floatValue += 0.012f } }
    return glow.below to t
}

/**
 * The full-screen player: [picture] fills the top edge to edge and fades into the page; [middle] lies over it (gestures, or the lyrics);
 * [controls] sit below. Swipe down to close.
 */
@Composable
fun PlayerPage(color: Color, art: Any?, playing: Boolean, lyricsOpen: Boolean, onClose: () -> Unit, swipe: Boolean = true, picture: @Composable BoxScope.() -> Unit,
               top: @Composable RowScope.() -> Unit, middle: @Composable BoxScope.() -> Unit, controls: @Composable ColumnScope.() -> Unit) {
    val down = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val seen by androidx.compose.animation.core.animateFloatAsState(if (lyricsOpen) 0f else 1f, tween(450), label = "picture")
    val (light, drift) = rememberCoverLight(art, playing)
    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { translationY = down.value; alpha = 1f - (down.value / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.5f }.background(color)
        .drawBehind { // the cover's own colours over the whole page, wandering slowly
            val b = light.value ?: return@drawBehind
            val t = drift.floatValue; val w = size.width * 1.7f; val h = size.height * 1.35f
            drawImage(b, dstOffset = androidx.compose.ui.unit.IntOffset(((size.width - w) * (0.5f + 0.5f * kotlin.math.sin(t))).toInt(), ((size.height - h) * (0.5f + 0.5f * kotlin.math.cos(t * 0.7f))).toInt()),
                dstSize = androidx.compose.ui.unit.IntSize(w.toInt(), h.toInt()), filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
        }
        .pointerInput(swipe, lyricsOpen) {
            if (!swipe) return@pointerInput
            detectVerticalDragGestures(onDragEnd = { if (down.value > size.height * 0.16f) onClose() else scope.launch { down.animateTo(0f, tween(220)) } },
                onDragCancel = { scope.launch { down.animateTo(0f, tween(220)) } }) { ch, d -> ch.consume(); scope.launch { down.snapTo((down.value + d).coerceAtLeast(0f)) } }
        }) {
        Box(Modifier.fillMaxWidth().height(minOf(maxWidth * 1.2f, maxHeight * 0.55f)).clip(androidx.compose.ui.graphics.RectangleShape)) {
            // the bottom of the picture melts into the light; with the lyrics open only the light stays
            Box(Modifier.matchParentSize().graphicsLayer { alpha = seen; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.45f to Color.Black, 0.75f to Color.Black.copy(alpha = 0.45f), 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            }) { picture() }
            // the buttons at the top stay readable on any picture; the bottom melts into the page
            Box(Modifier.fillMaxWidth().height(130.dp).background(Brush.verticalGradient(listOf(BW.bg.copy(alpha = 0.5f), Color.Transparent))))
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.Rounded.KeyboardArrowDown, "Close", size = 32, onClick = onClose); top() }
            Box(Modifier.weight(1f).fillMaxWidth(), content = middle)
            Column(Modifier.padding(horizontal = 20.dp), content = controls)
        }
    }
}

/** two icons in one rounded box, the chosen one filled */
@Composable
fun RowScope.TwoWay(a: ImageVector, aName: String, b: ImageVector, bName: String, second: Boolean, pick: (Boolean) -> Unit) {
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
        Row(Modifier.height(36.dp).clip(Pill).background(BW.bg.copy(alpha = 0.4f))) {
            listOf(Triple(a, aName, false), Triple(b, bName, true)).forEach { (i, n, v) ->
                Box(Modifier.width(48.dp).fillMaxHeight().tap { pick(v) }.clip(Pill).background(if (second == v) BW.bg.copy(alpha = 0.7f) else Color.Transparent), contentAlignment = Alignment.Center) {
                    Icon(i, n, tint = if (second == v) BW.fg else BW.fg.copy(alpha = 0.7f), modifier = Modifier.size(20.dp)) }
            }
        }
    }
}

/** big name with an arrow when it leads somewhere */
@Composable
fun BigTitle(text: String, onClick: (() -> Unit)? = null) = Row(if (onClick != null) Modifier.tap(onClick) else Modifier, verticalAlignment = Alignment.CenterVertically) {
    T(text, Modifier.weight(1f, false), 24, bold = true)
    if (onClick != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = BW.fg, modifier = Modifier.padding(start = 6.dp).size(28.dp))
}

@Composable
private fun pill(modifier: Modifier = Modifier) = modifier.height(36.dp).clip(Pill).background(BW.fg.copy(alpha = 0.18f)).border(1.dp, BW.fg.copy(alpha = 0.3f), Pill)

@Composable
private fun PillPart(icon: ImageVector, name: String, text: String?, onClick: (() -> Unit)?) =
    Row((if (onClick != null) Modifier.tap(onClick) else Modifier).fillMaxHeight().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, name, tint = BW.fg, modifier = Modifier.size(19.dp))
        if (!text.isNullOrEmpty()) T(text, Modifier.padding(start = 6.dp), 13)
    }

@Composable
fun PillBtn(icon: ImageVector, name: String, text: String? = null, onClick: (() -> Unit)? = null) = Row(pill()) { PillPart(icon, name, text, onClick) }

@Composable
fun Pills(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** the row of five: something, previous, the big round play button, next, something */
@Composable
fun BigControls(playing: Boolean, toggle: () -> Unit, prev: () -> Unit, next: () -> Unit, left: @Composable () -> Unit, right: @Composable () -> Unit, modifier: Modifier = Modifier, size: Int = 72) =
    Row(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 40.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        left()
        IconBtn(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(56.dp), size = 44, onClick = prev)
        Box(Modifier.size(size.dp).tap(toggle).clip(CircleShape).background(BW.fg), contentAlignment = Alignment.Center) {
            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", tint = BW.bg, modifier = Modifier.size((size * 0.58f).dp)) }
        IconBtn(Icons.Rounded.SkipNext, "Next", Modifier.size(56.dp), size = 44, onClick = next)
        right()
    }

/** what plays next, at the bottom of the player; tap (or pull up) for the whole list */
@Composable
fun NextUp(title: String?, sub: String?, art: Any?, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().pointerInput(Unit) { var y = 0f; detectVerticalDragGestures(onDragStart = { y = 0f }, onDragEnd = { if (y < -40) onOpen() }) { c, d -> c.consume(); y += d } }
        .tap(onOpen).padding(top = 4.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(40.dp, 4.dp).clip(Pill).background(BW.fg.copy(alpha = 0.3f)))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(art, Modifier.size(42.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                T(if (title == null) "End of the list" else title, bold = true)
                T(if (title == null) "Nothing after this" else listOfNotNull("Next", sub?.takeIf { it.isNotBlank() }).joinToString(" · "), size = 12, color = BW.fg.copy(alpha = 0.7f))
            }
            T("Open", size = 14)
        }
    }
}
