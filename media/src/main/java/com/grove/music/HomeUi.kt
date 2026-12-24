package com.grove.music

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun dayNo(): Int = java.util.Calendar.getInstance().run { get(java.util.Calendar.YEAR) * 1000 + get(java.util.Calendar.DAY_OF_YEAR) }

/** something you stopped half way: a video, a comic or a book */
private class Cont(val title: String, val sub: String, val at: Long, val video: Video?, val cover: Any?, val go: () -> Unit)

/** First tab: pick up where you left off, shuffle, your pins, and what's new. */
@Composable
fun HomePage(vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val songs = vm.songs.value
    val videos = vm.videos.value
    val byId = remember(songs) { songs.associateBy { it.id } }
    LaunchedEffect(Unit) { if (vm.videos.value.isEmpty()) vm.loadVideos() }
    var plays by remember { mutableStateOf<List<Play>>(emptyList()) }
    LaunchedEffect(songs) { plays = withContext(Dispatchers.IO) { StatsLog.read(ctx) } }
    val play: (List<Song>, Int) -> Unit = { l, i -> if (l.isNotEmpty()) { conn.playSongs(l, i); open(Screen.Playing) } }

    // refreshed every time Mosaic comes back (e.g. after closing the reader or a video)
    var tick by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev -> if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val cont by produceState(emptyList<Cont>(), videos, tick, WatchVersion.intValue) {
        value = withContext(Dispatchers.IO) {
            (resumeList(ctx, videos).map { r -> Cont(r.label, cap(r.sub), r.at, r.v, null) { VideoActivity.open(ctx, r.v, if (r.v.parsed.isEpisode) VideoQueue.label(r.v) else r.label) } } +
                Reading.recent(ctx).map { b -> Cont(b.title, cap(b.sub), b.at, null, b.cover) { b.open(ctx) } }).sortedByDescending { it.at }
        }
    }
    var allCont by remember { mutableStateOf(false) }
    var lib by remember { mutableStateOf<List<Books.Lib>>(emptyList()) }
    var books by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) { lib = Books.library(ctx); books = BookTime(ctx).top.map { it.first } }
        ComicWidget.refresh(ctx)
    }
    val updates = remember(lib) { lib.filter { it.unread > 0 } }

    // your pinned songs first, then the ones you play most
    val dial = remember(vm.pins.value, plays, songs) {
        val pinned = vm.pins.value.filter { it.startsWith("song:") }
        val auto = plays.groupBy { it.id }.entries.sortedByDescending { e -> e.value.sumOf { it.ms } }.mapNotNull { byId[it.key] }.map { "song:${it.id}" }
        val rest = auto.ifEmpty { songs.shuffled(kotlin.random.Random(dayNo())).take(12).map { "song:${it.id}" } }
        (pinned + rest).distinct().mapNotNull { k -> byId[k.substringAfter(':').toLongOrNull()] }.take(9)
    }
    // your pins, then your own songs and YouTube Music's speed dial taking turns
    val yt = remember(YtDial.list.value) { YtDial.load(ctx) }
    var allDial by remember { mutableStateOf(false) }
    val tiles = remember(dial, yt, vm.pins.value) {
        val (pinned, own) = dial.partition { "song:${it.id}" in vm.pins.value }
        pinned + (0 until maxOf(own.size, yt.size)).flatMap { listOfNotNull<Any>(own.getOrNull(it), yt.getOrNull(it)) }
    }
    val recent = remember(plays, songs) { plays.sortedByDescending { it.ts }.mapNotNull { byId[it.id] }.distinctBy { it.id }.take(15) }
    val rediscover = remember(plays, songs) {
        val last = plays.groupBy { it.id }.mapValues { e -> e.value.maxOf { it.ts } }
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000
        songs.filter { (last[it.id] ?: 0L) < cutoff }.shuffled(kotlin.random.Random(dayNo())).take(30)
    }
    val fresh = remember(songs) {
        val cutoff = System.currentTimeMillis() / 1000 - 30L * 86_400
        songs.filter { it.added >= cutoff }.sortedByDescending { it.added }.take(60).shuffled(kotlin.random.Random(dayNo())).take(30)
    }
    // today's picks: episodes from different shows, a comic and a book; new every day or with "New picks"
    var reroll by remember { mutableIntStateOf(0) }
    val seed = dayNo() * 31 + reroll
    val episodes = remember(videos, seed, TvPick.version.intValue) {
        val rnd = kotlin.random.Random(seed)
        val watched = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getStringSet("watched_eps", emptySet()) ?: emptySet()
        val shows = videos.filter { it.parsed.isEpisode }.groupBy { it.parsed.title.lowercase() }.values.shuffled(rnd)
        val picks = shows.take(6).map { eps -> (eps.filter { it.id.toString() !in watched }.ifEmpty { eps }).random(rnd) }.toMutableList()
        if (picks.size < 6) picks += videos.filter { it.parsed.isEpisode && it !in picks }.shuffled(rnd).take(6 - picks.size)
        picks.toList()
    }
    val book = remember(books, seed) { books.shuffled(kotlin.random.Random(seed)).firstOrNull() }
    val comic = remember(lib, seed) { lib.shuffled(kotlin.random.Random(seed + 7)).firstOrNull() }
    val newVideos = remember(videos) { videos.sortedByDescending { it.added }.take(12) }
    val mixes = remember(songs, vm.mixSalt.intValue, vm.metaTick.intValue) { Radio.dailyMixes(songs, vm.playlists.liked.ids, vm.mixSalt.intValue, { Meta.genreOf(ctx, it) }) }
    val genres = remember(songs, vm.metaTick.intValue) {
        songs.groupBy { Meta.genreOf(ctx, it) }.filterKeys { it != "other" }.entries.sortedByDescending { it.value.size }.take(12).map { it.key to it.value }
    }
    val pad = Modifier.padding(horizontal = Edge)

    Column(Modifier.fillMaxSize()) {
        PageHeader("Home") {
            IconBtn(Icons.Rounded.Search, "Search") { open(Screen.Search) }
            IconBtn(Icons.Rounded.Person, "You") {
                Menu.show(null, listOf(
                    Triple(Icons.Rounded.BarChart, "My stats") { open(Screen.Stats) },
                    Triple(Icons.Rounded.Settings, "Settings") { open(Screen.Settings) },
                    Triple(Icons.Rounded.Refresh, "Rescan library") { vm.rescanAll(ctx) },
                    Triple(Icons.Rounded.Language, "Open network stream") { HomeNav.stream.value = true }))
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            if (cont.isNotEmpty()) {
                item { Section("Continue", pad, if (cont.size > 3) (if (allCont) "Show less" else "Show all") else null) { allCont = !allCont } }
                items(if (allCont) cont.size else minOf(3, cont.size)) { i ->
                    val c = cont[i]
                    Item(c.title, c.sub, pad, lead = {
                        Box(Modifier.width(76.dp).height(48.dp), contentAlignment = Alignment.Center) {
                            if (c.video != null) VideoThumb(c.video, Modifier.fillMaxSize()) else Pic(c.cover, Modifier.fillMaxSize(), Icons.AutoMirrored.Rounded.MenuBook)
                        }
                    }, tail = { Icon(if (c.video != null) Icons.Rounded.PlayArrow else Icons.AutoMirrored.Rounded.MenuBook, null, tint = BW.fg, modifier = Modifier.padding(horizontal = 8.dp)) },
                        onLong = c.video?.let { v -> { Peek.video(ctx, v) { c.go() } } }) { c.go() }
                }
            }
            item {
                Row(pad.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Shuffle all", Modifier.weight(1f), Icons.Rounded.Shuffle) {
                        if (songs.isNotEmpty()) { conn.playSongs(songs, 0, shuffled = true); open(Screen.Playing) } else toast(ctx, "No music found yet")
                    }
                    Btn("YouTube Music", Modifier.weight(1f), Icons.Rounded.PlayCircle, main = false) { UiMemory.tabs["music"] = "youtube"; HomeNav.goto.value = "music" }
                }
            }
            if (tiles.isNotEmpty()) {
                item { Section("Speed dial", pad, if (tiles.size > 9) (if (allDial) "Show less" else "Show all") else null) { allDial = !allDial } }
                grid(if (allDial) tiles else tiles.take(9), 3) { d, m ->
                    if (d is YtDial) Card(d.title, d.artist, m, onLong = {
                        Menu.show(d.title, listOf(Triple(Icons.Rounded.Close, "Remove YouTube's songs from the speed dial") { YtDial.clear(ctx) })) }, onClick = {
                            YtWeb.open(ctx, d)
                            if (d.plays) open(Screen.Playing) else { UiMemory.tabs["music"] = "youtube"; HomeNav.goto.value = "music" } }) {
                        Pic(d.art, Modifier.matchParentSize())
                        Icon(Icons.Rounded.PlayCircle, "From YouTube Music", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp))
                    }
                    if (d is Song) Card(d.title, d.artist, m, onLong = { vm.togglePin("song:${d.id}"); toast(ctx, if (vm.isPinned("song:${d.id}")) "Pinned to Home" else "Unpinned") },
                        onClick = { conn.playSongs(listOf(d) + Radio.build(d, songs).drop(1), 0, radio = true); open(Screen.Playing) }) {
                        Pic(d.artUri, Modifier.matchParentSize())
                        if ("song:${d.id}" in vm.pins.value) Icon(Icons.Rounded.PushPin, "Pinned", tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp))
                    }
                }
            }
            if (updates.isNotEmpty()) item {
                Section("New chapters", pad, "See all") { BookBridge.comicsSub.value = "updates"; HomeNav.goto.value = "comics" }
                Shelf(updates, 3) { _, f, m ->
                    Card(f.title, "${f.unread} new", m, 0.7f, { Peek.comic(ctx, f) }, { Books.openBook(ctx, f.id) }) { Pic(f.cover, Modifier.matchParentSize(), Icons.AutoMirrored.Rounded.MenuBook) }
                }
            }
            if (recent.isNotEmpty()) item {
                Section("Recently played", pad)
                Shelf(recent, 3) { i, s, m -> Card(s.title, s.artist, m, onLong = { Peek.song(ctx, s, vm) }, onClick = { play(recent, i) }) { Pic(s.artUri, Modifier.matchParentSize()) } }
            }
            if (episodes.isNotEmpty() || comic != null || book != null) item {
                Section("For today", pad, "New picks") { reroll++ }
                if (episodes.isNotEmpty()) Shelf(episodes, 2) { _, v, m ->
                    val go = { VideoActivity.open(ctx, v, VideoQueue.label(v)) }
                    Card(v.parsed.title, "S%02d E%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0), m, 16f / 9f, { Peek.video(ctx, v, go) }, go) { VideoThumb(v, Modifier.matchParentSize()) }
                }
                comic?.let { f -> Item(f.title, "A comic for today", pad, lead = { Pic(f.cover, Modifier.size(40.dp, 56.dp), Icons.AutoMirrored.Rounded.MenuBook) }, onLong = { Peek.comic(ctx, f) }) { Books.openBook(ctx, f.id) } }
                book?.let { b -> Item(b, "A book for today", pad, lead = { Pic(null, Modifier.size(40.dp, 56.dp), Icons.AutoMirrored.Rounded.MenuBook) }, onLong = { Peek.book(ctx, b) }) { HomeNav.goto.value = "book" } }
            }
            if (newVideos.isNotEmpty()) item {
                Section("New videos", pad, "See all") { HomeNav.goto.value = "videos" }
                Shelf(newVideos, 2) { _, v, m ->
                    Card(v.parsed.title, if (v.parsed.isEpisode) "S${v.parsed.season} E${v.parsed.episode}" else fmtDur(v.duration), m, 16f / 9f,
                        { Peek.video(ctx, v) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } },
                        { if (v.parsed.isEpisode) open(Screen.Show(v.parsed.title)) else open(Screen.VideoInfo(v.id)) }) { VideoThumb(v, Modifier.matchParentSize()) }
                }
            }
            item {
                Section("Playlists and mixes", pad, "New mixes") { vm.newMixes() }
                val lists = vm.playlists.lists.value
                Shelf(lists.map { Triple(it.name, it.ids.mapNotNull { id -> byId[id] }, it.id) } + mixes.map { Triple(it.first, it.second, null) }, 3) { _, (name, l, id), m ->
                    Card(cap(name), "${l.size} songs", m, onClick = { open(if (id != null) Screen.PlaylistView(id) else Screen.Detail(name, "Radio mix", l)) }) {
                        if (id == PlaylistStore.LIKED) Pic(null, Modifier.matchParentSize(), Icons.Rounded.Favorite) else Pic(l.firstOrNull()?.artUri, Modifier.matchParentSize())
                        if (id == null) Icon(Icons.Rounded.Radio, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).size(20.dp))
                    }
                }
            }
            if (fresh.isNotEmpty()) item {
                Item("New songs", "${fresh.size} songs added this month", pad.padding(top = 10.dp), lead = { Pic(fresh[0].artUri, Modifier.size(56.dp)) },
                    tail = { IconBtn(Icons.Rounded.PlayArrow, "Play") { play(fresh, 0) } }) { open(Screen.Detail("New songs", "Added in the last 30 days", fresh)) }
            }
            if (rediscover.size >= 5) item {
                Item("Rediscover", "${rediscover.size} songs you haven't played in a month", pad, lead = { Pic(rediscover[0].artUri, Modifier.size(56.dp)) },
                    tail = { IconBtn(Icons.Rounded.PlayArrow, "Play") { play(rediscover, 0) } }) { open(Screen.Detail("Rediscover", "Songs you haven't played lately", rediscover)) }
            }
            if (genres.isNotEmpty()) item {
                Section("Genres", pad)
                Chips(genres.map { it.first to cap(it.first) }, null) { g -> genres.firstOrNull { it.first == g }?.let { open(Screen.Detail(cap(g), "Genre", it.second)) } }
            }
        }
    }
}
