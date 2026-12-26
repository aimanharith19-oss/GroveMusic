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

/** What a website plays, for Mosaic's own player, small bar and notification. */
object WebNow {
    /** the website it comes from ([Site.id]) */
    var tab: String? = null
        private set
    /** it was the last thing played: Mosaic's player shows it (not the phone's own music) */
    val active = mutableStateOf(false)
    val title = mutableStateOf("")
    val artist = mutableStateOf("")
    val art = mutableStateOf<String?>(null)
    val playing = mutableStateOf(false)
    val pos = mutableLongStateOf(0L)
    /** when [pos] was read, so lyrics can follow in between */
    var at = 0L
    val dur = mutableLongStateOf(0L)

    fun set(ctx: Context, id: String, t: String, a: String, pic: String?, on: Boolean, p: Long, d: Long) {
        if (id != tab && !on) return
        val began = on && (!playing.value || id != tab)
        if (id != tab) Webs.tab(tab)?.let { if (it.playing) it.pause() } // one website at a time
        val changed = id != tab || t != title.value || a != artist.value || pic != art.value || on != playing.value || d != dur.longValue || kotlin.math.abs(p - pos.longValue) > 4000
        tab = id; at = android.os.SystemClock.elapsedRealtime()
        title.value = t; artist.value = a; art.value = pic; playing.value = on; pos.longValue = p; dur.longValue = d
        if (began) { active.value = true; PlaybackService.pauseMusic(); VideoNow.send(ctx, VideoActivity.ACT_PAUSE) } // only one thing plays at a time
        if (active.value && changed) WebService.update(ctx)
    }
    /** something else plays now, or the page was closed */
    fun clear() { active.value = false; playing.value = false; tab = null; WebService.stop() }
    private val page get() = Webs.tab(tab)
    fun play() { page?.play() }
    fun pause() { page?.pause() }
    fun toggle() = if (playing.value) pause() else play()
    fun next() { page?.next() }
    fun previous() { page?.previous() }
    fun seek(ms: Long) { pos.longValue = ms; at = android.os.SystemClock.elapsedRealtime(); page?.seek(ms) }
    fun stop() { pause(); clear() }
    /** opens the website itself */
    fun visit() { tab?.let { Webs.show(it) }; HomeNav.goto.value = "web" }
}

/** Keeps the page alive while you use other apps, with the phone's usual media controls. */
class WebService : Service() {
    private lateinit var session: MediaSession
    private var cover: Bitmap? = null
    private var coverOf: String? = null
    private var seen = false
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate(); live = this
        session = MediaSession(this, "Mosaic web").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = WebNow.play()
                override fun onPause() = WebNow.pause()
                override fun onStop() = WebNow.pause()
                override fun onSkipToNext() = WebNow.next()
                override fun onSkipToPrevious() = WebNow.previous()
                override fun onSeekTo(p: Long) = WebNow.seek(p)
            })
            isActive = true
        }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) { PLAY -> WebNow.play(); PAUSE -> WebNow.pause(); NEXT -> WebNow.next(); PREV -> WebNow.previous(); CLOSE -> WebNow.stop() }
        show(); seen = true
        if (!WebNow.active.value) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        return START_NOT_STICKY
    }

    private fun show() {
        val pic = WebNow.art.value
        if (pic != coverOf) {
            coverOf = pic; cover = null
            if (pic != null) imageLoader.enqueue(ImageRequest.Builder(this).data(pic).size(512).allowHardware(false).target { d -> if (coverOf == pic) { cover = (d as? BitmapDrawable)?.bitmap; post() } }.build())
        }
        post()
    }

    private fun post() {
        val on = WebNow.playing.value
        val line = WebNow.artist.value
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, WebNow.title.value).putString(MediaMetadata.METADATA_KEY_ARTIST, line)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, WebNow.dur.longValue).apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build())
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, WebNow.pos.longValue, if (on) 1f else 0f).build())
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "Website playback", NotificationManager.IMPORTANCE_LOW))
        fun act(icon: Int, name: String, a: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), name,
            PendingIntent.getService(this, a.hashCode(), Intent(this, WebService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_n_play).setContentTitle(WebNow.title.value).setContentText(line).setLargeIcon(cover).setOngoing(on)
            .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra("openPlaying", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(act(R.drawable.ic_n_prev, "Previous", PREV)).addAction(if (on) act(R.drawable.ic_n_pause, "Pause", PAUSE) else act(R.drawable.ic_n_play, "Play", PLAY))
            .addAction(act(R.drawable.ic_n_next, "Next", NEXT)).addAction(act(R.drawable.ic_n_close, "Close", CLOSE))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
        try { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) } catch (e: Exception) { Log.w("Mosaic", "website controls couldn't be shown", e) }
    }

    override fun onDestroy() { live = null; session.release(); super.onDestroy() }

    companion object {
        private const val CH = "web"; private const val ID = 7702
        const val PLAY = "grove.web.PLAY"; const val PAUSE = "grove.web.PAUSE"; const val NEXT = "grove.web.NEXT"; const val PREV = "grove.web.PREV"; const val CLOSE = "grove.web.CLOSE"
        fun update(c: Context) { try { c.startForegroundService(Intent(c, WebService::class.java)) } catch (e: Exception) { Log.w("Mosaic", "a website can't go on in the background", e) } }
        private var live: WebService? = null
        /** a start that is still on its way ends itself (stopping it from outside at that moment would crash the app) */
        fun stop() { live?.let { it.stopForeground(STOP_FOREGROUND_REMOVE); if (it.seen) it.stopSelf() } }
    }
}

/** YouTube's larger still pictures have black bars above and below; this size hasn't */
private fun noBars(u: String?) = u?.replace(Regex("(i\\d*\\.ytimg\\.com/vi/[^/]+)/(hq|sd|)default\\.jpg.*"), "$1/mqdefault.jpg")

/** the small bar above the bottom icons, while a website plays */
@Composable
fun WebBar(onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.bg).border(1.dp, BW.line, R12)) {
        Row(Modifier.fillMaxWidth().tap(onOpen).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(noBars(WebNow.art.value), Modifier.size(42.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { T(WebNow.title.value, bold = true); Sub(WebNow.artist.value, size = 12) }
            IconBtn(if (WebNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", size = 28) { WebNow.toggle() }
            IconBtn(Icons.Rounded.SkipNext, "Next", size = 28) { WebNow.next() }
        }
        ProgressStrip { val d = WebNow.dur.longValue; if (d > 0) WebNow.pos.longValue.toFloat() / d else 0f }
    }
}

/** "Song (Official Video) [4K]" → "Song", for finding lyrics */
private fun plainTitle(t: String) = t.replace(Regex("""\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|remaster|4k|hd|mv|m/v)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "").trim().ifEmpty { t }

/** Mosaic's own Now playing page for websites */
@Composable
fun WebPlayingScreen() {
    val back = LocalBack.current
    val ctx = LocalContext.current
    val title = WebNow.title.value; val artist = WebNow.artist.value
    val id = "web:$artist - $title"
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var lyrics by remember(id) { mutableStateOf<Lyrics?>(null) }
    var loading by remember(id) { mutableStateOf(true) }
    LaunchedEffect(id, reload) {
        loading = true
        var n = 0; while (WebNow.dur.longValue <= 0 && n++ < 20) delay(200) // the length helps to find the right version
        lyrics = LyricsRepository.load(ctx, TrackKey(id, null, null, plainTitle(title), artist, null, WebNow.dur.longValue, plainTitle(title)))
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
    LaunchedEffect(Unit) { while (true) { now.longValue = WebNow.pos.longValue + if (WebNow.playing.value) (android.os.SystemClock.elapsedRealtime() - WebNow.at).coerceIn(0, 6000) else 0; delay(100) } }
    val color by rememberPageColor(noBars(WebNow.art.value))
    val website = { WebNow.visit() }
    PlayerPage(color, noBars(WebNow.art.value), WebNow.playing.value, showLyrics, back, picture = { WebNow.art.value.let { u -> Cover(u, if (noBars(u) != u) Modifier.clipToBounds().graphicsLayer { scaleX = 1.36f; scaleY = 1.36f } else Modifier) } }, top = {
        TwoWay(Icons.Rounded.MusicNote, "Cover", Icons.Rounded.Lyrics, "Lyrics", showLyrics) { showLyrics = it }
        IconBtn(Icons.Rounded.MoreVert, "More") { Menu.show(null, listOf(
            Triple(Icons.Rounded.Language, "Show the website", website),
            Triple(Icons.Rounded.Lyrics, "Use my own .lrc lyrics file") { pick.launch(arrayOf("*/*")) },
            Triple(Icons.Rounded.Close, "Stop") { back(); WebNow.stop() })) }
    }, middle = {
        if (showLyrics) LyricsView(lyrics, loading, { now.longValue }, WebNow::seek, { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { showLyrics = true } })
    }, controls = {
        BigTitle(title, website)
        T(artist, Modifier.padding(top = 2.dp, bottom = 4.dp), 16, BW.fg.copy(alpha = 0.7f))
        LiveLyric(if (showLyrics) null else lyrics, { now.longValue }) { showLyrics = true }
        Pills(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
            PillBtn(Icons.Rounded.Language, "Website", Webs.site(WebNow.tab)?.name ?: "Website", website)
            PillBtn(Icons.Rounded.Lyrics, "Lyrics", "Lyrics") { showLyrics = !showLyrics }
        }
        SeekBar(now, WebNow.dur, off = BW.fg.copy(alpha = 0.25f), onSeek = WebNow::seek)
        TimeRow(now, WebNow.dur, "")
        BigControls(WebNow.playing.value, WebNow::toggle, WebNow::previous, WebNow::next,
            { IconBtn(Icons.Rounded.Replay10, "Back 10 seconds", size = 28) { WebNow.seek((now.longValue - 10_000).coerceAtLeast(0)) } },
            { IconBtn(Icons.Rounded.Forward10, "Forward 10 seconds", size = 28) { WebNow.seek(now.longValue + 10_000) } })
        Spacer(Modifier.height(24.dp))
    })
}
