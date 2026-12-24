package com.grove.music

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.imageLoader
import kotlinx.coroutines.launch
import kotlin.math.abs

private val EdgePad = Modifier.padding(horizontal = Edge)
private fun songsN(n: Int) = "$n ${if (n == 1) "song" else "songs"}"
private fun albumOrder(l: List<Song>) = l.sortedWith(compareBy({ it.track }, { it.title }))

/** one song: tap to play, ⋯ (or a long press) for everything else */
@Composable
fun SongRow(s: Song, sub: String = "${s.artist} · ${s.album}", modifier: Modifier = Modifier, end: Int = 0, onClick: () -> Unit) {
    val ctx = LocalContext.current; val vm = LocalVm.current
    val more = { if (vm != null) Peek.song(ctx, s, vm) }
    Item(s.title, sub, modifier.padding(start = Edge, end = (4 + end).dp), lead = { Pic(s.artUri, Modifier.size(44.dp)) },
        tail = { IconBtn(Icons.Rounded.MoreHoriz, "More", tint = BW.dim) { more() } }, onLong = { more() }, onClick = onClick)
}

/** Music: songs, artists, albums, playlists, genres, folders, songs with no info */
@Composable
fun MusicPage(vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit, askPerms: () -> Unit) {
    val ctx = LocalContext.current
    val songs = vm.songs.value
    var sec by rememberTab("music", "songs")
    Column(Modifier.fillMaxSize()) {
        PageHeader("Music") {
            IconBtn(Icons.Rounded.Search, "Search") { open(Screen.Search) }
            IconBtn(Icons.Rounded.Shuffle, "Shuffle all") { if (songs.isNotEmpty()) { conn.playSongs(songs, 0, shuffled = true); open(Screen.Playing) } else toast(ctx, "No music found yet") }
        }
        val tabs = listOf("songs" to "Songs", "artists" to "Artists", "albums" to "Albums", "playlists" to "Playlists", "genres" to "Genres", "folders" to "Folders", "youtube" to "YouTube")
        TextTabs(tabs, sec) { sec = it }
        // (the website has its own sideways lists, so swiping there stays inside it)
        SwipeTabs(tabs.map { it.first }, sec, { sec = it }, Modifier.weight(1f), swipe = sec != "youtube") { s ->
            when (s) {
                "artists" -> Artists(vm) { open(Screen.Artist(it)) }
                "albums" -> Albums(songs) { l -> open(Screen.Detail(l[0].album, l[0].artist, albumOrder(l))) }
                "playlists" -> Playlists(vm, { n, l -> open(Screen.Detail(n, "Radio mix", l)) }) { open(Screen.PlaylistView(it)) }
                "genres" -> Genres(vm) { n, l -> open(Screen.Detail(cap(n), "Genre", l)) }
                "youtube" -> if (sec == "youtube") YoutubeTab()
                "folders" -> MusicFolders(vm, { l, i -> conn.playSongs(l, i); open(Screen.Playing) })
                else -> Songs(songs, vm.loading.value, askPerms, { open(Screen.NoInfo) }) { conn.playSongs(songs, it); open(Screen.Playing) }
            }
        }
    }
}

/** songs with no cover, artist or album, on their own page */
@Composable
fun NoInfoScreen(vm: MusicViewModel) = SubPage("Songs with no info") { MissingInfo(vm) }

@Composable
private fun Songs(songs: List<Song>, loading: Boolean, askPerms: () -> Unit, noInfo: () -> Unit, onPlay: (Int) -> Unit) {
    if (songs.isEmpty()) { if (loading) Empty("Loading your music…") else Empty("No music found on this phone", "Allow access and look again", askPerms); return }
    val state = rememberLazyListState(); val scope = rememberCoroutineScope()
    val letters = remember(songs) { songs.withIndex().groupBy { letterOf(it.value.title) }.mapValues { it.value.first().index } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 16.dp)) {
            item { Row(EdgePad.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Sub(songsN(songs.size), Modifier.weight(1f)); Box(Modifier.height(36.dp).tap(noInfo).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Sub("No info ›") } } }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SongRow(s, end = 18) { onPlay(i) } }
        }
        AzBar(letters) { scope.launch { state.scrollToItem(it + 1) } }
    }
}

@Composable
private fun Artists(vm: MusicViewModel, onOpen: (String) -> Unit) {
    val songs = vm.songs.value
    // one entry per main artist: "A feat. B", "A, B", "a" all go under A
    val groups = remember(songs) {
        songs.groupBy { ArtistRepository.key(ArtistRepository.primary(it.artist)) }.map { (_, l) ->
            l.map { ArtistRepository.primary(it.artist) }.groupingBy { it }.eachCount().maxBy { it.value }.key to l.size
        }.sortedBy { it.first.lowercase() }
    }
    if (groups.isEmpty()) { Empty("No artists yet"); return }
    val ctx = LocalContext.current
    val tick = vm.artistTick.intValue; val sync = vm.artistSync.value
    val state = rememberLazyListState(); val scope = rememberCoroutineScope()
    val letters = remember(groups) { groups.withIndex().groupBy { letterOf(it.value.first) }.mapValues { it.value.first().index } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                if (sync != null) Column(EdgePad.padding(bottom = 8.dp)) { Sub("Downloading artist info, ${sync.first} of ${sync.second}"); Line(sync.first.toFloat() / sync.second.coerceAtLeast(1), Modifier.padding(top = 6.dp)) }
                else Sub("${groups.size} artists", EdgePad.padding(bottom = 4.dp))
            }
            itemsIndexed(groups, key = { _, g -> g.first }) { _, (name, n) ->
                val info = remember(name, tick) { ArtistRepository.cached(ctx, name) }
                Item(name, songsN(n), Modifier.padding(start = Edge, end = 30.dp), lead = { Pic(info?.image, Modifier.size(48.dp), letter = name, round = true) }) { onOpen(name) }
            }
        }
        AzBar(letters) { scope.launch { state.scrollToItem(it + 1) } }
    }
}

@Composable
private fun Albums(songs: List<Song>, onOpen: (List<Song>) -> Unit) {
    val albums = remember(songs) { songs.groupBy { it.albumId }.values.sortedBy { it[0].album.lowercase() } }
    if (albums.isEmpty()) { Empty("No albums yet"); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Sub("${albums.size} albums", EdgePad.padding(bottom = 10.dp)) }
        grid(albums, 2) { l, m -> Card(l[0].album, l[0].artist, m, onClick = { onOpen(l) }) { Pic(l[0].artUri, Modifier.matchParentSize()) } }
    }
}

/** four covers in one square */
@Composable
private fun BoxScope.Mosaic(l: List<Song>) {
    val c = remember(l) { l.distinctBy { it.albumId }.take(4) }
    if (c.size < 4) { Pic(c.firstOrNull()?.artUri, Modifier.matchParentSize()); return }
    Column(Modifier.matchParentSize()) { for (r in 0..1) Row(Modifier.weight(1f)) { for (k in 0..1)
        coil.compose.AsyncImage(c[r * 2 + k].artUri, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight()) } }
}

@Composable
private fun Genres(vm: MusicViewModel, onOpen: (String, List<Song>) -> Unit) {
    val ctx = LocalContext.current
    val groups = remember(vm.songs.value, vm.metaTick.intValue) {
        vm.songs.value.groupBy { Meta.genreOf(ctx, it) }.entries.sortedWith(compareBy({ it.key == "other" || it.key == "unknown" }, { -it.value.size })).map { it.key to it.value }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        vm.metaSync.value?.let { s -> item { Sub("Finding genres online, ${s.first} of ${s.second}", EdgePad.padding(bottom = 10.dp)) } }
        if (groups.isEmpty()) item { Empty("No genres yet") }
        grid(groups, 2) { (n, l), m -> Card(cap(n), songsN(l.size), m, onClick = { onOpen(n, l) }) { Mosaic(l) } }
    }
}

@Composable
private fun Playlists(vm: MusicViewModel, onMix: (String, List<Song>) -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current; val store = vm.playlists
    val mixes = remember(vm.songs.value, store.liked.ids, vm.mixSalt.intValue, vm.metaTick.intValue) {
        Radio.dailyMixes(vm.songs.value, store.liked.ids, vm.mixSalt.intValue, { Meta.genreOf(ctx, it) }) }
    var naming by remember { mutableStateOf(false) }
    if (naming) NameAsk("New playlist", "", "Create", { naming = false }) { val p = store.create(it); naming = false; onOpen(p.id) }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item { MenuRowPad(Icons.Rounded.Add, "New playlist") { naming = true } }
        itemsIndexed(store.lists.value, key = { _, p -> p.id }) { _, p ->
            val first = p.ids.firstNotNullOfOrNull { vm.song(it.toString()) }
            Item(cap(p.name), songsN(p.ids.size), EdgePad, lead = {
                if (p.id == PlaylistStore.LIKED) Pic(null, Modifier.size(56.dp), Icons.Rounded.Favorite) else Pic(first?.artUri, Modifier.size(56.dp), Icons.AutoMirrored.Rounded.QueueMusic)
            }) { onOpen(p.id) }
        }
        if (mixes.isNotEmpty()) {
            item { Section("Radio mixes, new every day", EdgePad, "New mixes") { vm.newMixes() } }
            grid(mixes, 2) { (n, l), m -> Card(n, songsN(l.size), m, onClick = { onMix(n, l) }) { Mosaic(l) } }
        }
    }
}

@Composable
private fun MenuRowPad(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, onClick: () -> Unit) =
    Item(title, null, EdgePad, lead = { Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) { RowIcon(icon) } }, onClick = onClick)

/** asks for a name */
@Composable
fun NameAsk(title: String, start: String, yes: String, close: () -> Unit, done: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    Ask(title, null, yes, onNo = close, onYes = { done(name) }) { Field(name, { name = it }, "Name") }
}

/** Browse your music by folder: tap into folders, play everything inside, back goes up a level. */
@Composable
private fun MusicFolders(vm: MusicViewModel, onPlay: (List<Song>, Int) -> Unit) {
    val songs = vm.songs.value
    val root = remember(songs) {
        // deepest folder that contains every music folder (usually /storage/emulated/0)
        val paths = songs.map { it.folder }.filter { it.startsWith("/") }.distinct()
        if (paths.isEmpty()) "/" else paths.reduce { a, b ->
            var i = 0; val pa = a.split('/'); val pb = b.split('/')
            while (i < pa.size && i < pb.size && pa[i] == pb[i]) i++
            pa.take(i).joinToString("/").ifEmpty { "/" }
        }
    }
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    val cur = path ?: root
    fun up() { path = cur.substringBeforeLast('/').takeIf { it.length >= root.length } ?: root }
    BackHandler(cur != root) { up() }
    val inside = remember(songs, cur) { songs.filter { it.folder == cur || it.folder.startsWith("$cur/") } }
    val subs = remember(inside, cur) {
        inside.filter { it.folder != cur }.groupBy { cur + "/" + it.folder.removePrefix("$cur/").substringBefore('/') }.entries.sortedBy { it.key.lowercase() }.map { it.key to it.value } }
    val here = remember(inside, cur) { inside.filter { it.folder == cur }.sortedBy { it.title.lowercase() } }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Item(cur.removePrefix(root).trim('/').replace("/", "  ›  ").ifEmpty { "All music folders" }, songsN(inside.size), EdgePad, bold = true,
                lead = if (cur != root) ({ IconBtn(Icons.Rounded.ArrowUpward, "Up one folder") { up() } }) else null,
                tail = { if (inside.isNotEmpty()) Btn("Play all", icon = Icons.Rounded.PlayArrow) { onPlay(inside, 0) } })
        }
        itemsIndexed(subs, key = { _, e -> "d" + e.first }) { _, (dir, l) ->
            Item(dir.substringAfterLast('/'), songsN(l.size), EdgePad, lead = { Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { RowIcon(Icons.Rounded.Folder) } }) { path = dir }
        }
        itemsIndexed(here, key = { _, s -> s.id }) { i, s -> SongRow(s, "${s.artist} · ${s.format}") { onPlay(here, i) } }
    }
}

/** songs with no cover, artist or album — tap one to edit it, or fix them all online */
@Composable
private fun MissingInfo(vm: MusicViewModel) {
    var list by remember { mutableStateOf<List<Song>?>(null) }
    LaunchedEffect(vm.songs.value) { list = vm.findMissing() }
    val l = list ?: run { Empty("Checking your songs…"); return }
    if (l.isEmpty()) { Empty("Every song has its title, artist, album and cover"); return }
    val fix = rememberFixAll(vm)
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(EdgePad.padding(bottom = 8.dp)) {
                Sub("${songsN(l.size)} missing a cover, artist or album")
                val job = vm.fixJob.value
                Btn(job?.let { "Fixing ${it.first + 1} of ${it.second}…" } ?: "Fix all online", Modifier.padding(top = 10.dp)) { if (job == null) fix(l) }
                vm.fixResult.value?.let { Sub(cap(it), Modifier.padding(top = 8.dp), max = 3) }
            }
        }
        itemsIndexed(l, key = { _, s -> s.id }) { _, s ->
            val missing = buildList { if (s.artist == "unknown artist") add("artist"); if (s.album == "unknown album") add("album") }.ifEmpty { listOf("cover") }
            Item(s.title, "No ${missing.joinToString(", ")} · ${s.displayName}", EdgePad, lead = { Pic(s.artUri, Modifier.size(44.dp)) },
                tail = { Icon(Icons.Rounded.Edit, "Edit", tint = BW.dim, modifier = Modifier.size(20.dp)) }) { vm.editTags?.invoke(s.id) }
        }
    }
}

/** asks Android once for permission, then finds the info of these songs online and saves it in the files */
@Composable
fun rememberFixAll(vm: MusicViewModel): (List<Song>) -> Unit {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) vm.fixMissing(vm.missingCache) }
    return { l ->
        vm.missingCache = l
        val pi = writeRequest(ctx, l.map { it.uri })
        if (pi != null) ask.launch(androidx.activity.result.IntentSenderRequest.Builder(pi).build()) else vm.fixMissing(l)
    }
}

/** big picture, name and play / shuffle at the top of an album, playlist or artist */
@Composable
private fun Hero(pic: @Composable () -> Unit, title: String, sub: String, play: (() -> Unit)?, shuffle: (() -> Unit)?, extra: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge).padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        pic()
        T(title, Modifier.padding(top = 14.dp), 22, bold = true, max = 2)
        Sub(sub, Modifier.padding(top = 2.dp), max = 2)
        extra?.invoke()
        if (play != null && shuffle != null) Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Play", Modifier.weight(1f), Icons.Rounded.PlayArrow, onClick = play)
            Btn("Shuffle", Modifier.weight(1f), Icons.Rounded.Shuffle, false, shuffle)
        }
    }
}

/** an album, a genre, a mix */
@Composable
fun DetailScreen(d: Screen.Detail, conn: PlayerConnection, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    // a single album: put its songs in the official order from the internet (cached for offline)
    val isAlbum = d.songs.isNotEmpty() && d.songs.all { it.albumId == d.songs[0].albumId }
    var songs by remember(d) { mutableStateOf(if (isAlbum) AlbumOrder.sort(d.songs, AlbumOrder.cached(ctx, d.songs[0].album, d.songs[0].artist)) else d.songs) }
    if (isAlbum) LaunchedEffect(d) { AlbumOrder.load(ctx, d.songs[0].album, d.songs[0].artist)?.let { songs = AlbumOrder.sort(d.songs, it) } }
    val radio = d.sub.startsWith("Radio mix")
    SubPage("") {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Hero({ Box(Modifier.size(190.dp).clip2()) { Mosaic(songs) } }, d.title, "${d.sub} · ${songsN(songs.size)}",
                    { if (songs.isNotEmpty()) { conn.playSongs(songs, 0, radio = radio); open(Screen.Playing) } }, { if (songs.isNotEmpty()) { conn.playSongs(songs, 0, shuffled = true); open(Screen.Playing) } })
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
                SongRow(s, if (isAlbum) "${s.artist} · ${s.format}" else "${s.artist} · ${s.album}") { conn.playSongs(songs, i, radio = radio); open(Screen.Playing) }
            }
        }
    }
}

private fun Modifier.clip2() = this.then(Modifier.graphicsLayer { clip = true; shape = R12 })

@Composable
fun PlaylistScreen(id: String, vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit, close: () -> Unit) {
    val store = vm.playlists
    val p = store.get(id) ?: run { LaunchedEffect(Unit) { close() }; return }
    val songs = remember(p, vm.songs.value) { p.ids.mapNotNull { vm.song(it.toString()) } }
    val liked = id == PlaylistStore.LIKED
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val play: (Int, Boolean) -> Unit = { i, sh -> if (songs.isNotEmpty()) { conn.playSongs(songs, i, shuffled = sh); open(Screen.Playing) } }
    if (renaming) NameAsk("Rename playlist", p.name, "Save", { renaming = false }) { store.rename(id, it); renaming = false }
    if (deleting) Ask("Delete this playlist?", "The songs stay on your phone.", "Delete", onNo = { deleting = false }, onYes = { store.delete(id); close() })
    SubPage("", { if (!liked) IconBtn(Icons.Rounded.MoreHoriz, "More") { Menu.show(null, listOf(
        Triple(Icons.Rounded.Edit, "Rename playlist") { renaming = true }, Triple(Icons.Rounded.Delete, "Delete playlist") { deleting = true })) } }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Hero({ Box(Modifier.size(190.dp).clip2()) { if (liked) Pic(null, Modifier.matchParentSize(), Icons.Rounded.Favorite) else Mosaic(songs) } }, cap(p.name),
                    songsN(songs.size) + if (songs.isNotEmpty()) " · slide a song sideways to remove it" else "", if (songs.isEmpty()) null else ({ play(0, false) }), { play(0, true) })
                if (songs.isEmpty()) Empty(if (liked) "Tap the heart while a song plays to keep it here" else "Tap ⋯ on any song, then Add to playlist")
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SwipeToRemove(Modifier.animateItem(), { store.remove(id, s.id) }) { SongRow(s) { play(i, false) } } }
        }
    }
}

/** Slide a row left or right past a third of the screen to remove it. */
@Composable
fun SwipeToRemove(modifier: Modifier, onRemove: () -> Unit, content: @Composable () -> Unit) {
    val off = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var w by remember { mutableIntStateOf(1) }
    val remove by rememberUpdatedState(onRemove)
    Box(modifier.fillMaxWidth().onSizeChanged { w = it.width }) {
        Row(Modifier.matchParentSize().graphicsLayer { alpha = (abs(off.value) / w * 2.5f).coerceIn(0f, 1f) }.background(BW.fg).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (off.value >= 0) Arrangement.Start else Arrangement.End) {
            Icon(Icons.Rounded.Delete, "Remove", tint = BW.bg)
        }
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = off.value }.background(if (off.value != 0f) BW.bg else Color.Transparent).pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragEnd = { scope.launch { if (abs(off.value) > w * 0.33f) { off.animateTo(if (off.value > 0) w.toFloat() else -w.toFloat(), tween(180)); remove() } else off.animateTo(0f, tween(220)) } },
                onDragCancel = { scope.launch { off.animateTo(0f, tween(220)) } }) { ch, d -> ch.consume(); scope.launch { off.snapTo(off.value + d) } }
        }) { content() }
    }
}

/** an artist: photo, play, biography, albums, everything they released, your songs */
@Composable
fun ArtistScreen(name: String, vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val key = ArtistRepository.key(name)
    // every song where this artist is credited (main or featured)
    val songs = remember(name, vm.songs.value) {
        vm.songs.value.filter { s -> ArtistRepository.split(s.artist).any { ArtistRepository.key(it) == key } }.sortedWith(compareBy({ it.album.lowercase() }, { it.track }, { it.title })) }
    val albums = remember(songs) { songs.groupBy { it.albumId }.values.toList() }
    val owned = remember(albums) { albums.associateBy { ArtistRepository.norm(it[0].album) } }
    var info by remember(name) { mutableStateOf(ArtistRepository.cached(ctx, name)) }
    var loading by remember(name) { mutableStateOf(info == null) }
    LaunchedEffect(name) { if (info == null) { info = ArtistRepository.load(ctx, name); loading = false } }
    var bioOpen by remember { mutableStateOf(false) }
    val (full, singles) = remember(info) { (info?.releases ?: emptyList()).partition { it.type == "album" || it.type == "compile" } }
    fun openAlbum(l: List<Song>) = open(Screen.Detail(l[0].album, l[0].artist, albumOrder(l)))
    SubPage("") {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Hero({ Pic(info?.image, Modifier.size(170.dp), letter = name, round = true) }, info?.name ?: name, listOfNotNull(songsN(songs.size),
                    albums.size.takeIf { it > 1 }?.let { "$it albums" }, info?.fans?.takeIf { it > 0 }?.let { fans(it) + " fans" }).joinToString(" · "),
                    if (songs.isEmpty()) null else ({ conn.playSongs(songs, 0); open(Screen.Playing) }), { conn.playSongs(songs, 0, shuffled = true); open(Screen.Playing) })
            }
            item {
                Column(EdgePad) {
                    val bio = info?.bio
                    if (loading) Sub("Finding out about this artist…")
                    else if (bio == null) Sub(if (info == null) "No information yet. Connect to the internet once." else "No biography found", max = 2)
                    else { T(bio, Modifier.tap { bioOpen = !bioOpen }, 15, max = if (bioOpen) Int.MAX_VALUE else 3); Sub(if (bioOpen) "Show less · from Wikipedia" else "Read more", Modifier.tap { bioOpen = !bioOpen }.padding(vertical = 8.dp)) }
                }
            }
            if (albums.isNotEmpty()) item {
                Section("Your albums", EdgePad)
                Shelf(albums, 3, 2) { _, l, m -> Card(l[0].album, songsN(l.size), m, onClick = { openAlbum(l) }) { Pic(l[0].artUri, Modifier.matchParentSize()) } }
            }
            listOf("Albums" to full, "Singles and EPs" to singles).forEach { (t, l) -> if (l.isNotEmpty()) item {
                // everything released; the ones you don't have are faded
                Section("$t, you have ${l.count { owned.containsKey(ArtistRepository.norm(it.title)) }} of ${l.size}", EdgePad)
                Shelf(l, 3, 2) { _, r, m ->
                    val mine = owned[ArtistRepository.norm(r.title)]
                    Card(r.title, if (mine == null) listOf(r.year, "not on phone").filter { it.isNotBlank() }.joinToString(" · ") else r.year,
                        m.graphicsLayer { alpha = if (mine != null) 1f else 0.5f }, onClick = { mine?.let { openAlbum(it) } }) { Pic(r.cover?.let { Uri.parse(it) }, Modifier.matchParentSize()) }
                }
            } }
            item { Section("Songs", EdgePad) }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SongRow(s, "${s.album} · ${s.format}") { conn.playSongs(songs, i); open(Screen.Playing) } }
        }
    }
}

private fun fans(n: Int): String = when { n >= 1_000_000 -> "%.1fM".format(n / 1_000_000f); n >= 1_000 -> "%.1fK".format(n / 1_000f); else -> n.toString() }

/** one search for everything: songs, artists, albums, playlists, videos, shows, comics */
@Composable
fun SearchScreen(vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val ctx = LocalContext.current
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() }.onFailure { android.util.Log.w("Mosaic", "search focus", it) }; if (vm.videos.value.isEmpty()) vm.loadVideos() }
    var lib by remember { mutableStateOf<List<Books.Lib>>(emptyList()) }
    LaunchedEffect(Unit) { lib = Books.library(ctx) }
    val songs = vm.songs.value; val videos = vm.videos.value
    val t = q.trim().lowercase()
    class Found(val songs: List<Song>, val artists: List<String>, val albums: List<List<Song>>, val lists: List<Playlist>, val shows: List<Video>, val videos: List<Video>, val comics: List<Books.Lib>)
    val r = remember(t, songs, videos, lib, vm.playlists.lists.value) {
        if (t.isEmpty()) null else Found(
            songs.filter { it.title.lowercase().contains(t) || it.artist.lowercase().contains(t) },
            songs.flatMap { ArtistRepository.split(it.artist) }.distinctBy { ArtistRepository.key(it) }.filter { it.lowercase().contains(t) }.sortedBy { it.lowercase() }.take(8),
            songs.groupBy { it.albumId }.values.filter { it[0].album.lowercase().contains(t) || it[0].artist.lowercase().contains(t) }.take(10),
            vm.playlists.lists.value.filter { it.name.lowercase().contains(t) },
            videos.filter { it.parsed.isEpisode && it.parsed.title.lowercase().contains(t) }.distinctBy { it.parsed.title.lowercase() }.take(10),
            videos.filter { !it.parsed.isEpisode && (it.parsed.title.lowercase().contains(t) || it.name.lowercase().contains(t)) }.take(30),
            lib.filter { it.title.lowercase().contains(t) }.take(10))
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = Edge, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val back = LocalBack.current
            IconBtn(Icons.Rounded.ArrowBack, "Back", onClick = back)
            Field(q, { q = it }, "Search everything", Modifier.weight(1f).padding(start = 4.dp).focusRequester(focus), icon = Icons.Rounded.Search, clear = true)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (r == null) { item { Empty("Songs, artists, albums, playlists, videos and comics") }; return@LazyColumn }
            if (listOf(r.songs, r.artists, r.albums, r.lists, r.shows, r.videos, r.comics).all { it.isEmpty() }) item { Empty("Nothing found for “$q”") }
            if (r.artists.isNotEmpty()) item { Section("Artists", EdgePad) }
            itemsIndexed(r.artists) { _, n ->
                val info = remember(n, vm.artistTick.intValue) { ArtistRepository.cached(ctx, n) }
                Item(n, null, EdgePad, lead = { Pic(info?.image, Modifier.size(44.dp), letter = n, round = true) }) { open(Screen.Artist(n)) }
            }
            if (r.albums.isNotEmpty()) item { Section("Albums", EdgePad) }
            itemsIndexed(r.albums) { _, l -> Item(l[0].album, l[0].artist, EdgePad, lead = { Pic(l[0].artUri, Modifier.size(44.dp)) }) { open(Screen.Detail(l[0].album, l[0].artist, albumOrder(l))) } }
            if (r.lists.isNotEmpty()) item { Section("Playlists", EdgePad) }
            itemsIndexed(r.lists) { _, p -> Item(cap(p.name), songsN(p.ids.size), EdgePad, lead = { Pic(null, Modifier.size(44.dp), Icons.AutoMirrored.Rounded.QueueMusic) }) { open(Screen.PlaylistView(p.id)) } }
            if (r.shows.isNotEmpty()) item { Section("TV shows", EdgePad) }
            itemsIndexed(r.shows) { _, v -> Item(v.parsed.title, null, EdgePad, lead = { VideoPoster(v, Modifier.size(44.dp)) }) { open(Screen.Show(v.parsed.title)) } }
            if (r.videos.isNotEmpty()) item { Section("Videos", EdgePad) }
            itemsIndexed(r.videos) { _, v -> Item(v.parsed.title.ifBlank { v.name }, fmtDur(v.duration), EdgePad, lead = { VideoThumb(v, Modifier.size(76.dp, 44.dp)) },
                onLong = { Peek.video(ctx, v) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } }) { VideoActivity.open(ctx, v, VideoQueue.label(v)) } }
            if (r.comics.isNotEmpty()) item { Section("Comics", EdgePad) }
            itemsIndexed(r.comics) { _, c -> Item(c.title, if (c.unread > 0) "${c.unread} new" else null, EdgePad, lead = { Pic(c.cover, Modifier.size(40.dp, 56.dp)) }) { Books.openBook(ctx, c.id) } }
            if (r.songs.isNotEmpty()) item { Section("Songs, ${r.songs.size}", EdgePad) }
            itemsIndexed(r.songs.take(100), key = { _, s -> "s${s.id}" }) { i, s -> SongRow(s) { conn.playSongs(r.songs, i); open(Screen.Playing) } }
        }
    }
}

/** pick a playlist, or make a new one, for these songs */
@Composable
fun ColumnScope.AddToPlaylist(vm: MusicViewModel, songs: List<Long>, onDone: () -> Unit) {
    val ctx = LocalContext.current; val store = vm.playlists
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    T("Add to playlist", Modifier.padding(bottom = 6.dp), 20, bold = true)
    if (naming) {
        Field(name, { name = it }, "Playlist name")
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Create") { store.create(name, songs); toast(ctx, "Added to ${name.ifBlank { "new playlist" }}"); onDone() }
            Btn("Cancel", main = false) { naming = false }
        }
        return
    }
    LazyColumn(Modifier.weight(1f, false)) {
        item { MenuRow(Icons.Rounded.Add, "New playlist", arrow = false) { naming = true } }
        itemsIndexed(store.lists.value, key = { _, p -> p.id }) { _, p ->
            Item(cap(p.name), songsN(p.ids.size), lead = { RowIcon(if (p.id == PlaylistStore.LIKED) Icons.Rounded.Favorite else Icons.AutoMirrored.Rounded.QueueMusic) }) {
                store.add(p.id, songs); toast(ctx, "Added to ${p.name}"); onDone() }
        }
    }
}

/** Edit a song's tags and cover — typed in, picked from the phone, or found online. Saved into the file itself. */
@Composable
fun EditTagsScreen(songId: Long, vm: MusicViewModel, close: () -> Unit) {
    val ctx = LocalContext.current
    val song = vm.song(songId.toString()) ?: run { LaunchedEffect(Unit) { close() }; return }
    val scope = rememberCoroutineScope()
    var t by remember(songId) { mutableStateOf(TagEditor.current(song)) }
    var cover by remember(songId) { mutableStateOf<ByteArray?>(null) }
    var preview by remember(songId) { mutableStateOf<Any?>(song.artUri) }
    var results by remember { mutableStateOf<List<OnlineMatch>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    fun doSave() {
        busy = "Saving…"
        scope.launch {
            val r = TagEditor.write(ctx, song, t, cover)
            busy = null
            r.onSuccess { ctx.imageLoader.memoryCache?.clear(); toast(ctx, "Saved"); vm.load(); close() }
                .onFailure { e -> toast(ctx, "Couldn't save: ${e.message ?: e.javaClass.simpleName}", true) }
        }
    }
    val writePerm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) doSave() else toast(ctx, "Permission is needed to change the file") }
    fun save() { val pi = writeRequest(ctx, listOf(song.uri)); if (pi != null) writePerm.launch(androidx.activity.result.IntentSenderRequest.Builder(pi).build()) else doSave() }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { cover = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }; preview = cover } }
    fun findOnline() {
        busy = "Searching online…"
        scope.launch {
            results = runCatching { TagEditor.search("${t.title} ${ArtistRepository.primary(t.artist)}".trim()) }.onFailure { toast(ctx, "Couldn't search: ${it.message}") }.getOrDefault(emptyList())
            busy = null
            if (results.isNullOrEmpty()) toast(ctx, "Nothing found online")
        }
    }
    fun apply(m: OnlineMatch) {
        t = t.copy(title = m.tags.title, artist = m.tags.artist, album = m.tags.album, albumArtist = m.tags.albumArtist,
            track = m.tags.track.ifBlank { t.track }, year = m.tags.year.ifBlank { t.year }, genre = m.tags.genre.ifBlank { t.genre })
        results = null
        m.coverUrl?.let { u -> busy = "Downloading picture…"; scope.launch { TagEditor.download(u)?.let { cover = it; preview = it }; busy = null } }
    }
    SubPage("Edit song info") {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = Edge, end = Edge, bottom = 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pic(preview, Modifier.size(120.dp))
                    Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Find online", icon = Icons.Rounded.Search) { findOnline() }
                        Btn("Change picture", main = false) { pickImage.launch("image/*") }
                    }
                }
                Sub(busy ?: song.displayName, Modifier.padding(top = 10.dp))
            }
            results?.takeIf { it.isNotEmpty() }?.let { list ->
                item { Section("Tap the right match", action = "Cancel") { results = null } }
                itemsIndexed(list) { _, m ->
                    Item(m.tags.title, listOf(m.tags.artist, m.tags.album, m.tags.year).filter { it.isNotBlank() }.joinToString(" · "), lead = { Pic(m.coverUrl, Modifier.size(48.dp)) }) { apply(m) } }
            }
            item {
                val num = KeyboardOptions(keyboardType = KeyboardType.Number)
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field(t.title, { t = t.copy(title = it) }, "", label = "Title")
                    Field(t.artist, { t = t.copy(artist = it) }, "", label = "Artist")
                    Field(t.album, { t = t.copy(album = it) }, "", label = "Album")
                    Field(t.albumArtist, { t = t.copy(albumArtist = it) }, "", label = "Album artist")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Field(t.track, { t = t.copy(track = it) }, "", Modifier.weight(1f), "Track", keys = num)
                        Field(t.year, { t = t.copy(year = it) }, "", Modifier.weight(1f), "Year", keys = num)
                    }
                    Field(t.genre, { t = t.copy(genre = it) }, "", label = "Genre")
                    Btn(if (busy != null) busy!! else "Save", Modifier.fillMaxWidth()) { if (busy == null) save() }
                    Sub("Saved in the song file itself, so other apps see it too", max = 2)
                }
            }
        }
    }
}

/**
 * Android's "allow Mosaic to change these files" prompt, or null when none is needed (older Android, or "all files" access).
 * Files that are gone from Android's media list (moved, renamed, deleted) are left out instead of crashing the app.
 */
fun writeRequest(ctx: Context, uris: List<Uri>): android.content.IntentSender? {
    if (Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()) return null
    val ok = uris.filter { u -> runCatching { ctx.contentResolver.query(u, arrayOf(android.provider.MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } == true }.getOrDefault(false) }
    if (ok.isEmpty()) return null
    return runCatching { android.provider.MediaStore.createWriteRequest(ctx.contentResolver, ok).intentSender }.getOrNull()
}
