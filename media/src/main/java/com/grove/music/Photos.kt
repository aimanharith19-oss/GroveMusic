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

private fun kotlinx.coroutines.CoroutineScope.launchLoad(ctx: Context) { launch { PhotoRepo.load(ctx) } }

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

