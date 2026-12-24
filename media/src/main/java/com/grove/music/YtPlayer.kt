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
    fun clear(ctx: Context) { active.value = false; playing.value = false; held.value = false; YtService.stop() }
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
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, YtNow.title.value).putString(MediaMetadata.METADATA_KEY_ARTIST, YtNow.artist.value)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, YtNow.dur.longValue).apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build())
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, YtNow.pos.longValue, if (on) 1f else 0f).build())
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "YouTube playback", NotificationManager.IMPORTANCE_LOW))
        fun act(icon: Int, name: String, a: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), name,
            PendingIntent.getService(this, a.hashCode(), Intent(this, YtService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_n_play).setContentTitle(YtNow.title.value).setContentText(if (YtNow.held.value) "Paused in the background. Goes on when you open Mosaic" else YtNow.artist.value).setLargeIcon(cover).setOngoing(on)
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

/** the small bar above the bottom icons, while YouTube Music plays */
@Composable
fun YtBar(onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.bg).border(1.dp, BW.line, R12)) {
        Row(Modifier.fillMaxWidth().tap(onOpen).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(YtNow.art.value, Modifier.size(42.dp))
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
    Column(Modifier.fillMaxSize().background(BW.bg)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.KeyboardArrowDown, "Close", size = 30, onClick = back)
            Sub("YouTube Music", Modifier.weight(1f).padding(horizontal = 8.dp).wrapContentWidth(Alignment.CenterHorizontally))
            IconBtn(Icons.Rounded.MoreHoriz, "More") { Menu.show(null, listOf(
                Triple(Icons.Rounded.Language, "Show in the YouTube tab") { UiMemory.tabs["music"] = "youtube"; HomeNav.goto.value = "music" },
                Triple(Icons.Rounded.Close, "Stop YouTube Music") { back(); YtWeb.stop() })) }
        }
        if (showLyrics) LyricsView(lyrics, loading, { now.longValue }, YtWeb::seek, { pick.launch(arrayOf("*/*")) }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp))
        else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Pic(YtNow.art.value, Modifier.size(minOf(maxWidth, maxHeight)).tap { showLyrics = true }) }
        Column(Modifier.padding(horizontal = 24.dp)) {
            LiveLyric(if (showLyrics) null else lyrics, { now.longValue }) { showLyrics = true }
            T(YtNow.title.value, Modifier.padding(top = 10.dp), 21, bold = true, max = 2)
            T(YtNow.artist.value, Modifier.padding(vertical = 4.dp), 16, BW.dim)
            Spacer(Modifier.height(6.dp))
            SeekBar(now, YtNow.dur, onSeek = YtWeb::seek)
            TimeRow(now, YtNow.dur, "YouTube")
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(56.dp), size = 40) { YtWeb.previous() }
                Box(Modifier.size(72.dp).tap { YtWeb.toggle() }.clip(CircleShape).background(BW.fg), contentAlignment = Alignment.Center) {
                    Icon(if (YtNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", tint = BW.bg, modifier = Modifier.size(40.dp)) }
                IconBtn(Icons.Rounded.SkipNext, "Next", Modifier.size(56.dp), size = 40) { YtWeb.next() }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { IconBtn(Icons.Rounded.Lyrics, "Lyrics", tint = if (showLyrics) BW.fg else BW.dim) { showLyrics = !showLyrics } }
        }
    }
}
