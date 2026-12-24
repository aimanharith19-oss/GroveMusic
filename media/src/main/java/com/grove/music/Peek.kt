package com.grove.music

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What a long press shows: picture, the item's details, and a few quick actions (like 3D Touch peek). */
class PeekData(
    val kind: String,
    val title: String,
    val sub: String,
    val image: Any?,
    /** 16:9 picture (videos) instead of a square / book cover */
    val ratio: Float = 1f,
    val rows: List<Pair<String, String>> = emptyList(),
    /** slower details (looked up online / cached), filled in while the card is open */
    val more: (suspend () -> PeekMore)? = null,
    val actions: List<Pair<String, () -> Unit>> = emptyList(),
)

class PeekMore(val rows: List<Pair<String, String>> = emptyList(), val about: String? = null)

object Peek {
    val shown = mutableStateOf<PeekData?>(null)
    fun show(d: PeekData) { shown.value = d }
    /** moves a video to hidden (set by the main screen) */
    var hide: ((String) -> Unit)? = null

    private fun dur(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    private fun ago(t: Long) = android.text.format.DateUtils.getRelativeTimeSpanString(t).toString()
    private fun hm(ms: Long): String { val m = ms / 60000; return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" }

    fun song(ctx: Context, s: Song, vm: MusicViewModel) {
        val all = vm.songs.value; val pin = "song:${s.id}"
        val artist = ArtistRepository.primary(s.artist)
        val lib = all.filter { it.album == s.album && s.album != "unknown album" }
        show(PeekData(
            kind = "SONG", title = s.title, sub = s.artist, image = s.artUri,
            rows = listOfNotNull(
                "artist" to s.artist,
                s.album.takeIf { it != "unknown album" }?.let { "album" to it },
                s.year.takeIf { it > 0 }?.let { "year" to it.toString() },
                Meta.genreOf(ctx, s).takeIf { it.isNotBlank() && !it.startsWith("unknown") }?.let { "genre" to it },
                lib.takeIf { it.size > 1 }?.let { "in your library" to "${it.size} songs from this album · ${hm(it.sumOf { x -> x.duration })}" },
            ),
            more = {
                val info = ArtistRepository.cached(ctx, artist) ?: ArtistRepository.load(ctx, artist)
                val rel = info?.releases?.firstOrNull { it.title.equals(s.album, true) }
                PeekMore(
                    rows = listOfNotNull(
                        rel?.let { "release" to listOf(it.type, it.year).filter { x -> x.isNotBlank() }.joinToString(" · ") }?.takeIf { it.second.isNotBlank() },
                        Meta.countryOf(ctx, s)?.let { "from" to it },
                        info?.releases?.size?.takeIf { it > 0 }?.let { "$artist has" to "$it releases" },
                    ),
                    about = info?.bio?.takeIf { it.isNotBlank() },
                )
            },
            actions = listOf(
                "Add to playlist" to { AddTo.target.value = listOf(s.id) },
                "Start radio from this song" to { vm.radio(s) },
                (if (vm.playlists.isLiked(s.id)) "Unlike" else "Like") to { vm.playlists.toggleLike(s.id); Unit },
                (if (vm.isPinned(pin)) "Unpin from Home" else "Pin to Home") to { vm.togglePin(pin) },
                "Go to $artist" to { HomeNav.screen.value = Screen.Artist(artist) },
                "Edit info and picture" to { vm.editTags?.invoke(s.id); Unit },
                "Delete" to { Deleter.ask("song", listOf(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, s.id))) },
            ),
        ))
    }

    fun video(ctx: Context, v: Video, open: () -> Unit) {
        val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).getLong(v.id.toString(), 0)
        show(PeekData(
            kind = if (v.parsed.isEpisode) "EPISODE" else "VIDEO",
            title = if (v.parsed.isEpisode) VideoQueue.label(v) else v.parsed.title.ifBlank { v.name },
            sub = "", image = v.uri, ratio = 16f / 9f,
            rows = listOfNotNull(
                "length" to dur(v.duration),
                pos.takeIf { it > 5000 }?.let { "watched" to "${dur(it)}" + if (v.duration > 0) " (${it * 100 / v.duration}%)" else "" },
            ),
            more = {
                val t = if (v.parsed.isEpisode) VideoMeta.show(ctx, v.parsed.title) else VideoMeta.movieFor(ctx, v)
                if (t == null) PeekMore() else PeekMore(
                    rows = listOfNotNull(
                        t.year?.let { "year" to it.toString() },
                        t.genres.takeIf { it.isNotEmpty() }?.let { "genre" to it.take(3).joinToString(", ") },
                        t.rating.takeIf { it > 0 }?.let { "rating" to "%.1f / 10".format(it) },
                        t.cast.takeIf { it.isNotEmpty() }?.let { "starring" to it.take(3).joinToString(", ") { c -> c.name } },
                    ),
                    about = t.overview.takeIf { it.isNotBlank() },
                )
            },
            actions = run {
                listOf((if (pos > 5000) "resume" else "play") to open,
                    (if (v.parsed.isEpisode) "Show details and episodes" else "Details and movie info") to { HomeNav.screen.value = if (v.parsed.isEpisode) Screen.Show(v.parsed.title) else Screen.VideoInfo(v.id) },
                    (if ("v:${v.id}" in Prefs(ctx).videoFavs) "Unlike" else "Like") to { toggleVideoFav(ctx, "v:${v.id}"); Unit },
                    "Hide" to { hide?.invoke("v:${v.id}"); Unit },
                    "delete" to { Deleter.ask("video", listOf(v.uri)) })
            },
        ))
    }

    fun comic(ctx: Context, b: BookRead) = show(PeekData(
        kind = "COMIC", title = b.title, sub = b.chapter, image = b.cover, ratio = 0.7f,
        rows = listOfNotNull(
            "last chapter" to b.chapter,
            b.lastRead.takeIf { it > 0 }?.let { "last read" to ago(it) },
            b.readMs.takeIf { it > 0 }?.let { "time on this chapter" to hm(it) },
        ),
        more = { withContext(Dispatchers.IO) {
            val h = Books.history(ctx).filter { it.mangaId == b.mangaId }
            PeekMore(listOfNotNull(
                ("chapters read" to h.size.toString()).takeIf { h.isNotEmpty() },
                h.sumOf { it.readMs }.takeIf { it > 0 }?.let { "total reading time" to hm(it) },
                Books.library(ctx).firstOrNull { it.id == b.mangaId }?.unread?.takeIf { it > 0 }?.let { "unread" to "$it chapters" },
            ))
        } },
        actions = listOf("continue" to { Books.openReader(ctx, b) }, "details" to { Books.openBook(ctx, b.mangaId) }),
    ))

    fun comic(ctx: Context, l: Books.Lib) = show(PeekData(
        kind = "COMIC", title = l.title, sub = if (l.unread > 0) "${l.unread} unread chapters" else "all caught up", image = l.cover, ratio = 0.7f,
        rows = listOf("unread" to l.unread.toString()),
        more = { withContext(Dispatchers.IO) {
            val h = Books.history(ctx).filter { it.mangaId == l.id }
            PeekMore(listOfNotNull(
                h.maxByOrNull { it.lastRead }?.let { "last read" to "${it.chapter} · ${ago(it.lastRead)}" },
                ("chapters read" to h.size.toString()).takeIf { h.isNotEmpty() },
                h.sumOf { it.readMs }.takeIf { it > 0 }?.let { "total reading time" to hm(it) },
            ))
        } },
        actions = listOf("open" to { Books.openBook(ctx, l.id) }),
    ))

    fun book(ctx: Context, name: String) {
        val t = BookTime(ctx).top.firstOrNull { it.first == name }
        show(PeekData(
            kind = "BOOK", title = name, sub = "from your book folders", image = null, ratio = 0.7f,
            rows = listOfNotNull(
                t?.second?.let { "reading time" to hm(it) },
                t?.third?.let { "progress" to "$it%" },
            ),
            more = { BookInfo.peek(ctx, name) },
            actions = listOf("open book tab" to { HomeNav.goto.value = "book" }),
        ))
    }
}

/** What you get from ⋯ or a long press: the picture, a few facts, and everything you can do with it. Tap outside to close. */
@Composable
fun PeekOverlay() {
    val d = Peek.shown.value
    var last by remember { mutableStateOf(d) }
    if (d != null) last = d
    val view = LocalView.current
    LaunchedEffect(d) { if (d != null) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) }
    Sheet(d != null, { Peek.shown.value = null }) {
        val x = last ?: return@Sheet
        var more by remember(x) { mutableStateOf(PeekMore()) }
        LaunchedEffect(x) { x.more?.let { f -> more = withContext(Dispatchers.IO) { runCatching { f() }.onFailure { android.util.Log.w("Mosaic", "details", it) }.getOrDefault(PeekMore()) } } }
        Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(x.image, if (x.ratio > 1.2f) Modifier.size(100.dp, 56.dp) else if (x.ratio < 1f) Modifier.size(56.dp, 80.dp) else Modifier.size(60.dp), letter = if (x.image == null) x.title else null)
            Column(Modifier.padding(start = 14.dp)) { T(x.title, size = 17, bold = true, max = 2); if (x.sub.isNotBlank()) Sub(x.sub) }
        }
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
            x.actions.forEach { (l, act) -> MenuRow(Menu.icon(l), cap(l), arrow = false) { Peek.shown.value = null; act() } }
            Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(BW.line))
            (x.rows + more.rows).distinctBy { it.first }.forEach { (k, v) -> Row(Modifier.padding(vertical = 3.dp)) { Sub(cap(k), Modifier.width(120.dp)); T(v, size = 13, max = 2) } }
            more.about?.let { Sub(it, Modifier.padding(top = 8.dp), max = 6) }
        }
    }
}
