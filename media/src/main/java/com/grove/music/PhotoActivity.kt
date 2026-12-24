package com.grove.music

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Full-screen photos (swipe, pinch to zoom, slideshow) and the built-in editor. */
class PhotoActivity : ComponentActivity() {
    companion object {
        private var list: List<Photo> = emptyList()
        private var start = 0
        private var show = false
        fun open(ctx: Context, l: List<Photo>, i: Int, slideshow: Boolean = false) {
            list = l; start = i.coerceAtLeast(0); show = slideshow
            ctx.startActivity(Intent(ctx, PhotoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val items = list.ifEmpty { finish(); return }
        val slideshow = show
        setContent {
            var editing by remember { mutableStateOf<Photo?>(null) }
            if (editing != null) { PhotoEditor(editing!!) { editing = null }; return@setContent }
            PhotoViewer(items, start.coerceIn(0, items.size - 1), slideshow, onEdit = { editing = it }) { finish() }
        }
    }
}

@Composable
private fun PhotoViewer(items: List<Photo>, start: Int, slideshow: Boolean, onEdit: (Photo) -> Unit, close: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val pager = rememberPagerState(start) { items.size }
    var chrome by remember { mutableStateOf(!slideshow) }
    var info by remember { mutableStateOf(false) }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }
    // slideshow for memories: a new photo every 3 seconds
    if (slideshow) LaunchedEffect(Unit) { while (true) { delay(3000); if (pager.currentPage + 1 < items.size) pager.animateScrollToPage(pager.currentPage + 1) else break } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { i ->
            var scale by remember { mutableFloatStateOf(1f) }
            var off by remember { mutableStateOf(Offset.Zero) }
            AsyncImage(items[i].uri, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()
                .pointerInput(i) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; off = Offset.Zero } else scale = 2.5f }, onTap = { chrome = !chrome }) }
                .pointerInput(i) { detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 6f); off = if (scale > 1f) off + pan else Offset.Zero } }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = off.x; translationY = off.y })
        }
        val p = items[pager.currentPage]
        if (chrome) {
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "back", tint = Color.White, modifier = Modifier.size(40.dp).tap { close() }.padding(8.dp))
                Column(Modifier.weight(1f).padding(start = 6.dp)) {
                    Text(cap(PhotoRepo.dayLabel(PhotoRepo.dayKey(p.taken))), color = Color.White, fontSize = 16.sp)
                    Text(java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(p.taken) + " · " + p.album, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                }
                Icon(Icons.Rounded.Info, "info", tint = Color.White, modifier = Modifier.size(40.dp).tap { info = !info }.padding(8.dp))
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).navigationBarsPadding().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                @Composable fun act(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, f: () -> Unit) {
                    Column(Modifier.tap { f() }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp)); Text(cap(label), color = Color.White, fontSize = 11.sp)
                    }
                }
                act(if (p.fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "like") {
                    runCatching { req.launch(IntentSenderRequest.Builder(MediaStore.createFavoriteRequest(ctx.contentResolver, listOf(p.uri), !p.fav).intentSender).build()) } }
                act(Icons.Rounded.Edit, "edit") { onEdit(p) }
                act(Icons.Rounded.Share, "Share") {
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, p.uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share")) } }
                act(Icons.Rounded.Delete, "delete") {
                    runCatching { req.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(ctx.contentResolver, listOf(p.uri), true).intentSender).build()) } }
            }
            if (info) Column(Modifier.align(Alignment.Center).clip(R12).background(Color.Black.copy(alpha = 0.85f)).padding(18.dp)) {
                Text(p.name, color = Color.White, fontSize = 15.sp)
                Text("${p.w} × ${p.h} · ${"%.1f".format(p.size / 1_048_576.0)} MB", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                Text(p.rel, color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                Text(java.text.SimpleDateFormat("d MMMM yyyy, HH:mm", java.util.Locale.getDefault()).format(p.taken), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
            }
        }
    }
}

/* ───────────────────────── editor (Snapseed-style) ───────────────────────── */

/** everything the editor can change; all values -100…100 unless noted */
data class Edit(
    val brightness: Float = 0f, val contrast: Float = 0f, val saturation: Float = 0f, val ambience: Float = 0f,
    val highlights: Float = 0f, val shadows: Float = 0f, val warmth: Float = 0f, val vignette: Float = 0f,
    val structure: Float = 0f, val sharpen: Float = 0f, val filter: String = "none",
    val rotate: Int = 0, val crop: String = "free", val heals: List<Triple<Float, Float, Float>> = emptyList(),
)

private val tuneParams = listOf("brightness", "contrast", "saturation", "ambience", "highlights", "shadows", "warmth")
private val detailParams = listOf("structure", "sharpen")
private val filters = listOf("none", "vivid", "warm", "cool", "mono", "noir", "vintage", "fade", "drama")

private fun Edit.get(k: String) = when (k) {
    "brightness" -> brightness; "contrast" -> contrast; "saturation" -> saturation; "ambience" -> ambience; "highlights" -> highlights
    "shadows" -> shadows; "warmth" -> warmth; "vignette" -> vignette; "structure" -> structure; "sharpen" -> sharpen; else -> 0f }
private fun Edit.set(k: String, v: Float) = when (k) {
    "brightness" -> copy(brightness = v); "contrast" -> copy(contrast = v); "saturation" -> copy(saturation = v); "ambience" -> copy(ambience = v)
    "highlights" -> copy(highlights = v); "shadows" -> copy(shadows = v); "warmth" -> copy(warmth = v); "vignette" -> copy(vignette = v)
    "structure" -> copy(structure = v); "sharpen" -> copy(sharpen = v); else -> this }

object PhotoFx {
    fun load(ctx: Context, uri: android.net.Uri, max: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2
        val b = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }) } ?: return null
        // the camera's own rotation (EXIF)
        val deg = runCatching { ctx.contentResolver.openInputStream(uri)?.use {
            when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90; 3 -> 180; 8 -> 270; else -> 0 } } ?: 0 }.getOrDefault(0)
        if (deg == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
    }.getOrNull()

    /** rotate and crop to the chosen shape (centred) */
    private fun geometry(src: Bitmap, e: Edit): Bitmap {
        var b = if (e.rotate % 360 != 0) Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(e.rotate.toFloat()) }, true) else src
        val r = when (e.crop) { "1:1" -> 1f; "4:3" -> 4f / 3f; "3:4" -> 3f / 4f; "16:9" -> 16f / 9f; "9:16" -> 9f / 16f; else -> 0f }
        if (r > 0f) {
            val cur = b.width.toFloat() / b.height
            val (w, h) = if (cur > r) (b.height * r).toInt() to b.height else b.width to (b.width / r).toInt()
            b = Bitmap.createBitmap(b, (b.width - w) / 2, (b.height - h) / 2, w, h)
        }
        return b
    }

    /** the whole edit on a picture: geometry, tones (one lookup table), colour, filter, vignette, detail, healing */
    fun apply(src: Bitmap, e: Edit): Bitmap {
        val g = geometry(src, e)
        val w = g.width; val h = g.height
        val px = IntArray(w * h); g.getPixels(px, 0, w, 0, 0, w, h)
        // tone curve: brightness, contrast, highlights, shadows, ambience (lifts darks / tames brights a little)
        val lut = IntArray(256)
        val br = e.brightness / 100f * 0.35f; val ct = 1f + e.contrast / 100f * 0.6f
        val hi = e.highlights / 100f; val sh = e.shadows / 100f; val am = e.ambience / 100f
        for (i in 0..255) {
            var x = i / 255f
            x += br
            x = (x - 0.5f) * ct + 0.5f
            x += sh * 0.35f * (1f - x) * (1f - x) * x * 4f      // shadows: mostly the dark part
            x += hi * 0.35f * x * x * (1f - x) * 4f              // highlights: mostly the bright part
            x += am * 0.25f * (0.5f - x) * (1f - abs(x - 0.5f) * 2f) // ambience: evens out light
            lut[i] = (x.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        var sat = 1f + e.saturation / 100f; val warm = e.warmth / 100f * 28f
        // filter looks
        var fR = 1f; var fG = 1f; var fB = 1f; var lift = 0f; var mono = false
        when (e.filter) {
            "vivid" -> sat *= 1.35f; "warm" -> { fR = 1.08f; fB = 0.9f }; "cool" -> { fR = 0.92f; fB = 1.1f }
            "mono" -> mono = true; "noir" -> { mono = true }; "vintage" -> { fR = 1.06f; fG = 1.0f; fB = 0.85f; lift = 18f; sat *= 0.8f }
            "fade" -> { lift = 30f; sat *= 0.85f }; "drama" -> { sat *= 1.1f }
        }
        val noirCt = e.filter == "noir"; val drama = e.filter == "drama"
        val cx = w / 2f; val cy = h / 2f; val maxD = cx * cx + cy * cy; val vig = e.vignette / 100f
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val c = px[i]
            var r = lut[c shr 16 and 255].toFloat(); var gg = lut[c shr 8 and 255].toFloat(); var bb = lut[c and 255].toFloat()
            val l = 0.299f * r + 0.587f * gg + 0.114f * bb
            if (mono) { r = l; gg = l; bb = l; if (noirCt) { val k = ((l - 128) * 1.45f + 128); r = k; gg = k; bb = k } }
            else { r = l + (r - l) * sat; gg = l + (gg - l) * sat; bb = l + (bb - l) * sat }
            if (drama) { r = (r - 128) * 1.2f + 128; gg = (gg - 128) * 1.2f + 128; bb = (bb - 128) * 1.2f + 128 }
            r = (r + warm) * fR + lift; gg = gg * fG + lift; bb = (bb - warm) * fB + lift
            if (vig != 0f) { val dx = x - cx; val dy = y - cy; val d = (dx * dx + dy * dy) / maxD; val f = 1f - vig * d * 0.85f; r *= f; gg *= f; bb *= f }
            px[i] = (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or (gg.toInt().coerceIn(0, 255) shl 8) or bb.toInt().coerceIn(0, 255)
        }
        // detail: structure (local contrast, wide) and sharpen (fine), as unsharp masks
        if (e.structure != 0f) unsharp(px, w, h, (maxOf(w, h) / 200).coerceAtLeast(2), e.structure / 100f * 0.9f)
        if (e.sharpen > 0f) unsharp(px, w, h, 1, e.sharpen / 100f * 1.4f)
        // healing: fill each spot from the ring around it
        e.heals.forEach { (nx, ny, nr) -> heal(px, w, h, (nx * w).toInt(), (ny * h).toInt(), (nr * maxOf(w, h)).toInt().coerceAtLeast(3)) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun blur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        // fast box blur (two passes) on each channel
        val tmp = IntArray(w * h); val out = IntArray(w * h)
        for (y in 0 until h) { var sr = 0; var sg = 0; var sb = 0; var n = 0
            for (x in -r..r) { val c = src[y * w + x.coerceIn(0, w - 1)]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255; n++ }
            for (x in 0 until w) {
                tmp[y * w + x] = (sr / n shl 16) or (sg / n shl 8) or (sb / n)
                val a = src[y * w + (x - r).coerceIn(0, w - 1)]; val b = src[y * w + (x + r + 1).coerceIn(0, w - 1)]
                sr += (b shr 16 and 255) - (a shr 16 and 255); sg += (b shr 8 and 255) - (a shr 8 and 255); sb += (b and 255) - (a and 255)
            } }
        for (x in 0 until w) { var sr = 0; var sg = 0; var sb = 0; var n = 0
            for (y in -r..r) { val c = tmp[y.coerceIn(0, h - 1) * w + x]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255; n++ }
            for (y in 0 until h) {
                out[y * w + x] = (sr / n shl 16) or (sg / n shl 8) or (sb / n)
                val a = tmp[(y - r).coerceIn(0, h - 1) * w + x]; val b = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sr += (b shr 16 and 255) - (a shr 16 and 255); sg += (b shr 8 and 255) - (a shr 8 and 255); sb += (b and 255) - (a and 255)
            } }
        return out
    }

    private fun unsharp(px: IntArray, w: Int, h: Int, r: Int, amt: Float) {
        val b = blur(px, w, h, r)
        for (i in px.indices) {
            val c = px[i]; val d = b[i]
            fun ch(s: Int) = ((c shr s and 255) + ((c shr s and 255) - (d shr s and 255)) * amt).toInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    private fun heal(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int) {
        for (y in (cy - r).coerceAtLeast(0) until (cy + r).coerceAtMost(h)) for (x in (cx - r).coerceAtLeast(0) until (cx + r).coerceAtMost(w)) {
            val dx = x - cx; val dy = y - cy; if (dx * dx + dy * dy > r * r) continue
            // blend the pixels on the edge of the spot, weighted by distance (smooth, no hard edge)
            var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
            for (k in 0 until 16) {
                val a = k * Math.PI / 8; val ex = (cx + Math.cos(a) * r * 1.3).toInt().coerceIn(0, w - 1); val ey = (cy + Math.sin(a) * r * 1.3).toInt().coerceIn(0, h - 1)
                val d = 1f / (1f + ((ex - x) * (ex - x) + (ey - y) * (ey - y)).toFloat())
                val c = px[ey * w + ex]; sr += (c shr 16 and 255) * d; sg += (c shr 8 and 255) * d; sb += (c and 255) * d; sw += d
            }
            px[y * w + x] = (0xFF shl 24) or ((sr / sw).toInt() shl 16) or ((sg / sw).toInt() shl 8) or (sb / sw).toInt()
        }
    }

    fun save(ctx: Context, b: Bitmap, name: String): Boolean = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name.substringBeforeLast('.') + "_edit_" + System.currentTimeMillis() / 1000 + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mosaic Edits")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        ctx.contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        true
    }.getOrDefault(false)
}

@Composable
private fun PhotoEditor(p: Photo, close: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var src by remember { mutableStateOf<Bitmap?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var edit by remember { mutableStateOf(Edit()) }
    val history = remember { mutableStateListOf<Edit>() }
    var tool by remember { mutableStateOf("tune") }
    var param by remember { mutableStateOf("brightness") }
    var hint by remember { mutableStateOf<String?>(null) }
    var compare by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    BackHandler { close() }
    LaunchedEffect(p.id) { src = withContext(Dispatchers.IO) { PhotoFx.load(ctx, p.uri, 1440) } }
    // live preview: recomputed in the background when the edit changes
    LaunchedEffect(src, edit) {
        val s = src ?: return@LaunchedEffect
        delay(16)
        preview = withContext(Dispatchers.Default) { PhotoFx.apply(s, edit) }
    }
    fun commit(n: Edit) { if (history.lastOrNull() != edit) history += edit; edit = n }
    val params = when (tool) { "tune" -> tuneParams; "details" -> detailParams; "vignette" -> listOf("vignette"); else -> emptyList() }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Close, "cancel", tint = Color.White, modifier = Modifier.size(40.dp).tap { close() }.padding(8.dp))
            Text("Edit", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 6.dp))
            Icon(Icons.Rounded.Undo, "undo", tint = if (history.isEmpty()) Color.Gray else Color.White,
                modifier = Modifier.size(40.dp).tap { history.removeLastOrNull()?.let { edit = it } }.padding(8.dp))
            Text(if (saving) "Saving…" else "Save copy", color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(Pill).background(Color.White).tap {
                if (saving) return@tap
                saving = true
                kotlinx.coroutines.MainScope().launch2 {
                    val ok = withContext(Dispatchers.Default) {
                        // full quality (up to 4096 px) for the saved copy
                        val big = PhotoFx.load(ctx, p.uri, 4096) ?: return@withContext false
                        PhotoFx.save(ctx, PhotoFx.apply(big, edit), p.name)
                    }
                    saving = false
                    android.widget.Toast.makeText(ctx, if (ok) "Saved to Pictures/Mosaic Edits (original kept)" else "couldn't save", android.widget.Toast.LENGTH_LONG).show()
                    if (ok) close()
                }
            }.padding(horizontal = 14.dp, vertical = 8.dp))
        }
        // the picture: slide up/down to choose what to change, left/right to change it; hold to see the original
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it }
            .pointerInput(tool, param) {
                if (tool == "heal") detectTapGestures(onPress = { compare = true; tryAwaitRelease(); compare = false }, onTap = { o ->
                    val img = preview ?: return@detectTapGestures
                    // where on the picture (it's fitted inside the box)
                    val s = minOf(box.width / img.width.toFloat(), box.height / img.height.toFloat())
                    val ox = (box.width - img.width * s) / 2; val oy = (box.height - img.height * s) / 2
                    val nx = (o.x - ox) / (img.width * s); val ny = (o.y - oy) / (img.height * s)
                    if (nx in 0f..1f && ny in 0f..1f) commit(edit.copy(heals = edit.heals + Triple(nx, ny, 0.018f)))
                })
                else detectTapGestures(onPress = { compare = true; tryAwaitRelease(); compare = false })
            }
            .pointerInput(tool, params) {
                if (params.isEmpty()) return@pointerInput
                var dir = 0 // 1 = choosing (vertical), 2 = changing (horizontal)
                var acc = Offset.Zero
                var start = edit
                detectDragGestures(onDragStart = { dir = 0; acc = Offset.Zero; start = edit }, onDragEnd = {
                    if (edit != start) { history += start }; dir = 0; hint = null }) { ch, d ->
                    ch.consume(); acc += d
                    if (dir == 0 && acc.getDistance() > 18f) dir = if (abs(acc.y) > abs(acc.x)) 1 else 2
                    if (dir == 1) {
                        val i = (params.indexOf(param).coerceAtLeast(0) + (acc.y / 70f).toInt()).coerceIn(0, params.size - 1)
                        param = params[i]; hint = param
                    } else if (dir == 2) {
                        val v = (edit.get(param) + d.x / 6f).coerceIn(-100f, 100f)
                        edit = edit.set(param, v); hint = "$param ${if (v > 0) "+" else ""}${v.roundToInt()}"
                    }
                }
            }, contentAlignment = Alignment.Center) {
            val shown = if (compare) src else preview ?: src
            if (shown != null) Image(shown.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else Text("Loading…", color = Color.Gray)
            if (tool == "heal" && preview != null) Canvas(Modifier.fillMaxSize()) {
                val img = preview!!
                val s = minOf(size.width / img.width, size.height / img.height)
                val ox = (size.width - img.width * s) / 2; val oy = (size.height - img.height * s) / 2
                edit.heals.forEach { (nx, ny, nr) -> drawCircle(Color.White.copy(alpha = 0.6f), nr * maxOf(img.width, img.height) * s, Offset(ox + nx * img.width * s, oy + ny * img.height * s), style = Stroke(2f)) }
            }
            (hint ?: if (compare) "original" else null)?.let { Text(it, color = Color.White, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 6.dp)) }
        }
        // the current tool's options
        when (tool) {
            "tune", "details", "vignette" -> FlowRow(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                params.forEach { k -> val v = edit.get(k).roundToInt()
                    Text(cap("$k ${if (v > 0) "+" else ""}$v"), color = if (k == param) Color.Black else Color.White, fontSize = 13.sp, modifier = Modifier.clip(Pill).background(if (k == param) Color.White else Color.White.copy(alpha = 0.1f))
                        .tap { param = k }.padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
            "filters" -> FlowRow(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                filters.forEach { f -> Text(cap(f), color = if (edit.filter == f) Color.Black else Color.White, fontSize = 13.sp, modifier = Modifier.clip(Pill).background(if (edit.filter == f) Color.White else Color.White.copy(alpha = 0.1f))
                    .tap { commit(edit.copy(filter = f)) }.padding(horizontal = 14.dp, vertical = 9.dp)) }
            }
            "crop" -> FlowRow(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Rotate", color = Color.White, fontSize = 13.sp, modifier = Modifier.clip(Pill).background(Color.White.copy(alpha = 0.1f))
                    .tap { commit(edit.copy(rotate = (edit.rotate + 90) % 360)) }.padding(horizontal = 14.dp, vertical = 9.dp))
                listOf("free", "1:1", "4:3", "3:4", "16:9", "9:16").forEach { c -> Text(if (c == "free") "Original" else c, color = if (edit.crop == c) Color.Black else Color.White, fontSize = 13.sp,
                    modifier = Modifier.clip(Pill).background(if (edit.crop == c) Color.White else Color.White.copy(alpha = 0.1f)).tap { commit(edit.copy(crop = c)) }.padding(horizontal = 14.dp, vertical = 9.dp)) }
            }
            "heal" -> Text("Tap a spot to remove it · hold to compare", color = Color.Gray, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
        }
        // the tools
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("tune" to Icons.Rounded.Tune, "details" to Icons.Rounded.Details, "filters" to Icons.Rounded.FilterVintage, "crop" to Icons.Rounded.Crop,
                "vignette" to Icons.Rounded.Vignette, "heal" to Icons.Rounded.Healing).forEach { (k, ic) ->
                Column(Modifier.tap { tool = k; (when (k) { "tune" -> tuneParams; "details" -> detailParams; "vignette" -> listOf("vignette"); else -> null })?.let { param = it.first() } }
                    .padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(ic, k, tint = if (tool == k) Color.White else Color.Gray, modifier = Modifier.size(24.dp))
                    Text(cap(k), color = if (tool == k) Color.White else Color.Gray, fontSize = 11.sp)
                }
            }
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launch2(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) { launch(block = block) }
