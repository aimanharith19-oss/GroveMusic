package com.grove.mediacar

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.TextView
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** one video on the phone */
data class CarVid(val id: Long, val name: String, val folder: String, val duration: Long, val added: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    val title get() = name.substringBeforeLast('.').replace('_', ' ')
}

object Vids {
    fun all(ctx: Context): List<CarVid> {
        val out = ArrayList<CarVid>()
        runCatching {
            ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH,
                    MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATE_ADDED), null, null, null)?.use { c ->
                while (c.moveToNext()) out += CarVid(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty().trimEnd('/').substringAfterLast('/'), c.getLong(3), c.getLong(4))
            }
        }
        return out
    }
    private fun p(ctx: Context) = ctx.getSharedPreferences("pos", Context.MODE_PRIVATE)
    fun pos(ctx: Context, id: Long) = p(ctx).getLong("$id", 0)
    fun save(ctx: Context, id: Long, t: Long, len: Long) = p(ctx).edit().apply {
        if (len > 0 && t > len - 30_000) remove("$id") else putLong("$id", t)
        putLong("last", id)
    }.apply()
}

/** phone screen: just asks for access to videos and says how to turn it on in Android Auto */
class SetupActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TextView(this).apply {
            setPadding(60, 160, 60, 60); textSize = 17f; setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFF10261C.toInt())
            text = "GroveMedia Car\n\nPlays the videos on this phone in Android Auto. The picture shows only while the car is parked; " +
                "while driving you hear the sound.\n\nIn Android Auto: Settings → tap Version 10 times → ⋮ → Developer settings → Unknown sources ON. " +
                "Then in Android Auto settings → Customise launcher, make sure \"GroveMedia video\" is ticked, and reconnect the car."
        })
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_VIDEO), 1)
    }
}

class CarVideoService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = VideoList(carContext)
    }
}

/** list: continue watching first, then the newest, then a random mix */
class VideoList(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val items = ItemList.Builder()
        if (carContext.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            items.setNoItemsMessage("open GroveMedia Car on your phone once and allow access to videos")
            return ListTemplate.Builder().setTitle("GroveMedia video").setHeaderAction(Action.APP_ICON).setSingleList(items.build()).build()
        }
        val all = Vids.all(carContext)
        val started = all.filter { Vids.pos(carContext, it.id) > 5000 }
        val list = (started + all.sortedByDescending { it.added }.take(20) + all.shuffled()).distinctBy { it.id }.take(100)
        list.forEach { v ->
            items.addItem(Row.Builder().setTitle(v.title.take(60))
                .addText((if (v in started) "continue · " else "") + v.folder)
                .setOnClickListener { screenManager.push(VideoPlayer(carContext, list, list.indexOf(v))) }.build())
        }
        if (list.isEmpty()) items.setNoItemsMessage("no videos found on your phone")
        return ListTemplate.Builder().setTitle("GroveMedia video").setHeaderAction(Action.APP_ICON).setSingleList(items.build()).build()
    }
}

/** the player: picture on the car screen only while parked */
class VideoPlayer(ctx: CarContext, private val list: List<CarVid>, private var index: Int) : Screen(ctx), DefaultLifecycleObserver {
    private var player: ExoPlayer? = null
    private var surface: android.view.Surface? = null
    private var w = 0; private var h = 0
    private var parked: Boolean? = null // null: the car hasn't told its speed yet
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val video get() = list[index]

    init { lifecycle.addObserver(this) }

    private val surfaceCb = object : SurfaceCallback {
        override fun onSurfaceAvailable(c: SurfaceContainer) { surface = c.surface; w = c.width; h = c.height; update() }
        override fun onSurfaceDestroyed(c: SurfaceContainer) { player?.clearVideoSurface(); surface = null }
    }

    private val speed = OnCarDataAvailableListener<Speed> { s ->
        val v = s.displaySpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
            ?: s.rawSpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
        val now = v?.let { kotlin.math.abs(it) < 0.5f }
        main.post { if (now != parked) { parked = now; update() } }
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCb)
        runCatching { carContext.requestPermissions(listOf("com.google.android.gms.permission.CAR_SPEED")) { _, _ -> listenSpeed() } }
        listenSpeed()
        player = ExoPlayer.Builder(carContext).build().apply {
            setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) next() }
                override fun onIsPlayingChanged(isPlaying: Boolean) { invalidate() }
            })
        }
        play()
    }

    private fun listenSpeed() = runCatching {
        carContext.getCarService(CarHardwareManager::class.java).carInfo.addSpeedListener(ContextCompat.getMainExecutor(carContext), speed)
    }

    private fun play() {
        val p = player ?: return
        p.setMediaItem(MediaItem.fromUri(video.uri), Vids.pos(carContext, video.id).let { if (it > 5000) it else 0 })
        p.prepare(); p.play()
        update(); invalidate()
    }

    private fun save() { player?.let { Vids.save(carContext, video.id, it.currentPosition, it.duration) } }
    private fun next() { save(); if (index + 1 < list.size) { index++; play() } }

    /** parked → video on the car screen; driving or speed unknown → a message (sound keeps playing) */
    private fun update() {
        val s = surface ?: return
        val p = player ?: return
        if (parked == true) { p.setVideoSurface(s); return }
        p.clearVideoSurface()
        main.postDelayed({
            if (parked == true || surface !== s) return@postDelayed
            runCatching {
                val c = s.lockCanvas(null)
                c.drawColor(android.graphics.Color.BLACK)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = h / 14f; textAlign = Paint.Align.CENTER }
                c.drawText(video.title.take(48), w / 2f, h / 2f - paint.textSize, paint)
                paint.color = 0xFF9FB5AA.toInt(); paint.textSize = h / 20f
                c.drawText(if (parked == null) "waiting for the car's speed — sound only" else "the picture shows when the car is parked — sound only while driving",
                    w / 2f, h / 2f + paint.textSize, paint)
                s.unlockCanvasAndPost(c)
            }
        }, 150)
    }

    override fun onGetTemplate(): Template {
        val playing = player?.isPlaying != false
        val strip = ActionStrip.Builder()
            .addAction(Action.Builder().setTitle(if (playing) "pause" else "play").setOnClickListener { player?.let { if (it.isPlaying) it.pause() else it.play() } }.build())
            .addAction(Action.Builder().setTitle("-10s").setOnClickListener { player?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) } }.build())
            .addAction(Action.Builder().setTitle("+10s").setOnClickListener { player?.let { it.seekTo(it.currentPosition + 10_000) } }.build())
            .addAction(Action.Builder().setTitle("next").setOnClickListener { next() }.build())
            .build()
        return NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        save()
        runCatching { carContext.getCarService(CarHardwareManager::class.java).carInfo.removeSpeedListener(speed) }
        player?.release(); player = null
        runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(null) }
    }
}
