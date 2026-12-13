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

    fun destFor(v: Video, kind: String): String = "Movies/GroveMedia/" + when (kind) {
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

/** Settings row: "organise videos into folders" on the phone storage or the SD card */
@Composable
fun OrganizeVideos(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<List<Pair<Video, String>>, String>?>(null) }
    var remove by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val del = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        busy = null; vm.loadVideos(); Toast.makeText(ctx, "videos organised", Toast.LENGTH_SHORT).show()
    }
    fun go(plan: List<Pair<Video, String>>, vol: String) {
        busy = "0 / ${plan.size}"
        Thread {
            val (n, rm) = Organizer.run(ctx, plan, vol) { k -> main.post { busy = "$k / ${plan.size}" } }
            main.post {
                if (rm.isNotEmpty()) runCatching { del.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, rm).intentSender).build()) }
                    .onFailure { busy = null }
                else { busy = null; vm.loadVideos(); Toast.makeText(ctx, "moved $n videos into GroveMedia folders", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
    val write = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val p = pending ?: return@rememberLauncherForActivityResult
        if (r.resultCode == Activity.RESULT_OK) go(p.first, p.second) else busy = null
    }
    Column(Modifier.padding(vertical = 10.dp)) {
        Text("organise videos into folders", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Light)
        Text("everything goes into one GroveMedia folder: TV Shows / show / season, Movies, MTV / artist, Shorts and Others", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
        if (busy != null) Text("working… $busy", color = accent, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
        else Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Organizer.volumes(ctx).forEach { (vol, label) ->
                Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.background(accent).tilt {
                    val videos = vm.videos.value
                    val artists = MvPick.artists(vm.songs.value)
                    val movies = VideoKinds.movieIds(ctx)
                    val plan = videos.map { v ->
                        val k = VideoKinds.of(ctx, v, artists, movies).let { if (it == "other" && Recommender.isShort(v)) "short" else it }
                        v to Organizer.destFor(v, k)
                    }
                    if (plan.isEmpty()) return@tilt
                    pending = plan to vol; busy = "asking…"
                    runCatching { write.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(ctx.contentResolver, plan.map { it.first.uri }).intentSender).build()) }
                        .onFailure { busy = null }
                }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
    }
}
