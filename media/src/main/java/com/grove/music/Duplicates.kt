package com.grove.music

import android.app.Activity
import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Same song more than once: same title + artist (ignoring "remastered", "official audio", case…) and about the same length. */
object Dupes {
    private val junk = Regex("""(?i)\s*[\[(][^\])]*(remaster|official|audio|lyric|video|hq|hd|explicit|clean|radio edit|\d{3,4}\s*kbps)[^\])]*[\])]""")
    private fun norm(s: String) = s.replace(junk, "").lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    class Copy(val song: Song, val size: Long, val kbps: Long, val lossless: Boolean)
    class Group(val copies: List<Copy>) { val best get() = copies.first() }

    fun find(songs: List<Song>): List<Group> =
        songs.groupBy { norm(it.title) + "|" + norm(ArtistRepository.primary(it.artist)) }.values
            .filter { it.size > 1 }
            .flatMap { same ->
                // split by length: within 4 seconds counts as the same recording
                val sorted = same.sortedBy { it.duration }
                val parts = ArrayList<MutableList<Song>>()
                for (s in sorted) if (parts.isNotEmpty() && s.duration - parts.last().last().duration <= 4000) parts.last() += s else parts += mutableListOf(s)
                parts.filter { it.size > 1 }
            }
            .map { g ->
                Group(g.map { s ->
                    val size = runCatching { s.path?.let { File(it).length() } ?: 0L }.getOrDefault(0L)
                    val lossless = s.mime?.let { it.contains("flac") || it.contains("wav") || it.contains("alac") || it.contains("dsd") } == true ||
                        s.path?.substringAfterLast('.')?.lowercase() in setOf("flac", "wav", "alac", "dsf", "dff", "ape")
                    Copy(s, size, if (s.duration > 0) size * 8 / s.duration else 0, lossless)
                }.sortedWith(compareByDescending<Copy> { it.lossless }.thenByDescending { it.kbps }.thenByDescending { it.size }))
            }
            .sortedBy { it.best.song.title.lowercase() }
}

/** Find duplicate songs; the best copy (lossless, then highest bitrate) is kept, the others are ticked to delete. */
@Composable
fun DuplicatesScreen(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    var groups by remember { mutableStateOf<List<Dupes.Group>?>(null) }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    LaunchedEffect(vm.songs.value) {
        val g = withContext(Dispatchers.Default) { Dupes.find(vm.songs.value) }
        groups = g; picked = g.flatMap { it.copies.drop(1) }.map { it.song.id }.toSet()
    }
    val deleter = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            android.widget.Toast.makeText(ctx, "deleted", android.widget.Toast.LENGTH_SHORT).show()
            vm.load()
        }
    }
    val W = Color.White; val D = Color.White.copy(alpha = 0.55f)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Duplicates", color = W, fontSize = Look.big(44), fontWeight = Look.bigWeight, modifier = Modifier.padding(top = 8.dp))
        val g = groups ?: run { Text("Looking…", color = D, fontSize = 15.sp); return }
        if (g.isEmpty()) { Text("No duplicate songs found", color = D, fontSize = 15.sp); return }
        Text("${g.size} songs have copies · best copy kept, ticked ones will be deleted", color = D, fontSize = 13.sp)
        Row(Modifier.padding(vertical = 10.dp)) {
            Text("Delete ${picked.size} ${if (picked.size == 1) "copy" else "copies"}", color = W, fontSize = 15.sp,
                modifier = Modifier.background(if (picked.isEmpty()) D.copy(alpha = 0.2f) else accent).tilt {
                    if (picked.isEmpty()) return@tilt
                    val uris = picked.map { ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) }
                    if (Build.VERSION.SDK_INT >= 30) {
                        // one Android prompt for all of them
                        val pi = runCatching { MediaStore.createDeleteRequest(ctx.contentResolver, uris) }.getOrNull() ?: return@tilt
                        deleter.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    } else {
                        uris.forEach { u -> runCatching { ctx.contentResolver.delete(u, null, null) } }
                        vm.load()
                    }
                }.padding(horizontal = 14.dp, vertical = 8.dp))
            Text("Tick none", color = W, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp).border(1.dp, W).tilt { picked = emptySet() }
                .padding(horizontal = 12.dp, vertical = 7.dp))
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(g, key = { it.best.song.id }) { grp ->
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(grp.best.song.title, color = W, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(grp.best.song.artist, color = D, fontSize = 12.sp, maxLines = 1)
                    grp.copies.forEachIndexed { i, c ->
                        val on = c.song.id in picked
                        Row(Modifier.fillMaxWidth().tilt { picked = if (on) picked - c.song.id else picked + c.song.id }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(22.dp).border(2.dp, if (on) accent else D).background(if (on) accent else Color.Transparent),
                                contentAlignment = Alignment.Center) { if (on) Icon(Icons.Rounded.Check, null, tint = W, modifier = Modifier.size(16.dp)) }
                            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                                Text(listOfNotNull(
                                    if (i == 0) "best" else null,
                                    c.song.path?.substringAfterLast('.')?.uppercase(),
                                    if (c.lossless) "lossless" else c.kbps.takeIf { it > 0 }?.let { "$it kbps" },
                                    "%.1f MB".format(c.size / 1048576.0),
                                ).joinToString(" · "), color = if (i == 0) accent else W, fontSize = 13.sp)
                                Text(c.song.path ?: c.song.folder, color = D, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
