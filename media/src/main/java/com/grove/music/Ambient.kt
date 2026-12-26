package com.grove.music

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.max

/**
 * Light from the video over the whole player. A tiny copy of the picture ([W]×[H] points) is taken a few times a second; the light glides to it,
 * so cuts don't flash, and is spread out softly here instead of with a costly blur on the graphics chip.
 */
class Ambient(/** the same strength everywhere (music) instead of fading away from the picture (video) */ private val even: Boolean = false) {
    /** the light below the picture, mirrored: what is at the bottom of the video shines closest to it */
    val below = mutableStateOf<ImageBitmap?>(null)
    /** the light above it, behind the clock */
    val above = mutableStateOf<ImageBitmap?>(null)

    private val aim = FloatArray(W * H * 3)
    private val now = FloatArray(W * H * 3)
    private var any = false
    private var turn = 0
    private val low = Array(2) { Bitmap.createBitmap(OW, OH, Bitmap.Config.ARGB_8888) }
    private val high = Array(2) { Bitmap.createBitmap(OW, 1, Bitmap.Config.ARGB_8888) }
    private val px = IntArray(OW * OH); private val top = IntArray(OW)
    private val mid = FloatArray(OW * H * 3)
    private val xs = spread(OW, W); private val ys = spread(OH, H)

    /** a new small copy of the picture ([SW]×[SH]) */
    @Synchronized fun feed(b: Bitmap) {
        val p = IntArray(SW * SH); b.getPixels(p, 0, SW, 0, 0, SW, SH)
        val n = (SW / W) * (SH / H) * 255f
        for (i in 0 until W * H) {
            var r = 0f; var g = 0f; var bl = 0f
            for (y in i / W * (SH / H) until (i / W + 1) * (SH / H)) for (x in i % W * (SW / W) until (i % W + 1) * (SW / W)) { val c = p[y * SW + x]; r += c shr 16 and 255; g += c shr 8 and 255; bl += c and 255 }
            r /= n; g /= n; bl /= n
            val l = 0.3f * r + 0.59f * g + 0.11f * bl
            // stronger colours than in the picture, as light on a wall looks
            aim[i * 3] = (l + (r - l) * 1.5f).coerceIn(0f, 1f); aim[i * 3 + 1] = (l + (g - l) * 1.5f).coerceIn(0f, 1f); aim[i * 3 + 2] = (l + (bl - l) * 1.5f).coerceIn(0f, 1f)
        }
        if (!any) { aim.copyInto(now); any = true }
    }

    /** no picture: the light goes out */
    @Synchronized fun dark() { aim.fill(0.12f); if (!any) { aim.copyInto(now); any = true } }

    /** one step towards the newest picture. False when the light already stands still. Not on the main thread. */
    @Synchronized fun step(light: Boolean): Boolean {
        if (!any) return false
        var far = 0f
        for (i in now.indices) { val d = aim[i] - now[i]; far = max(far, kotlin.math.abs(d)); now[i] += d * 0.16f }
        if (far < 0.004f && below.value != null && light == wasLight) return false
        wasLight = light; turn = 1 - turn
        for (y in 0 until H) for (x in 0 until OW) for (c in 0..2) { var v = 0f; for (k in 0..3) v += now[(y * W + xs.at[x * 4 + k]) * 3 + c] * xs.w[x * 4 + k]; mid[(y * OW + x) * 3 + c] = v }
        for (y in 0 until OH) {
            val down = y / (OH - 1f); val strong = if (even) 1f else 1f - 0.55f * down
            for (x in 0 until OW) {
                var r = 0f; var g = 0f; var b = 0f
                for (k in 0..3) { val i = ((H - 1 - ys.at[y * 4 + k]) * OW + x) * 3; val w = ys.w[y * 4 + k]; r += mid[i] * w; g += mid[i + 1] * w; b += mid[i + 2] * w }
                px[y * OW + x] = shade(r, g, b, strong, light)
            }
        }
        for (x in 0 until OW) top[x] = shade(mid[x * 3], mid[x * 3 + 1], mid[x * 3 + 2], 0.9f, false) // the clock is always white there
        low[turn].setPixels(px, 0, OW, 0, 0, OW, OH); high[turn].setPixels(top, 0, OW, 0, 0, OW, 1)
        below.value = low[turn].asImageBitmap(); above.value = high[turn].asImageBitmap()
        return true
    }
    private var wasLight = false

    /** dark enough for white text (or light enough for black text), whatever the video shows */
    private fun shade(r: Float, g: Float, b: Float, strong: Float, light: Boolean): Int {
        val l = 0.3f * r + 0.59f * g + 0.11f * b
        val k = (if (l > 0.02f) minOf(0.62f, 0.27f / l) else 0.62f) * strong
        fun c(v: Float) = ((if (light) 1f - (1f - v) * 0.34f * strong else v * k) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (255 shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    private class Spread(val at: IntArray, val w: FloatArray)
    /** soft in-between values: for each of [n] places the four nearest of [m] points and their shares */
    private fun spread(n: Int, m: Int): Spread {
        val at = IntArray(n * 4); val w = FloatArray(n * 4)
        for (i in 0 until n) {
            val p = (i + 0.5f) * m / n - 0.5f; val f = kotlin.math.floor(p); val t = p - f
            val s = floatArrayOf((1 - t) * (1 - t) * (1 - t) / 6, (3 * t * t * t - 6 * t * t + 4) / 6, (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6, t * t * t / 6)
            for (k in 0..3) { at[i * 4 + k] = (f.toInt() - 1 + k).coerceIn(0, m - 1); w[i * 4 + k] = s[k] }
        }
        return Spread(at, w)
    }
    companion object { const val SW = 64; const val SH = 40; private const val W = 8; private const val H = 5; private const val OW = 48; private const val OH = 80 }
}
