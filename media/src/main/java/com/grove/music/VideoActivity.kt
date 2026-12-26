package com.grove.music

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/** Full-screen video player on VLC (plays almost any format) with picture-in-picture. */
class VideoActivity : ComponentActivity() {
    private lateinit var lib: LibVLC
    private lateinit var player: MediaPlayer
    /** hardware engine (ExoPlayer) for 4K / 8K — same screen and controls, only the decoder changes */
    private var exo: androidx.media3.exoplayer.ExoPlayer? = null
    private val hw = mutableStateOf(false)
    private val loading = mutableStateOf(true)
    // once the player is released (closing, or jumping to the next episode) nothing may touch VLC again:
    // a late timer asking "is it playing?" crashed the app ("can't get VLCObject instance")
    @Volatile private var dead = false
    private var openJob: kotlinx.coroutines.Job? = null
    /** the file being played (for seek-bar frame previews) */
    private var src: Uri? = null
    private var preview: FramePreview? = null
    private val exoListener = object : androidx.media3.common.Player.Listener {
                            override fun onIsPlayingChanged(isPlaying: Boolean) { refresh() }
                            // the real picture size (Android's file info is often missing or 16:9): picture-in-picture follows it
                            override fun onVideoSizeChanged(vs: androidx.media3.common.VideoSize) {
                                if (vs.width > 0 && vs.height > 0) setVideoSize((vs.width * vs.pixelWidthHeightRatio).toInt(), vs.height)
                            }
                            override fun onPlaybackStateChanged(state: Int) {
                                if (state == androidx.media3.common.Player.STATE_ENDED) playNextEpisode()
                            }
                            // the hardware engine can't play this file (e.g. DTS / TrueHD audio, odd codec) → VLC takes over
                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { fallbackToVlc() }
                            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                                val audio = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                                if (audio.isNotEmpty() && audio.none { g -> (0 until g.length).any { g.isTrackSupported(it) } }) fallbackToVlc()
                            }
    }
    private val handler by lazy { android.os.Handler(mainLooper) }
    /** VLC is busy switching or stopping a video on its own thread: the player is locked until it's done, so the main
     *  thread must not touch it (asking even the time then froze the app); last known values are used meanwhile */
    private val vlcBusy = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastTime = 0L
    @Volatile private var lastLen = 0L
    @Volatile private var lastPlaying = false
    private inline fun <T> vlc(def: T, f: () -> T): T = if (dead || vlcBusy.get() > 0) def else runCatching(f).getOrDefault(def)
    /** run on VLC's own thread, marking the player busy until done */
    private fun onVlc(after: (() -> Unit)? = null, task: () -> Unit) {
        if (vlcThread.isShutdown) return
        vlcBusy.incrementAndGet()
        vlcThread.execute {
            try { task() } catch (e: Exception) { android.util.Log.w("Mosaic", "video player task failed", e) }
            finally { vlcBusy.decrementAndGet() }
            // the rest carries on on the main thread once the player is free again
            if (!dead) handler.post { if (!dead) { after?.invoke(); fitPicture() } }
        }
    }

    /** VLC's picture view, and how it should fill its box (whole picture, or zoomed to fill) */
    private var vlcView: VLCVideoLayout? = null
    /** this screen's own place for the picture, and the place it should be in now (null = nowhere, only sound) */
    private var ownBox: PictureBox? = null
    private var target: PictureBox? = null
    private var ownScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    /** VLC's drawing surfaces: kept while the view moves to another screen, so the picture never stops or restarts */
    private val surfaces = HashMap<android.view.TextureView, android.graphics.SurfaceTexture>()
    private var trackOff = false

    /**
     * A place where the picture can be. There is one picture view for the whole app and it travels between these.
     * In the mini player it keeps its full size and is only shown smaller, so VLC doesn't have to do anything.
     */
    class PictureBox(c: Context, val own: Boolean) : android.widget.FrameLayout(c) {
        init { clipChildren = true }
        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
            setMeasuredDimension(w, h)
            val k = getChildAt(0) ?: return
            val (kw, kh) = if (own || fullW <= 0) w to h else fullW to fullH
            k.measure(MeasureSpec.makeMeasureSpec(kw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(kh, MeasureSpec.EXACTLY))
        }
        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val k = getChildAt(0) ?: return
            val w = r - l; val h = b - t; val kw = k.measuredWidth; val kh = k.measuredHeight
            k.layout(0, 0, kw, kh)
            val z = if (own || kw == 0 || kh == 0) 1f else maxOf(w.toFloat() / kw, h.toFloat() / kh)
            k.pivotX = 0f; k.pivotY = 0f; k.scaleX = z; k.scaleY = z
            k.translationX = (w - kw * z) / 2; k.translationY = (h - kh * z) / 2
        }
        companion object { var fullW = 0; var fullH = 0 }
    }

    /** put the picture here from now on (this screen, the mini player, or the small window over a comic) */
    fun showIn(b: PictureBox) { target = b; handler.removeCallbacks(noPicture); place() }
    /** this place is going away: if nothing else takes the picture within a moment, only the sound goes on */
    fun releaseFrom(b: PictureBox) { if (target === b) { target = null; handler.removeCallbacks(noPicture); handler.postDelayed(noPicture, 700) } }

    private val noPicture: Runnable = object : Runnable { override fun run() {
        if (dead || target != null) return
        if (vlcBusy.get() > 0) { handler.postDelayed(this, 150); return }
        // nobody takes the frames now: VLC would get stuck on them
        grabCover(); trackOff = true
        vlc(Unit) { player.setVideoTrackEnabled(false) }
    } }

    private fun place() {
        val b = target ?: return
        if (dead) return
        try {
            val v = vlcView ?: VLCVideoLayout(this).also { v ->
                v.background = null
                player.attachViews(v, null, true, true)
                keepSurfaces(v); vlcView = v
                v.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob -> if (r - l != or - ol || bt - t != ob - ot) fitPicture() }
            }
            if (v.parent !== b) {
                if (v.parent != null) grabCover()
                (v.parent as? android.view.ViewGroup)?.removeView(v)
                surfaces.forEach { (tv, st) -> if (tv.surfaceTexture !== st) tv.setSurfaceTexture(st) }
                b.addView(v, android.widget.FrameLayout.LayoutParams(-1, -1))
                handler.removeCallbacks(uncover); handler.postDelayed(uncover, if (trackOff) 1500 else 500)
            }
            vlcScale = ownScale
            if (trackOff) trackOn()
        } catch (e: Exception) { android.util.Log.w("Mosaic", "couldn't move the picture", e) }
    }
    /** the picture was off (only sound): decoding must begin at a whole frame, else there are green or grey blocks */
    private fun trackOn() {
        if (dead || target == null || !trackOff) return
        if (vlcBusy.get() > 0) { handler.postDelayed({ trackOn() }, 120); return }
        trackOff = false
        vlc(Unit) { player.setVideoTrackEnabled(true); val at = player.time; if (at > 0) player.time = at }
        fitPicture()
    }
    /** when Android takes the view off a screen, its surface stays alive for the next one */
    private fun keepSurfaces(v: android.view.View) {
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) keepSurfaces(v.getChildAt(i))
        val tv = v as? android.view.TextureView ?: return
        val vlcs = tv.surfaceTextureListener
        tv.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) { surfaces[tv] = st; vlcs?.onSurfaceTextureAvailable(st, w, h) }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) { vlcs?.onSurfaceTextureSizeChanged(st, w, h) }
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture) = false
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) { vlcs?.onSurfaceTextureUpdated(st) }
        }
    }
    /** the last frame lies behind the picture for the instant it needs to appear in its new place */
    private val uncover = Runnable { VideoNow.cover.value = null }
    private fun grabCover() {
        val x = vlcView?.let { textureOf(it) } ?: return
        if (!x.isAvailable || x.width <= 0 || x.height <= 0) return
        val w = x.width.coerceAtMost(480)
        x.getBitmap(w, (w.toFloat() * x.height / x.width).toInt().coerceAtLeast(1))?.let { VideoNow.cover.value = it }
    }
    private fun textureOf(v: android.view.View): android.view.TextureView? = v as? android.view.TextureView
        ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { textureOf(g.getChildAt(it)) } }

    // ── moving between the full player and the mini player ──
    /** 0 = full player, 1 = exactly over the mini player's picture */
    private val dock = mutableFloatStateOf(1f)
    /** the full player is put away (its screen is empty and behind the app) */
    private var docked = true
    private val dockGo = mutableIntStateOf(0)
    private val dockTo = mutableStateOf(0f to 0f) // where it glides to, and how fast it was already going
    private fun glide(to: Float, speed: Float = 0f) {
        if (to > 0f) VideoNow.bar.value = true
        dockTo.value = to to speed; dockGo.intValue++
    }
    /** glided all the way down: hand the picture to the mini player and step behind the app, without any screen animation */
    private fun dockDone() {
        if (docked || isFinishing) return
        docked = true
        savePos()
        VideoNow.picture.value = true
        audioOnly.value = true
        refresh(); pipParams(true)
        val t0 = android.os.SystemClock.uptimeMillis()
        lateinit var step: Runnable
        step = Runnable {
            if (dead || !docked) return@Runnable
            val taken = target != null && target !== ownBox
            if (!taken && VideoNow.under.get() > 0 && android.os.SystemClock.uptimeMillis() - t0 < 600) { handler.postDelayed(step, 16); return@Runnable }
            handler.postDelayed({ if (docked && !dead) {
                away.value = true
                shown = kotlinx.coroutines.CompletableDeferred()
                if (VideoNow.under.get() > 0) handler.postDelayed({ if (docked && !dead) moveTaskToBack(true) }, 40)
                else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
            } }, 50)
        }
        handler.post(step)
    }
    private val away = mutableStateOf(false)
    /** waits until a frame of this screen has really been drawn; false if none was for a while */
    private suspend fun drawn(): Boolean = kotlinx.coroutines.withTimeoutOrNull(120) {
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c ->
            val v = window.decorView
            if (Build.VERSION.SDK_INT >= 29) v.viewTreeObserver.registerFrameCommitCallback { handler.post { if (c.isActive) c.resumeWith(Result.success(Unit)) } }
            else v.postOnAnimation { if (c.isActive) c.resumeWith(Result.success(Unit)) }
            v.invalidate()
        }
        true
    } ?: false
    /** the picture grows from the mini player. Each step waits for the one before to be on screen, so it's never skipped */
    private suspend fun grow() {
        val began = android.os.SystemClock.uptimeMillis()
        kotlinx.coroutines.withTimeoutOrNull(250) { shown.await() }
        var ok = 0
        while (ok < 2 && android.os.SystemClock.uptimeMillis() - began < 600) if (drawn()) ok++
        val ease = androidx.compose.animation.core.FastOutSlowInEasing
        var t = 0f; var last = System.nanoTime()
        while (t < 1f) {
            val y = drawn(); val n = System.nanoTime()
            t += if (y) ((n - last) / 1e6f).coerceIn(4f, 34f) / 300f else 0.12f
            last = n
            dock.floatValue = 1f - ease.transform(t.coerceAtMost(1f))
        }
        dock.floatValue = 0f
    }
    /** Android shows this screen only some time after it was asked for: the growing starts once it is really there */
    private var shown = kotlinx.coroutines.CompletableDeferred<Unit>()
    override fun onEnterAnimationComplete() { super.onEnterAnimationComplete(); shown.complete(Unit) }

    /** how much has been watched, for the mini player's line */
    fun fraction(): Float { val l = pLen; return if (l > 0) (pTime.toFloat() / l).coerceIn(0f, 1f) else 0f }
    private var vlcScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    private val fitNow = Runnable { fitOnce() }
    /**
     * Makes the picture fill its box again. Asked for whenever the box changes size (small window, full screen, turning the phone)
     * and after every video change. Done a few times, because the box is still changing while Android animates the small window.
     */
    fun fitPicture() {
        handler.removeCallbacks(fitNow)
        for (d in longArrayOf(0, 150, 400, 900, 1800)) handler.postDelayed(fitNow, d)
    }
    private fun fitOnce() {
        if (dead || vlcView == null || exo != null) return
        // busy switching videos: not skipped (that left the picture at the small window's size), only later
        if (vlcBusy.get() > 0) { handler.postDelayed(fitNow, 120); return }
        try { if (player.videoScale != vlcScale) player.videoScale = vlcScale; player.updateVideoSurfaces() }
        catch (e: Exception) { android.util.Log.w("Mosaic", "couldn't resize the picture", e) }
    }
    /** the picture is clearly smaller than its box both ways: it kept an old size */
    private fun pictureTooSmall(): Boolean {
        val box = vlcView ?: return false
        val pic = textureOf(box) ?: return false
        return exo == null && pic.width > 0 && box.width > 0 && pic.width < box.width * 0.96f && pic.height < box.height * 0.96f
    }
    private var pTime: Long
        get() = if (vlcBusy.get() > 0) lastTime else vlc(lastTime) { exo?.currentPosition ?: player.time }.also { lastTime = it }
        set(v) { lastTime = v; vlc(Unit) { val e = exo; if (e != null) e.seekTo(v) else player.time = v } }
    private val pLen: Long get() = if (vlcBusy.get() > 0) lastLen else vlc(lastLen) { exo?.let { e -> e.duration.takeIf { it > 0 } ?: 0L } ?: player.length }.also { lastLen = it }
    private val pPlaying: Boolean get() = if (vlcBusy.get() > 0) lastPlaying else vlc(lastPlaying) { exo?.isPlaying ?: player.isPlaying }.also { lastPlaying = it }
    // a video starting pauses the music (only one plays at a time)
    private fun pPlay() = vlc(Unit) { PlaybackService.pauseMusic(); Webs.yield(this); val e = exo; if (e != null) e.play() else player.play() }
    private fun pPause() = vlc(Unit) { val e = exo; if (e != null) e.pause() else player.pause() }
    private fun pStop() = vlc(Unit) { val e = exo; if (e != null) e.stop() else onVlc { player.stop() } }
    private var pfd: ParcelFileDescriptor? = null
    // a Compose state, so the episode list under the video follows what is playing
    private var videoId by mutableLongStateOf(0L)
    @Volatile private var vw = 16
    @Volatile private var vh = 9
    private val inPip = mutableStateOf(false)
    /** the playing picture's shape, so the portrait box fits it (tall videos aren't squeezed into a 16:9 strip) */
    private val videoRatio = androidx.compose.runtime.mutableFloatStateOf(16f / 9f)
    /** the picture's real shape, for sizing VLC's view ourselves */
    private val rawRatio = androidx.compose.runtime.mutableFloatStateOf(16f / 9f)

    // ── shared with the notification service ──
    private var session: android.media.session.MediaSession? = null
    var thumb: android.graphics.Bitmap? = null
    fun titleText() = title.value
    /** what the user asked for; VLC only reports the real state a moment later */
    private var want: Boolean? = null
    private fun playingNow() = want ?: pPlaying
    fun isPlaying() = ::player.isInitialized && playingNow()
    fun sessionToken() = session?.sessionToken
    fun toggle() {
        val play = !playingNow()
        want = play
        if (play) pPlay() else pPause()
        refresh()
        // once VLC has switched, go back to its real state
        handler.postDelayed({ if (pPlaying == play) { want = null }; refresh() }, 700)
    }
    fun skip(ms: Long) { pTime = (pTime + ms).coerceAtLeast(0); refresh() }

    /** audio only: keep the sound going in the background with no picture */
    private val audioOnly = mutableStateOf(false)
    /** setting (button in the player): leaving the player keeps the video's sound going, e.g. while reading comics or books */
    private val keep by lazy { mutableStateOf(getSharedPreferences("grove", MODE_PRIVATE).getBoolean("video_keep_playing", false)) }
    private fun setKeep(on: Boolean) {
        keep.value = on
        getSharedPreferences("grove", MODE_PRIVATE).edit().putBoolean("video_keep_playing", on).apply()
        pipParams(true)
        android.widget.Toast.makeText(this, if (on) "Leaving the player floats the video on top of comics, books and other apps" else "the video stops when you leave the player", android.widget.Toast.LENGTH_SHORT).show()
    }
    /** subtitles from the internet: "off", "en" or "ms" (button in the player) */
    private val subs by lazy { mutableStateOf(Subs.lang(this)) }
    private var subsFor = Long.MIN_VALUE
    private fun fetchSubs(force: Boolean = false) {
        val l = subs.value
        if (l == "off") return
        val id = videoId
        if (!force && subsFor == id) return
        subsFor = id
        val v = VideoQueue.all.firstOrNull { it.id == id }
        val name = v?.name ?: title.value
        val parsed = v?.parsed ?: ParsedName.of(name)
        lifecycleScope.launch {
            val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Subs.find(this@VideoActivity, name, parsed, l) }
            if (dead || id != videoId) return@launch
            if (f == null) { android.widget.Toast.makeText(this@VideoActivity, "No subtitles found online", android.widget.Toast.LENGTH_SHORT).show(); return@launch }
            val u = Uri.fromFile(f)
            val e = exo
            if (hw.value && e != null) {
                val pos = e.currentPosition
                val item = (e.currentMediaItem ?: return@launch).buildUpon().setSubtitleConfigurations(listOf(
                    androidx.media3.common.MediaItem.SubtitleConfiguration.Builder(u).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_SUBRIP)
                        .setLanguage(l).setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT).build())).build()
                e.setMediaItem(item, pos); e.prepare()
            } else vlc(Unit) { player.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, u, true) }
            android.widget.Toast.makeText(this@VideoActivity, "Subtitles added", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun cycleSubs() {
        val next = when (subs.value) { "off" -> "en"; "en" -> "ms"; else -> "off" }
        subs.value = next; Subs.setLang(this, next)
        android.widget.Toast.makeText(this, when (next) { "en" -> "finding English subtitles online"; "ms" -> "finding Malay subtitles online"; else -> "online subtitles off" },
            android.widget.Toast.LENGTH_SHORT).show()
        if (next != "off") fetchSubs(force = true)
        else exo?.let { e -> if (hw.value) e.trackSelectionParameters = e.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true).build() } ?: vlc(Unit) { player.spuTrack = -1 }
        if (next != "off") exo?.let { e -> e.trackSelectionParameters = e.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false).build() }
    }

    /** back with "keep playing" on: go to GroveMedia, sound keeps going (controls in the notification) */
    private fun leave() {
        if (!portraitNow() && !inPip.value) { exitFull(); return }
        if (!pPlaying) { finish(); return }
        // leaving while it plays: it goes on in the mini player
        toMini()
    }

    private fun refresh() {
        val st = android.media.session.PlaybackState.Builder()
            .setActions(android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_PAUSE or
                android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_SEEK_TO or
                android.media.session.PlaybackState.ACTION_FAST_FORWARD or android.media.session.PlaybackState.ACTION_REWIND or
                android.media.session.PlaybackState.ACTION_STOP)
            .setState(if (playingNow()) android.media.session.PlaybackState.STATE_PLAYING else android.media.session.PlaybackState.STATE_PAUSED,
                pTime, if (playingNow()) 1f else 0f).build()
        session?.setPlaybackState(st)
        session?.setMetadata(android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title.value)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "Mosaic")
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, pLen)
            .putBitmap(android.media.MediaMetadata.METADATA_KEY_ART, thumb).build())
        VideoService.update(this)
        pipActions()
        // what the app's own mini bar shows while the video plays as sound only
        VideoNow.title.value = title.value; VideoNow.id.longValue = videoId
        VideoNow.playing.value = playingNow(); VideoNow.audio.value = audioOnly.value
    }

    // picture-in-picture buttons: play/pause and "audio only"
    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            when (i.action) {
                VideoService.ACT_TOGGLE -> toggle()
                ACT_AUDIO -> goAudioOnly()
                ACT_STOP -> { pStop(); finish() }
                ACT_PAUSE -> if (pPlaying) { pPause(); refresh() }
                ACT_NEXT -> playNextEpisode()
            }
        }
    }

    private var pipKey = ""
    private fun pipActions() {
        if (Build.VERSION.SDK_INT < 26) return
        // only when something changed: re-sending the same picture-in-picture settings makes the window flicker
        val k = "${playingNow()}|$pPlaying|$vw|$vh|${audioOnly.value}"
        if (k == pipKey) return
        pipKey = k
        fun ra(icon: Int, t: String, action: String) = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, icon), t, t,
            android.app.PendingIntent.getBroadcast(this, action.hashCode(), Intent(action).setPackage(packageName), android.app.PendingIntent.FLAG_IMMUTABLE))
        val b = PictureInPictureParams.Builder().setActions(listOf(
            ra(if (playingNow()) R.drawable.ic_n_pause else R.drawable.ic_n_play, if (playingNow()) "Pause" else "Play", VideoService.ACT_TOGGLE),
            ra(R.drawable.ic_n_headphones, "Audio only", ACT_AUDIO)))
        runCatching { setPictureInPictureParams(b.build()) }
        runCatching { pipParams(true) } // auto-enter only while playing
    }

    /** close the picture, keep listening (controls stay in the notification) */
    private fun goAudioOnly() {
        VideoNow.picture.value = false
        soundOnly()
        moveTaskToBack(true)
    }

    companion object {
        const val ACT_AUDIO = "grove.video.AUDIO"
        const val ACT_STOP = "grove.video.STOP"
        const val ACT_PAUSE = "grove.video.PAUSE"
        const val ACT_NEXT = "grove.video.NEXT"
        var current: VideoActivity? = null
        /** play anything VLC can open from the internet: http(s) files, HLS (.m3u8), DASH, RTSP, RTMP, IPTV… */
        fun openUrl(ctx: Context, url: String) = VideoNow.stay().let { ctx.startActivity(Intent(ctx, VideoActivity::class.java)
            .putExtra("url", url).putExtra("title", Uri.parse(url).let { (it.lastPathSegment ?: it.host ?: url) })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        /** back from the mini player to the full player */
        fun resume(ctx: Context) { VideoNow.stay()
            ctx.startActivity(Intent(ctx, VideoActivity::class.java).putExtra("resume", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()) }
        /** GroveMedia's own portrait player, always on the VLC engine */
        fun open(ctx: Context, v: Video, title: String) {
            runCatching { PlaybackService.pauseMusic() }
            // from a TV show (its page, the videos tab, anywhere but the YouTube-style tab): play the whole show in order;
            // the YouTube-style tab plays a random mix next
            val feed = VideoQueue.feed; VideoQueue.feed = false
            VideoQueue.mode = if (feed) "feed" else "show"
            if (!feed) VideoQueue.fromStart = false
            VideoNow.stay()
            if (!feed && v.parsed.isEpisode && v.id !in VideoQueue.playlist)
                VideoQueue.playlist = VideoQueue.episodes(v).map { it.id }
            val hw = false
            if (v.id < 0) { ctx.startActivity(Intent(ctx, VideoActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.fromFile(java.io.File(v.path ?: "")))
                .putExtra("title", title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return }
            ctx.startActivity(Intent(ctx, VideoActivity::class.java).putExtra("id", v.id).putExtra("title", title)
                .putExtra("w", v.w).putExtra("h", v.h).putExtra("hw", hw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle())
        }
        fun openVlc(ctx: Context, v: Video, title: String) = if (v.id < 0) open(ctx, v, title) else ctx.startActivity(Intent(ctx, VideoActivity::class.java)
            .putExtra("id", v.id).putExtra("title", title).putExtra("w", v.w).putExtra("h", v.h)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        BW.init(this)
        super.onCreate(savedInstanceState)
        followPhone()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() = leave() })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // true full screen: draw under the camera cut-out, hide status & navigation bars (swipe from an edge to peek)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        applyBars(resources.configuration)
        fitPicture()
        current = this
        // let VLC drop late frames: forcing every frame made 4K 60fps fall behind and show a black picture
        lib = LibVLC(this, arrayListOf("--audio-time-stretch", "--codec=mediacodec_ndk,mediacodec_jni,all"))
        player = MediaPlayer(lib)
        session = android.media.session.MediaSession(this, "Mosaic Video").apply {
            setCallback(object : android.media.session.MediaSession.Callback() {
                override fun onPlay() { if (!playingNow()) toggle() }
                override fun onPause() { if (playingNow()) toggle() }
                override fun onSeekTo(pos: Long) { pTime = pos; refresh() }
                override fun onFastForward() = skip(10_000)
                override fun onRewind() = skip(-10_000)
                override fun onStop() { finish() }
            })
            isActive = true
        }
        player.setEventListener { e ->
            if (e.type == MediaPlayer.Event.Vout) { vouts = e.voutCount; if (e.voutCount > 0) { vlcSize(); loading.value = false;} }
            // VLC's spinning cone while the video opens or buffers
            if (e.type == MediaPlayer.Event.Opening) loading.value = true
            if (e.type == MediaPlayer.Event.Buffering) loading.value = e.buffering < 100f && !(pPlaying && vouts > 0)
            if (e.type == MediaPlayer.Event.Playing && vouts > 0) loading.value = false
            if (e.type == MediaPlayer.Event.EndReached || e.type == MediaPlayer.Event.EncounteredError || e.type == MediaPlayer.Event.Stopped) loading.value = false
            // the track's real size (and pixel shape) is often known only a moment later: ask again
            if (e.type == MediaPlayer.Event.Playing || e.type == MediaPlayer.Event.ESSelected || e.type == MediaPlayer.Event.Vout) {
                vlcSize(); handler.postDelayed({ vlcSize() }, 400); handler.postDelayed({ vlcSize() }, 1500) }
            if (e.type == MediaPlayer.Event.Playing && !retried) handler.postDelayed({ blackCheck() }, 1800)
            if (e.type == MediaPlayer.Event.Playing || e.type == MediaPlayer.Event.Paused) refresh()
            if (e.type == MediaPlayer.Event.EndReached) { refresh(); playNextEpisode() }
        }
        val f = android.content.IntentFilter().apply { addAction(VideoService.ACT_TOGGLE); addAction(ACT_AUDIO); addAction(ACT_STOP); addAction(ACT_NEXT); addAction(ACT_PAUSE) }
        registerReceiver(pipReceiver, f, RECEIVER_NOT_EXPORTED)
        load(intent)
        setContent { Screen() }
        pipParams(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("resume", false)) return
        if (intent.getLongExtra("id", 0L) == 0L && intent.data == null && intent.getStringExtra("url") == null) return // nothing new to open
        load(intent)
    }

    /** swipe down, back or the down arrow: the video goes on in the app's own mini player, picture and all */
    private fun toMini() {
        glide(1f)
    }
    private fun hwCanDecode(uri: Uri): Boolean = runCatching {
        val ex = android.media.MediaExtractor()
        try {
            ex.setDataSource(this, uri, null)
            val f = (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: return@runCatching true
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) != null
        } finally { ex.release() }
    }.getOrDefault(true)

    /** VLC's media switching waits for the old video to close, which can take seconds (it froze the app on the main
     *  thread: "not responding"); it runs on its own thread, and the rest carries on on the main thread afterwards */
    private val vlcThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mosaic-vlc") }
    private fun swapMedia(m: Media, oldFd: android.os.ParcelFileDescriptor? = null, then: () -> Unit = {}) {
        if (vlcThread.isShutdown) { m.release(); return }
        lastTime = 0L; lastLen = 0L
        onVlc(after = then) {
            runCatching { player.media = m }.onFailure { android.util.Log.w("Mosaic", "couldn't open video", it) }
            m.release()
            // the old file is closed only once VLC has let go of it
            oldFd?.let { f -> runCatching { f.close() }.onFailure { android.util.Log.w("Mosaic", "couldn't close old video file", it) } }
        }
    }

    private var stallTried = 0L
    private fun stallCheck(id: Long, path: String?) {
        if (dead || id != videoId || exo != null || stallTried == id) return
        if (vlc(true) { player.isPlaying || player.length > 0 || player.time > 0 }) return
        stallTried = id
        val m = path?.let { Media(lib, Uri.fromFile(java.io.File(it))) } ?: mk?.invoke() ?: return
        m.setHWDecoderEnabled(false, false); m.addOption(":no-mediacodec-dr")
        swapMedia(m) { vlc(Unit) { player.setVideoTrackEnabled(true) }; pPlay() }
        handler.postDelayed({
            if (!dead && id == videoId && vlc(false) { !player.isPlaying && player.length <= 0 })
                android.widget.Toast.makeText(this, "This video can't be played (file damaged or not supported)", android.widget.Toast.LENGTH_LONG).show()
        }, 4500)
    }

    private fun load(i: Intent) {
        // videos from For you start from the beginning; everything else goes on where you stopped
        val fresh = VideoQueue.fromStart || VideoQueue.restart; VideoQueue.restart = false
        loading.value = true
        savePos()
        videoId = i.getLongExtra("id", 0)
        if (!i.getBooleanExtra("back", false)) VideoQueue.watched(videoId)
        vw = i.getIntExtra("w", 16).coerceAtLeast(1); vh = i.getIntExtra("h", 9).coerceAtLeast(1)
        title.value = i.getStringExtra("title").orEmpty()
        if (i.getBooleanExtra("hw", false) && videoId != 0L &&
            hwCanDecode(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoId))) {
            if (exo == null) {
                onVlc { player.stop() }
                exo = androidx.media3.exoplayer.ExoPlayer.Builder(this, androidx.media3.exoplayer.DefaultRenderersFactory(this).setEnableDecoderFallback(true))
                    .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA)
                        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                    .setHandleAudioBecomingNoisy(true).build().also { e -> e.addListener(exoListener) }
            }
            hw.value = true
            val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoId)
            exo!!.setMediaItem(androidx.media3.common.MediaItem.fromUri(uri))
            src = uri; preview?.close(); preview = FramePreview(this, uri)
            val resume = getSharedPreferences("video_pos", MODE_PRIVATE).getLong(videoId.toString(), 0)
            if (resume > 5000 && !fresh) exo!!.seekTo(resume)
            exo!!.prepare(); exo!!.play()
            fetchSubs()
            lifecycleScope.launch { thumb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { contentResolver.loadThumbnail(uri, android.util.Size(512, 288), null) }.getOrNull() } }
            return
        }
        exo?.let { it.release(); exo = null }; hw.value = false
        // opened from a file manager / another app
        if (i.action == Intent.ACTION_VIEW && i.data != null) {
            val u = i.data!!
            src = u; preview?.close(); preview = FramePreview(this, u)
            title.value = runCatching { contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull()?.substringBeforeLast('.') ?: (u.lastPathSegment ?: "video")
            var old: android.os.ParcelFileDescriptor? = null
            if (u.scheme == "content") { val nf = contentResolver.openFileDescriptor(u, "r") ?: return; old = pfd; pfd = nf }
            retried = false; vouts = 0
            mk = { if (u.scheme == "content") Media(lib, pfd!!.fileDescriptor) else Media(lib, u).apply { addOption(":network-caching=1500") } }
            val m = mk!!()
            swapMedia(m, old) {
                @Suppress("DEPRECATION")
                (getSystemService(AUDIO_SERVICE) as AudioManager).requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                pPlay(); fetchSubs()
            }
            return
        }
        i.getStringExtra("url")?.let { url ->
            val m = Media(lib, Uri.parse(url)).apply { addOption(":network-caching=1500"); setHWDecoderEnabled(true, false) }
            thumb = null
            swapMedia(m) {
                @Suppress("DEPRECATION")
                (getSystemService(AUDIO_SERVICE) as AudioManager).requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                pPlay()
            }
            return
        }
        val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videoId)
        src = uri; preview?.close(); preview = FramePreview(this, uri)
        val id = videoId
        // opening the file asks Android's media storage, which can be slow: never on the main thread (it froze the app)
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            val fd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { contentResolver.openFileDescriptor(uri, "r") }.getOrNull() }
            // Android wouldn't hand the file over: open it by its path instead (before, nothing played: 0:00, no sound, no picture)
            val path = VideoQueue.all.firstOrNull { it.id == id }?.path ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { contentResolver.query(uri, arrayOf(android.provider.MediaStore.Video.Media.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull() }
            if (fd == null && path == null) { android.widget.Toast.makeText(this@VideoActivity, "Can't open this video", android.widget.Toast.LENGTH_LONG).show(); return@launch }
            if (dead || id != videoId) { fd?.close(); return@launch }
            val oldFd = pfd; pfd = fd
            retried = false; vouts = 0
            // can the phone's video chip decode this file? (AV1 / some HEVC can't on many phones → software, else only sound plays)
            val chipOk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hwCanDecode(uri) }
            mk = { (pfd?.let { Media(lib, it.fileDescriptor) } ?: Media(lib, Uri.fromFile(java.io.File(path!!)))).apply { setHWDecoderEnabled(chipOk, false) } }
            vlc(Unit) { player.setVideoTrackEnabled(true) }
            // still stuck at 0:00 after a few seconds: try again by its path with software decoding
            handler.postDelayed({ stallCheck(id, path) }, 4500)
            val m = mk!!()
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            swapMedia(m, oldFd) { started.complete(Unit) }
            started.await()
            if (dead || id != videoId) return@launch
            // pause the music player
            @Suppress("DEPRECATION")
            (getSystemService(AUDIO_SERVICE) as AudioManager).requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            pPlay()
            val resume = getSharedPreferences("video_pos", MODE_PRIVATE).getLong(id.toString(), 0)
            if (resume > 5000 && !fresh) pTime = resume
            fetchSubs()
            thumb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { contentResolver.loadThumbnail(uri, android.util.Size(512, 288), null) }.getOrNull() }
            refresh()
        }
    }

    private val title = mutableStateOf("")

    /** TV shows: when an episode ends, start the next one (the next season after the last episode). */
    private fun playNextEpisode() {
        // remember finished episodes (home picks the next one you haven't seen)
        if (videoId > 0) getSharedPreferences("grove", MODE_PRIVATE).let { p ->
            p.edit().putStringSet("watched_eps", (p.getStringSet("watched_eps", emptySet()) ?: emptySet()) + videoId.toString()).apply()
        }
        val next = VideoQueue.next(videoId) ?: return
        handler.post {
            if (isFinishing) return@post
            // this episode is finished: don't resume it from the end next time
            getSharedPreferences("video_pos", MODE_PRIVATE).edit().remove(videoId.toString()).apply()
            if (audioOnly.value || inPip.value) {
                // listening only, or watching in picture-in-picture: carry on in the same player and window (no screen pops up)
                load(if (next.id < 0) Intent(Intent.ACTION_VIEW, Uri.fromFile(java.io.File(next.path ?: ""))).putExtra("title", VideoQueue.label(next))
                     else Intent().putExtra("id", next.id).putExtra("title", VideoQueue.label(next)).putExtra("w", next.w).putExtra("h", next.h).putExtra("hw", false))
                if (audioOnly.value) handler.postDelayed({ if (audioOnly.value && target == null) vlc(Unit) { player.setVideoTrackEnabled(false) } }, 600)
                pipKey = ""; handler.postDelayed({ pipActions() }, 800) // the window takes the new video's shape
                return@post
            }
            android.widget.Toast.makeText(this, if (next.parsed.isEpisode) "Next: S%02dE%02d".format(next.parsed.season ?: 0, next.parsed.episode ?: 0) else "next: ${mvNames(next).second}", android.widget.Toast.LENGTH_SHORT).show()
            VideoQueue.feed = VideoQueue.mode == "feed" // a random mix stays a random mix
            open(this, next, VideoQueue.label(next))
        }
    }

    /** back to the video you watched before this one (like YouTube's back) */
    private fun playPrevious() {
        val prev = VideoQueue.previous(videoId) ?: run { pTime = 0; return }
        // step the history back so pressing again keeps going back
        VideoQueue.history.removeAll { it == videoId }
        savePos()
        if (prev.id < 0) { open(this, prev, VideoQueue.label(prev)); return }
        load(Intent().putExtra("id", prev.id).putExtra("title", VideoQueue.label(prev)).putExtra("w", prev.w).putExtra("h", prev.h).putExtra("back", true))
        pipKey = ""; handler.postDelayed({ pipActions() }, 800)
    }

    private fun fallbackToVlc() {
        val id = videoId; if (id == 0L || exo == null) return
        val t = exo?.currentPosition ?: 0
        exo?.release(); exo = null; hw.value = false
        handler.post {
            load(Intent().putExtra("id", id).putExtra("title", title.value).putExtra("w", vw).putExtra("h", vh).putExtra("hw", false))
            if (t > 1000) pTime = t
            android.widget.Toast.makeText(this, "Playing with VLC (this file needs it)", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // black-picture guard: some phones can't draw 4K / 10-bit video through the fast path; reopen it the safe way
    private var mk: (() -> Media)? = null
    private var vouts = 0
    private var retried = false
    private fun blackCheck() {
        if (retried || audioOnly.value || !::player.isInitialized || !pPlaying) return
        if (vlc(0) { player.videoTracksCount } > 0 && vouts == 0) {
            retried = true
            val t = pTime
            val m = mk?.invoke() ?: return
            // the phone's video chip can't decode this file (e.g. AV1 or 10-bit HEVC): decode it in software instead
            m.setHWDecoderEnabled(false, false); m.addOption(":no-mediacodec-dr")
            swapMedia(m) { pPlay(); pTime = t }
            android.widget.Toast.makeText(this, "Switched to software decoding (this video's format isn't supported by the phone's chip)", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @Volatile private var watched = 0L
    private var watchStart = System.currentTimeMillis()

    private fun savePos() {
        if (videoId == 0L || !::player.isInitialized) return
        StatsLog.recordWatch(this, watchStart, videoId, watched); watched = 0; watchStart = System.currentTimeMillis()
        val t = pTime; val len = pLen
        val done = len > 0 && t > len - 30_000
        WatchLog.record(this, videoId, t, len)
        getSharedPreferences("video_pos", MODE_PRIVATE).edit().apply {
            // only just started: keep the place from last time
            if (done) remove(videoId.toString()) else if (t > 5000) putLong(videoId.toString(), t)
        }.apply()
        // when it was last watched (for "continue watching"), and whether it was finished
        if (t > 5000 || done) getSharedPreferences("video_last", MODE_PRIVATE).edit().putLong(videoId.toString(), System.currentTimeMillis()).apply()
        if (done) getSharedPreferences("grove", MODE_PRIVATE).let { p ->
            p.edit().putStringSet("watched_eps", (p.getStringSet("watched_eps", emptySet()) ?: emptySet()) + videoId.toString()).apply()
        }
        WatchVersion.intValue++
    }

    private fun setVideoSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == vw && h == vh)) return
        vw = w; vh = h
        VideoNow.ratio.floatValue = (w.toFloat() / h).coerceIn(0.5f, 2.3f)
        videoRatio.floatValue = (w.toFloat() / h).coerceIn(0.75f, 2.4f)
        rawRatio.floatValue = (w.toFloat() / h).coerceIn(0.2f, 5f)
        if (Build.VERSION.SDK_INT >= 26) runCatching { pipParams(true)?.let { setPictureInPictureParams(it) } }
    }
    private fun vlcSize() = vlc(Unit) {
        val t = player.currentVideoTrack ?: return@vlc
        var w = t.width; val h = t.height
        if (t.sarNum > 0 && t.sarDen > 0) w = w * t.sarNum / t.sarDen
        if (t.orientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.LeftTop ||
            t.orientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.RightBottom) setVideoSize(h, w) else setVideoSize(w, h)
    }

    /** the video's box on screen (set by the layout) */
    private var videoBox: android.graphics.Rect? = null

    private fun pipParams(auto: Boolean): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < 26) return null
        val r = (vw.toFloat() / vh).coerceIn(0.42f, 2.38f)
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational((r * 1000).toInt(), 1000))
        // where the picture is on screen, so the shrink animation starts from the video itself (no stretch / jump)
        val dv = window.decorView
        val box = videoBox
        if (box != null && !box.isEmpty) {
            // the video's own shape inside its box on screen
            val W = box.width().toFloat(); val H = box.height().toFloat()
            val (w, h) = if (W / H > r) H * r to H else W to W / r
            val l = box.left + ((W - w) / 2).toInt(); val t = box.top + ((H - h) / 2).toInt()
            b.setSourceRectHint(android.graphics.Rect(l, t, l + w.toInt(), t + h.toInt()))
        } else if (dv.width > 0 && dv.height > 0) {
            val W = dv.width.toFloat(); val H = dv.height.toFloat()
            val (w, h) = if (W / H > r) H * r to H else W to W / r
            val l = ((W - w) / 2).toInt(); val t = ((H - h) / 2).toInt()
            b.setSourceRectHint(android.graphics.Rect(l, t, l + w.toInt(), t + h.toInt()))
        }
        // swiping home with the gesture bar drops the video into picture-in-picture; seamless resize off for video (Android's advice, avoids flicker)
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(auto && pPlaying && !audioOnly.value).setSeamlessResizeEnabled(false)
        return b.build().also { setPictureInPictureParams(it) }
    }

    /** PiP button: shrink the video and go back to Grove's own home screen (not the phone's) */
    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        pipParams(true)?.let { enterPictureInPictureMode(it) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (audioOnly.value) return
        // Android 12+ enters picture-in-picture by itself (auto-enter); asking again here made it enter twice and flicker
        if (Build.VERSION.SDK_INT in 26..30 && pPlaying && !inPip.value) pipParams(true)?.let { enterPictureInPictureMode(it) }
    }

    /** portrait: keep the status bar (time, battery) at the top; landscape: true full screen */
    private fun applyBars(c: Configuration) {
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // upright the bars stay as they are in the app, so nothing shifts when moving to and from the mini player
            if (c.orientation == Configuration.ORIENTATION_PORTRAIT) show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            else hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = false
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyBars(newConfig); VideoNow.turned(!portraitNow()) // the app behind turns along
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
        fitPicture()
        // the PiP window was closed with its ✕ → stop the video (unless it switched to audio only)
        if (!isInPictureInPictureMode && !audioOnly.value &&
            lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) { pStop(); finish() }
    }

    override fun onResume() {
        super.onResume()
        if (held.canDetectOrientation()) held.enable()
        applyBars(resources.configuration)
        if (audioOnly.value) {
            audioOnly.value = false; VideoNow.audio.value = false; pipParams(true)
            // back from the mini player: the picture just moves over, and grows from where the mini player was
            val was = pPlaying || want == true
            VideoNow.picture.value = true
            ownBox?.let { showIn(it) }
            VideoNow.bar.value = true // stays on the page until the picture has left it
            handler.postDelayed({ if (was && !pPlaying) pPlay(); refresh() }, 300)
        }
        if (docked) { docked = false; away.value = false; dock.floatValue = 1f; glide(0f) }
    }

    /** follows the phone when its auto-rotate is on. Said outright: this page is see-through, so without it Android takes the upright setting of the page behind. */
    private fun followPhone() { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER }
    /** full screen like YouTube: the button turns to landscape, back / the button returns to portrait; once the phone is held that way too, it follows the phone again */
    private fun enterFull() { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
    private fun exitFull() { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    private val held by lazy { object : android.view.OrientationEventListener(this) {
        override fun onOrientationChanged(angle: Int) {
            if (angle == ORIENTATION_UNKNOWN) return
            val side = angle in 60..120 || angle in 240..300; val up = angle < 30 || angle > 330
            val auto = android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
            when (requestedOrientation) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> if (side && auto) followPhone()
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> if (up) followPhone()
            }
        }
    } }

    /** sound only: VLC stops drawing (no screen to draw on — trying to made it freeze and refuse to resume) */
    private fun soundOnly() {
        audioOnly.value = true
        refresh()
    }

    /** swiping to the recent-apps page (or anywhere away) while a video plays: drop it into picture-in-picture */
    override fun onPause() {
        super.onPause()
        held.disable()
        if (Build.VERSION.SDK_INT in 26..30 && pPlaying && !isFinishing && !inPip.value && !audioOnly.value &&
            !isInPictureInPictureMode && (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive)
            runCatching { pipParams(true)?.let { enterPictureInPictureMode(it) } }
    }

    override fun onStop() {
        super.onStop()
        savePos()
        if (!inPip.value && !audioOnly.value && !isFinishing) {
            // switching to another app: the video keeps going as sound (bar in GroveMedia + notification)
            if (pPlaying) { VideoNow.picture.value = true; soundOnly() } else pPause()
        }
        if (audioOnly.value) ownBox?.let { releaseFrom(it) }
        VideoNow.bar.value = false
    }

    override fun onDestroy() {
        savePos()
        dead = true
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(pipReceiver) }
        if (current === this || current == null) { VideoNow.audio.value = false; VideoNow.id.longValue = 0; VideoNow.cover.value = null; VideoNow.bar.value = false; VideoNow.turned(false) }
        VideoService.stop(this); session?.release(); if (current === this) current = null
        preview?.close()
        runCatching { exo?.release() }; exo = null
        runCatching { player.detachViews() }
        val p = player; val l = lib; val f = pfd; pfd = null
        vlcThread.execute {
            runCatching { p.stop(); p.release(); l.release() }.onFailure { android.util.Log.w("Mosaic", "couldn't close the video player", it) }
            f?.let { runCatching { it.close() } }
        }
        vlcThread.shutdown()
        super.onDestroy()
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Screen() {
        var show by remember { mutableStateOf(true) }
        var playing by remember { mutableStateOf(true) }
        var pos by remember { mutableLongStateOf(0L) }
        var len by remember { mutableLongStateOf(0L) }
        var drag by remember { mutableStateOf<Float?>(null) }
        // zoom to fill is on by default; your last choice is remembered
        var fill by remember { mutableStateOf(getSharedPreferences("grove", MODE_PRIVATE).getBoolean("video_fill", true)) }
        LaunchedEffect(fill) { getSharedPreferences("grove", MODE_PRIVATE).edit().putBoolean("video_fill", fill).apply() }
        val fillNow = rememberUpdatedState(fill)
        val pip by inPip
        LaunchedEffect(Unit) {
            while (true) {
                if (exo != null) { pos = pTime; len = pLen; playing = pPlaying }
                else {
                    // VLC can wait for the main thread while it resizes the picture: asking it from here would freeze the screen
                    val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Triple(pTime, pLen, pPlaying) }
                    pos = r.first; len = r.second; playing = r.third
                }
                if (playing) watched += 250
                if (pictureTooSmall()) fitOnce()
                delay(250)
            }
        }
        // scrubbing: by sliding sideways in the middle of the picture, or along the bar (with a frame preview)
        var scrub by remember { mutableStateOf<Long?>(null) }
        var scrubFrac by remember { mutableFloatStateOf(0.5f) }
        var fromBar by remember { mutableStateOf(false) }
        var scrubStart by remember { mutableLongStateOf(0L) }
        var frame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
        LaunchedEffect(scrub?.div(2000)) {
            val t = scrub ?: run { frame = null; return@LaunchedEffect }
            delay(30)
            preview?.let { p -> frame = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { p.at(t) } ?: frame }
        }
        // the controls go away 5 seconds after the last touch on the picture
        var touching by remember { mutableStateOf(false) }
        LaunchedEffect(show, touching, scrub) { if (show && !touching && scrub == null) { delay(5000); show = false } }
        // never leave the player shrunk in or after picture-in-picture
        LaunchedEffect(inPip.value) { if (!docked) dock.floatValue = 0f }
        LaunchedEffect(dockGo.intValue) {
            if (dockGo.intValue == 0) return@LaunchedEffect
            val (to, v) = dockTo.value
            // coming up from the mini player: the page is laid out first, so the growing itself isn't skipped
            if (to == 0f && dock.floatValue == 1f) { grow(); VideoNow.bar.value = false; return@LaunchedEffect }
            androidx.compose.animation.core.animate(dock.floatValue, to, v, androidx.compose.animation.core.spring(stiffness = 420f, visibilityThreshold = 0.001f)) { x, _ -> dock.floatValue = x.coerceIn(0f, 1f) }
            if (to == 1f) dockDone() else VideoNow.bar.value = false
        }
        val posS = remember { mutableLongStateOf(0L) }; val durS = remember { mutableLongStateOf(0L) }
        LaunchedEffect(pos, len) { posS.longValue = pos; durS.longValue = len }
        val moving by remember { derivedStateOf { dock.floatValue > 0f } }
        val portrait = androidx.compose.ui.platform.LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
        val cur = remember(title.value) { VideoQueue.all.firstOrNull { it.id == videoId } }
        // TV show: its episodes; a movie / other video: all your movies (music videos left out)
        val eps = remember(title.value) {
            when {
                cur == null -> emptyList()
                cur.id in VideoQueue.playlist -> VideoQueue.playlist.mapNotNull { id -> VideoQueue.all.firstOrNull { it.id == id } }
                cur.parsed.isEpisode -> VideoQueue.episodes(cur)
                else -> VideoQueue.all.filter { !it.parsed.isEpisode && !isMusicVideo(this@VideoActivity, it, emptySet()) }
                    .sortedBy { it.parsed.title.lowercase() }
            }
        }
        // portrait: YouTube's watch page — video on top, title, like / share, then up next (episodes, the queue, or picks for you)
        val split = portrait && !pip && cur != null
        // like the YouTube app: the picture follows the finger and shrinks into the mini player, the page behind shows through
        val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * androidx.compose.ui.platform.LocalDensity.current.density
        val dens = androidx.compose.ui.platform.LocalDensity.current.density
        // where the picture is on this screen, and where it is in the mini player
        fun from(): androidx.compose.ui.geometry.Rect {
            val b = videoBox ?: android.graphics.Rect(0, 0, window.decorView.width, window.decorView.height)
            val w = b.width().toFloat(); val h = b.height().toFloat(); val q = videoRatio.floatValue.coerceIn(1f, 2.4f)
            val (pw, ph) = if (w / h.coerceAtLeast(1f) > q) h * q to h else w to w / q
            return androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset(b.left + (w - pw) / 2, b.top + (h - ph) / 2), androidx.compose.ui.geometry.Size(pw, ph))
        }
        fun into(): androidx.compose.ui.geometry.Rect = VideoNow.slot ?: androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset(10 * dens, screenH - 90 * dens), androidx.compose.ui.geometry.Size(112 * dens, 63 * dens))
        fun travel() = (into().top - from().top).coerceAtLeast(200f)
        val scope = rememberCoroutineScope()
        // light from the video: a tiny copy of the picture some times a second, only while this page is on screen
        val glow = remember { Ambient() }
        val lit = !pip && !away.value && !docked
        LaunchedEffect(videoId) { val v = VideoQueue.all.firstOrNull { it.id == videoId } ?: return@LaunchedEffect
            val b = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Thumbs.get(this@VideoActivity, v, false)?.let { tiny(it) } }; if (b != null) glow.feed(b) }
        LaunchedEffect(lit) { if (lit) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            launch { while (true) { if (dock.floatValue == 0f && !loading.value) sample { glow.feed(it) }; delay(if (playing) 220 else 1000) } }
            launch(kotlinx.coroutines.Dispatchers.Default) { while (true) delay(if (glow.step(BW.light)) 60 else 200) }
        } }
        Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (away.value) 0f else 1f }.pointerInput(Unit) {
            // swipe down = the mini player. Measured here, outside the moving layer, from where the finger went down to where it is:
            // a busy moment (video starting) or another control taking a touch no longer loses the swipe. A list scroll wins over it.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (docked || !portraitNow()) return@awaitEachGesture
                val speed = androidx.compose.ui.input.pointer.util.VelocityTracker()
                speed.addPosition(down.uptimeMillis, down.position)
                val first = awaitVerticalTouchSlopOrCancellation(down.id) { c, _ -> if (c.position.y > down.position.y) c.consume() } ?: return@awaitEachGesture
                var moved = first.position.y - down.position.y
                VideoNow.bar.value = true
                dock.floatValue = (moved / travel()).coerceIn(0f, 1f)
                speed.addPosition(first.uptimeMillis, first.position)
                while (true) {
                    val ev = awaitPointerEvent()
                    if (ev.changes.count { it.pressed } > 1) { moved = 0f; break } // a second finger: pinching, not swiping
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    moved = c.position.y - down.position.y
                    dock.floatValue = (moved / travel()).coerceIn(0f, 1f)
                    speed.addPosition(c.uptimeMillis, c.position)
                    c.consume()
                    if (!c.pressed) break
                }
                val fast = speed.calculateVelocity().y
                glide(if (moved > screenH * 0.12f && fast > -800f || moved > 60f && fast > 1200f) 1f else 0f, (fast / travel()).coerceIn(-12f, 12f))
            }
        }.drawBehind { drawRect(Color.Black, alpha = if (VideoNow.under.get() > 0) (1f - dock.floatValue * 1.15f).coerceIn(0f, 1f) else 1f)
            val a = (1f - dock.floatValue * 2.2f).coerceIn(0f, 1f); val box = videoBox
            if (a > 0f && !pip && box != null) {
                val w = size.width.toInt(); val h = size.height.toInt(); val to = if (split) box.bottom.coerceIn(0, h) else 0
                fun put(b: androidx.compose.ui.graphics.ImageBitmap, y: Int, t: Int) { if (t > 0) drawImage(b, dstOffset = androidx.compose.ui.unit.IntOffset(0, y), dstSize = androidx.compose.ui.unit.IntSize(w, t), alpha = a, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low) }
                if (split) glow.above.value?.let { put(it, 0, box.top.coerceIn(0, h)) }
                glow.below.value?.let { put(it, to, h - to) }
            }
        }) {
        Box((if (split) Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.statusBarsIgnoringVisibility).only(WindowInsetsSides.Top)).aspectRatio(videoRatio.floatValue.coerceIn(1f, 2.4f)) else Modifier.fillMaxSize())
            .onGloballyPositioned { c ->
                // where the video really is on screen: picture-in-picture (swipe home or swipe down) grows from here
                val b = c.boundsInWindow()
                val nr = android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                if (nr != videoBox && nr.width() > 0 && nr.height() > 0) { videoBox = nr; if (!inPip.value && dock.floatValue == 0f) pipParams(true) }
            }.graphicsLayer {
                val k = dock.floatValue
                if (k > 0f && !pip) {
                    val a = from(); val b = into(); val z = 1f + (b.width / a.width - 1f) * k
                    val o = videoBox
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    scaleX = z; scaleY = z
                    translationX = a.left + (b.left - a.left) * k - (o?.left ?: 0) - (a.left - (o?.left ?: 0)) * z
                    translationY = a.top + (b.top - a.top) * k - (o?.top ?: 0) - (a.top - (o?.top ?: 0)) * z
                }
            }.drawBehind { if (split) drawRect(Color.Black) }.pointerInput(Unit) {
            awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); val on = e.changes.any { it.pressed }; if (on != touching) touching = on } }
        }.pointerInput(Unit) {
            // slide sideways across the picture to seek (full width ≈ 2 minutes, or the whole video if shorter)
            var acc = 0f
            detectHorizontalDragGestures(
                onDragStart = { acc = 0f; scrubStart = pTime; fromBar = false; scrub = scrubStart; show = true },
                onDragEnd = { scrub?.let { pTime = it }; scrub = null },
                onDragCancel = { scrub = null },
            ) { ch, d ->
                ch.consume(); acc += d
                val len = pLen
                val span = if (len in 1..120_000) len else 120_000L
                val t = (scrubStart + (acc / size.width * span).toLong()).let { if (len > 0) it.coerceIn(0, len) else it.coerceAtLeast(0) }
                scrub = t; scrubFrac = if (len > 0) t.toFloat() / len else 0.5f
            }
        }.pointerInput(Unit) {
            detectTapGestures(onTap = { show = !show }, onDoubleTap = { o ->
                pTime = (pTime + if (o.x > size.width / 2f) 10_000 else -10_000).coerceAtLeast(0)
            })
        }) {
            var exoView by remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }
            if (hw.value) AndroidView({ c -> androidx.media3.ui.PlayerView(c).also { v ->
                    v.useController = false; v.player = exo; v.setBackgroundColor(android.graphics.Color.BLACK); exoView = v; hwView = v } },
                Modifier.fillMaxSize(), update = { v -> v.player = exo })
            // the picture: VLC's own view, drawn the same way VLC's player does (VLC keeps the video's shape inside it);
            // a TextureView so it moves and resizes exactly with the page
            else {
                VideoNow.cover.value?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                AndroidView({ c -> PictureBox(c, true).also { l ->
                    ownBox = l; ownScale = if (fillNow.value) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN else MediaPlayer.ScaleType.SURFACE_BEST_FIT
                    showIn(l)
                } }, Modifier.fillMaxSize().onSizeChanged { if (!inPip.value && portraitNow()) { PictureBox.fullW = it.width; PictureBox.fullH = it.height }; fitPicture() })
            }
            if (loading.value && !moving) VlcCone(Modifier.align(Alignment.Center))
            // pinch out = zoom to fill the screen, pinch in = whole picture (like the YouTube app)
            var zoomMsg by remember { mutableStateOf<String?>(null) }
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var scale = 1f
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.count { it.pressed } >= 2) {
                            scale *= ev.calculateZoom()
                            ev.changes.forEach { it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (scale > 1.15f && !fill) { fill = true; zoomMsg = "Zoomed to fill" }
                    else if (scale < 0.87f && fill) { fill = false; zoomMsg = "Whole picture" }
                }
            })
            LaunchedEffect(zoomMsg) { if (zoomMsg != null) { delay(1200); zoomMsg = null } }
            zoomMsg?.let { Text(it, color = Color.White, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center)
                .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 16.dp, vertical = 8.dp)) }
            LaunchedEffect(fill, exoView) {
                if (hw.value) exoView?.resizeMode = if (fill) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                else { ownScale = if (fill) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN else MediaPlayer.ScaleType.SURFACE_BEST_FIT; vlcScale = ownScale; fitPicture() }
            }
            // sliding across the middle: big preview frame with how far you've moved
            scrub?.takeIf { !fromBar }?.let { sc ->
                Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.55f), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    frame?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.width(220.dp).height(124.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))) }
                    val dlt = sc - scrubStart
                    Text((if (dlt >= 0) "+" else "−") + t(kotlin.math.abs(dlt)), color = Color.White, fontSize = 22.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    Text("${t(sc)} / ${t(pLen)}", color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                }
            }
            // YouTube-style controls: dim the picture, prev / play / next in the middle, time and full screen at the bottom
            val landscape = !portrait
            androidx.compose.animation.AnimatedVisibility(show && !pip && !moving, enter = fadeIn(androidx.compose.animation.core.tween(150)), exit = fadeOut(androidx.compose.animation.core.tween(200))) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
                    Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.displayCutout).then(if (split) Modifier else Modifier.statusBarsPadding())
                        .padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        // down arrow: shrink to the mini player (like YouTube); in full screen it goes back to portrait
                        Btn(if (landscape) Icons.Rounded.FullscreenExit else Icons.Rounded.KeyboardArrowDown, 40, outline = false) {
                            if (landscape) exitFull() else toMini()
                        }
                        Text(if (landscape) title.value else "", color = Color.White, fontSize = 16.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Light, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 4.dp))
                        Btn(if (subs.value != "off") Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionOff, 40, outline = false) { cycleSubs() }
                        Btn(Icons.Rounded.Headphones, 40, outline = false) { goAudioOnly() }
                        Btn(Icons.Rounded.PictureInPictureAlt, 40, outline = false) { enterPip() }
                    }
                    // a wide, low picture gets smaller buttons
                    val big = if (landscape) 72 else if (videoRatio.floatValue > 2f) 50 else 60
                    if (scrub == null) Row(Modifier.align(Alignment.Center).then(if (split) Modifier.offset(y = (-4).dp) else Modifier), horizontalArrangement = Arrangement.spacedBy(if (landscape) 34.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Btn(Icons.Rounded.Replay10, 46, outline = false, name = "Back 10 seconds") { skip(-10_000) }
                        // previous: back to the start, or (in the first seconds) back to what you watched before
                        Btn(Icons.Rounded.SkipPrevious, 48, outline = false, name = "Previous") { if (pTime > 5000) pTime = 0 else playPrevious() }
                        Box(Modifier.size(big.dp).clip(CircleShape).background(Color.White)
                            .pointerInput(Unit) { detectTapGestures { toggle() } }, contentAlignment = Alignment.Center) {
                            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", tint = Color.Black, modifier = Modifier.size((big * 0.58f).dp))
                        }
                        Btn(Icons.Rounded.SkipNext, 48, outline = false, name = "Next") { playNextEpisode() }
                        Btn(Icons.Rounded.Forward10, 46, outline = false, name = "Forward 10 seconds") { skip(10_000) }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.displayCutout)
                        .then(if (split) Modifier else Modifier.navigationBarsPadding()).padding(horizontal = 12.dp)) {
                        if (scrub != null && fromBar) Box(Modifier.fillMaxWidth().height(if (split) 88.dp else 110.dp)) {
                            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                                val w = if (split) 120.dp else 160.dp
                                val x = (maxWidth * scrubFrac - w / 2).coerceIn(0.dp, maxWidth - w)
                                Column(Modifier.padding(start = x).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.width(w).aspectRatio(16f / 9f).clip(R8).background(Color.Black)) {
                                        frame?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                    }
                                    Text(t(scrub!!), color = Color.White, fontSize = 13.sp)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${t(posS.longValue)} / ${t(durS.longValue)}", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
                            if (landscape) Btn(if (fill) Icons.Rounded.FitScreen else Icons.Rounded.AspectRatio, 38, outline = false) { fill = !fill }
                            Btn(if (landscape) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, 38, outline = false, name = "Full screen") { if (landscape) exitFull() else enterFull() }
                        }
                        SeekBar(posS, durS, Color.White, Color.White.copy(alpha = 0.3f), onDrag = { ms, f -> scrub = ms; scrubFrac = f; fromBar = ms != null }) { pTime = it }
                    }
                }
            }
            // controls hidden: a thin progress line along the bottom of the picture, like YouTube
            if (!show && !pip && split) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(if (durS.longValue > 0) (posS.longValue.toFloat() / durS.longValue).coerceIn(0f, 1f) else 0f).background(Color.White))
            }
        }
        if (split) EpisodeList(cur!!, eps, Modifier.weight(1f).graphicsLayer { val k = dock.floatValue; alpha = (1f - k * 2.2f).coerceIn(0f, 1f); translationY = k * size.height })
        }
    }

    /** under the video (portrait only), like YouTube: title, like / share, then the show's episodes, the queue, or "up next" picks */
    @Composable
    private fun EpisodeList(curV: Video, epsIn: List<Video>, modifier: Modifier) {
        val ctx = this@VideoActivity
        val showList = epsIn.size > 1 && curV.id in VideoQueue.playlist
        val recs = remember(curV.id) { if (showList) emptyList() else upNextFor(ctx, curV) }
        LaunchedEffect(recs) { recs.firstOrNull()?.let { VideoQueue.autoNext = VideoQueue.autoNext + (curV.id to it.id) } }
        val eps = if (showList) epsIn else recs
        val isShow = showList && curV.parsed.isEpisode
        val cur = eps.indexOfFirst { it.id == videoId }.coerceAtLeast(0)
        val state = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(cur) { if (showList && cur > 1) state.scrollToItem(cur) }
        val watched = remember { getSharedPreferences("grove", MODE_PRIVATE).getStringSet("watched_eps", emptySet()) ?: emptySet() }
        val movies = remember { VideoKinds.movieIds(ctx) }
        val kind = remember(curV.id) { VideoKinds.of(ctx, curV, emptySet(), movies) }
        val (title0, channel) = remember(curV.id) { videoLines(curV, kind) }
        val curEp = if (curV.parsed.isEpisode) rememberEpName(curV) else null
        val title = if (curEp != null) "%s · S%02dE%02d · %s".format(curV.parsed.title, curV.parsed.season ?: 0, curV.parsed.episode ?: 0, curEp) else title0
        val favKey = "v:${curV.id}"
        var liked by remember(curV.id) { mutableStateOf(favKey in Prefs(ctx).videoFavs) }
        var times by remember(curV.id) { mutableIntStateOf(0) }
        LaunchedEffect(curV.id) { times = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { StatsLog.readWatch(ctx).count { it.id == curV.id && it.ms >= 30_000 } } }
        Column(modifier.fillMaxWidth()) { // no background: the light of the video is behind it
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
                T(cap(title), size = 21, bold = true, max = 2)
                T(listOf(channel, cap(VideoKinds.label(kind)), videoAgo(curV.added * 1000)).filter { it.isNotBlank() }.distinct().joinToString(" · "), Modifier.padding(top = 2.dp), 14, BW.fg.copy(alpha = 0.7f))
                Pills(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
                    PillBtn(Icons.Rounded.PlayArrow, "Times watched", "$times")
                    PillBtn(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Unlike" else "Like", if (liked) "Liked" else "Like") { liked = toggleVideoFav(ctx, favKey) }
                    PillBtn(Icons.Rounded.Share, "Share") {
                        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, curV.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video")) }
                        catch (e: Exception) { android.util.Log.w("Mosaic", "sharing a video", e); toast(ctx, "Couldn't share this video") }
                    }
                }
                T(if (isShow) "${curV.parsed.title}, ${eps.size} episodes" else if (showList) "Queue, ${eps.size} videos" else "Up next", Modifier.padding(top = 14.dp, bottom = 6.dp), 17, bold = true)
            }
        androidx.compose.foundation.lazy.LazyColumn(state = state, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            items(eps.size) { i ->
                val e = eps[i]
                val now = e.id == videoId
                val ek = if (isShow) "tv" else VideoKinds.of(ctx, e, emptySet(), movies)
                val (et, ech) = videoLines(e, ek)
                val epn = if (isShow) rememberEpName(e) else null
                val sub = (if (isShow) epn ?: e.name.substringBeforeLast('.') else "$ech · ${VideoKinds.label(ek)}") + if (e.id.toString() in watched && !now) " · watched" else ""
                Item(cap(if (isShow) "S%02d E%02d".format(e.parsed.season ?: 0, e.parsed.episode ?: 0) else et), cap(sub), Modifier.background(if (now) BW.fg.copy(alpha = 0.1f) else Color.Transparent).padding(horizontal = 20.dp),
                    bold = now, titleMax = 2, subMax = 2, lead = {
                        Box(Modifier.width(140.dp).aspectRatio(16f / 9f).clip(R8)) { VideoThumb(e, Modifier.fillMaxSize(), mv = ek == "mtv"); Tag(if (now) "Playing" else t(e.duration)) }
                    }) { if (!now) { if (!showList) { VideoQueue.playlist = emptyList(); VideoQueue.feed = VideoQueue.mode == "feed" }; open(ctx, e, VideoQueue.label(e)) } }
            }
        }
        }
    }

    /** a tiny copy of the picture on screen, for the light around it */
    private fun sample(got: (android.graphics.Bitmap) -> Unit) {
        val b = android.graphics.Bitmap.createBitmap(Ambient.W, Ambient.H, android.graphics.Bitmap.Config.ARGB_8888)
        val sv = hwView?.takeIf { hw.value }?.videoSurfaceView as? android.view.SurfaceView
        try {
            if (hw.value) { if (sv != null && sv.holder.surface.isValid) android.view.PixelCopy.request(sv, b, { if (it == android.view.PixelCopy.SUCCESS) got(b) }, handler) }
            else vlcView?.let { textureOf(it) }?.takeIf { it.isAvailable && it.width > 0 }?.let { it.getBitmap(b); got(b) }
        } catch (e: IllegalArgumentException) { android.util.Log.i("Mosaic", "no picture to take light from yet: $e") } // the picture is just moving to another place
    }
    private fun tiny(b: android.graphics.Bitmap) = android.graphics.Bitmap.createScaledBitmap(if (b.config == android.graphics.Bitmap.Config.HARDWARE) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else b, Ambient.W, Ambient.H, true)
    private var hwView: androidx.media3.ui.PlayerView? = null

    private fun portraitNow() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    private fun t(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    @Composable
    private fun Btn(icon: ImageVector, size: Int = 44, outline: Boolean = true, name: String? = null, onClick: () -> Unit) {
        Box(Modifier.size(size.dp).clip(CircleShape).then(if (outline) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
            .pointerInput(Unit) { detectTapGestures { onClick() } }, contentAlignment = Alignment.Center) {
            Icon(icon, name, tint = Color.White, modifier = Modifier.size((size * 0.6f).dp))
        }
    }
}


/** the video going on outside its own screen, for the mini player in Mosaic */
object VideoNow {
    val id = androidx.compose.runtime.mutableLongStateOf(0L)
    val title = androidx.compose.runtime.mutableStateOf("")
    val playing = androidx.compose.runtime.mutableStateOf(false)
    /** playing without its own screen: the mini player shows it */
    val audio = androidx.compose.runtime.mutableStateOf(false)
    /** the mini player shows the moving picture (off after choosing "Sound only") */
    val picture = androidx.compose.runtime.mutableStateOf(true)
    val ratio = androidx.compose.runtime.mutableFloatStateOf(16f / 9f)
    /** the mini player is on the page already while the full player moves down to it or up from it */
    val bar = androidx.compose.runtime.mutableStateOf(false)
    /** where the mini player's picture is on screen */
    var slot: androidx.compose.ui.geometry.Rect? = null
    /** how many of Mosaic's own pages are visible (behind the full player too) */
    val under = java.util.concurrent.atomic.AtomicInteger(0)
    /** the last frame, behind the picture while it moves to another place */
    val cover = androidx.compose.runtime.mutableStateOf<android.graphics.Bitmap?>(null)
    /** Mosaic itself is the small floating window (left the app while the mini player was playing) */
    val floating = androidx.compose.runtime.mutableStateOf(false)
    /** set by Mosaic's main screen: opening the full player must not make the app float */
    var stay: () -> Unit = {}
    /** set by Mosaic's main screen: the full player is turned sideways (it lies on top, so both must turn) */
    var turned: (Boolean) -> Unit = {}
    fun send(ctx: Context, action: String) = ctx.sendBroadcast(Intent(action).setPackage(ctx.packageName))
}

/** loading: Mosaic's own logo spinning (no VLC cone) */
@Composable
fun VlcCone(modifier: Modifier = Modifier) {
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "cone")
    val a by spin.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(800, easing = androidx.compose.animation.core.FastOutSlowInEasing)), label = "a")
    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.gm_fg), null,
        modifier.size(110.dp).graphicsLayer { rotationZ = a })
}
