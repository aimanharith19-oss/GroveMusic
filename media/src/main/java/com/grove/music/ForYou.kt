package com.grove.music

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* Offline YouTube: a "for you" feed of your own videos, YouTube-style liked videos and the "up next" list under the player. */

private val W = Color.White
private val D = Color.White.copy(alpha = 0.6f)

/** favourites changed in the player (another screen): the videos tab reloads them */
object VideoFavBus { val tick = mutableIntStateOf(0) }

fun toggleVideoFav(ctx: Context, key: String): Boolean {
    val p = Prefs(ctx); val l = p.videoFavs
    val on = key !in l
    p.videoFavs = if (on) listOf(key) + l else l - key
    VideoFavBus.tick.intValue++
    return on
}

object VideoKinds {
    /** "tv", "mtv", "movie" or "other" */
    fun of(ctx: Context, v: Video, artists: Set<String>, movies: Set<Long>): String = GroveFolders.kindOf(v)?.let { if (it == "short") "other" else it } ?: when {
        KindPick.of(ctx, v.id) == "other" -> "other"
        KindPick.of(ctx, v.id) == "movie" -> "movie"
        v.parsed.isEpisode -> "tv"
        isMusicVideo(ctx, v, artists) -> "mtv"
        v.id in movies -> "movie"
        else -> "other"
    }
    fun label(k: String) = when (k) { "tv" -> "TV show"; "mtv" -> "MTV"; "movie" -> "movie"; else -> "video" }
    fun movieIds(ctx: Context): Set<Long> = VideoTabCache.found.value.keys.ifEmpty { VideoTabCache.saved(ctx) }
}

/** title / channel line for a card, like YouTube */
fun videoLines(v: Video, kind: String): Pair<String, String> = when (kind) {
    "mtv" -> mvNames(v).let { (a, s) -> GroveFolders.artistOf(v)?.let { fa -> (if (a.equals(fa, true)) s else v.name.substringBeforeLast('.')) to fa } ?: (s to a.ifBlank { "music video" }) }
    "tv" -> (v.parsed.title + " · " + "S%02dE%02d".format(v.parsed.season ?: 0, v.parsed.episode ?: 0)) to v.parsed.title
    "movie" -> (v.parsed.title.ifBlank { v.name.substringBeforeLast('.') } + (v.parsed.year?.let { " ($it)" } ?: "")) to "movie"
    else -> v.name.substringBeforeLast('.') to v.folder.substringAfterLast('/')
}

fun videoAgo(ms: Long): String {
    if (ms <= 0) return ""
    val d = (System.currentTimeMillis() - ms) / 86_400_000L
    return when { d < 1 -> "today"; d < 2 -> "yesterday"; d < 30 -> "$d days ago"
        d < 365 -> (d / 30).let { "$it ${if (it == 1L) "month" else "months"} ago" }; else -> (d / 365).let { "$it ${if (it == 1L) "year" else "years"} ago" } }
}

/** random mix of everything; half-watched videos come up more; one episode per TV show (the next unwatched one) */
fun forYouMix(ctx: Context, all: List<Video>, seed: Long): List<Video> {
    val pos = ctx.getSharedPreferences("video_pos", Context.MODE_PRIVATE)
    val watched = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getStringSet("watched_eps", emptySet()) ?: emptySet()
    val (eps, rest) = all.partition { it.parsed.isEpisode }
    val rnd = java.util.Random(seed)
    // TV shows: the next unwatched episode plus a few random ones from anywhere in the show (new picks each shuffle)
    val shows = eps.groupBy { it.parsed.title.lowercase() }.values.flatMap { l ->
        val sorted = l.sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode }))
        val next = sorted.firstOrNull { it.id.toString() !in watched } ?: sorted.first()
        val n = (l.size * 0.25).toInt().coerceIn(2, 6)
        (listOf(next) + l.shuffled(rnd).take(n)).distinctBy { it.id }
    }
    // random score; started-but-not-finished videos get a head start
    return (rest + shows).map { v -> v to rnd.nextDouble() + if (pos.getLong(v.id.toString(), 0) > 5000) 0.6 else 0.0 }
        .sortedByDescending { it.second }.map { it.first }
}

/** what plays after [cur] and fills the list under the player */
fun upNextFor(ctx: Context, cur: Video): List<Video> {
    val all = VideoQueue.all.filter { it.id != cur.id }
    val movies = VideoKinds.movieIds(ctx)
    val kind = VideoKinds.of(ctx, cur, emptySet(), movies)
    // a TV episode: the next two episodes first
    val nextEps = if (cur.parsed.isEpisode && VideoQueue.mode != "feed") VideoQueue.episodes(cur).let { eps ->
        val i = eps.indexOfFirst { it.id == cur.id }; if (i >= 0) eps.drop(i + 1).take(2) else emptyList() } else emptyList()
    // a music video: one more by the same singer
    val sameArtist = if (kind == "mtv") mvNames(cur).first.lowercase().takeIf { it.isNotBlank() }?.let { a ->
        all.filter { mvNames(it).first.lowercase() == a }.shuffled().take(1) } ?: emptyList() else emptyList()
    // then from your whole collection, mixed by what you like to watch (learned from what you finish or skip)
    return (nextEps + sameArtist + habitMix(ctx, all, System.nanoTime())).distinctBy { it.id }.take(40)
}

/** a random mix of your videos tilted to your habits; a show gives at most 2 episodes so it stays varied */
fun habitMix(ctx: Context, all: List<Video>, seed: Long, size: Int = 40): List<Video> {
    val movies = VideoKinds.movieIds(ctx)
    val kinds = all.associate { it.id to VideoKinds.of(ctx, it, emptySet(), movies) }
    val perShow = HashMap<String, Int>()
    return Recommender.rank(ctx, all, kinds, seed).map { it.v }
        .filter { v -> !Recommender.isShort(v) && (!v.parsed.isEpisode || (perShow.merge(v.parsed.title.lowercase(), 1, Int::plus) ?: 0) <= 2) }
        .take(size)
}

/** the round picture by a video: the singer's photo for MTV, the poster for movies and TV shows, otherwise a letter */
@Composable
fun VideoAvatar(v: Video, kind: String, text: String, size: Int = 34) {
    val ctx = LocalContext.current
    val pic = rememberVideoPic(v, kind)
    Box(Modifier.size(size.dp).clip(CircleShape).background(BW.fill), contentAlignment = Alignment.Center) {
        Text(text.trim().take(1).uppercase().ifBlank { "•" }, color = BW.dim, fontSize = (size * 0.45f).sp, fontWeight = FontWeight.SemiBold)
        if (pic != null) coil.compose.AsyncImage(pic, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/** the video's own picture from its info: singer's photo (MTV), poster (movie / TV show); null when there is none */
@Composable
fun rememberVideoPic(v: Video, kind: String): String? {
    val ctx = LocalContext.current
    val pic by produceState<String?>(avatarCache[v.id], v.id, kind) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (kind) {
                    "mtv" -> mvNames(v).first.takeIf { it.isNotBlank() }?.let { ArtistRepository.cached(ctx, ArtistRepository.primary(it))?.image }
                    "movie" -> VideoTabCache.found.value[v.id]?.poster ?: VideoMeta.movieFor(ctx, v)?.poster
                    "tv" -> VideoTabCache.shows[v.parsed.title]?.poster ?: VideoMeta.show(ctx, v.parsed.title)?.poster
                    else -> null
                }
            }.getOrNull()
        }?.also { avatarCache[v.id] = it }
    }
    return pic
}

/** square picture for lists (stats): the info picture when there is one, otherwise a frame from the video */
@Composable
fun VideoPoster(v: Video, modifier: Modifier) {
    val ctx = LocalContext.current
    val kind = remember(v.id) { VideoKinds.of(ctx, v, emptySet(), VideoKinds.movieIds(ctx)) }
    val pic = rememberVideoPic(v, kind)
    Box(modifier.background(Color.Black)) {
        VideoThumb(v, Modifier.matchParentSize(), mv = kind == "mtv")
        if (pic != null) coil.compose.AsyncImage(pic, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}
private val avatarCache = java.util.concurrent.ConcurrentHashMap<Long, String>()

fun fmtTime(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/**
 * What you watch, kept on the phone only: per video how often it was played, how far, when, and whether it was skipped.
 * The "for you" recommendations learn from it.
 */
object WatchLog {
    data class Entry(val plays: Int, val best: Float, val last: Long, val skips: Int, val hours: Int)
    private fun p(ctx: Context) = ctx.getSharedPreferences("watchlog", Context.MODE_PRIVATE)
    @Volatile private var cache: Map<Long, Entry>? = null

    fun record(ctx: Context, id: Long, posMs: Long, lenMs: Long) {
        if (id == 0L || lenMs <= 0) return
        val e = all(ctx)[id] ?: Entry(0, 0f, 0, 0, 0)
        val frac = (posMs.toFloat() / lenMs).coerceIn(0f, 1f)
        val skipped = frac < 0.15f && posMs < 90_000
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val n = Entry(e.plays + 1, maxOf(e.best, frac), System.currentTimeMillis(), e.skips + if (skipped) 1 else 0, e.hours or (1 shl hour))
        p(ctx).edit().putString("$id", "${n.plays}|${n.best}|${n.last}|${n.skips}|${n.hours}").apply()
        cache = null
    }

    fun all(ctx: Context): Map<Long, Entry> = cache ?: p(ctx).all.mapNotNull { (k, v) ->
        val id = k.toLongOrNull() ?: return@mapNotNull null
        val f = (v as? String)?.split('|') ?: return@mapNotNull null
        if (f.size < 5) return@mapNotNull null
        id to Entry(f[0].toIntOrNull() ?: 0, f[1].toFloatOrNull() ?: 0f, f[2].toLongOrNull() ?: 0, f[3].toIntOrNull() ?: 0, f[4].toIntOrNull() ?: 0)
    }.toMap().also { cache = it }
}

/**
 * The recommender. Every video gets a score from what you've watched:
 *  - which kinds (MTV / movies / TV / other), artists, shows and folders you finish → those go up; ones you keep skipping → down
 *  - videos you've already finished drop a lot (but favourites come back now and then); half-watched ones go up
 *  - things you watch at this time of day go up a little; new videos on the phone get a small boost
 *  - a pinch of randomness so the feed isn't the same every time
 */
object Recommender {
    data class Pick(val v: Video, val kind: String, val score: Double, val why: String?)

    fun rank(ctx: Context, all: List<Video>, kinds: Map<Long, String>, seed: Long): List<Pick> {
        val log = WatchLog.all(ctx)
        val byId = all.associateBy { it.id }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val now = System.currentTimeMillis()
        // learn tastes: sum of "liked" (finished) minus "skipped" per kind / artist / show / folder
        val kindW = HashMap<String, Double>(); val artistW = HashMap<String, Double>(); val showW = HashMap<String, Double>(); val folderW = HashMap<String, Double>()
        val lastLiked = ArrayList<Pair<Video, Long>>()
        log.forEach { (id, e) ->
            val v = byId[id] ?: return@forEach
            val k = kinds[id] ?: "other"
            val w = e.best * 2.0 * minOf(e.plays, 4) - e.skips * 1.5
            kindW.merge(k, w, Double::plus)
            if (k == "mtv") mvNames(v).first.lowercase().takeIf { it.isNotBlank() }?.let { artistW.merge(it, w, Double::plus) }
            if (v.parsed.isEpisode) showW.merge(v.parsed.title.lowercase(), w, Double::plus)
            folderW.merge(v.folder, w * 0.5, Double::plus)
            if (e.best > 0.6f) lastLiked += v to e.last
        }
        val rnd = java.util.Random(seed)
        val recent = lastLiked.sortedByDescending { it.second }.take(3).map { it.first }
        return all.map { v ->
            val k = kinds[v.id] ?: "other"
            val e = log[v.id]
            // chance leads (a real shuffle each time), your taste only tilts it
            var s = rnd.nextDouble() * 5.0
            s += (kindW[k] ?: 0.0).coerceIn(-6.0, 12.0) * 0.08
            if (k == "mtv") s += (artistW[mvNames(v).first.lowercase()] ?: 0.0).coerceIn(-6.0, 10.0) * 0.12
            if (v.parsed.isEpisode) s += (showW[v.parsed.title.lowercase()] ?: 0.0).coerceIn(-6.0, 10.0) * 0.12
            s += (folderW[v.folder] ?: 0.0).coerceIn(-4.0, 6.0) * 0.05
            if (e != null) {
                if (e.best in 0.05f..0.9f) s += 1.5                      // half-watched: carry on
                if (e.best > 0.9f) s -= if (k == "mtv") 0.8 else 3.0         // finished (music videos are fine to replay)
                s -= e.skips * 0.8
                if (e.hours and (1 shl hour) != 0) s += 0.4               // you watch this at this time of day
                if (now - e.last < 6 * 3_600_000L) s -= 1.0               // just watched
            } else s += 0.3                                               // never watched: a little curiosity
            if (now / 1000 - v.added < 14 * 86_400) s += 0.6              // new on the phone
            val why = recent.firstOrNull { r -> r.id != v.id && (
                (k == "mtv" && kinds[r.id] == "mtv" && mvNames(r).first.equals(mvNames(v).first, true) && mvNames(v).first.isNotBlank()) ||
                (v.parsed.isEpisode && r.parsed.isEpisode && r.parsed.title.equals(v.parsed.title, true)) ||
                (kinds[r.id] == k && r.folder == v.folder)) }?.let { "because you watched ${videoLines(it, kinds[it.id] ?: "other").first}" }
            Pick(v, k, s + if (why != null) 0.8 else 0.0, why)
        }.sortedByDescending { it.score }
    }

    /** short or portrait clips for the shorts row */
    fun isShort(v: Video) = GroveFolders.kindOf(v)?.let { it == "short" } ?: false || GroveFolders.kindOf(v) == null && isShortLen(v)
    private fun isShortLen(v: Video) = v.duration in 1..75_000 || (v.h > v.w && v.duration in 1..240_000)
}

/** episode names: from the file name ("Show S05E16 Dark Side of the Moon"), otherwise looked up online once per show */
object EpNames {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loaded = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val tail = Regex("""(?i)(?:s\d{1,2}[\s._-]*e\d{1,3}|\b\d{1,2}x\d{2,3}\b)[\s._-]*(.*)$""")
    private val junk = Regex("""(?i)\b(2160p|1080p|720p|480p|4k|hdtv|web-?dl|webrip|bluray|brrip|x264|x265|h264|h265|hevc|aac|ac3|10bit|proper|repack|xvid)\b.*""")
    fun fromFile(v: Video): String? = tail.find(v.name.substringBeforeLast('.'))?.groupValues?.get(1)
        ?.replace(Regex("""[._]+"""), " ")?.replace(Regex("""\s*[\[(].*?[\])]\s*"""), " ")?.replace(junk, "")?.trim(' ', '-')?.takeIf { it.length >= 2 }
    private fun key(show: String, s: Int, e: Int) = "${show.lowercase()}|$s|$e"
    suspend fun online(ctx: Context, v: Video): String? {
        val show = v.parsed.title; val s = v.parsed.season ?: return null; val e = v.parsed.episode ?: return null
        cache[key(show, s, e)]?.let { return it }
        if (loaded.add(show.lowercase())) runCatching {
            val t = VideoMeta.show(ctx, show) ?: return null
            VideoMeta.episodes(ctx, t).forEach { ep -> if (ep.name.isNotBlank()) cache[key(show, ep.season, ep.number)] = ep.name }
        }
        return cache[key(show, s, e)]
    }
}

@Composable
fun rememberEpName(v: Video): String? {
    val ctx = LocalContext.current
    val file = remember(v.id) { if (v.parsed.isEpisode) EpNames.fromFile(v) else null }
    val net by produceState<String?>(null, v.id) { if (file == null && v.parsed.isEpisode) value = withContext(Dispatchers.IO) { EpNames.online(ctx, v) } }
    return file ?: net
}
