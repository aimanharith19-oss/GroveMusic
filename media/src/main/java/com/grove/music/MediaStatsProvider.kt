package com.grove.music

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore

/**
 * Simple overall stats for Grove Launcher's feed card: time spent on music, videos, comics and books for a period
 * ("today", "month" (default), "year", "all" — pass it as the selection), plus the top item of each.
 * Only Grove Launcher may read it.
 */
class MediaStatsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val ctx = context ?: return null
        if (callingPackage != "org.canopy.launcher" && callingPackage != ctx.packageName) throw SecurityException("Mosaic stats are for Grove Launcher")
        if (uri.lastPathSegment == "artist") { // artist photo by name, for the launcher's top artists list
            val c = MatrixCursor(arrayOf("art"), 1)
            val img = runCatching { ArtistRepository.cached(ctx, ArtistRepository.primary(uri.getQueryParameter("name") ?: ""))?.image }.getOrNull()
            c.addRow(arrayOf<Any?>(img?.takeIf { it.isNotBlank() }?.let { ArtProvider.url(it).toString() }))
            return c
        }
        when (uri.lastPathSegment) { // Canopy's Media tab
            "now" -> return runCatching { now(ctx) }.getOrElse { throw IllegalStateException("Mosaic now playing: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
            "library" -> return runCatching { library(ctx) }.getOrElse { throw IllegalStateException("Mosaic library: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
            "poster" -> return poster(ctx, uri)
            // Canopy's Mosaic page (home, videos, photos, comics); music comes from the media browser
            "home" -> return runCatching { CanopyData.home(ctx, uri.getQueryParameter("part")) }.getOrElse { throw IllegalStateException("Mosaic home: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
            "videos" -> return runCatching { CanopyData.videos(ctx) }.getOrElse { throw IllegalStateException("Mosaic videos: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
            "photos" -> return runCatching { CanopyData.photos(ctx) }.getOrElse { throw IllegalStateException("Mosaic photos: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
            "comics" -> return runCatching { CanopyData.comics(ctx) }.getOrElse { throw IllegalStateException("Mosaic comics: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
        }
        val period = selection?.takeIf { it in setOf("today", "month", "year", "all") } ?: "month"
        // any failure goes back to the launcher with its reason (shown on the card), instead of a silent nothing
        return runCatching { stats(ctx, period) }.getOrElse { throw IllegalStateException("Mosaic stats: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
    }

    private fun stats(ctx: android.content.Context, period: String): Cursor {
        val music = Stats(StatsLog.read(ctx))
        val watch = Stats(StatsLog.readWatch(ctx))
        val comics = runCatching { ComicTime(ctx) }.getOrNull()
        val book = runCatching { BookTime(ctx) }.getOrNull()
        fun ms(s: Stats) = when (period) { "today" -> s.todayMs; "month" -> s.monthMs; "year" -> s.yearMs; else -> s.totalMs }
        val topSong = music.top(period, 1).firstOrNull()
        val topVideo = watch.top(period, 1).firstOrNull()
        // pictures for the launcher: the top song's album cover and the top artist's photo (served by ArtProvider)
        val songs = music.top(period, 9999)
        val info = songInfo(ctx, songs.map { it.first })
        val songArt = topSong?.let { info[it.first]?.second }?.let { ArtProvider.album(it).toString() }
        val byArtist = HashMap<String, Int>()
        for ((id, plays, _) in songs) info[id]?.first?.takeIf { it.isNotBlank() && it != "<unknown>" }?.let { a ->
            val n = ArtistRepository.primary(a); byArtist[n] = (byArtist[n] ?: 0) + plays }
        val topArtist = byArtist.maxByOrNull { it.value }
        val artistArt = topArtist?.let { runCatching { ArtistRepository.cached(ctx, it.key)?.image }.getOrNull() }
            ?.takeIf { it.isNotBlank() }?.let { ArtProvider.url(it).toString() }
        val c = MatrixCursor(COLUMNS, 1)
        c.addRow(arrayOf<Any?>(
            period,
            ms(music), music.top(period, 9999).sumOf { it.second },
            ms(watch), watch.top(period, 9999).size,
            comics?.of(period) ?: 0L, comics?.chapters ?: 0,
            book?.of(period) ?: 0L, book?.top?.size ?: 0,
            topSong?.let { title(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it.first) }, topSong?.second ?: 0,
            topVideo?.let { title(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.first) }, topVideo?.third ?: 0L,
            comics?.top?.firstOrNull()?.title,
            book?.top?.firstOrNull()?.first,
            songArt, topArtist?.key, topArtist?.value ?: 0, artistArt,
            topSong?.let { info[it.first]?.first },
        ))
        return c
    }

    /** What's playing now: one "music" row and/or one "video" row. */
    private fun now(ctx: android.content.Context): Cursor {
        val c = MatrixCursor(NOW_COLUMNS, 2)
        val p = PlaybackService.live
        if (p != null) {
            // the player may only be read on its own (main) thread
            val row = arrayOfNulls<Any?>(NOW_COLUMNS.size)
            val done = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    val item = p.currentMediaItem
                    if (item != null) {
                        val md = item.mediaMetadata
                        row[0] = "music"; row[1] = md.title?.toString(); row[2] = md.artist?.toString()
                        row[4] = if (p.isPlaying) 1 else 0; row[5] = p.currentPosition; row[6] = p.duration.coerceAtLeast(0)
                        row[7] = item.mediaId.substringAfterLast("::").toLongOrNull() ?: 0L
                    }
                } finally { done.countDown() }
            }
            done.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (row[0] != null) {
                val id = row[7] as Long
                songInfo(ctx, listOf(id))[id]?.second?.let { row[3] = ArtProvider.album(it).toString() }
                c.addRow(row)
            }
        }
        val vid = VideoNow.id.longValue
        if (vid != 0L) {
            val v = runCatching { videos(ctx).firstOrNull { it.id == vid } }.getOrNull()
            val sub = v?.let { if (it.parsed.isEpisode) "Season %d · Episode %d".format(it.parsed.season ?: 0, it.parsed.episode ?: 0) else it.parsed.year?.toString() }
            c.addRow(arrayOf<Any?>("video", v?.parsed?.title ?: VideoNow.title.value, sub, ArtProvider.video(vid).toString(),
                if (VideoNow.playing.value) 1 else 0, 0L, v?.duration ?: 0L, vid))
        }
        return c
    }

    /** Every TV show (one row per show) and every movie, like Mosaic's video tab. */
    private fun library(ctx: android.content.Context): Cursor {
        val all = videos(ctx)
        val c = MatrixCursor(LIB_COLUMNS)
        all.filter { it.parsed.isEpisode }.groupBy { it.parsed.title.lowercase() }.values
            .sortedBy { it[0].parsed.title.lowercase() }.forEach { eps ->
                val f = eps[0]
                c.addRow(arrayOf<Any?>("tv", f.parsed.title, f.parsed.year, eps.size, eps.mapNotNull { it.parsed.season }.distinct().size,
                    eps.maxOf { it.added }, f.parsed.title, f.id))
            }
        val saved = VideoTabCache.saved(ctx)
        all.filter { v -> !v.parsed.isEpisode && GroveFolders.kindOf(v).let { k -> k == "movie" || (k == null && v.id in saved) } }
            .sortedBy { it.parsed.title.lowercase() }.forEach { v ->
                c.addRow(arrayOf<Any?>("movie", v.parsed.title, v.parsed.year, 1, 0, v.added, v.id.toString(), v.id))
            }
        return c
    }

    /** A poster picture for one show (?show=name) or movie (?movie=videoId), looked up once and cached by Mosaic. */
    private fun poster(ctx: android.content.Context, uri: Uri): Cursor {
        val c = MatrixCursor(arrayOf("art"), 1)
        val url = runCatching {
            kotlinx.coroutines.runBlocking {
                uri.getQueryParameter("show")?.let { name -> (VideoTabCache.shows[name] ?: VideoMeta.show(ctx, name)?.also { VideoTabCache.shows[name] = it })?.poster }
                    ?: uri.getQueryParameter("movie")?.toLongOrNull()?.let { id -> videos(ctx).firstOrNull { it.id == id }?.let { VideoMeta.movieFor(ctx, it)?.poster } }
            }
        }.getOrNull()
        val id = uri.getQueryParameter("movie")?.toLongOrNull()
        c.addRow(arrayOf<Any?>(url?.takeIf { it.isNotBlank() }?.let { ArtProvider.url(it).toString() } ?: id?.let { ArtProvider.video(it).toString() }))
        return c
    }

    private fun title(ctx: android.content.Context, base: Uri, id: Long): String? = titles.getOrPut("$base/$id") { titleNow(ctx, base, id) ?: "" }.ifEmpty { null }
    private fun titleNow(ctx: android.content.Context, base: Uri, id: Long): String? = runCatching {
        ctx.contentResolver.query(android.content.ContentUris.withAppendedId(base, id), arrayOf(MediaStore.MediaColumns.TITLE, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) ?: it.getString(1) else null
        }
    }.getOrNull()

    /** song id → (artist, album id), in one query */
    private fun songInfo(ctx: android.content.Context, ids: List<Long>): Map<Long, Pair<String?, Long>> {
        if (ids.isEmpty()) return emptyMap()
        // remembered: the launcher asks often (now playing), and each ask to Android's media store is a system call
        val out = HashMap<Long, Pair<String?, Long>>()
        ids.forEach { id -> infoCache[id]?.let { out[id] = it } }
        val missing = ids.filter { it !in out }
        if (missing.isEmpty()) return out
        runCatching {
            missing.chunked(500).forEach { part ->
                ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM_ID),
                    MediaStore.Audio.Media._ID + " IN (" + part.joinToString(",") + ")", null, null)?.use {
                    while (it.moveToNext()) (it.getString(1) to it.getLong(2)).let { p -> out[it.getLong(0)] = p; infoCache[it.getLong(0)] = p }
                }
            }
        }
        if (infoCache.size > 20_000) infoCache.clear()
        return out
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    /** Canopy's video player saving where you stopped (content://…/position with id and position). */
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val ctx = context ?: return 0
        if (callingPackage != "org.canopy.launcher" && callingPackage != ctx.packageName) throw SecurityException("only Canopy")
        if (uri.lastPathSegment != "position" || values == null) return 0
        val id = values.getAsLong("id") ?: return 0
        CanopyData.savePosition(ctx, id, values.getAsLong("position") ?: 0L)
        return 1
    }

    companion object {
        /** the phone's videos, kept a minute so the Media tab's many poster lookups don't each rescan */
        @Volatile private var vids: Pair<Long, List<Video>>? = null
        private val infoCache = java.util.concurrent.ConcurrentHashMap<Long, Pair<String?, Long>>()
        private val titles = java.util.concurrent.ConcurrentHashMap<String, String>()
        fun videos(ctx: android.content.Context): List<Video> {
            vids?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
            return VideoRepository.query(ctx).also { vids = System.currentTimeMillis() to it }
        }
        val NOW_COLUMNS = arrayOf("kind", "title", "subtitle", "art", "playing", "position", "duration", "id")
        val LIB_COLUMNS = arrayOf("kind", "title", "year", "episodes", "seasons", "added", "key", "id")
        val COLUMNS = arrayOf("period", "music_ms", "music_plays", "videos_ms", "videos_watched", "comics_ms", "comics_chapters",
            "book_ms", "books", "top_song", "top_song_plays", "top_video", "top_video_ms", "top_comic", "top_book",
            "top_song_art", "top_artist", "top_artist_plays", "top_artist_art", "top_song_artist")
    }
}
