package com.grove.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.request.ImageRequest

/** one song in the website's own list */
data class YtNext(val title: String, val artist: String, val art: String?, val now: Boolean)

/** What the YouTube Music page is playing, for Mosaic's own player, small bar and notification. */
object YtNow {
    /** it was the last thing played: Mosaic's player shows it (not the phone's own music) */
    val active = mutableStateOf(false)
    val title = mutableStateOf("")
    val artist = mutableStateOf("")
    val art = mutableStateOf<String?>(null)
    val playing = mutableStateOf(false)
    val pos = mutableLongStateOf(0L)
    /** when [pos] was read, so lyrics can follow in between */
    var at = 0L
    /** the song was paused (by the web engine or the site) because Mosaic was left */
    val held = mutableStateOf(false)
    /** ...and it was the website that did it */
    val bySite = mutableStateOf(false)
    /** the website's list, the song playing now included */
    val queue = mutableStateOf<List<YtNext>>(emptyList())
    val views = mutableStateOf<String?>(null)
    val likes = mutableStateOf<String?>(null)
    /** "LIKE", "DISLIKE" or nothing */
    val mine = mutableStateOf("")
    /** "NONE", "ALL" or "ONE" */
    val repeat = mutableStateOf("")
    /** from the line under the song's name ("Artist • 409K views • 2.1K likes") and the page's buttons */
    fun extra(line: String, like: String, rep: String) {
        fun n(words: String) = Regex("([\\d.,]+\\s?[KMB]?)\\s*(?:$words)", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.trim()
        views.value = n("views|plays|tontonan|main"); likes.value = n("likes?|suka"); mine.value = like; repeat.value = rep
    }
    val dur = mutableLongStateOf(0L)

    fun set(ctx: Context, t: String, a: String, pic: String?, on: Boolean, p: Long, d: Long) {
        at = android.os.SystemClock.elapsedRealtime(); if (on) held.value = false
        val began = on && !playing.value
        val changed = t != title.value || a != artist.value || pic != art.value || on != playing.value || d != dur.longValue || kotlin.math.abs(p - pos.longValue) > 4000
        title.value = t; artist.value = a; art.value = pic; playing.value = on; pos.longValue = p; dur.longValue = d
        if (began) { // only one thing plays at a time
            active.value = true
            PlaybackService.pauseMusic(); VideoNow.send(ctx, VideoActivity.ACT_PAUSE)
        }
        if (active.value && changed) YtService.update(ctx)
    }
    /** something else plays now, or the page was closed */
    fun clear(ctx: Context) { active.value = false; playing.value = false; held.value = false; queue.value = emptyList(); YtService.stop() }
}

/** Keeps the page alive while you use other apps, with the phone's usual media controls. */
class YtService : Service() {
    private lateinit var session: MediaSession
    private var cover: Bitmap? = null
    private var coverOf: String? = null
    private var seen = false
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate(); live = this
        session = MediaSession(this, "Mosaic YouTube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = YtWeb.play()
                override fun onPause() = YtWeb.pause()
                override fun onStop() = YtWeb.pause()
                override fun onSkipToNext() = YtWeb.next()
                override fun onSkipToPrevious() = YtWeb.previous()
                override fun onSeekTo(p: Long) = YtWeb.seek(p)
            })
            isActive = true
        }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) { PLAY -> YtWeb.play(); PAUSE -> YtWeb.pause(); NEXT -> YtWeb.next(); PREV -> YtWeb.previous(); CLOSE -> YtWeb.stop() }
        show(); seen = true
        if (!YtNow.active.value) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        return START_NOT_STICKY
    }

    private fun show() {
        val pic = YtNow.art.value
        if (pic != coverOf) {
            coverOf = pic; cover = null
            if (pic != null) imageLoader.enqueue(ImageRequest.Builder(this).data(pic).size(512).allowHardware(false).target { d -> if (coverOf == pic) { cover = (d as? BitmapDrawable)?.bitmap; post() } }.build())
        }
        post()
    }

    private fun post() {
        val on = YtNow.playing.value
        val line = if (!YtNow.held.value) YtNow.artist.value else if (YtNow.bySite.value) "Stopped by YouTube in the background" else "Paused in the background"
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, YtNow.title.value).putString(MediaMetadata.METADATA_KEY_ARTIST, line)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, YtNow.dur.longValue).apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build())
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, YtNow.pos.longValue, if (on) 1f else 0f).build())
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "YouTube playback", NotificationManager.IMPORTANCE_LOW))
        fun act(icon: Int, name: String, a: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), name,
            PendingIntent.getService(this, a.hashCode(), Intent(this, YtService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_n_play).setContentTitle(YtNow.title.value).setContentText(line).setLargeIcon(cover).setOngoing(on)
            .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra("openPlaying", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(act(R.drawable.ic_n_prev, "Previous", PREV)).addAction(if (on) act(R.drawable.ic_n_pause, "Pause", PAUSE) else act(R.drawable.ic_n_play, "Play", PLAY))
            .addAction(act(R.drawable.ic_n_next, "Next", NEXT)).addAction(act(R.drawable.ic_n_close, "Close", CLOSE))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
        try { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) } catch (e: Exception) { Log.w("Mosaic", "YouTube controls couldn't be shown", e) }
    }

    override fun onDestroy() { live = null; session.release(); super.onDestroy() }

    companion object {
        private const val CH = "youtube"; private const val ID = 7702
        const val PLAY = "grove.yt.PLAY"; const val PAUSE = "grove.yt.PAUSE"; const val NEXT = "grove.yt.NEXT"; const val PREV = "grove.yt.PREV"; const val CLOSE = "grove.yt.CLOSE"
        fun update(c: Context) { try { c.startForegroundService(Intent(c, YtService::class.java)) } catch (e: Exception) { Log.w("Mosaic", "YouTube can't go on in the background", e) } }
        private var live: YtService? = null
        /** a start that is still on its way ends itself (stopping it from outside at that moment would crash the app) */
        fun stop() { live?.let { it.stopForeground(STOP_FOREGROUND_REMOVE); if (it.seen) it.stopSelf() } }
    }
}

/** YouTube's larger still pictures have black bars above and below; this size hasn't */
private fun noBars(u: String?) = u?.replace(Regex("(i\\d*\\.ytimg\\.com/vi/[^/]+)/(hq|sd|)default\\.jpg.*"), "$1/mqdefault.jpg")

/** the small bar above the bottom icons, while YouTube Music plays */
@Composable
fun YtBar(onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.bg).border(1.dp, BW.line, R12)) {
        Row(Modifier.fillMaxWidth().tap(onOpen).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(noBars(YtNow.art.value), Modifier.size(42.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { T(YtNow.title.value, bold = true); Sub(YtNow.artist.value, size = 12) }
            IconBtn(if (YtNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", size = 28) { YtWeb.toggle() }
            IconBtn(Icons.Rounded.SkipNext, "Next", size = 28) { YtWeb.next() }
        }
        ProgressStrip { val d = YtNow.dur.longValue; if (d > 0) YtNow.pos.longValue.toFloat() / d else 0f }
    }
}

/** "Song (Official Video) [4K]" → "Song", for finding lyrics */
private fun plainTitle(t: String) = t.replace(Regex("""\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|remaster|4k|hd|mv|m/v)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "").trim().ifEmpty { t }

/** Mosaic's own Now playing page for YouTube Music */
@Composable
fun YtPlayingScreen() {
    val back = LocalBack.current
    val ctx = LocalContext.current
    val title = YtNow.title.value; val artist = YtNow.artist.value
    val id = "yt:$artist - $title"
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var lyrics by remember(id) { mutableStateOf<Lyrics?>(null) }
    var loading by remember(id) { mutableStateOf(true) }
    LaunchedEffect(id, reload) {
        loading = true
        var n = 0; while (YtNow.dur.longValue <= 0 && n++ < 20) delay(200) // the length helps to find the right version
        lyrics = LyricsRepository.load(ctx, TrackKey(id, null, null, plainTitle(title), artist, null, YtNow.dur.longValue, plainTitle(title)))
        loading = false
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: SecurityException) { Log.w("Mosaic", "lyrics file permission", e) }
            Prefs(ctx).setLyricsFor(id, uri.toString()); reload++
        }
    }
    // the page is asked once a second; the lyrics follow smoothly in between
    val now = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { now.longValue = YtNow.pos.longValue + if (YtNow.playing.value) (android.os.SystemClock.elapsedRealtime() - YtNow.at).coerceIn(0, 3000) else 0; delay(100) } }
    LaunchedEffect(id) { while (true) { YtWeb.readQueue(); delay(3000) } }
    val queue = YtNow.queue.value
    val at = queue.indexOfFirst { it.now }.let { if (it >= 0) it else queue.indexOfFirst { q -> q.title == title } }
    val next = queue.getOrNull(at + 1)
    var showQueue by remember { mutableStateOf(false) }
    val color by rememberPageColor(noBars(YtNow.art.value))
    val website = { UiMemory.tabs["music"] = "youtube"; HomeNav.goto.value = "music" }
    PlayerPage(color, showLyrics, back, picture = { YtNow.art.value.let { u -> Cover(u, if (noBars(u) != u) Modifier.clipToBounds().graphicsLayer { scaleX = 1.36f; scaleY = 1.36f } else Modifier) } }, top = {
        TwoWay(Icons.Rounded.MusicNote, "Cover", Icons.Rounded.Lyrics, "Lyrics", showLyrics) { showLyrics = it }
        IconBtn(Icons.Rounded.MoreVert, "More") { Menu.show(null, listOf(
            Triple(Icons.Rounded.Language, "Show in the YouTube tab", website),
            Triple(Icons.Rounded.Lyrics, "Use my own .lrc lyrics file") { pick.launch(arrayOf("*/*")) },
            Triple(Icons.Rounded.Close, "Stop YouTube Music") { back(); YtWeb.stop() })) }
    }, middle = {
        if (showLyrics) LyricsView(lyrics, loading, { now.longValue }, YtWeb::seek, { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxSize().padding(horizontal = 20.dp))
        else Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { showLyrics = true } })
    }, controls = {
        BigTitle(title, website)
        T(artist, Modifier.padding(top = 2.dp, bottom = 4.dp), 16, BW.fg.copy(alpha = 0.7f))
        LiveLyric(if (showLyrics) null else lyrics, { now.longValue }) { showLyrics = true }
        Pills(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
            YtNow.views.value?.let { PillBtn(Icons.Rounded.PlayArrow, "Views", it) }
            VotePill(YtNow.likes.value, YtNow.mine.value, { YtWeb.like(true) }, { YtWeb.like(false) })
            PillBtn(Icons.Rounded.Lyrics, "Lyrics", "Lyrics") { showLyrics = !showLyrics }
        }
        SeekBar(now, YtNow.dur, off = BW.fg.copy(alpha = 0.25f), onSeek = YtWeb::seek)
        TimeRow(now, YtNow.dur, "YouTube")
        BigControls(YtNow.playing.value, YtWeb::toggle, YtWeb::previous, YtWeb::next,
            { IconBtn(Icons.Rounded.Shuffle, "Shuffle", size = 26) { YtWeb.shuffle(); toast(ctx, "Next songs shuffled") } },
            { IconBtn(if (YtNow.repeat.value == "ONE") Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat", size = 26,
                tint = if (YtNow.repeat.value == "ONE" || YtNow.repeat.value == "ALL") BW.fg else BW.fg.copy(alpha = 0.5f)) { YtWeb.repeat() } })
        NextUp(next?.title, next?.artist, next?.art) { showQueue = true }
    })
    Sheet(showQueue, { showQueue = false }) {
        T("Next", size = 20, bold = true)
        Sub(if (queue.isEmpty()) "YouTube has no list for this song" else "From YouTube Music. Tap a song to play it", Modifier.padding(bottom = 6.dp))
        val list = rememberLazyListState(at.coerceAtLeast(0))
        LazyColumn(Modifier.weight(1f, false), list) {
            itemsIndexed(queue) { i, q ->
                Item(q.title, q.artist, bold = i == at, lead = { Pic(q.art, Modifier.size(44.dp)) }, tail = { if (i == at) Sub("Playing") }) { if (i != at) YtWeb.playFrom(i, q.title) }
            }
        }
    }
}
