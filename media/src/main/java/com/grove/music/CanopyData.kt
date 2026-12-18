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
        songCache?.takeIf { System.currentTimeMillis() - it.first < 60_000 }?.let { return it.second }
        return MusicRepository.query(ctx).also { songCache = System.currentTimeMillis() to it }
    }

    private fun dayNo(): Int = java.util.Calendar.getInstance().run { get(java.util.Calendar.YEAR) * 1000 + get(java.util.Calendar.DAY_OF_YEAR) }

    /** The home page's song lists, by name; also what Mosaic plays when Canopy taps a song in one ("canopy:<name>"). */
    fun songList(ctx: Context, name: String): List<Song> {
        val songs = songs(ctx)
        val byId = songs.associateBy { it.id }
        val plays = runCatching { StatsLog.read(ctx) }.getOrDefault(emptyList())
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

    fun home(ctx: Context): Cursor {
        val c = MatrixCursor(HOME_COLUMNS)
        for (sec in listOf("dial", "recent", "fresh", "rediscover")) for (s in songList(ctx, sec))
            c.addRow(arrayOf<Any?>(sec, "song", s.title, s.artist, ArtProvider.album(s.albumId).toString(), s.id, null))
        val vids = runCatching { MediaStatsProvider.videos(ctx) }.getOrDefault(emptyList())
        runCatching { resumeList(ctx, vids) }.getOrDefault(emptyList()).forEach { r ->
            val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).getLong(r.v.id.toString(), 0)
            c.addRow(arrayOf<Any?>("continue", "video", r.label, r.sub, ArtProvider.video(r.v.id).toString(), r.v.id, pos))
        }
        vids.sortedByDescending { it.added }.take(15).forEach { v ->
            c.addRow(arrayOf<Any?>("added", "video", v.parsed.title.ifBlank { v.name },
                if (v.parsed.isEpisode) "S%02dE%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0) else v.parsed.year?.toString(),
                ArtProvider.video(v.id).toString(), v.id, 0L))
        }
        runCatching { kotlinx.coroutines.runBlocking { Books.recent(ctx, 10) } }.getOrDefault(emptyList()).forEach { b ->
            c.addRow(arrayOf<Any?>("reading", "comic", b.title, b.chapter, coverUri(b.cover), b.mangaId, b.chapterId))
        }
        return c
    }

    fun videos(ctx: Context): Cursor {
        val c = MatrixCursor(VIDEO_COLUMNS)
        val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
        val saved = VideoTabCache.saved(ctx)
        for (v in MediaStatsProvider.videos(ctx)) {
            val k = if (v.parsed.isEpisode) "tv" else GroveFolders.kindOf(v) ?: if (v.id in saved) "movie" else "other"
            c.addRow(arrayOf<Any?>(v.id, k, v.parsed.title.ifBlank { v.name }, if (v.parsed.isEpisode) v.parsed.title else null,
                v.parsed.season, v.parsed.episode, v.parsed.year, v.duration, pos.getLong(v.id.toString(), 0), v.added, v.name))
        }
        return c
    }

    fun photos(ctx: Context): Cursor {
        val hidden = PhotoRepo.hidden(ctx)
        val c = MatrixCursor(PHOTO_COLUMNS)
        for (p in PhotoRepo.query(ctx)) if (PhotoRepo.folderOf(p) !in hidden)
            c.addRow(arrayOf<Any?>(p.id, p.taken, p.w, p.h, PhotoRepo.folderOf(p), if (p.fav) 1 else 0))
        return c
    }

    fun comics(ctx: Context): Cursor {
        val c = MatrixCursor(COMIC_COLUMNS)
        kotlinx.coroutines.runBlocking {
            runCatching { Books.recent(ctx, 15) }.getOrDefault(emptyList()).forEach { b ->
                c.addRow(arrayOf<Any?>("reading", b.mangaId, b.title, coverUri(b.cover), 0, b.chapter, b.chapterId, b.lastRead))
            }
            runCatching { Books.library(ctx) }.getOrDefault(emptyList()).forEach { l ->
                c.addRow(arrayOf<Any?>("library", l.id, l.title, coverUri(l.cover), l.unread, null, 0L, 0L))
            }
        }
        BookBridge.lastError?.let { c.addRow(arrayOf<Any?>("error", 0L, it, null, 0, null, 0L, 0L)) }
        return c
    }

    /** a comic cover: a file Mosaic saved, or a web address */
    private fun coverUri(cover: Any?): String? = when (cover) {
        is java.io.File -> ArtProvider.cover(cover.name).toString()
        is String -> ArtProvider.url(cover).toString()
        else -> null
    }

    /** Canopy's player saves where you stopped, so Mosaic continues from there too. */
    fun savePosition(ctx: Context, id: Long, pos: Long) {
        ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE).edit().putLong(id.toString(), pos).apply()
        ctx.getSharedPreferences("video_last", Context.MODE_PRIVATE).edit().putLong(id.toString(), System.currentTimeMillis()).apply()
    }
}
