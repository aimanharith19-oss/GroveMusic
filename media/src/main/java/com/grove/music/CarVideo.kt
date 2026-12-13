package com.grove.music

import android.content.Intent
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.AppManager
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * GroveMedia videos in Android Auto (shows up as a separate "GroveMedia video" app).
 * The picture is only shown while the car is parked; while driving the screen says so and only the sound plays.
 * Android Auto needs "Unknown sources" turned on in its developer settings to list an app that isn't from the Play Store.
 */
class CarVideoService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = CarVideoList(carContext)
    }
}

/** list of videos: continue watching first, then a random mix */
class CarVideoList(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val all = VideoQueue.all.ifEmpty { runCatching { VideoRepository.query(carContext) }.getOrDefault(emptyList()).also { VideoQueue.all = it } }
        val pos = carContext.getSharedPreferences("video_pos", android.content.Context.MODE_PRIVATE)
        val started = all.filter { pos.getLong(it.id.toString(), 0) > 5000 }
        val list = (started + forYouMix(carContext, all, System.currentTimeMillis() / 3_600_000L)).distinctBy { it.id }.take(100)
        val items = ItemList.Builder()
        list.forEach { v ->
            items.addItem(Row.Builder().setTitle(v.name.substringBeforeLast('.').take(60))
                .addText(if (v.id in started.map { it.id }) "continue watching" else (if (v.parsed.isEpisode) v.parsed.title else v.folder.substringAfterLast('/')))
                .setOnClickListener { screenManager.push(CarVideoPlayer(carContext, v)) }.build())
        }
        if (list.isEmpty()) items.setNoItemsMessage("no videos found on your phone")
        return ListTemplate.Builder().setTitle("GroveMedia videos").setHeaderAction(Action.APP_ICON).setSingleList(items.build()).build()
    }
}

/** the player: draws the video on the car screen (when parked) */
class CarVideoPlayer(ctx: CarContext, private var video: Video) : Screen(ctx), DefaultLifecycleObserver {
    private var lib: LibVLC? = null
    private var player: MediaPlayer? = null
    private var surface: android.view.Surface? = null
    private var w = 0; private var h = 0
    private var parked: Boolean? = null // null = car hasn't said yet
    private var attached = false
    private var focus: AudioFocusRequest? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    init { lifecycle.addObserver(this) }

    private val surfaceCb = object : SurfaceCallback {
        override fun onSurfaceAvailable(c: SurfaceContainer) {
            surface = c.surface; w = c.width; h = c.height
            update()
        }
        override fun onSurfaceDestroyed(c: SurfaceContainer) { detach(); surface = null }
    }

    private val speed = androidx.car.app.hardware.common.OnCarDataAvailableListener<Speed> { s ->
        val v = s.displaySpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
            ?: s.rawSpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
        val now = v?.let { kotlin.math.abs(it) < 0.5f }
        main.post { if (now != parked) { parked = now; update() } }
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCb)
        // the car's speed decides whether the picture may show
        runCatching {
            carContext.requestPermissions(listOf("com.google.android.gms.permission.CAR_SPEED")) { _, _ -> listenSpeed() }
        }
        listenSpeed()
        start()
    }

    private fun listenSpeed() = runCatching {
        carContext.getCarService(CarHardwareManager::class.java).carInfo.addSpeedListener(ContextCompat.getMainExecutor(carContext), speed)
    }

    private fun start() {
        val am = carContext.getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()).build()
        am.requestAudioFocus(focus!!) // pauses GroveMedia's music
        lib = LibVLC(carContext, arrayListOf("--audio-time-stretch"))
        player = MediaPlayer(lib).apply {
            setEventListener { e -> if (e.type == MediaPlayer.Event.EndReached) main.post { next() } }
        }
        play(video)
    }

    private fun play(v: Video) {
        video = v
        val m = (v.path?.let { Media(lib, Uri.fromFile(java.io.File(it))) } ?: Media(lib, v.uri)).apply { setHWDecoderEnabled(true, false) }
        player?.media = m; m.release()
        val from = carContext.getSharedPreferences("video_pos", android.content.Context.MODE_PRIVATE).getLong(v.id.toString(), 0)
        player?.play()
        if (from > 5000) main.postDelayed({ player?.time = from }, 400)
        invalidate()
        update()
    }

    private fun next() { save(); VideoQueue.next(video.id)?.let { play(it) } ?: upNextFor(carContext, video).firstOrNull()?.let { play(it) } }

    private fun save() {
        val p = player ?: return
        val t = p.time; val len = p.length
        carContext.getSharedPreferences("video_pos", android.content.Context.MODE_PRIVATE).edit().apply {
            if (len > 0 && t > len - 30_000) remove(video.id.toString()) else putLong(video.id.toString(), t)
        }.apply()
    }

    /** parked → picture on the car screen; driving (or speed unknown) → a message, sound only */
    private fun update() {
        val s = surface ?: return
        val p = player ?: return
        if (parked == true) {
            if (!attached) {
                p.vlcVout.setVideoSurface(s, null); p.vlcVout.setWindowSize(w, h); p.vlcVout.attachViews(); attached = true
                p.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
            }
        } else {
            detach()
            runCatching {
                val c = s.lockCanvas(null)
                c.drawColor(android.graphics.Color.BLACK)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = h / 14f; textAlign = Paint.Align.CENTER }
                c.drawText(video.name.substringBeforeLast('.').take(50), w / 2f, h / 2f - paint.textSize, paint)
                paint.color = 0xFF9FB5AA.toInt(); paint.textSize = h / 20f
                c.drawText(if (parked == null) "waiting for the car's speed… (sound only)" else "the picture shows when the car is parked — sound only while driving",
                    w / 2f, h / 2f + paint.textSize, paint)
                s.unlockCanvasAndPost(c)
            }
        }
    }

    private fun detach() { if (attached) { runCatching { player?.vlcVout?.detachViews() }; attached = false } }

    override fun onGetTemplate(): Template {
        val p = player
        val strip = ActionStrip.Builder()
            .addAction(Action.Builder().setTitle(if (p?.isPlaying != false) "pause" else "play").setOnClickListener {
                player?.let { if (it.isPlaying) it.pause() else it.play() }; invalidate() }.build())
            .addAction(Action.Builder().setTitle("−10s").setOnClickListener { player?.let { it.time = (it.time - 10_000).coerceAtLeast(0) } }.build())
            .addAction(Action.Builder().setTitle("+10s").setOnClickListener { player?.let { it.time = it.time + 10_000 } }.build())
            .addAction(Action.Builder().setTitle("next").setOnClickListener { next() }.build())
            .build()
        return NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        save()
        runCatching { carContext.getCarService(CarHardwareManager::class.java).carInfo.removeSpeedListener(speed) }
        detach()
        runCatching { player?.stop(); player?.release(); lib?.release() }
        focus?.let { carContext.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(null) }
    }
}
