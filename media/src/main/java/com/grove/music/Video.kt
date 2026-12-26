package com.grove.music

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

data class Video(
    val id: Long, val title: String, val name: String, val path: String?, val duration: Long,
    val size: Long, val w: Int, val h: Int, val added: Long,
) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    val ext: String get() = name.substringAfterLast('.', "mp4")
    val folder: String get() = path?.substringBeforeLast('/', "")?.ifEmpty { null } ?: "unknown folder"
    private val fromName: ParsedName by lazy { ParsedName.of(name) }
    /** your TV show choice first (always current), otherwise what the file name says */
    private val fromFolder: ParsedName? by lazy { GroveFolders.tvParsed(this, fromName) }
    /** the GroveMedia TV Shows folder first, then an older choice, otherwise what the file name says */
    val parsed: ParsedName get() = fromFolder ?: when (GroveFolders.kindOf(this)) {
        null -> TvPick.override(id, name) ?: fromName
        else -> fromName.copy(season = null, episode = null) // in Movies / MTV / Shorts / Others: never an episode
    }
}

/**
 * Your own choice of what is / isn't a TV show episode (••• on a video, or long press → TV), like MTV.
 * Kept in "grove" prefs as tv:<id> = "show|season|episode" or "no".
 */
object TvPick {
    val version = androidx.compose.runtime.mutableIntStateOf(0)
    /** a video waiting for you to type its show's name (long press → TV show…) */
    val ask = androidx.compose.runtime.mutableStateOf<Video?>(null)
    @Volatile private var map: Map<Long, String> = emptyMap()
    private fun p(ctx: Context) = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE)

    @Volatile private var auto: Map<Long, String> = emptyMap()
    fun load(ctx: Context) {
        val all = p(ctx).all
        map = all.mapNotNull { (k, v) -> if (k.startsWith("tv:")) k.drop(3).toLongOrNull()?.let { it to (v as? String ?: "") } else null }.toMap()
        auto = all.mapNotNull { (k, v) -> if (k.startsWith("tvauto:")) k.drop(7).toLongOrNull()?.let { it to (v as? String ?: "") } else null }.toMap()
    }
    /** found by searching the internet (your own choice always wins) */
    fun setAuto(ctx: Context, items: List<Pair<Video, Triple<String, Int, Int>>>) {
        // a fresh check replaces the last one, so a wrong guess from before doesn't stay forever
        val e = p(ctx).edit()
        p(ctx).all.keys.filter { it.startsWith("tvauto:") }.forEach { e.remove(it) }
        items.forEach { (v, t) -> e.putString("tvauto:${v.id}", "${t.first.replace('|', ' ').trim()}|${t.second}|${t.third}") }
        e.apply(); load(ctx); version.intValue++
    }
    /** null = no choice made (the file name decides) */
    fun override(id: Long, name: String): ParsedName? {
        val v = map[id] ?: auto[id] ?: return null
        if (v == "no") return plain(name)
        val parts = v.split('|')
        if (parts.size < 3) return null
        return ParsedName(parts[0], null, parts[1].toIntOrNull() ?: 1, parts[2].toIntOrNull() ?: 1)
    }
    fun choice(id: Long): String? = map[id]

    fun setShow(ctx: Context, items: List<Pair<Video, Triple<String, Int, Int>>>) {
        val e = p(ctx).edit()
        items.forEach { (v, t) -> e.putString("tv:${v.id}", "${t.first.replace('|', ' ').trim()}|${t.second}|${t.third}") }
        e.apply(); load(ctx); version.intValue++
    }
    fun setNot(ctx: Context, vs: List<Video>) {
        val e = p(ctx).edit()
        vs.forEach { v -> e.putString("tv:${v.id}", "no") }
        e.apply(); load(ctx); version.intValue++
    }
    fun clear(ctx: Context, vs: List<Video>) {
        val e = p(ctx).edit(); vs.forEach { e.remove("tv:${it.id}") }; e.apply(); load(ctx); version.intValue++
    }
    /** the file name read as a movie / plain video (no season or episode) */
    fun plain(file: String): ParsedName {
        val p = ParsedName.of(file)
        return if (p.isEpisode) ParsedName(p.title, null, null, null) else p
    }
    private val epR = Regex("""(?i)(?:\bep(?:isode)?|\be|第)[\s._-]*(\d{1,4})""")
    private val numR = Regex("""(?:^|[\s._\-\[(])(\d{1,3})(?=[\s._\-\])]|$)""")
    private val seasonR = Regex("""(?i)(?:season|\bs)[\s._-]*(\d{1,2})\b""")
    /** episode number written in a file name without SxxEyy ("Episode 5", "Ep05", "Show - 12") */
    fun epNumber(file: String): Int? {
        val base = file.substringBeforeLast('.')
        epR.find(base)?.let { return it.groupValues[1].toIntOrNull() }
        return numR.findAll(base).map { it.groupValues[1].toInt() }.lastOrNull { it in 1..999 && it !in setOf(264, 265, 480, 720) }
    }
    fun seasonOf(folder: String): Int? = seasonR.find(folder)?.groupValues?.get(1)?.toIntOrNull()

    /** episode guesses for a folder: names with SxxEyy keep their numbers, the rest are numbered in name order */
    fun guessFolder(folderVideos: List<Video>, show: String, season: Int): List<Pair<Video, Triple<String, Int, Int>>> =
        folderVideos.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).mapIndexed { i, v ->
            val f = ParsedName.of(v.name)
            v to if (f.isEpisode) Triple(show, f.season!!, f.episode!!) else Triple(show, season, epNumber(v.name) ?: (i + 1))
        }
}

/** What a file name says: "Breaking.Bad.S02E05.720p.mkv" → show Breaking Bad, season 2, episode 5. */
data class ParsedName(val title: String, val year: Int?, val season: Int?, val episode: Int?) {
    val isEpisode get() = season != null && episode != null

    companion object {
        private val junk = Regex("""(?i)\b(2160p|1080p|720p|480p|4k|uhd|hdr|x264|x265|h264|h265|hevc|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|hdrip|dvdrip|hdtv|aac|ac3|dts|ddp?5\.1|10bit|proper|repack|extended|unrated|remastered|yify|rarbg)\b.*""")
        private val tv1 = Regex("""(?i)^(.*?)[\s._-]*s(\d{1,2})[\s._-]*e(\d{1,3})""")
        private val tv2 = Regex("""(?i)^(.*?)[\s._-]+(\d{1,2})x(\d{2,3})\b""")
        private val tv3 = Regex("""(?i)^(.*?)[\s._-]*season[\s._-]*(\d{1,2})[\s._-]*episode[\s._-]*(\d{1,3})""")
        private val yearR = Regex("""^(.*?)[\s._(\[-]+((?:19|20)\d{2})(?:[)\]\s._-]|$)""")

        private fun clean(s: String) = s.replace(Regex("""[._]+"""), " ").replace(Regex("""\s*[\[(].*?[])]\s*"""), " ")
            .replace(junk, "").replace(Regex("""\s+"""), " ").trim(' ', '-')

        fun of(file: String): ParsedName {
            val base = file.substringBeforeLast('.')
            (tv1.find(base) ?: tv2.find(base) ?: tv3.find(base))?.let { m ->
                val t = clean(m.groupValues[1]).replace(Regex("""\s(19|20)\d{2}$"""), "")
                if (t.isNotBlank()) return ParsedName(t, null, m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }
            yearR.find(base.replace('_', ' '))?.let { m ->
                val t = clean(m.groupValues[1])
                if (t.isNotBlank()) return ParsedName(t, m.groupValues[2].toInt(), null, null)
            }
            return ParsedName(clean(base).ifBlank { base }, null, null, null)
        }
    }
}

object VideoRepository {
    fun query(ctx: Context): List<Video> {
        TvPick.load(ctx)
        val cols = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.ORIENTATION,
        )
        val out = ArrayList<Video>()
        ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, null, null,
            "${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE")?.use { c ->
            fun i(n: String) = c.getColumnIndexOrThrow(n)
            while (c.moveToNext()) {
                val name = c.getString(i(MediaStore.Video.Media.DISPLAY_NAME)) ?: continue
                // filmed upright: stored lying on its side with a mark to turn it, so the sides change places
                val turned = c.getInt(i(MediaStore.Video.Media.ORIENTATION)) % 180 != 0
                out += Video(c.getLong(i(MediaStore.Video.Media._ID)), c.getString(i(MediaStore.Video.Media.TITLE)) ?: name, name,
                    c.getString(i(MediaStore.Video.Media.DATA)), c.getLong(i(MediaStore.Video.Media.DURATION)),
                    c.getLong(i(MediaStore.Video.Media.SIZE)), c.getInt(i(if (turned) MediaStore.Video.Media.HEIGHT else MediaStore.Video.Media.WIDTH)),
                    c.getInt(i(if (turned) MediaStore.Video.Media.WIDTH else MediaStore.Video.Media.HEIGHT)), c.getLong(i(MediaStore.Video.Media.DATE_ADDED)))
            }
        }
        // like VLC: with "all files access", also find videos Android doesn't index (rmvb, vob, iso, mxf, odd mkv/ts…)
        if (android.os.Environment.isExternalStorageManager()) runCatching {
            val known = out.mapNotNull { it.path }.toHashSet()
            val root = android.os.Environment.getExternalStorageDirectory()
            fun walk(d: java.io.File, depth: Int) {
                if (depth > 8) return
                d.listFiles()?.forEach { f ->
                    if (f.isDirectory) { if (!f.name.startsWith(".") && !(depth == 0 && f.name == "Android")) walk(f, depth + 1) }
                    else if (f.extension.lowercase() in VLC_EXT && f.path !in known && f.length() > 100_000)
                        out += Video(-(f.path.hashCode().toLong() and 0x7fffffffL) - 1, f.nameWithoutExtension, f.name, f.path, 0, f.length(), 0, 0, f.lastModified() / 1000)
                }
            }
            walk(root, 0)
        }
        return out
    }

    /** video containers VLC can open */
    val VLC_EXT = setOf("3g2", "3gp", "3gpp", "amv", "asf", "avi", "bik", "divx", "dv", "evo", "f4v", "flv", "gxf", "iso", "m1v", "m2t", "m2ts",
        "m2v", "m4v", "mkv", "mov", "mp2v", "mp4", "mp4v", "mpe", "mpeg", "mpeg1", "mpeg2", "mpeg4", "mpg", "mpv2", "mts", "mtv", "mxf", "nsv",
        "nuv", "ogg", "ogm", "ogv", "ogx", "ps", "rec", "rm", "rmvb", "tod", "trp", "ts", "tts", "vob", "vro", "webm", "wm", "wmv", "wtv", "xesc", "xvid")
}


/** The visible video list, so the player can find the next episode of a show (across seasons). */
object VideoQueue {
    @Volatile var all: List<Video> = emptyList()

    /** every episode of [v]'s show, in season then episode order */
    fun episodes(v: Video): List<Video> {
        if (!v.parsed.isEpisode) return emptyList()
        val show = v.parsed.title.lowercase()
        return all.filter { it.parsed.isEpisode && it.parsed.title.lowercase() == show }
            .distinctBy { (it.parsed.season ?: 1) * 10_000 + (it.parsed.episode ?: 0) }
            .sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode }))
    }

    /** a queue of videos to play one after another (MTV play all / shuffle) */
    @Volatile var playlist: List<Long> = emptyList()

    /** the episode after [id], moving on to the next season when a season ends (or the next in the MTV queue) */
    fun next(id: Long): Video? {
        if (id !in playlist) return autoNext[id]?.let { n -> all.firstOrNull { it.id == n } }
        val q = playlist.indexOf(id)
        return playlist.getOrNull(q + 1)?.let { n -> all.firstOrNull { it.id == n } }
    }
    /** the episode after [v] in its show, whatever is playing */
    fun nextEpisode(v: Video): Video? {
        val eps = episodes(v)
        val i = eps.indexOfFirst { it.parsed.season == v.parsed.season && it.parsed.episode == v.parsed.episode }
        return if (i >= 0) eps.getOrNull(i + 1) else null
    }

    /** what plays after the video that is opened: a random mix, its whole TV show (only from the TV section), or the list it was chosen from */
    enum class Then { MIX, SHOW, LIST }

    /** set by the YouTube-style tab for the next open: keeps [fromStart] */
    @Volatile var feed = false
    /** how the current video was started: "feed" (random up next) or "show" (a show or a list) */
    @Volatile var mode = "feed"

    /** For you: every video starts from the beginning (its line still shows where you stopped) */
    @Volatile var fromStart = false
    /** "From start" on a movie or show page: only the next video opened */
    @Volatile var restart = false

    /** what you watched, in order (this session): "previous" goes back through it */
    val history = ArrayList<Long>()
    fun watched(id: Long) { if (id != 0L && history.lastOrNull() != id) { history.remove(id); history += id; if (history.size > 200) history.removeAt(0) } }
    /** the video before [id] in what you watched */
    fun previous(id: Long): Video? {
        val i = history.lastIndexOf(id)
        val before = if (i > 0) history[i - 1] else if (i < 0) history.lastOrNull() else null
        return before?.let { b -> all.firstOrNull { it.id == b } }
    }

    /** video → what "up next" plays after it */
    @Volatile var autoNext: Map<Long, Long> = emptyMap()

    fun label(v: Video) = if (!v.parsed.isEpisode) v.name.substringBeforeLast('.') else v.parsed.title + " · " + "S%02dE%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0)
}
