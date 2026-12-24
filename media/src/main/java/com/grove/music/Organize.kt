package com.grove.music

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Puts every video into one GroveMedia folder, sorted by kind:
 *   Movies/GroveMedia/TV Shows/<show>/Season N, Movies/GroveMedia/Movies, …/MTV/<artist>, …/Shorts, …/Others
 * on the phone's storage or the SD card. On the same storage the file just moves (nothing is copied);
 * to the other storage it is copied, then the original is removed (Android asks once to allow that).
 */
object Organizer {
    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), " ").replace(Regex("\\s+"), " ").trim().take(80).ifBlank { "Unknown" }

    fun destFor(v: Video, kind: String): String = GroveFolders.ROOT + "/" + when (kind) {
        "tv" -> "TV Shows/${safe(v.parsed.title)}/Season ${v.parsed.season ?: 1}/"
        "movie" -> "Movies/"
        "mtv" -> "MTV/${safe(mvNames(v).first.ifBlank { "Various" })}/"
        "short" -> "Shorts/"
        else -> "Others/"
    }

    fun volumes(ctx: Context): List<Pair<String, String>> = MediaStore.getExternalVolumeNames(ctx).map { n ->
        n to if (n == MediaStore.VOLUME_EXTERNAL_PRIMARY) "phone storage" else "SD card"
    }

    private fun volumeOf(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** moves / copies everything; returns (moved, copied originals to remove) */
    fun run(ctx: Context, plan: List<Pair<Video, String>>, volume: String, progress: (Int) -> Unit): Pair<Int, List<Uri>> {
        var done = 0; val toRemove = ArrayList<Uri>()
        plan.forEachIndexed { i, (v, rel) ->
            runCatching {
                val src = v.uri
                if ((volumeOf(ctx, src) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY) == volume) {
                    // same storage: just change its folder
                    val n = ctx.contentResolver.update(src, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, rel) }, null, null)
                    if (n > 0) done++
                } else {
                    // other storage: copy, then remove the original afterwards
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, v.name); put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val dst = ctx.contentResolver.insert(MediaStore.Video.Media.getContentUri(volume), values) ?: return@runCatching
                    ctx.contentResolver.openInputStream(src)!!.use { inp -> ctx.contentResolver.openOutputStream(dst)!!.use { out -> inp.copyTo(out, 1 shl 20) } }
                    ctx.contentResolver.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    toRemove += src; done++
                }
            }
            progress(i + 1)
        }
        return done to toRemove
    }
}

