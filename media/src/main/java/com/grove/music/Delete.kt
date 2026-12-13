package com.grove.music

import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Deleting songs, videos and photos from the phone. Always asks first (GroveMedia's own warning,
 * then Android's), and works on one file or many.
 */
object Deleter {
    class Req(val what: String, val uris: List<Uri>, val done: () -> Unit = {})
    val ask = mutableStateOf<Req?>(null)
    /** the "select many to delete" screen: "songs" or "videos" */
    val bulk = mutableStateOf<String?>(null)
    fun ask(what: String, uris: List<Uri>, done: () -> Unit = {}) { if (uris.isNotEmpty()) ask.value = Req(what, uris, done) }
}

/** the warning, then Android's permission; put once at the root of the app */
@Composable
fun DeleteHost(vm: MusicViewModel, accent: Color) {
    val ctx = LocalContext.current
    var running by remember { mutableStateOf<Deleter.Req?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val req = running; running = null
        if (r.resultCode == android.app.Activity.RESULT_OK && req != null) {
            android.widget.Toast.makeText(ctx, "deleted ${req.uris.size} ${req.what}", android.widget.Toast.LENGTH_SHORT).show()
            vm.loadVideos(); vm.load(); req.done()
        }
    }
    Deleter.ask.value?.let { req ->
        AlertDialog(onDismissRequest = { Deleter.ask.value = null }, containerColor = lerp(accent, Color.Black, 0.6f),
            title = { Text("delete ${req.uris.size} ${req.what}?", color = Color.White, fontWeight = FontWeight.Light) },
            text = { Text("${if (req.uris.size == 1) "This file is" else "These files are"} removed from your phone for good — not just hidden in GroveMedia. This can't be undone.",
                color = Color.White.copy(alpha = 0.8f)) },
            confirmButton = { Text("delete", color = Color(0xFFFF6B6B), fontWeight = FontWeight.SemiBold, modifier = Modifier.tilt {
                Deleter.ask.value = null; running = req
                runCatching { launcher.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, req.uris).intentSender).build()) }
                    .onFailure { running = null; android.widget.Toast.makeText(ctx, "couldn't delete", android.widget.Toast.LENGTH_SHORT).show() }
            }.padding(10.dp)) },
            dismissButton = { Text("cancel", color = Color.White, modifier = Modifier.tilt { Deleter.ask.value = null }.padding(10.dp)) })
    }
    Deleter.bulk.value?.let { kind -> BulkDelete(vm, kind, accent) }
}

/** pick many songs or videos to delete */
@Composable
private fun BulkDelete(vm: MusicViewModel, kind: String, accent: Color) {
    BackHandler { Deleter.bulk.value = null }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var q by remember { mutableStateOf("") }
    val rows: List<Triple<Long, String, String>> = if (kind == "songs")
        vm.songs.value.map { Triple(it.id, it.title, "${it.artist} · ${it.album}") }
    else vm.videos.value.map { Triple(it.id, it.name.substringBeforeLast('.'), it.folder.substringAfterLast('/')) }
    val shown = rows.filter { q.isBlank() || it.second.contains(q, true) || it.third.contains(q, true) }
    fun uriOf(id: Long): Uri = if (kind == "songs") android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        else android.content.ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    Column(Modifier.fillMaxSize().background(lerp(accent, Color.Black, 0.85f)).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("delete $kind", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Light, modifier = Modifier.weight(1f))
            Text("close", color = Color.White, modifier = Modifier.tilt { Deleter.bulk.value = null }.padding(8.dp))
        }
        androidx.compose.foundation.text.BasicTextField(q, { q = it }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Color.White.copy(alpha = 0.08f)).padding(12.dp),
            decorationBox = { inner -> if (q.isEmpty()) Text("search…", color = Color.Gray); inner() })
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (picked.size == shown.size && shown.isNotEmpty()) "select none" else "select all", color = Color.White,
                modifier = Modifier.background(Color.White.copy(alpha = 0.1f)).tilt {
                    picked = if (picked.size == shown.size) emptySet() else shown.map { it.first }.toSet() }.padding(12.dp, 8.dp))
            Text("delete ${picked.size}", color = Color.White, modifier = Modifier.background(if (picked.isEmpty()) Color.Gray else Color(0xFFB03030))
                .tilt { if (picked.isNotEmpty()) Deleter.ask(kind, picked.map { uriOf(it) }) { picked = emptySet() } }.padding(12.dp, 8.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp)) {
            items(shown, key = { it.first }) { (id, t, sub) ->
                val on = id in picked
                Row(Modifier.fillMaxWidth().tilt { picked = if (on) picked - id else picked + id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(22.dp).border(2.dp, Color.White).background(if (on) accent else Color.Transparent))
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(t, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
