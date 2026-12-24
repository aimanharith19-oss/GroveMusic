package com.grove.music

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val track: Int,
    val duration: Long,
    val uri: Uri,
    val path: String?,
    val mime: String?,
    val displayName: String,
    val genre: String,
    val year: Int = 0,
    /** when the file arrived on the phone (epoch seconds) */
    val added: Long = 0,
) {
    val folder: String get() = path?.substringBeforeLast('/', "")?.ifEmpty { null } ?: "unknown folder"
    /** album cover; songs with no album use their own embedded picture, never another song's cover */
    val artUri: Uri get() = if (album == "unknown album")
        Uri.parse("content://media/external/audio/media/$id/albumart")
    else ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)
    val format: String get() = formatOf(mime, displayName)
}

fun formatOf(mime: String?, name: String?): String {
    val ext = name?.substringAfterLast('.', "")?.uppercase().orEmpty()
    return when {
        mime?.contains("flac") == true || ext == "FLAC" -> "FLAC"
        ext.length in 1..4 -> ext
        else -> mime?.substringAfter('/')?.uppercase().orEmpty()
    }
}

fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id.toString())
    .setUri(uri)
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title).setArtist(artist).setAlbumTitle(album).setGenre(genre)
            .setArtworkUri(artUri)
            .setExtras(Bundle().apply {
                putString("path", path); putString("name", displayName)
                putString("fmt", format); putLong("dur", duration)
            })
            .build()
    ).build()

object MusicRepository {
    fun query(ctx: Context): List<Song> {
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.DATE_ADDED,
        ) + (if (android.os.Build.VERSION.SDK_INT >= 30) arrayOf("genre") else emptyArray())
        val sel = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE '%flac%'"
        val out = ArrayList<Song>()
        ctx.contentResolver.query(base, cols, sel, null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE")?.use { c ->
            fun s(col: String): String? = c.getColumnIndex(col).let { if (it < 0) null else c.getString(it) }
            fun l(col: String): Long = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) 0L else c.getLong(it) }
            while (c.moveToNext()) {
                val id = l(MediaStore.Audio.Media._ID)
                val name = s(MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
                out += Song(
                    id = id,
                    title = s(MediaStore.Audio.Media.TITLE)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    artist = s(MediaStore.Audio.Media.ARTIST).clean("unknown artist"),
                    album = s(MediaStore.Audio.Media.ALBUM).clean("unknown album"),
                    albumId = l(MediaStore.Audio.Media.ALBUM_ID),
                    track = (l(MediaStore.Audio.Media.TRACK) % 1000).toInt(),
                    duration = l(MediaStore.Audio.Media.DURATION),
                    uri = ContentUris.withAppendedId(base, id),
                    path = s(MediaStore.Audio.Media.DATA),
                    mime = s(MediaStore.Audio.Media.MIME_TYPE),
                    displayName = name,
                    genre = s("genre").clean("unknown genre"),
                    year = l(MediaStore.Audio.Media.YEAR).toInt().takeIf { it in 1900..2100 } ?: 0,
                    added = l(MediaStore.Audio.Media.DATE_ADDED),
                )
            }
        }
        // DSD: wrap any Android indexed, then add the ones it didn't (and the picked DSD folders)
        val names = HashSet<String>()
        val fixed = out.map { if (Dsd.isDsdName(it.displayName)) { names += it.displayName; it.copy(uri = Dsd.wrap(it.uri, it.displayName), mime = "audio/dsd") } else it }
        return (fixed + runCatching { Dsd.songs(ctx) }.getOrDefault(emptyList()).filter { it.displayName !in names }).sortedBy { it.title.lowercase() }
    }

    private fun String?.clean(def: String) =
        if (this.isNullOrBlank() || this == "<unknown>") def else this.trim()
}

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    val playlists = PlaylistStore.get(app)
    val mixSalt = androidx.compose.runtime.mutableIntStateOf(prefs.mixSalt)
    init {
        // a TV show choice changed (••• or long press): read the videos again so shows / movies regroup
        viewModelScope.launch { androidx.compose.runtime.snapshotFlow { TvPick.version.intValue }.collect { if (it > 0) loadVideos() } }
    }
    /** start a radio from a song (seed first, then a related random mix) */
    var playRadio: ((List<Song>) -> Unit)? = null
    var editTags: ((Long) -> Unit)? = null
    fun radio(seed: Song) { playRadio?.invoke(Radio.build(seed, songs.value)) }
    fun newMixes() { mixSalt.intValue++; prefs.mixSalt = mixSalt.intValue }
    val songs = mutableStateOf<List<Song>>(emptyList())
    /** every folder that contains music, with its song count (hidden ones included) */
    val folders = mutableStateOf<List<Pair<String, Int>>>(emptyList())
    val hidden = mutableStateOf(prefs.hiddenFolders)
    val loading = mutableStateOf(false)
    /** bumps whenever a new artist picture/info lands in the cache */
    val artistTick = androidx.compose.runtime.mutableIntStateOf(0)
    private var all: List<Song> = emptyList()
    private var byId: Map<String, Song> = emptyMap()

    fun song(id: String?): Song? = id?.let { byId[it] }

    /** music + videos + books (re-read folders) + new comic chapters */
    fun rescanAll(ctx: android.content.Context) {
        // ask Android to index newly copied files first
        val roots = listOf(android.os.Environment.DIRECTORY_MUSIC, android.os.Environment.DIRECTORY_MOVIES, android.os.Environment.DIRECTORY_DOWNLOADS)
            .map { android.os.Environment.getExternalStoragePublicDirectory(it).absolutePath }
        runCatching { android.media.MediaScannerConnection.scanFile(ctx, roots.toTypedArray(), null) { _, _ -> } }
        load(); loadVideos()
        BookBridge.tick.intValue++
        BookBridge.rescan?.invoke(ctx)
        android.widget.Toast.makeText(ctx, "Rescanning music, videos and books… new comic chapters are being checked", android.widget.Toast.LENGTH_LONG).show()
    }

    fun load() = viewModelScope.launch {
        loading.value = true
        all = withContext(Dispatchers.IO) { runCatching { MusicRepository.query(getApplication()) }.getOrDefault(emptyList()) }
        byId = all.associateBy { it.id.toString() }
        ArtistRepository.learn(all)
        folders.value = all.groupingBy { mainFolder(it.folder) }.eachCount().toList().sortedBy { it.first.lowercase() }
        apply()
        loading.value = false
        syncArtists()
        autoFix()
    }

    private var autoRan = false
    /** once per app start: songs with missing info get it from the internet automatically (each song tried once) */
    private fun autoFix() {
        val app = getApplication<Application>()
        if (autoRan || !Prefs(app).autoTags) return
        autoRan = true
        viewModelScope.launch {
            kotlinx.coroutines.delay(8000)
            val sp = app.getSharedPreferences("grove", Context.MODE_PRIVATE)
            // songs that weren't found are tried again every few days (the internet may have been off)
            if (System.currentTimeMillis() - sp.getLong("autotag_since", 0) > 3 * 86_400_000L)
                sp.edit().remove("autotag_tried").putLong("autotag_since", System.currentTimeMillis()).apply()
            val tried = sp.getStringSet("autotag_tried", emptySet()) ?: emptySet()
            renameAll()
            val list = findMissing().filter { it.id.toString() !in tried }.take(80)
            if (list.isEmpty()) return@launch
            sp.edit().putStringSet("autotag_tried", tried + list.map { it.id.toString() }).apply()
            fixMissing(list)
        }
    }

    /** "Artist - Title.ext" for a song, safe as a file name */
    private fun infoName(artist: String, title: String, ext: String): String? {
        if (title.isBlank() || artist.isBlank() || artist == "unknown artist") return null
        val n = "${ArtistRepository.primary(artist)} - $title".replace(Regex("""[\\/:*?"<>|]+"""), " ").replace(Regex("\\s+"), " ").trim().take(150)
        return "$n.$ext"
    }

    /** rename the file to match the song's info (needs "all files" access, so no prompt for each song) */
    private suspend fun renameToInfo(s: Song, artist: String, title: String): Boolean = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        if (!Prefs(app).autoRename || android.os.Build.VERSION.SDK_INT < 30 || !android.os.Environment.isExternalStorageManager()) return@withContext false
        val ext = s.displayName.substringAfterLast('.', "mp3")
        val name = infoName(artist, title, ext) ?: return@withContext false
        if (name.equals(s.displayName, ignoreCase = true)) return@withContext false
        val f = java.io.File(s.path ?: return@withContext false)
        val t = java.io.File(f.parentFile, name)
        if (t.exists()) return@withContext false
        val ok = runCatching { f.renameTo(t) }.getOrDefault(false)
        if (ok) android.media.MediaScannerConnection.scanFile(app, arrayOf(f.path, t.path), null, null)
        ok
    }

    /** every song whose file name doesn't match its info gets renamed "Artist - Title" */
    suspend fun renameAll(): Int {
        var n = 0
        songs.value.forEach { s -> if (renameToInfo(s, s.artist, s.title)) n++ }
        if (n > 0) { delay(3000); load() }
        return n
    }

    // ── fix songs with missing info (no cover / unknown artist or album) ──
    val fixJob = mutableStateOf<Pair<Int, Int>?>(null)
    val fixResult = mutableStateOf<String?>(null)
    var missingCache: List<Song> = emptyList()

    suspend fun findMissing(): List<Song> = withContext(Dispatchers.IO) {
        val r = getApplication<Application>().contentResolver
        songs.value.filter { s ->
            val noArt = runCatching { r.openFileDescriptor(s.artUri, "r")?.use { false } ?: true }.getOrDefault(true)
            noArt || s.artist == "unknown artist" || s.album == "unknown album"
        }
    }

    fun fixMissing(list: List<Song>) {
        if (fixJob.value != null || list.isEmpty()) return
        viewModelScope.launch {
            var fixed = 0
            list.forEachIndexed { i, s ->
                fixJob.value = i to list.size
                // 1. by its sound (most accurate: works even when the name / tags are wrong)
                val heard = withContext(Dispatchers.IO) { runCatching { Fingerprint.identify(getApplication(), s) }.getOrNull() }
                if (heard != null) {
                    val m = runCatching { TagEditor.search("${heard.title} ${ArtistRepository.primary(heard.artist)}") }.getOrDefault(emptyList()).firstOrNull { m ->
                        ArtistRepository.norm(m.tags.title) == ArtistRepository.norm(heard.title) }
                    val cur = TagEditor.current(s)
                    val tags = cur.copy(title = heard.title, artist = heard.artist,
                        album = heard.album.ifBlank { m?.tags?.album ?: cur.album }, albumArtist = m?.tags?.albumArtist ?: heard.artist.substringBefore(","),
                        track = cur.track.ifBlank { m?.tags?.track.orEmpty() }, year = m?.tags?.year ?: cur.year,
                        genre = if (s.genre == "unknown genre") m?.tags?.genre ?: cur.genre else cur.genre)
                    val cover = m?.coverUrl?.let { TagEditor.download(it) }
                    if (TagEditor.write(getApplication(), s, tags, cover).isSuccess) { fixed++; renameToInfo(s, tags.artist, tags.title) }
                    return@forEachIndexed
                }
                // 2. by name: tags, or the file name ("01. Artist - Title (Official Video) [320kbps]" → Artist, Title)
                val unknownArtist = s.artist.isBlank() || s.artist == "unknown artist" || s.artist == "<unknown>"
                val fromFile = mvNamesOf(s.displayName.substringBeforeLast('.').replace(Regex("""(?i)\s*[\[(]\s*\d{2,3}\s*k(bps)?\s*[\])]"""), ""))
                val rawTitle = s.title.takeIf { it.isNotBlank() && !it.equals(s.displayName.substringBeforeLast('.'), true) }
                val title = mvNamesOf(rawTitle ?: fromFile.second).second.ifBlank { fromFile.second }
                val artist = if (unknownArtist) fromFile.first else ArtistRepository.primary(s.artist)
                fun close(a: String, b: String) = ArtistRepository.norm(a).let { x -> val y = ArtistRepository.norm(b); x.isNotEmpty() && y.isNotEmpty() && (x == y || x.contains(y) || y.contains(x)) }
                val queries = listOfNotNull(
                    if (artist.isNotBlank()) "artist:\"$artist\" track:\"$title\"" else null,
                    if (artist.isNotBlank()) "$artist $title" else null,
                    title)
                var match: OnlineMatch? = null
                for (q in queries) {
                    val hits = runCatching { TagEditor.search(q) }.getOrDefault(emptyList())
                    match = hits.firstOrNull { m -> close(m.tags.title, title) && (artist.isBlank() || close(m.tags.artist, artist)) }
                        ?: hits.firstOrNull { m -> artist.isNotBlank() && close(m.tags.artist, artist) && ArtistRepository.norm(m.tags.title).startsWith(ArtistRepository.norm(title).take(6)) }
                    if (match != null) break
                }
                if (match != null) {
                    val cur = TagEditor.current(s)
                    val tags = cur.copy(
                        title = if (rawTitle == null) match.tags.title else cur.title.ifBlank { match.tags.title },
                        artist = if (unknownArtist) match.tags.artist else cur.artist,
                        album = if (s.album == "unknown album") match.tags.album else cur.album,
                        albumArtist = match.tags.albumArtist, track = cur.track.ifBlank { match.tags.track },
                        year = match.tags.year, genre = if (s.genre == "unknown genre") match.tags.genre else cur.genre)
                    val cover = match.coverUrl?.let { TagEditor.download(it) }
                    if (TagEditor.write(getApplication(), s, tags, cover).isSuccess) { fixed++; renameToInfo(s, tags.artist, tags.title) }
                }
            }
            fixJob.value = null
            fixResult.value = "fixed $fixed of ${list.size} songs" + if (fixed < list.size) " · the rest weren't found online" else ""
            load()
        }
    }

    /** genre/country lookups */
    val metaSync = mutableStateOf<Pair<Int, Int>?>(null)
    val metaTick = androidx.compose.runtime.mutableIntStateOf(0)

    /** (done, total) while artist info is downloading, null when idle */
    val artistSync = mutableStateOf<Pair<Int, Int>?>(null)
    private var syncing = false

    /** fetch & keep info + pictures for every artist at once, so artist pages work offline */
    fun syncArtists() {
        if (syncing) return
        syncing = true
        viewModelScope.launch {
            val names = songs.value.flatMap { ArtistRepository.split(it.artist) }.distinctBy { ArtistRepository.key(it) }
            ArtistRepository.syncAll(getApplication(), names) { d, t ->
                artistSync.value = if (t == 0 || d >= t) null else d to t
                if (d % 5 == 0 || d == t) artistTick.intValue++
            }
            artistSync.value = null; artistTick.intValue++
            // genre per album + country per singer, kept for offline
            Meta.sync(getApplication(), songs.value) { d, t -> metaSync.value = if (d >= t) null else d to t; if (d % 10 == 0) metaTick.intValue++ }
            metaSync.value = null; metaTick.intValue++
            // official track order for every album, kept for offline
            songs.value.distinctBy { it.albumId }.forEach { AlbumOrder.load(getApplication(), it.album, it.artist) }
            syncing = false
        }
    }

    fun artistNames() = songs.value.flatMap { ArtistRepository.split(it.artist) }.distinctBy { ArtistRepository.key(it) }

    val preferFlac = mutableStateOf(prefs.preferFlac)

    val videos = mutableStateOf<List<Video>>(emptyList())
    val videoFavs = mutableStateOf(prefs.videoFavs)
    fun isFav(k: String) = k in videoFavs.value
    fun toggleFav(k: String) { val l = if (k in videoFavs.value) videoFavs.value - k else listOf(k) + videoFavs.value; videoFavs.value = l; prefs.videoFavs = l }
    /** every folder with videos (count), hidden ones included */
    val videoFolders = mutableStateOf<List<Pair<String, Int>>>(emptyList())
    val hiddenVideo = mutableStateOf(prefs.hiddenVideoFolders)
    private var allVideos: List<Video> = emptyList()
    fun loadVideos() = viewModelScope.launch {
        allVideos = withContext(Dispatchers.IO) { runCatching { VideoRepository.query(getApplication()) }.getOrDefault(emptyList()) }
        videoFolders.value = allVideos.groupingBy { mainFolder(it.folder) }.eachCount().toList().sortedBy { it.first.lowercase() }
        applyVideos()
    }
    val hiddenItems = mutableStateOf(prefs.hiddenVideos)
    /** last item hidden, for the "moved to hidden · undo" bar */
    val lastHidden = mutableStateOf<String?>(null)
    /** hidden videos (single ones and whole shows) */
    fun hiddenList(): List<Video> { val items = hiddenItems.value
        return allVideos.filter { v -> !isAdultVideo(v) && ("v:${v.id}" in items || (v.parsed.isEpisode && "show:${v.parsed.title.lowercase()}" in items)) } }
    fun hideVideo(k: String, hide: Boolean = true) {
        if (hide) lastHidden.value = k
        val h = if (hide) hiddenItems.value + k else hiddenItems.value - k
        hiddenItems.value = h; prefs.hiddenVideos = h; applyVideos()
    }
    /** adult videos: hidden everywhere (not even in "hidden"), only counted */
    val adultCount = mutableStateOf(0)
    fun isAdultVideo(v: Video) = Adult.isAdultName(v.name) || Adult.isAdultName(v.folder.substringAfterLast('/')) || "v:${v.id}" in prefs.adultVideos
    fun markAdult(v: Video) { prefs.adultVideos = prefs.adultVideos + "v:${v.id}"; applyVideos() }
    private fun applyVideos() {
        val h = hiddenVideo.value; val items = hiddenItems.value
        val adult = allVideos.filter { isAdultVideo(it) }.mapTo(HashSet()) { it.id }
        adultCount.value = adult.size
        videos.value = allVideos.filter { v -> v.id !in adult && !inHidden(v.folder, h) && "v:${v.id}" !in items &&
            !(v.parsed.isEpisode && "show:${v.parsed.title.lowercase()}" in items) }
        VideoQueue.all = videos.value
    }
    fun setVideoFolder(folder: String, show: Boolean) {
        val h = if (show) hiddenVideo.value - folder else hiddenVideo.value + folder
        hiddenVideo.value = h; prefs.hiddenVideoFolders = h; applyVideos()
    }

    // ── speed dial pins: "song:<id>", "album:<albumId>", "artist:<name>", "playlist:<id>" ──
    val pins = mutableStateOf(prefs.pins)
    fun isPinned(k: String) = k in pins.value
    fun togglePin(k: String) {
        val l = if (k in pins.value) pins.value - k else (listOf(k) + pins.value).take(12)
        pins.value = l; prefs.pins = l
    }

    fun setPreferFlac(on: Boolean) { preferFlac.value = on; prefs.preferFlac = on; apply() }

    fun setHidden(folder: String, hide: Boolean) {
        val h = if (hide) hidden.value + folder else hidden.value - folder
        hidden.value = h; prefs.hiddenFolders = h; apply()
    }

    private fun apply() { songs.value = visibleSongs(all, hidden.value, preferFlac.value) }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE)
    var accent: Int
        get() = sp.getInt("accent", 0xFF0050EF.toInt())
        set(v) = sp.edit().putInt("accent", v).apply()
    var lyricsFolder: String?
        get() = sp.getString("lyrics_folder", null)
        set(v) = sp.edit().putString("lyrics_folder", v).apply()
    var onlineLyrics: Boolean
        get() = sp.getBoolean("online_lyrics", true)
        set(v) = sp.edit().putBoolean("online_lyrics", v).apply()
    fun saveQueue(ids: List<String>, index: Int, pos: Long) =
        sp.edit().putString("q_ids", ids.joinToString(",")).putInt("q_idx", index).putLong("q_pos", pos).apply()
    fun saveQueuePosition(index: Int, pos: Long) = sp.edit().putInt("q_idx", index).putLong("q_pos", pos).apply()
    fun loadQueue(): Triple<List<String>, Int, Long> = Triple(
        sp.getString("q_ids", "")!!.split(',').filter { it.isNotBlank() }, sp.getInt("q_idx", 0), sp.getLong("q_pos", 0))
    /** acoustid.org application key (free): recognise songs by their sound */
    var acoustidKey: String
        get() = sp.getString("acoustid_key", "")!!
        set(v) = sp.edit().putString("acoustid_key", v).apply()
    /** rename song files to "Artist - Title" when the name doesn't match the song's info */
    var autoRename: Boolean
        get() = sp.getBoolean("auto_rename", true)
        set(v) = sp.edit().putBoolean("auto_rename", v).apply()
    /** themoviedb.org API key (free) for movie info */
    var tmdbKey: String
        get() = sp.getString("tmdb_key", "")!!
        set(v) = sp.edit().putString("tmdb_key", v).apply()
    /** speed dial: fill empty spots with most-played songs (false = only your pins) */
    var dialAuto: Boolean
        get() = sp.getBoolean("dial_auto", true)
        set(v) = sp.edit().putBoolean("dial_auto", v).apply()
    var streamUrls: List<String>
        get() = sp.getString("stream_urls", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("stream_urls", v.take(10).joinToString("\n")).apply()
    /** favourite videos ("v:<id>" or "show:<name>") */
    /** videos/shows the user hid ("v:<id>" or "show:<name>") */
    var hiddenVideos: Set<String>
        get() = sp.getStringSet("hidden_videos", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("hidden_videos", v).apply()
    /** videos found to be adult (TMDB flag): always hidden, no way to show them */
    var adultVideos: Set<String>
        get() = sp.getStringSet("adult_videos", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("adult_videos", v).apply()
    var videoFavs: List<String>
        get() = sp.getString("video_favs", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("video_favs", v.joinToString("\n")).apply()
    var pins: List<String>
        get() = sp.getString("pins", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("pins", v.joinToString("\n")).apply()
    /** day number on which the user said "not now" to rediscover */
    var rediscoverSkip: Int
        get() = sp.getInt("rediscover_skip", 0)
        set(v) = sp.edit().putInt("rediscover_skip", v).apply()
    var mixSalt: Int
        get() = sp.getInt("mix_salt", 0)
        set(v) = sp.edit().putInt("mix_salt", v).apply()
    /** crossfade length in seconds (0 = off) */
    var bitPerfect: Boolean
        get() = sp.getBoolean("bit_perfect", false)
        set(v) = sp.edit().putBoolean("bit_perfect", v).apply()
    var hiRes: Boolean
        get() = sp.getBoolean("hi_res", true)
        set(v) = sp.edit().putBoolean("hi_res", v).apply()
    var gaplessAlbums: Boolean
        get() = sp.getBoolean("gapless_albums", true)
        set(v) = sp.edit().putBoolean("gapless_albums", v).apply()
    var videoEngine: String
        get() = sp.getString("video_engine", "auto") ?: "auto"
        set(v) = sp.edit().putString("video_engine", v).apply()
    /** fill in missing song info (artist, album, year, genre, cover) from the internet by itself */
    var autoTags: Boolean
        get() = sp.getBoolean("auto_tags", true)
        set(v) = sp.edit().putBoolean("auto_tags", v).apply()
    var swipeMini: Boolean
        get() = sp.getBoolean("swipe_mini", true)
        set(v) = sp.edit().putBoolean("swipe_mini", v).apply()
    var iconStyle: String
        get() = if (sp.getString("icon_style", "black") == "white") "white" else "black" // older choices (colour, neon, glass) became black
        set(v) = sp.edit().putString("icon_style", v).apply()
    var crossfade: Int
        get() = sp.getInt("crossfade", 0)
        set(v) = sp.edit().putInt("crossfade", v).apply()
    var pauseOnMute: Boolean
        get() = sp.getBoolean("pause_on_mute", true)
        set(v) = sp.edit().putBoolean("pause_on_mute", v).apply()
    /** YouTube Music web cache limit in GB */
    var ytCacheGb: Int
        get() = sp.getInt("yt_cache_gb", 2)
        set(v) = sp.edit().putInt("yt_cache_gb", v).apply()
    var ytTab: Boolean
        get() = sp.getBoolean("yt_tab", true)
        set(v) = sp.edit().putBoolean("yt_tab", v).apply()
    var lyricsEverywhere: Boolean
        get() = sp.getBoolean("lyrics_everywhere", false)
        set(v) = sp.edit().putBoolean("lyrics_everywhere", v).apply()
    var carLyrics: Boolean
        get() = sp.getBoolean("car_lyrics", true)
        set(v) = sp.edit().putBoolean("car_lyrics", v).apply()
    var preferFlac: Boolean
        get() = sp.getBoolean("prefer_flac", true)
        set(v) = sp.edit().putBoolean("prefer_flac", v).apply()
    var liveTiles: Boolean
        get() = sp.getBoolean("live_tiles", false)
        set(v) = sp.edit().putBoolean("live_tiles", v).apply()
    var hiddenVideoFolders: Set<String>
        get() = sp.getStringSet("hidden_video_folders", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("hidden_video_folders", v).apply()
    var hiddenFolders: Set<String>
        get() = sp.getStringSet("hidden_folders", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("hidden_folders", v).apply()
    fun lyricsFor(id: String): String? = sp.getString("lrc_$id", null)
    fun setLyricsFor(id: String, uri: String) = sp.edit().putString("lrc_$id", uri).apply()
}

/** the top folder a file sits in, e.g. /storage/emulated/0/Music/Pop/2020 → /storage/emulated/0/Music (settings list only these) */
fun mainFolder(f: String): String {
    val p = f.trimEnd('/')
    val root = Regex("""^(/storage/emulated/\d+|/storage/[^/]+|/sdcard|/mnt/[^/]+/[^/]+)""").find(p)?.value ?: return p
    val rest = p.removePrefix(root).trimStart('/')
    return if (rest.isEmpty()) p else root + "/" + rest.substringBefore('/')
}

/** hidden when its folder, or any folder above it, is hidden */
fun inHidden(folder: String, hidden: Set<String>): Boolean {
    if (hidden.isEmpty()) return false
    val f = folder.trimEnd('/')
    return f in hidden || hidden.any { f.startsWith(it.trimEnd('/') + "/") }
}

/** Library as the user sees it: hidden folders removed and, when [dedupe] is on, one copy per song
 *  (same title + artist and length within a few seconds) — the best-quality one is kept. */
fun visibleSongs(all: List<Song>, hidden: Set<String>, dedupe: Boolean): List<Song> {
    val list = if (hidden.isEmpty()) all else all.filter { !inHidden(it.folder, hidden) }
    if (!dedupe) return list
    val keep = ArrayList<Song>(list.size)
    list.groupBy { ArtistRepository.norm(it.title) + "|" + ArtistRepository.norm(ArtistRepository.primary(it.artist)) }
        .forEach { (_, group) ->
            if (group.size == 1) { keep += group[0]; return@forEach }
            // split by length so a live/extended version with the same name isn't hidden
            val clusters = ArrayList<MutableList<Song>>()
            for (s in group.sortedBy { it.duration }) {
                val c = clusters.lastOrNull()
                if (c != null && s.duration - c.first().duration <= 5000) c += s else clusters += mutableListOf(s)
            }
            clusters.forEach { c -> keep += c.maxBy { quality(it) } }
        }
    val ids = keep.map { it.id }.toHashSet()
    return list.filter { it.id in ids } // keep original order
}

/** lossless first, then the highest bitrate (file size ÷ length) */
fun quality(s: Song): Double {
    val m = (s.mime.orEmpty() + " " + s.displayName.substringAfterLast('.', "")).lowercase()
    val tier = when {
        listOf("flac", "wav", "alac", "ape", "aiff", "dsd", "dsf").any { m.contains(it) } -> 3
        listOf("opus", "ogg", "vorbis", "m4a", "aac", "mp4").any { m.contains(it) } -> 2
        else -> 1
    }
    val size = runCatching { s.path?.let { java.io.File(it).length() } ?: 0L }.getOrDefault(0L)
    val kbps = if (s.duration > 0) size * 8.0 / s.duration else 0.0
    return tier * 1_000_000.0 + kbps
}
