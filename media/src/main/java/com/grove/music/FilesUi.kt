package com.grove.music

import android.app.Activity
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Pad = Modifier.padding(horizontal = Edge)

/** asks before deleting, then lets Android confirm */
@Composable
fun DeleteHost(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var running by remember { mutableStateOf<Deleter.Req?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val req = running; running = null
        if (r.resultCode == Activity.RESULT_OK && req != null) { toast(ctx, "Deleted ${req.uris.size} ${req.what}"); vm.loadVideos(); vm.load(); req.done() }
    }
    Deleter.bulk.value?.let { BulkDelete(vm, it) }
    Deleter.ask.value?.let { req ->
        Ask("Delete ${req.uris.size} ${req.what}?", "${if (req.uris.size == 1) "This file is" else "These files are"} removed from your phone for good, not just hidden. This can't be undone.", "Delete",
            onNo = { Deleter.ask.value = null }, onYes = {
                Deleter.ask.value = null; running = req
                runCatching { launcher.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, req.uris).intentSender).build()) }
                    .onFailure { running = null; toast(ctx, "Couldn't delete: ${it.message}", true) }
            })
    }
}

/** pick many songs or videos to delete */
@Composable
private fun BulkDelete(vm: MusicViewModel, kind: String) {
    val close = { Deleter.bulk.value = null }
    BackHandler { close() }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var q by remember { mutableStateOf("") }
    val rows = remember(vm.songs.value, vm.videos.value) {
        if (kind == "songs") vm.songs.value.map { Triple(it.id, it.title, "${it.artist} · ${it.album}") } else vm.videos.value.map { Triple(it.id, it.name.substringBeforeLast('.'), it.folder.trimEnd('/').substringAfterLast('/')) } }
    val shown = remember(rows, q) { rows.filter { q.isBlank() || it.second.contains(q, true) || it.third.contains(q, true) } }
    fun uriOf(id: Long): Uri = ContentUris.withAppendedId(if (kind == "songs") MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    val all = shown.isNotEmpty() && picked.containsAll(shown.map { it.first })
    Column(Modifier.fillMaxSize().background(BW.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        PageHeader("Delete $kind", close) { Btn(if (all) "Select none" else "Select all", main = false) { picked = if (all) emptySet() else shown.map { it.first }.toSet() } }
        Field(q, { q = it }, "Search", Pad.padding(bottom = 8.dp), icon = Icons.Rounded.Search, clear = true)
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(shown, key = { _, x -> x.first }) { _, (id, t, s) -> val on = id in picked; Item(t, s, Pad, lead = { Tick(on) }) { picked = if (on) picked - id else picked + id } }
        }
        if (picked.isNotEmpty()) Btn("Delete ${picked.size}", Pad.fillMaxWidth().padding(vertical = 10.dp), Icons.Rounded.Delete) { Deleter.ask(kind, picked.map { uriOf(it) }) { picked = emptySet() } }
    }
}

/** Duplicate songs; the best copy (lossless, then highest bitrate) is kept, the others are ticked to delete. */
@Composable
fun DuplicatesScreen(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var groups by remember { mutableStateOf<List<Dupes.Group>?>(null) }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    LaunchedEffect(vm.songs.value) {
        val g = withContext(Dispatchers.Default) { Dupes.find(vm.songs.value) }
        groups = g; picked = g.flatMap { it.copies.drop(1) }.map { it.song.id }.toSet()
    }
    val deleter = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r -> if (r.resultCode == Activity.RESULT_OK) { toast(ctx, "Deleted"); vm.load() } }
    fun delete() {
        val uris = picked.map { ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) }
        // one Android prompt for all of them
        if (Build.VERSION.SDK_INT >= 30) runCatching { deleter.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, uris).intentSender).build()) }.onFailure { toast(ctx, "Couldn't delete: ${it.message}", true) }
        else { val bad = uris.count { u -> runCatching { ctx.contentResolver.delete(u, null, null) }.isFailure }; if (bad > 0) toast(ctx, "Couldn't delete $bad files"); vm.load() }
    }
    SubPage("Duplicate songs") {
        val g = groups ?: run { Empty("Looking…"); return@SubPage }
        if (g.isEmpty()) { Empty("No duplicate songs found"); return@SubPage }
        LazyColumn(Modifier.weight(1f)) {
            item { Sub("${g.size} songs have copies. The best one is kept; ticked ones are deleted.", Pad, max = 2) }
            g.forEach { grp ->
                item(key = "g${grp.best.song.id}") { Section(grp.best.song.title, Pad); Sub(grp.best.song.artist, Pad) }
                itemsIndexed(grp.copies, key = { _, c -> c.song.id }) { i, c ->
                    val on = c.song.id in picked
                    Item(listOfNotNull(if (i == 0) "Best" else null, c.song.path?.substringAfterLast('.')?.uppercase(), if (c.lossless) "lossless" else c.kbps.takeIf { it > 0 }?.let { "$it kbps" }, "%.1f MB".format(c.size / 1048576.0)).joinToString(" · "),
                        c.song.path ?: c.song.folder, Pad, bold = i == 0, lead = { Tick(on) }) { picked = if (on) picked - c.song.id else picked + c.song.id }
                }
            }
        }
        if (picked.isNotEmpty()) Btn("Delete ${picked.size} ${if (picked.size == 1) "copy" else "copies"}", Pad.fillMaxWidth().padding(vertical = 10.dp), Icons.Rounded.Delete) { delete() }
    }
}

/** moves every video into tidy Mosaic folders, on the phone or the SD card */
@Composable
fun OrganizeVideos(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<List<Pair<Video, String>>, String>?>(null) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val del = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { busy = null; vm.loadVideos(); toast(ctx, "Videos organised") }
    fun go(plan: List<Pair<Video, String>>, vol: String) {
        busy = "0 of ${plan.size}"
        Thread {
            val r = runCatching { Organizer.run(ctx, plan, vol) { k -> main.post { busy = "$k of ${plan.size}" } } }
            main.post {
                r.onFailure { busy = null; toast(ctx, "Couldn't move the videos: ${it.message}", true) }.onSuccess { (n, rm) ->
                    if (rm.isNotEmpty()) runCatching { del.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(ctx.contentResolver, rm).intentSender).build()) }.onFailure { busy = null; toast(ctx, "Moved, but the old copies are still there", true) }
                    else { busy = null; vm.loadVideos(); toast(ctx, "Moved $n videos into Mosaic folders", true) }
                }
            }
        }.start()
    }
    val write = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r -> pending?.let { p -> if (r.resultCode == Activity.RESULT_OK) go(p.first, p.second) else busy = null } }
    Item("Organise videos into folders", if (busy != null) "Working… $busy" else "TV shows, Movies, MTV, Shorts and Others, inside one Mosaic folder", subMax = 3, lead = { RowIcon(Icons.Rounded.CreateNewFolder) })
    if (busy == null) Row(Modifier.padding(start = 36.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Organizer.volumes(ctx).forEach { (vol, label) -> Btn(cap(label), main = false) {
            val artists = MvPick.artists(vm.songs.value); val movies = VideoKinds.movieIds(ctx)
            val plan = vm.videos.value.map { v -> v to Organizer.destFor(v, VideoKinds.of(ctx, v, artists, movies).let { if (it == "other" && Recommender.isShort(v)) "short" else it }) }
            if (plan.isEmpty()) { toast(ctx, "No videos to organise"); return@Btn }
            pending = plan to vol; busy = "waiting for permission"
            runCatching { write.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(ctx.contentResolver, plan.map { it.first.uri }).intentSender).build()) }.onFailure { busy = null; toast(ctx, "Couldn't start: ${it.message}", true) }
        } }
    }
}
