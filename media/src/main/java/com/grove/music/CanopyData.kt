package com.grove.music

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor

/**
 * Mosaic's library as plain rows for Canopy's Mosaic page (the launcher draws it in its own style).
 * Only Canopy can ask (MediaStatsProvider checks the caller). Music lists themselves come from the
 * media browser (the same tree Android Auto uses); this covers what the browser doesn't: the home page,
 * videos, photos, comics and books.
 */
object CanopyData {
    val HOME_COLUMNS = arrayOf("section", "kind", "title", "subtitle", "art", "id", "extra")
    val VIDEO_COLUMNS = arrayOf("id", "kind", "title", "show", "season", "episode", "year", "duration", "position", "added", "name")
    val PHOTO_COLUMNS = arrayOf("id", "taken", "w", "h", "folder", "fav")
    val COMIC_COLUMNS = arrayOf("section", "id", "title", "art", "unread", "chapter", "chapterId", "lastRead")

    @Volatile private var songCache: Pair<Long, List<Song>>? = null
    fun songs(ctx: Context): List<Song> {
        songCache?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
        return MusicRepository.query(ctx).also { songCache = System.currentTimeMillis() to it }
    }

    @Volatile private var playCache: Pair<Long, List<Play>>? = null
    private fun plays(ctx: Context): List<Play> {
        playCache?.takeIf { System.currentTimeMillis() - it.first < 2 * 60_000 }?.let { return it.second }
        return runCatching { StatsLog.read(ctx) }.getOrDefault(emptyList()).also { playCache = System.currentTimeMillis() to it }
    }

    /** Answers kept a short while, so flipping tabs on Canopy's page is instant (rows, rebuilt into a fresh cursor). */
    private val memo = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Array<Any?>>>>()
    private fun cached(key: String, cols: Array<String>, ttl: Long, make: () -> List<Array<Any?>>): Cursor {
        val rows = memo[key]?.takeIf { System.currentTimeMillis() - it.first < ttl }?.second ?: make().also { memo[key] = System.currentTimeMillis() to it }
        return MatrixCursor(cols, rows.size).apply { rows.forEach { addRow(it) } }
    }

    /** Comics live in another database that may still be starting: never wait long for it. */
    private fun <T> quick(ms: Long, def: T, f: suspend () -> T): T =
        runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(ms) { f() } } }.getOrNull() ?: def

    private fun dayNo(): Int = java.util.Calendar.getInstance().run { get(java.util.Calendar.YEAR) * 1000 + get(java.util.Calendar.DAY_OF_YEAR) }

    /** The home page's song lists, by name; also what Mosaic plays when Canopy taps a song in one ("canopy:<name>"). */
    fun songList(ctx: Context, name: String): List<Song> {
        val songs = songs(ctx)
        val byId = songs.associateBy { it.id }
        val plays = plays(ctx)
        return when (name) {
            "dial" -> {
                val pinned = Prefs(ctx).pins.filter { it.startsWith("song:") }.mapNotNull { byId[it.substringAfter(':').toLongOrNull()] }
                val auto = plays.groupBy { it.id }.entries.sortedByDescending { e -> e.value.sumOf { it.ms } }.mapNotNull { byId[it.key] }
                val fill = auto.ifEmpty { songs.shuffled(kotlin.random.Random(dayNo())).take(12) }
                (pinned + fill).distinctBy { it.id }.take(12)
            }
            "recent" -> plays.sortedByDescending { it.ts }.mapNotNull { byId[it.id] }.distinctBy { it.id }.take(15)
            "rediscover" -> {
                val last = plays.groupBy { it.id }.mapValues { e -> e.value.maxOf { it.ts } }
                val cutoff = System.currentTimeMillis() - 30L * 86_400_000
                songs.filter { (last[it.id] ?: 0L) < cutoff }.shuffled(kotlin.random.Random(dayNo())).take(30)
            }
            "fresh" -> {
                val cutoff = System.currentTimeMillis() / 1000 - 30L * 86_400
                songs.filter { it.added >= cutoff }.sortedByDescending { it.added }.take(30)
            }
            else -> emptyList()
        }
    }

    /** The home page in parts ("music", "video", "reading"), so Canopy shows each as soon as it's ready; null = all. */
    fun home(ctx: Context, part: String?): Cursor = cached("home:$part", HOME_COLUMNS, 90_000) {
        val out = ArrayList<Array<Any?>>()
        if (part == null || part == "music") for (sec in listOf("dial", "recent", "fresh", "rediscover")) for (s in songList(ctx, sec))
            out += arrayOf<Any?>(sec, "song", s.title, s.artist, ArtProvider.album(s.albumId).toString(), s.id, null)
        if (part == null || part == "video") {
            val vids = runCatching { MediaStatsProvider.videos(ctx) }.getOrDefault(emptyList())
            val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
            runCatching { resumeList(ctx, vids) }.getOrDefault(emptyList()).forEach { r ->
                out += arrayOf<Any?>("continue", "video", r.label, r.sub, ArtProvider.video(r.v.id).toString(), r.v.id, pos.getLong(r.v.id.toString(), 0))
            }
            vids.sortedByDescending { it.added }.take(15).forEach { v ->
                out += arrayOf<Any?>("added", "video", v.parsed.title.ifBlank { v.name },
                    if (v.parsed.isEpisode) "S%02dE%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0) else v.parsed.year?.toString(),
                    ArtProvider.video(v.id).toString(), v.id, 0L)
            }
        }
        if (part == null || part == "reading") quick(3000, emptyList<BookRead>()) { Books.recent(ctx, 10) }.forEach { b ->
            out += arrayOf<Any?>("reading", "comic", b.title, b.chapter, coverUri(b.cover), b.mangaId, b.chapterId)
        }
        out
    }

    fun videos(ctx: Context): Cursor = cached("videos", VIDEO_COLUMNS, 90_000) {
        val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
        val saved = VideoTabCache.saved(ctx)
        MediaStatsProvider.videos(ctx).map { v ->
            val k = if (v.parsed.isEpisode) "tv" else GroveFolders.kindOf(v) ?: if (v.id in saved) "movie" else "other"
            arrayOf<Any?>(v.id, k, v.parsed.title.ifBlank { v.name }, if (v.parsed.isEpisode) v.parsed.title else null,
                v.parsed.season, v.parsed.episode, v.parsed.year, v.duration, pos.getLong(v.id.toString(), 0), v.added, v.name)
        }
    }

    fun photos(ctx: Context): Cursor = cached("photos", PHOTO_COLUMNS, 5 * 60_000) {
        val hidden = PhotoRepo.hidden(ctx)
        PhotoRepo.query(ctx).filter { PhotoRepo.folderOf(it) !in hidden }
            .map { p -> arrayOf<Any?>(p.id, p.taken, p.w, p.h, PhotoRepo.folderOf(p), if (p.fav) 1 else 0) }
    }

    fun comics(ctx: Context): Cursor = cached("comics", COMIC_COLUMNS, 90_000) {
        val out = ArrayList<Array<Any?>>()
        quick(4000, emptyList<BookRead>()) { Books.recent(ctx, 15) }.forEach { b ->
            out += arrayOf<Any?>("reading", b.mangaId, b.title, coverUri(b.cover), 0, b.chapter, b.chapterId, b.lastRead)
        }
        quick(4000, emptyList<Books.Lib>()) { Books.library(ctx) }.forEach { l ->
            out += arrayOf<Any?>("library", l.id, l.title, coverUri(l.cover), l.unread, null, 0L, 0L)
        }
        BookBridge.lastError?.let { out += arrayOf<Any?>("error", 0L, it, null, 0, null, 0L, 0L) }
        out
    }

    /** A video's place changed (Canopy's player): the lists showing it are read again next time. */
    fun forgetVideos() { memo.remove("videos"); memo.remove("home:video"); memo.remove("home:null") }

    /** a comic cover: a file Mosaic saved, or a web address */
    private fun coverUri(cover: Any?): String? = when (cover) {
        is java.io.File -> ArtProvider.cover(cover.name).toString()
        is String -> ArtProvider.url(cover).toString()
        else -> null
    }

    /** Canopy's player saves where you stopped, so Mosaic continues from there too. */
    fun savePosition(ctx: Context, id: Long, pos: Long) {
        forgetVideos()
        ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).edit().putLong(id.toString(), pos).apply()
        ctx.getSharedPreferences("video_last", Context.MODE_PRIVATE).edit().putLong(id.toString(), System.currentTimeMillis()).apply()
    }
}
