package com.grove.music

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

private fun hrs(ms: Long): String = if (ms >= 3_600_000) "%.1f h".format(ms / 3_600_000f) else "${ms / 60_000} min"
private val PERIODS = listOf("today" to "Today", "month" to "This month", "year" to "This year", "all" to "All time")
private val Pad = Modifier.padding(horizontal = Edge)

/** My stats: everything, your taste, then music, videos, comics and books */
@Composable
fun StatsPage(vm: MusicViewModel) {
    var sub by rememberTab("stats", "all")
    SubPage("My stats") {
        val tabs = listOf("all" to "All", "for you" to "Taste", "music" to "Music", "videos" to "Videos", "comics" to "Comics", "book" to "Books")
        TextTabs(tabs, sub) { sub = it }
        SwipeTabs(tabs.map { it.first }, sub, { sub = it }, Modifier.weight(1f)) { s ->
            when (s) {
                "for you" -> TasteStats(vm); "music" -> MusicStats(vm); "videos" -> VideoStats(vm); "comics" -> ComicStats(); "book" -> BookStats(); else -> AllStats(vm)
            }
        }
    }
}

/** a big number with a word under it */
@Composable
private fun Num(v: String, label: String, modifier: Modifier = Modifier) = Column(modifier) { T(v, size = 20, bold = true); Sub(label, size = 12) }

@Composable
private fun Nums(l: List<Pair<String, String>>) = Column(Pad) { l.chunked(2).forEach { r -> Row(Modifier.padding(vertical = 8.dp)) { r.forEach { Num(it.first, it.second, Modifier.weight(1f)) } } } }

@Composable
private fun PeriodNums(today: Long, month: Long, year: Long, all: Long) = Nums(listOf(hrs(today) to "Today", hrs(month) to "This month", hrs(year) to "This year", hrs(all) to "All time"))

/** bar chart, oldest to newest; the last bar is the current day or month */
@Composable
private fun Bars(v: List<Long>, from: String, to: String) {
    val max = (v.maxOrNull() ?: 0L).coerceAtLeast(1)
    Column(Pad) {
        Row(Modifier.fillMaxWidth().height(96.dp).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
            v.forEachIndexed { i, x -> Box(Modifier.weight(1f).fillMaxHeight((x.toFloat() / max).coerceAtLeast(0.02f)).clip(androidx.compose.foundation.shape.RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                .background(if (i == v.lastIndex) BW.fg else BW.dim.copy(alpha = 0.55f))) }
        }
        Row(Modifier.padding(top = 4.dp)) { Sub(from, Modifier.weight(1f), size = 12); Sub(to, size = 12) }
    }
}

/** share of a whole: word, line, value */
@Composable
private fun Share(label: String, frac: Float, value: String? = null) = Row(Pad.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
    T(label, Modifier.width(120.dp), 14); Line(if (frac > 0f) frac.coerceAtLeast(0.02f) else 0f, Modifier.weight(1f), 6.dp)
    if (value != null) Sub(value, Modifier.width(72.dp).wrapContentWidth(Alignment.End))
}

/** numbered row of a top list */
@Composable
private fun Rank(n: Int, title: String, sub: String?, value: String, pic: @Composable () -> Unit, onClick: (() -> Unit)? = null) =
    Item(title, sub, Pad, lead = { Row(verticalAlignment = Alignment.CenterVertically) { T("$n", Modifier.width(28.dp), 15, if (n <= 3) BW.fg else BW.dim, bold = n <= 3); pic() } }, tail = { Sub(value, Modifier.padding(start = 10.dp)) }, onClick = onClick)

private class AllData(val music: Stats, val watch: Stats, val comics: ComicTime, val book: BookTime)

@Composable
private fun AllStats(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var d by remember { mutableStateOf<AllData?>(null) }
    var period by rememberTab("stats_period", "month")
    LaunchedEffect(Unit) { d = withContext(Dispatchers.IO) { AllData(Stats(StatsLog.read(ctx)), Stats(StatsLog.readWatch(ctx)), ComicTime(ctx), BookTime(ctx)) } }
    val x = d ?: run { Empty("Loading…"); return }
    fun ms(s: Stats) = when (period) { "today" -> s.todayMs; "month" -> s.monthMs; "year" -> s.yearMs; else -> s.totalMs }
    val parts = listOf("Music" to ms(x.music), "Videos" to ms(x.watch), "Comics" to x.comics.of(period), "Books" to x.book.of(period))
    val total = parts.sumOf { it.second }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Chips(PERIODS, period) { period = it }
            Column(Pad.padding(top = 20.dp, bottom = 10.dp)) { T(hrs(total), size = 40, bold = true); Sub("Total time in Mosaic") }
            parts.forEach { (l, v) -> Share(l, if (total > 0) v.toFloat() / total else 0f, hrs(v)) }
            Nums(listOf("${x.music.top(period, 9999).sumOf { it.second }}" to "Songs played", "${x.watch.top(period, 9999).size}" to "Videos watched", "${x.comics.chapters}" to "Chapters read", "${x.book.started}" to "Books started"))
            Section("Your top", Pad)
            x.music.top(period, 1).firstOrNull()?.let { (id, n, _) -> vm.song(id.toString())?.let { s -> Item(s.title, "Song · $n plays", Pad, lead = { Pic(s.artUri, Modifier.size(52.dp)) }) } }
            x.watch.top(period, 1).firstOrNull()?.let { (id, _, m) -> vm.videos.value.firstOrNull { it.id == id }?.let { v -> Item(v.parsed.title, "Video · ${hrs(m)}", Pad, lead = { VideoPoster(v, Modifier.size(52.dp).clip(R8)) }) } }
            x.comics.top.firstOrNull()?.let { c -> Item(c.title, "Comic · ${c.chapters} chapters · ${hrs(c.ms)}", Pad, lead = { Pic(c.cover, Modifier.size(52.dp), Icons.AutoMirrored.Rounded.MenuBook) }) }
            x.book.top.firstOrNull()?.let { (t, m, _) -> Item(t, "Book · ${hrs(m)}", Pad, lead = { Pic(null, Modifier.size(52.dp), Icons.Rounded.Book) }) }
            if (total == 0L) Sub("Nothing yet in this period", Pad)
        }
    }
}

@Composable
private fun VideoStats(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var st by remember { mutableStateOf<Stats?>(null) }
    LaunchedEffect(Unit) { st = withContext(Dispatchers.IO) { Stats(StatsLog.readWatch(ctx)) } }
    val w = st ?: run { Empty("Loading…"); return }
    if (w.all.isEmpty()) { Empty("Watch something and your video stats show up here"); return }
    val vids = remember(vm.videos.value) { vm.videos.value.associateBy { it.id } }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item { PeriodNums(w.todayMs, w.monthMs, w.yearMs, w.totalMs); Section("Most watched", Pad) }
        itemsIndexed(w.top("all", 10)) { i, (id, _, ms) -> val v = vids[id]
            Rank(i + 1, v?.parsed?.title ?: "Removed video", v?.takeIf { it.parsed.isEpisode }?.let { "S${it.parsed.season} E${it.parsed.episode}" }, hrs(ms), {
                if (v != null) VideoPoster(v, Modifier.size(40.dp, 56.dp).clip(R8)) else Pic(null, Modifier.size(40.dp, 56.dp), Icons.Rounded.Movie) })
        }
    }
}

/** Comics: kept by Mosaic's own reading log, so it opens straight away. */
@Composable
private fun ComicStats() {
    val ctx = LocalContext.current
    var c by remember { mutableStateOf<ComicTime?>(null) }
    LaunchedEffect(Unit) {
        c = withContext(Dispatchers.IO) { ComicTime(ctx) }
        // first time: bring in what was read before (from the comic history), in the background
        val sp = ctx.getSharedPreferences("grove_comics", Context.MODE_PRIVATE)
        if (!sp.getBoolean("imported", false)) {
            val h = withContext(Dispatchers.IO) { runCatching { Books.history(ctx) }.onFailure { android.util.Log.w("Mosaic", "comic history", it) }.getOrDefault(emptyList()) }
            if (h.isNotEmpty()) withContext(Dispatchers.IO) {
                h.forEach { r -> ComicLog.add(ctx, r.mangaId, r.title, (r.cover as? String), r.chapterId, r.chapter, 0) }
                h.groupBy { it.mangaId }.forEach { (id, l) -> sp.edit().putLong("time:$id", sp.getLong("time:$id", 0) + l.sumOf { it.readMs }).putLong("last:$id", l.maxOf { it.lastRead }).apply() }
                h.filter { it.lastRead > 0 && it.readMs > 0 }.groupBy { java.time.Instant.ofEpochMilli(it.lastRead).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() }
                    .forEach { (d, l) -> sp.edit().putLong("day:$d", sp.getLong("day:$d", 0) + l.sumOf { it.readMs }).apply() }
                sp.edit().putBoolean("imported", true).apply()
                c = ComicTime(ctx)
            }
        }
    }
    val x = c ?: run { Empty("Loading…"); return }
    if (x.comics == 0) { Empty("Read a chapter and your comic stats show up here"); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            PeriodNums(x.today, x.month, x.year, x.total)
            Sub("${x.chapters} chapters from ${x.comics} comics", Pad)
            Bars(x.daily.map { it.second }, "2 weeks ago", "Today")
            Section("Most read", Pad)
        }
        itemsIndexed(x.top) { i, b -> Rank(i + 1, b.title, "${b.chapters} chapters" + (b.chapter?.let { " · last: $it" } ?: ""), hrs(b.ms), { Pic(b.cover, Modifier.size(40.dp, 56.dp), Icons.AutoMirrored.Rounded.MenuBook) }) { Books.openBook(ctx, b.id) } }
    }
}

@Composable
private fun BookStats() {
    val ctx = LocalContext.current
    var b by remember { mutableStateOf<BookTime?>(null) }
    LaunchedEffect(Unit) { b = withContext(Dispatchers.IO) { BookTime(ctx) } }
    val x = b ?: run { Empty("Loading…"); return }
    if (x.started == 0) { Empty("Open a book and your reading stats show up here"); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            PeriodNums(x.today, x.month, x.year, x.total)
            Sub("${x.started} books started, ${x.finished} finished", Pad)
            Bars(x.daily.map { it.second }, "2 weeks ago", "Today")
            Section("Most read", Pad)
        }
        itemsIndexed(x.top) { i, (t, ms, pr) -> Rank(i + 1, t, pr?.let { "$it% read" }, hrs(ms), { Pic(null, Modifier.size(40.dp, 56.dp), Icons.Rounded.Book) }) }
    }
}

@Composable
private fun MusicStats(vm: MusicViewModel) {
    val ctx = LocalContext.current
    var st by remember { mutableStateOf<Stats?>(null) }
    var period by remember { mutableStateOf("month") }
    var chart by remember { mutableStateOf("days") }
    LaunchedEffect(Unit) { while (true) { st = withContext(Dispatchers.IO) { Stats(StatsLog.read(ctx)) }; kotlinx.coroutines.delay(60_000) } }
    val s = st ?: run { Empty("Loading…"); return }
    if (s.all.isEmpty()) { Empty("Play some music and your listening stats show up here"); return }
    val top = s.top(period)
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            PeriodNums(s.todayMs, s.monthMs, s.yearMs, s.totalMs)
            Section("Listening", Pad, if (chart == "days") "By month" else "By day") { chart = if (chart == "days") "months" else "days" }
            Bars((if (chart == "days") s.lastDays(30) else s.lastMonths()).map { it.second }, if (chart == "days") "30 days ago" else "12 months ago", if (chart == "days") "Today" else "This month")
            s.top("all", 1).firstOrNull()?.let { (id, n, ms) -> vm.song(id.toString())?.let { so ->
                Section("Favourite song", Pad); Item(so.title, "${so.artist} · $n plays · ${hrs(ms)}", Pad, lead = { Pic(so.artUri, Modifier.size(64.dp)) }) } }
            Section("Records", Pad)
            listOf(Triple("Best day", Calendar.DAY_OF_YEAR, "d MMM yyyy"), Triple("Best month", Calendar.MONTH, "MMMM yyyy"), Triple("Best year", Calendar.YEAR, "yyyy")).forEach { (l, f, fmt) ->
                s.best(f)?.let { (ts, ms) -> Row(Pad.padding(vertical = 8.dp)) { Sub(l, Modifier.width(110.dp), size = 15); T(java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault()).format(java.util.Date(ts)), Modifier.weight(1f)); T(hrs(ms), bold = true) } } }
            Section("Top 10", Pad)
            Chips(PERIODS, period, Modifier.padding(bottom = 6.dp)) { period = it }
            if (top.isEmpty()) Sub("Nothing played in this period", Pad.padding(vertical = 10.dp))
        }
        itemsIndexed(top) { i, (id, n, ms) -> val so = vm.song(id.toString())
            Rank(i + 1, so?.title ?: "Removed song", so?.artist, "$n plays · ${hrs(ms)}", { Pic(so?.artUri, Modifier.size(44.dp)) }) }
    }
}

/** what Mosaic has learned about your taste, and the songs it picks for you */
@Composable
private fun TasteStats(vm: MusicViewModel) {
    val ctx = LocalContext.current
    val songs = vm.songs.value
    var prof by remember { mutableStateOf<Taste.Profile?>(null) }
    var picks by remember { mutableStateOf<List<Taste.Pick>>(emptyList()) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(songs, again) { withContext(Dispatchers.IO) { picks = Taste.recommend(ctx, songs); prof = Taste.profile(ctx, songs) } }
    val p = prof ?: run { Empty("Learning…"); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Sub(if (p.listens == 0) "Play some music: the more you listen, the better the picks get" else "Learned from ${p.listens} listens and ${p.skips} skips", Pad, max = 2)
            listOf("Genres" to p.genres, "Artists" to p.artists, "Decades" to p.decades.map { "${it.first}s" to it.second }).forEach { (t, l) ->
                if (l.isNotEmpty()) { Section(t, Pad); l.forEach { (k, v) -> Share(cap(k), v.toFloat()) } } }
            Section("What matters most to you", Pad)
            val mx = p.weights.values.maxOrNull() ?: 1.0
            p.weights.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                Share(when (k) { "song" -> "Favourite songs"; "time" -> "Time of day"; "session" -> "Played together"; else -> "Same $k" }, (v / mx).toFloat()) }
            if (picks.isNotEmpty()) {
                Section("Picked for you", Pad, "Refresh") { again++ }
                Btn("Play all", Pad.padding(bottom = 6.dp), Icons.Rounded.PlayArrow) { vm.playRadio?.invoke(picks.map { it.song }) }
            }
        }
        itemsIndexed(picks) { i, pk -> SongRow(pk.song, "${pk.song.artist} · ${pk.why}") { vm.playRadio?.invoke(picks.drop(i).map { it.song }) } }
    }
}
