package com.grove.music

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Pad = Modifier.padding(horizontal = Edge)
private fun play(ctx: Context, v: Video, then: VideoQueue.Then = VideoQueue.Then.MIX) = VideoActivity.open(ctx, v, VideoQueue.label(v), then)
/** play with the random feed after it (YouTube-style), not the rest of the show */
private fun playFeed(ctx: Context, v: Video, fromStart: Boolean = true) { VideoQueue.fromStart = fromStart; VideoQueue.feed = true; VideoQueue.playlist = emptyList(); play(ctx, v) }

/** your videos sorted into shows, movies, music videos and the rest */
private class Sorted(val shows: List<List<Video>>, val movies: List<Video>, val mtv: List<Video>, val others: List<Video>, val found: Map<Long, Title>, val checked: Boolean)

@Composable
private fun rememberSorted(vm: MusicViewModel): Sorted {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    LaunchedEffect(Unit) { if (videos.isEmpty()) vm.loadVideos() }
    val tvVer = TvPick.version.intValue; val mvVer = MvPick.version.intValue
    val shows = remember(videos, tvVer) { videos.filter { it.parsed.isEpisode }.groupBy { it.parsed.title.lowercase() }.values.sortedBy { it[0].parsed.title.lowercase() } }
    val all = remember(videos, tvVer) { videos.filter { !it.parsed.isEpisode } }
    // every video is looked up once (kept while the app runs, and on disk), then split into movies found online and everything else
    var found by VideoTabCache.found
    var checked by VideoTabCache.checked
    val savedMovies = remember { VideoTabCache.saved(ctx) }
    LaunchedEffect(all) {
        val sig = all.size * 31 + vm.videos.value.size
        if (checked && VideoTabCache.sig == sig) return@LaunchedEffect
        // same videos as last time the app ran: reuse last time's sorting, no re-checking
        if (!checked && VideoTabCache.savedSig(ctx) == sig) {
            val m = HashMap<Long, Title>()
            all.filter { it.id in savedMovies }.forEach { v -> VideoMeta.movieFor(ctx, v)?.let { m[v.id] = it } }
            found = m; checked = true; VideoTabCache.sig = sig
            return@LaunchedEffect
        }
        // first: videos that are really TV shows (searched online), so they never land in movies
        withContext(Dispatchers.IO) {
            val artists = MvPick.artists(vm.songs.value) // once, not once per video (that froze the app)
            runCatching { TvAuto.run(ctx, (all + vm.videos.value.filter { it.parsed.isEpisode }).distinctBy { it.id }.filter { GroveFolders.kindOf(it) == null && !isMusicVideo(ctx, it, artists) }) }
                .onFailure { android.util.Log.w("Mosaic", "TV lookup", it) }
        }
        val m = HashMap(found)
        all.filter { !it.parsed.isEpisode && it.id !in m && GroveFolders.kindOf(it).let { k -> k == null || k == "movie" } }.forEach { v -> VideoMeta.movieFor(ctx, v)?.let { m[v.id] = it }; if (m.size % 6 == 0) found = m.toMap() }
        m.keys.retainAll(all.mapTo(HashSet()) { it.id })
        found = m.toMap(); checked = true; VideoTabCache.sig = sig
        VideoTabCache.save(ctx, m.keys, sig)
    }
    val artists = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val mtv = remember(all, artists, mvVer) { all.filter { isMusicVideo(ctx, it, artists) } }
    val kinds = remember(all, mvVer) { all.associate { it.id to (GroveFolders.kindOf(it) ?: KindPick.of(ctx, it.id)) } }
    return remember(shows, all, mtv, kinds, found, checked) {
        val mtvIds = mtv.mapTo(HashSet()) { it.id }
        // until this run's lookups finish, last time's movies stay in movies (no jumping between tabs)
        fun isMovie(v: Video) = v.id !in mtvIds && kinds[v.id].let { it == null || it == "movie" } && (kinds[v.id] == "movie" || v.id in found || (!checked && v.id in savedMovies))
        val movies = all.filter { isMovie(it) }; val movieIds = movies.mapTo(HashSet()) { it.id }
        Sorted(shows, movies, mtv, all.filter { it.id !in mtvIds && it.id !in movieIds }.sortedByDescending { it.added }, found, checked)
    }
}

/** Videos: a feed made for you, TV shows, movies, music videos, liked, others, hidden */
@Composable
fun VideosPage(vm: MusicViewModel, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    var sub by rememberTab("videos", "for you")
    LaunchedEffect(Unit) { if (sub == "all") sub = "for you" }
    LaunchedEffect(HomeNav.videoSub.value) { HomeNav.videoSub.value?.let { sub = it; HomeNav.videoSub.value = null } }
    var seed by rememberSaveable { mutableLongStateOf(System.nanoTime()) }
    val sorted = rememberSorted(vm)
    Column(Modifier.fillMaxSize()) {
        PageHeader("Videos") {
            IconBtn(Icons.Rounded.Search, "Search") { open(Screen.Search) }
            IconBtn(Icons.Rounded.Shuffle, "Play a random mix") {
                val mix = habitMix(ctx, vm.videos.value, System.nanoTime())
                mix.firstOrNull()?.let { VideoQueue.fromStart = true; VideoQueue.feed = true; VideoQueue.playlist = mix.map { v -> v.id }; play(ctx, it, VideoQueue.Then.LIST) } ?: toast(ctx, "No videos found yet")
            }
        }
        val tabs = listOf("for you" to "For you", "tv" to "TV", "movies" to "Movies", "mtv" to "MTV", "favourites" to "Liked", "others" to "Others", "hidden" to "Hidden")
        TextTabs(tabs, sub) { sub = it }
        SwipeTabs(tabs.map { it.first }, sub, { sub = it }, Modifier.weight(1f)) { s ->
            when (s) {
                "tv" -> Shows(sorted.shows, vm, open)
                "movies" -> Movies(sorted, open)
                "mtv" -> Mtv(sorted.mtv)
                "favourites" -> Liked(vm, open)
                "others" -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    item { AllFormatsBanner(vm) }
                    if (sorted.others.isEmpty()) item { Empty("Nothing here. Everything is sorted into TV, movies or MTV") }
                    itemsIndexed(sorted.others, key = { _, v -> v.id }) { _, v -> VideoRow(v, v.name.substringBeforeLast('.'), videoAgo(v.added * 1000)) { playFeed(ctx, v, false) } }
                }
                "hidden" -> Hidden(vm)
                else -> ForYou(vm, seed) { seed = System.nanoTime() }
            }
        }
    }
}

/** a video in a list: picture on the left, name on the right */
@Composable
fun VideoRow(v: Video, title: String, sub: String, modifier: Modifier = Modifier, mv: Boolean = false, tail: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Item(title, sub, modifier.padding(start = Edge, end = if (tail == null) 4.dp else 0.dp), titleMax = 2, lead = {
        Box(Modifier.width(132.dp).aspectRatio(16f / 9f).clip(R8)) { VideoThumb(v, Modifier.matchParentSize(), mv); Tag(fmtDur(v.duration)) }
    }, tail = tail ?: { IconBtn(Icons.Rounded.MoreHoriz, "More", tint = BW.dim) { Peek.video(ctx, v) { onClick() } } }, onLong = { Peek.video(ctx, v) { onClick() } }, onClick = onClick)
}

/** big picture, name under it */
@Composable
private fun FeedCard(v: Video, kind: String, why: String?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val (t0, ch) = videoLines(v, kind)
    val ep = if (kind == "tv") rememberEpName(v) else null
    Column(Pad.tap({ Peek.video(ctx, v) { onClick() } }, onClick).padding(bottom = 18.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(R12)) { VideoThumb(v, Modifier.matchParentSize(), kind == "mtv"); Tag(fmtTime(v.duration)) }
        T(cap(if (ep != null) "S%02d E%02d · %s".format(v.parsed.season ?: 0, v.parsed.episode ?: 0, ep) else t0), Modifier.padding(top = 8.dp), 16, bold = true, max = 2)
        Sub(listOf(ch, VideoKinds.label(kind), videoAgo(v.added * 1000)).filter { it.isNotBlank() }.distinct().joinToString(" · "))
        if (why != null) Sub(cap(why), size = 12)
    }
}

/** the whole collection as a random feed that learns from what you finish or skip */
@Composable
private fun ForYou(vm: MusicViewModel, seed: Long, again: () -> Unit) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    var chip by rememberSaveable { mutableStateOf("all") }
    val artists = remember(vm.songs.value) { MvPick.artists(vm.songs.value) }
    val ver = MvPick.version.intValue + TvPick.version.intValue
    val movies = remember(videos, ver) { VideoKinds.movieIds(ctx) }
    val kinds = remember(videos, artists, ver) { videos.associate { it.id to VideoKinds.of(ctx, it, artists, movies) } }
    val picks = remember(videos, seed, kinds) {
        val perShow = HashMap<String, Int>() // a show gives a few episodes, not all of them
        Recommender.rank(ctx, videos, kinds, seed).filter { p -> !p.v.parsed.isEpisode || (perShow.merge(p.v.parsed.title.lowercase(), 1, Int::plus) ?: 0) <= 3 }
    }
    val shown = remember(picks, chip) { picks.filter { p -> if (chip == "all") !Recommender.isShort(p.v) else kinds[p.v.id] == chip } }
    val shorts = remember(picks) { picks.map { it.v }.filter { Recommender.isShort(it) }.take(30) }
    val fresh = remember(videos) { videos.sortedByDescending { it.added }.take(12) }
    val list = rememberLazyListState()
    LaunchedEffect(seed, chip) { list.scrollToItem(0) }
    LazyColumn(state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Chips(listOf("all" to "All", "tv" to "TV", "movie" to "Movies", "mtv" to "MTV", "other" to "Others"), chip, Modifier.padding(bottom = 12.dp)) { chip = it }
            AllFormatsBanner(vm)
        }
        if (videos.isEmpty()) item { Empty("No videos found on this phone") }
        if (chip == "all") {
            if (shorts.isNotEmpty()) item {
                Section("Shorts", Pad)
                Shelf(shorts, 3) { i, v, m -> Card(videoLines(v, kinds[v.id] ?: "other").first, null, m, 9f / 16f, { Peek.video(ctx, v) { ShortsActivity.open(ctx, shorts, i) } }, { ShortsActivity.open(ctx, shorts, i) }) { VideoPoster(v, Modifier.matchParentSize()) } }
            }
            if (fresh.isNotEmpty()) item {
                Section("New on your phone", Pad)
                Shelf(fresh, 2) { _, v, m -> Card(videoLines(v, kinds[v.id] ?: "other").first, videoAgo(v.added * 1000), m, 16f / 9f, { Peek.video(ctx, v) { playFeed(ctx, v) } }, { playFeed(ctx, v) }) {
                    VideoThumb(v, Modifier.matchParentSize(), kinds[v.id] == "mtv"); Tag(fmtDur(v.duration)) } }
            }
        }
        if (shown.isNotEmpty()) item { Section("Recommended", Pad.padding(bottom = 4.dp), "New mix") { again() } }
        if (shown.isEmpty() && videos.isNotEmpty()) item { Empty("Nothing here yet") }
        itemsIndexed(shown, key = { _, p -> p.v.id }) { _, p -> FeedCard(p.v, kinds[p.v.id] ?: "other", p.why) { playFeed(ctx, p.v) } }
    }
}

/** what you stopped half way, at the top of TV and Movies */
@Composable
private fun ContinueRow(videos: List<Video>, names: (Video) -> String?) {
    val ctx = LocalContext.current
    val list = remember(videos, WatchVersion.intValue) { resumeList(ctx, videos) }
    if (list.isEmpty()) return
    Column(Modifier.padding(bottom = 8.dp)) {
        Section("Continue watching", Pad.padding(bottom = 2.dp))
        Shelf(list, 2) { _, r, m -> val name = names(r.v) ?: r.label
            val go = { VideoActivity.open(ctx, r.v, if (r.v.parsed.isEpisode) VideoQueue.label(r.v) else name, if (r.v.parsed.isEpisode) VideoQueue.Then.SHOW else VideoQueue.Then.MIX) }
            Card(name, cap(r.sub), m, 16f / 9f, { Peek.video(ctx, r.v) { go() } }, { go() }) { VideoThumb(r.v, Modifier.matchParentSize()) } }
    }
}

/** Continue (where you stopped) and From start; a plain Play when it hasn't been started */
@Composable
private fun PlayButtons(v: Video, name: String, extra: (@Composable (Modifier) -> Unit)? = null, go: () -> Unit) {
    val ctx = LocalContext.current
    val at = remember(v.id, WatchVersion.intValue) { ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).getLong(v.id.toString(), 0) }
    if (at > 5000) {
        Btn("Continue$name · ${fmtTime(at)}", Pad.fillMaxWidth(), Icons.Rounded.PlayArrow, onClick = go)
        Row(Pad.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("From start", Modifier.weight(1f), Icons.Rounded.Replay, false) { VideoQueue.restart = true; go() }
            extra?.invoke(Modifier.weight(1f))
        }
    } else Row(Pad, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Btn("Play$name", Modifier.weight(1f), Icons.Rounded.PlayArrow, onClick = go)
        extra?.invoke(Modifier.weight(1f))
    }
}

@Composable
private fun Shows(shows: List<List<Video>>, vm: MusicViewModel, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    if (shows.isEmpty()) { Empty(if (vm.videos.value.isEmpty()) "No videos found on this phone" else "No TV shows found"); return }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        item { ContinueRow(remember(shows) { shows.flatten() }) { VideoTabCache.shows[it.parsed.title]?.name } }
        grid(shows, 3) { eps, m ->
            val name = eps[0].parsed.title
            val t by produceState(VideoTabCache.shows[name], name) { value = VideoMeta.show(ctx, name)?.also { VideoTabCache.shows[name] = it } ?: value }
            Card(t?.name ?: name, "${eps.size} episodes", m, 2f / 3f, onClick = { open(Screen.Show(name)) }) {
                if (t?.poster != null) AsyncImage(t!!.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize()) else VideoThumb(eps[0], Modifier.matchParentSize()) }
        }
    }
}

@Composable
private fun Movies(s: Sorted, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
        if (!s.checked) item { Sub("Checking your videos…", Pad.padding(bottom = 10.dp)) }
        if (s.movies.isEmpty() && s.checked) item { Empty("No movies found") }
        if (s.movies.isNotEmpty() && Prefs(ctx).tmdbKey.isBlank()) item { Sub("For posters, cast and info, add a free TMDB key in Settings, Videos", Pad.padding(bottom = 12.dp), max = 2) }
        if (s.movies.isNotEmpty()) item { ContinueRow(s.movies) { s.found[it.id]?.name } }
        grid(s.movies, 3) { v, m ->
            val t = s.found[v.id]
            Card(t?.name ?: v.parsed.title, listOfNotNull(t?.year ?: v.parsed.year, fmtDur(v.duration)).joinToString(" · "), m, 2f / 3f, { Peek.video(ctx, v) { play(ctx, v) } }, { open(Screen.VideoInfo(v.id)) }) {
                if (t?.poster != null) { AsyncImage(t.poster, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize()); WatchBar(v, Modifier.align(Alignment.BottomStart)) }
                else VideoThumb(v, Modifier.matchParentSize()) }
        }
    }
}

/** music videos: search, sort, one singer, play all or shuffle */
@Composable
private fun Mtv(all: List<Video>) {
    val ctx = LocalContext.current
    if (all.isEmpty()) { Empty("No music videos found"); return }
    var q by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("artist") }
    val named = remember(all) { all.map { v -> val (a, t) = mvNames(v); Triple(v, a.ifBlank { "Unknown artist" }, t) } }
    val shown = remember(named, q, sort) {
        named.filter { (_, a, t) -> q.isBlank() || a.contains(q, true) || t.contains(q, true) }.let { l -> when (sort) {
            "newest" -> l.sortedByDescending { it.first.added }; "song" -> l.sortedBy { it.third.lowercase() }; else -> l.sortedWith(compareBy({ it.second.lowercase() }, { it.third.lowercase() })) } } }
    val singers = remember(named) { named.groupingBy { it.second }.eachCount().entries.sortedByDescending { it.value }.take(6).map { it.key to "${it.key} · ${it.value}" } }
    val state = rememberLazyListState(); val scope = rememberCoroutineScope()
    fun start(l: List<Video>, v: Video) { VideoQueue.playlist = l.map { it.id }; VideoActivity.open(ctx, v, mvNames(v).second, VideoQueue.Then.LIST) }
    val letters = remember(shown, sort) { if (sort == "newest") emptyMap() else shown.withIndex().groupBy { letterOf(if (sort == "song") it.value.third else it.value.second) }.mapValues { it.value.first().index } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Field(q, { q = it }, "Search ${all.size} music videos", Pad, icon = Icons.Rounded.Search, clear = true)
                Row(Pad.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Play all", Modifier.weight(1f), Icons.Rounded.PlayArrow) { shown.firstOrNull()?.let { start(shown.map { x -> x.first }, it.first) } }
                    Btn("Shuffle", Modifier.weight(1f), Icons.Rounded.Shuffle, false) { val l = shown.map { it.first }.shuffled(); l.firstOrNull()?.let { start(l, it) } }
                }
                Chips(listOf("artist" to "By artist", "song" to "By song", "newest" to "Newest"), sort) { sort = it }
                // the singers you have most of: tap to see only theirs, tap again for all
                Chips(singers, q, Modifier.padding(vertical = 10.dp)) { q = if (q == it) "" else it }
            }
            itemsIndexed(shown, key = { _, x -> x.first.id }) { _, (v, a, t) -> VideoRow(v, t, a, Modifier.padding(end = 18.dp), true) { start(shown.map { it.first }, v) } }
        }
        AzBar(letters) { scope.launch { state.scrollToItem(it + 1) } }
    }
}

@Composable
private fun Liked(vm: MusicViewModel, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val videos = vm.videos.value
    LaunchedEffect(VideoFavBus.tick.intValue) { vm.videoFavs.value = Prefs(ctx).videoFavs }
    val favs = vm.videoFavs.value.mapNotNull { k ->
        if (k.startsWith("v:")) videos.firstOrNull { it.id.toString() == k.drop(2) }?.let { k to it } else videos.firstOrNull { it.parsed.isEpisode && it.parsed.title.equals(k.drop(5), true) }?.let { k to it } }
    if (favs.isEmpty()) { Empty("Tap the heart under a video to keep it here"); return }
    val movies = remember(videos) { VideoKinds.movieIds(ctx) }
    fun all(shuffle: Boolean) { val l = favs.filter { it.first.startsWith("v:") }.map { it.second }.let { if (shuffle) it.shuffled() else it }; if (l.isNotEmpty()) { VideoQueue.playlist = l.map { it.id }; play(ctx, l[0], VideoQueue.Then.LIST) } }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Row(Pad.padding(top = 4.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Play all", Modifier.weight(1f), Icons.Rounded.PlayArrow) { all(false) }; Btn("Shuffle", Modifier.weight(1f), Icons.Rounded.Shuffle, false) { all(true) } } }
        itemsIndexed(favs, key = { _, f -> f.first }) { _, (k, v) ->
            val show = k.startsWith("show:"); val kind = if (show) "tv" else VideoKinds.of(ctx, v, emptySet(), movies)
            val (t, ch) = if (show) v.parsed.title to "Whole show" else videoLines(v, kind)
            VideoRow(v, cap(t), ch, mv = kind == "mtv", tail = { IconBtn(Icons.Rounded.Favorite, "Unlike") { toggleVideoFav(ctx, k) } }) { if (show) open(Screen.Show(v.parsed.title)) else playFeed(ctx, v) }
        }
    }
}

@Composable
private fun Hidden(vm: MusicViewModel) {
    val ctx = LocalContext.current
    val list = remember(vm.hiddenItems.value, vm.videos.value) { vm.hiddenList() }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        val n = vm.adultCount.value
        if (n > 0) item { Sub("$n ${if (n == 1) "video" else "videos"} marked 18+ stay out of every list", Pad.padding(bottom = 8.dp), max = 2) }
        if (list.isEmpty()) item { Empty("Nothing hidden. Videos you hide move here") }
        itemsIndexed(list, key = { _, v -> v.id }) { _, v ->
            VideoRow(v, v.parsed.title.ifBlank { v.name }, if (v.parsed.isEpisode) "S${v.parsed.season} E${v.parsed.episode}" else "Hidden", tail = {
                IconBtn(Icons.Rounded.Visibility, "Unhide") { vm.hideVideo("v:${v.id}", false); if (v.parsed.isEpisode) vm.hideVideo("show:${v.parsed.title.lowercase()}", false); toast(ctx, "Back in your videos") } }) { VideoActivity.open(ctx, v, v.parsed.title) }
        }
    }
}

/** picture, name and facts at the top of a movie, show or person */
@Composable
private fun InfoTop(pic: Any?, title: String, facts: String, thumb: Video? = null) {
    Row(Pad.padding(bottom = 14.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.width(120.dp).aspectRatio(2f / 3f).clip(R12)) { Pic(pic, Modifier.matchParentSize(), Icons.Rounded.Movie); if (pic == null && thumb != null) VideoThumb(thumb, Modifier.matchParentSize()) }
        Column(Modifier.padding(start = 16.dp)) { T(title, size = 22, bold = true, max = 4); Sub(facts, Modifier.padding(top = 4.dp), max = 3) }
    }
}

@Composable
private fun Cast(cast: List<CastMember>, open: (Screen) -> Unit) {
    if (cast.isEmpty()) return
    Section("Cast", Pad)
    Shelf(cast, 4) { _, c, m -> Column(m.tap { open(Screen.PersonView(c.personId)) }, horizontalAlignment = Alignment.CenterHorizontally) {
        Pic(c.photo, Modifier.size(76.dp), letter = c.name, round = true); T(c.name, Modifier.padding(top = 6.dp), 13); Sub(c.role, size = 12) } }
}

@Composable
private fun Fav(vm: MusicViewModel, key: String) { val on = vm.isFav(key); IconBtn(if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (on) "Unlike" else "Like", size = 28) { vm.toggleFav(key) } }

private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "").trim()

/** One movie or video: poster, info, cast, play. */
@Composable
fun VideoInfoScreen(id: Long, vm: MusicViewModel, open: (Screen) -> Unit, gone: () -> Unit) {
    val ctx = LocalContext.current
    // hidden (or removed) while this page was open: step back instead of staying blank
    val v = vm.videos.value.firstOrNull { it.id == id } ?: run { LaunchedEffect(id) { gone() }; return }
    var again by remember { mutableIntStateOf(0) }
    val t by produceState<Title?>(null, id, again) { value = VideoMeta.movieFor(ctx, v) }
    // TMDB marks it adult: hide it everywhere (the page then closes itself)
    LaunchedEffect(t) { if (t?.adult == true) vm.markAdult(v) }
    var searching by remember { mutableStateOf(false) }
    val (_, rename) = rememberRenamer { n -> toast(ctx, if (n > 0) "Renamed" else "The name already matches"); vm.loadVideos() }
    val scope = rememberCoroutineScope()
    fun renameFile() {
        val m = t
        if (v.parsed.isEpisode) scope.launch {
            val show = VideoMeta.show(ctx, v.parsed.title)
            val e = show?.let { VideoMeta.episodes(ctx, it) }?.firstOrNull { it.season == v.parsed.season && it.number == v.parsed.episode }
            if (show == null || e == null || e.name.isBlank()) toast(ctx, "Couldn't find this episode online")
            else rename(listOf(v to safe("%s - S%02dE%02d - %s".format(show.name, e.season, e.number, e.name)) + ".${v.ext}"))
        } else if (m != null) rename(listOf(v to safe("${m.name}${m.year?.let { " ($it)" } ?: ""}") + ".${v.ext}"))
        else toast(ctx, "Search for it online first")
    }
    SubPage("", {
        Fav(vm, "v:${v.id}")
        IconBtn(Icons.Rounded.MoreHoriz, "More") { Menu.show(null, listOf(
            Triple(Icons.Rounded.Search, if (t == null) "Search for its info online" else "Wrong movie? Search again") { searching = true },
            Triple(Icons.Rounded.Edit, "Rename the file to match") { renameFile() },
            Triple(Icons.Rounded.VisibilityOff, "Hide video") { vm.hideVideo("v:${v.id}") },
            Triple(Icons.Rounded.Delete, "Delete video") { Deleter.ask("video", listOf(v.uri)) })) }
    }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                InfoTop(t?.poster, t?.name ?: v.parsed.title, listOfNotNull(t?.year?.toString(), t?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, fmtDur(v.duration), t?.genres?.take(3)?.joinToString(", ")?.ifBlank { null }).joinToString(" · "), v)
                PlayButtons(v, "") { VideoActivity.open(ctx, v, t?.name ?: v.parsed.title) }
                if (searching) OnlineSearch(v) { searching = false; again++ }
                val about = t?.overview
                if (!about.isNullOrBlank()) T(about, Pad.padding(top = 16.dp), max = 20)
                else if (t == null) Sub(if (Prefs(ctx).tmdbKey.isBlank()) "Add a free TMDB key in Settings, Videos to find movie info online" else "Not found online. Use ⋯ to search for it", Pad.padding(top = 16.dp), max = 2)
                Cast(t?.cast ?: emptyList(), open)
                Sub(v.name, Pad.padding(top = 18.dp), max = 3, size = 12)
            }
        }
    }
}

/** Type words, pick the right movie (TMDB). Remembered for this file. */
@Composable
private fun OnlineSearch(v: Video, done: () -> Unit) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf(v.parsed.title) }
    var hits by remember { mutableStateOf<List<VideoMeta.Hit>?>(null) }
    val scope = rememberCoroutineScope()
    fun go() { scope.launch { hits = VideoMeta.searchMovies(ctx, q) } }
    LaunchedEffect(Unit) { go() }
    Column(Pad.padding(top = 16.dp)) {
        Field(q, { q = it }, "Movie name", icon = Icons.Rounded.Search, keys = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { go() }), tail = { IconBtn(Icons.Rounded.ArrowForward, "Search") { go() } })
        if (Prefs(ctx).tmdbKey.isBlank()) Sub("Needs a free TMDB key, in Settings, Videos", Modifier.padding(top = 6.dp))
        if (hits?.isEmpty() == true) Sub("Nothing found", Modifier.padding(top = 6.dp))
        hits?.forEach { h -> Item(h.name + (h.year?.let { " ($it)" } ?: ""), h.overview, subMax = 2, lead = { Pic(h.poster, Modifier.size(44.dp, 66.dp), Icons.Rounded.Movie) }) { VideoMeta.setPick(ctx, v, "tmdb:${h.id}"); done() } }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (VideoMeta.pick(ctx, v) != null) Btn("Forget my choice", main = false) { VideoMeta.setPick(ctx, v, null); done() }
            Btn("Close", main = false) { done() }
        }
    }
}

/** A TV show: info, then one season at a time as a list (yours playable, missing ones faded). */
@Composable
fun ShowScreen(name: String, vm: MusicViewModel, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val mine = remember(vm.videos.value, name, TvPick.version.intValue) { vm.videos.value.filter { it.parsed.isEpisode && it.parsed.title.equals(name, true) } }
    val t by produceState<Title?>(null, name) { value = VideoMeta.show(ctx, name) }
    var eps by remember { mutableStateOf<List<Episode>>(emptyList()) }
    LaunchedEffect(t) { t?.let { eps = VideoMeta.episodes(ctx, it) } }
    var onlyMine by rememberSaveable { mutableStateOf(true) }
    val (_, rename) = rememberRenamer { n -> toast(ctx, "Renamed $n files"); vm.loadVideos() }
    val have = remember(mine) { mine.associateBy { (it.parsed.season ?: 1) * 1000 + (it.parsed.episode ?: 0) } }
    val order = remember(mine) { mine.sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode })) }
    val list: List<Pair<Episode, Video?>> = remember(eps, mine, onlyMine) {
        val known = eps.map { it to have[it.season * 1000 + it.number] }
        val ids = known.mapNotNull { it.second?.id }.toSet()
        // episodes on the phone that the online list doesn't know are kept too
        val extra = order.filter { it.id !in ids }.map { Episode(it.parsed.season ?: 1, it.parsed.episode ?: 0, "", "", null, "") to it }
        (known.filter { !onlyMine || it.second != null } + extra).sortedWith(compareBy({ it.first.season }, { it.first.number }))
    }
    val seasons = remember(list) { list.map { it.first.season }.distinct().sorted() }
    // where you are in this show: the episode to go on with
    val next = remember(mine, WatchVersion.intValue) { resumeList(ctx, mine).firstOrNull()?.v ?: order.firstOrNull() }
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val season = (picked ?: next?.parsed?.season)?.takeIf { it in seasons } ?: seasons.firstOrNull()
    fun start(v: Video, e: Episode?) = VideoActivity.open(ctx, v, if (e == null) VideoQueue.label(v) else "${t?.name ?: name} · S${e.season}E${e.number}${if (e.name.isNotBlank()) " · ${e.name}" else ""}", VideoQueue.Then.SHOW)
    SubPage("", {
        Fav(vm, "show:$name")
        IconBtn(Icons.Rounded.MoreHoriz, "More") { Menu.show(null, buildList {
            if (eps.isNotEmpty()) add(Triple(Icons.Rounded.FilterList, if (onlyMine) "Show episodes I don't have" else "Show only my episodes") { onlyMine = !onlyMine })
            if (t != null && eps.isNotEmpty()) add(Triple(Icons.Rounded.Edit, "Rename my files to match") {
                rename(mine.mapNotNull { v -> eps.firstOrNull { it.season == v.parsed.season && it.number == v.parsed.episode }?.let { e -> v to safe("%s - S%02dE%02d - %s".format(t!!.name, e.season, e.number, e.name)) + ".${v.ext}" } }) })
            add(Triple(Icons.Rounded.VisibilityOff, "Hide show") { vm.hideVideo("show:${name.lowercase()}") })
        }) }
    }) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                InfoTop(t?.poster, t?.name ?: name, listOfNotNull(t?.year?.toString(), t?.rating?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }, "${mine.size} episodes on your phone").joinToString(" · "), mine.firstOrNull())
                if (next != null) PlayButtons(next, " S${next.parsed.season} E${next.parsed.episode}", { m ->
                    Btn("Random", m, Icons.Rounded.Shuffle, false) { mine.randomOrNull()?.let { start(it, null) } } }) { start(next, null) }
                var more by remember { mutableStateOf(false) }
                t?.overview?.takeIf { it.isNotBlank() }?.let { T(it, Pad.tap { more = !more }.padding(top = 16.dp), max = if (more) 40 else 3) }
                Cast(t?.cast ?: emptyList(), open)
                Section("Episodes", Pad)
                if (seasons.size > 1) Chips(seasons.map { "$it" to "Season $it" }, "$season", Modifier.padding(bottom = 6.dp)) { picked = it.toInt() }
            }
            itemsIndexed(list.filter { it.first.season == season }) { _, (e, v) ->
                Item("${e.number}. ${e.name.ifBlank { "Episode ${e.number}" }}", if (v == null) "Not on your phone" else listOf(fmtDur(v.duration), e.air).filter { it.isNotBlank() }.joinToString(" · "),
                    Pad.graphicsLayer { alpha = if (v != null) 1f else 0.45f }, titleMax = 2, lead = {
                        Box(Modifier.width(132.dp).aspectRatio(16f / 9f).clip(R8)) {
                            if (e.still != null) { Pic(e.still, Modifier.matchParentSize(), Icons.Rounded.Movie); v?.let { WatchBar(it, Modifier.align(Alignment.BottomStart)) } }
                            else if (v != null) VideoThumb(v, Modifier.matchParentSize()) else Pic(null, Modifier.matchParentSize(), Icons.Rounded.Movie)
                        }
                    }, onLong = v?.let { x -> { Peek.video(ctx, x) { start(x, e) } } }, onClick = { if (v != null) start(v, e) else toast(ctx, e.overview.ifBlank { "This episode isn't on your phone" }, true) })
            }
        }
    }
}

/** An actor: photo, bio and all their films and TV shows (the ones you have are marked). */
@Composable
fun PersonScreen(id: String, vm: MusicViewModel, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val p by produceState<Person?>(null, id) { value = VideoMeta.person(ctx, id) }
    val mine = remember(vm.videos.value) { vm.videos.value.associateBy { ArtistRepository.norm(it.parsed.title) } }
    var more by remember { mutableStateOf(false) }
    SubPage("") {
        val x = p ?: run { Empty("Loading…"); return@SubPage }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                InfoTop(x.photo, x.name, x.born?.takeIf { it.isNotBlank() }?.let { "Born $it" } ?: "")
                if (x.bio.isNotBlank()) T(x.bio, Pad.tap { more = !more }, max = if (more) 200 else 4)
                Section("Films and TV shows, ${x.credits.size}", Pad)
            }
            grid(x.credits, 3) { c, m ->
                val have = mine[ArtistRepository.norm(c.title)]
                Card(c.title, listOfNotNull(c.year?.toString(), c.role.takeIf { it.isNotBlank() }).joinToString(" · "), m, 2f / 3f, onClick = {
                    if (c.tv) open(Screen.Show(have?.parsed?.title ?: c.title)) else if (have != null) open(Screen.VideoInfo(have.id)) else toast(ctx, "This movie isn't on your phone") }) {
                    Pic(c.poster, Modifier.matchParentSize(), Icons.Rounded.Movie)
                    if (have != null) Tag("On phone", Alignment.TopStart)
                    if (c.tv) Tag("TV", Alignment.TopEnd)
                }
            }
        }
    }
}

/** Paste a link and play it; recent links are remembered. */
@Composable
fun StreamBox() {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf(Prefs(ctx).streamUrls) }
    fun go(u: String) { val x = u.trim(); if (x.isEmpty()) return; val l = listOf(x) + recent.filter { it != x }; Prefs(ctx).streamUrls = l; recent = l.take(10); VideoActivity.openUrl(ctx, x) }
    Column {
        Field(url, { url = it }, "Paste a link", keys = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri), actions = KeyboardActions(onGo = { go(url) }), tail = { IconBtn(Icons.Rounded.PlayArrow, "Play") { go(url) } })
        Sub("Video or audio files and live streams (HLS, DASH, RTSP, RTMP)", Modifier.padding(vertical = 6.dp), max = 2)
        recent.take(5).forEach { u -> Item(u, null) { go(u) } }
    }
}

/** Android only lists some video types; with all-files access Mosaic finds every format VLC plays. */
@Composable
private fun AllFormatsBanner(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(android.os.Environment.isExternalStorageManager()) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
            val now = android.os.Environment.isExternalStorageManager(); if (now && !ok) vm.loadVideos(); ok = now } }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (!ok) Item("Some videos missing?", "Allow file access so mkv, avi, rmvb and every other format show up", Pad, subMax = 2, lead = { RowIcon(Icons.Rounded.VideoFile) }, tail = { Icon(Icons.Rounded.ChevronRight, null, tint = BW.dim) }) {
        runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:${ctx.packageName}"))) }
            .onFailure { toast(ctx, "Couldn't open Android's settings") } }
}
