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
        if (callingPackage != "org.canopy.launcher" && callingPackage != ctx.packageName) throw SecurityException("GroveMedia stats are for Grove Launcher")
        if (uri.lastPathSegment == "artist") { // artist photo by name, for the launcher's top artists list
            val c = MatrixCursor(arrayOf("art"), 1)
            val img = runCatching { ArtistRepository.cached(ctx, ArtistRepository.primary(uri.getQueryParameter("name") ?: ""))?.image }.getOrNull()
            c.addRow(arrayOf<Any?>(img?.takeIf { it.isNotBlank() }?.let { ArtProvider.url(it).toString() }))
            return c
        }
        val period = selection?.takeIf { it in setOf("today", "month", "year", "all") } ?: "month"
        // any failure goes back to the launcher with its reason (shown on the card), instead of a silent nothing
        return runCatching { stats(ctx, period) }.getOrElse { throw IllegalStateException("GroveMedia stats: " + it.javaClass.simpleName + " " + (it.message ?: "")) }
    }

    private fun stats(ctx: android.content.Context, period: String): Cursor {
        val music = Stats(StatsLog.read(ctx))
        val watch = Stats(StatsLog.readWatch(ctx))
        val comics = runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { Books.ReadStats(Books.history(ctx)) } } }.getOrNull()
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
            comics?.top?.firstOrNull()?.first?.title,
            book?.top?.firstOrNull()?.first,
            songArt, topArtist?.key, topArtist?.value ?: 0, artistArt,
            topSong?.let { info[it.first]?.first },
        ))
        return c
    }

    private fun title(ctx: android.content.Context, base: Uri, id: Long): String? = runCatching {
        ctx.contentResolver.query(android.content.ContentUris.withAppendedId(base, id), arrayOf(MediaStore.MediaColumns.TITLE, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) ?: it.getString(1) else null
        }
    }.getOrNull()

    /** song id → (artist, album id), in one query */
    private fun songInfo(ctx: android.content.Context, ids: List<Long>): Map<Long, Pair<String?, Long>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, Pair<String?, Long>>()
        runCatching {
            ids.chunked(500).forEach { part ->
                ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM_ID),
                    MediaStore.Audio.Media._ID + " IN (" + part.joinToString(",") + ")", null, null)?.use {
                    while (it.moveToNext()) out[it.getLong(0)] = it.getString(1) to it.getLong(2)
                }
            }
        }
        return out
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        val COLUMNS = arrayOf("period", "music_ms", "music_plays", "videos_ms", "videos_watched", "comics_ms", "comics_chapters",
            "book_ms", "books", "top_song", "top_song_plays", "top_video", "top_video_ms", "top_comic", "top_book",
            "top_song_art", "top_artist", "top_artist_plays", "top_artist_art", "top_song_artist")
    }
}
