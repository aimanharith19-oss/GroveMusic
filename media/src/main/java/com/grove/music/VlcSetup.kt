package com.grove.music

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.videolan.libvlc.Dialog
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.LibVLCFactory
import org.videolan.libvlc.MediaFactory
import org.videolan.libvlc.interfaces.ILibVLCFactory
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AppContextProvider
import org.videolan.resources.VLCInstance
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_INCOGNITO
import org.videolan.tools.KEY_PERSISTENT_INCOGNITO
import org.videolan.tools.KEY_SET_LOCALE
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.helpers.NotificationHelper
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.util.DialogDelegate
import org.videolan.vlc.util.FontCache
import org.videolan.vlc.util.NetworkConnectionManager
import org.videolan.vlc.util.VersionMigration

/**
 * Starts VLC's own player parts when the app starts: the same set-up VLC's app does
 * (VLCApplication / AppSetupDelegate), without its TV, remote access and widget parts.
 */
class VlcSetup : ContentProvider() {
    companion object {
        @Volatile private var started = false
        private var self: VlcSetup? = null
        /** VLC's full start before using VLC's own player or service */
        fun ensure(ctx: Context) { (ctx.applicationContext as? Application)?.let { app -> self?.full(app) } }
    }
    override fun onCreate(): Boolean {
        self = this
        val app = context?.applicationContext as? Application ?: return true
        runCatching { setup(app) }
        return true
    }

    private fun setup(app: Application) {
        // light part only at start: Mosaic's process is also started in the background (Canopy's Media tab, widgets),
        // and VLC's full start (VLC engine, font scan, network watch) there made Android flag it for too much work
        AppContextProvider.init(app)
        FactoryManager.registerFactory(IMediaFactory.factoryId, MediaFactory())
        FactoryManager.registerFactory(ILibVLCFactory.factoryId, LibVLCFactory())
        val settings = Settings.getInstance(app)
        settings.putSingle(org.videolan.tools.PREF_TIPS_SHOWN, true) // no VLC tips overlay over the video
        // leaving the app goes to picture-in-picture by default (still changeable in VLC's player settings)
        if (!settings.contains(org.videolan.tools.KEY_VIDEO_APP_SWITCH)) settings.putSingle(org.videolan.tools.KEY_VIDEO_APP_SWITCH, "2")
        if (!settings.getBoolean(KEY_PERSISTENT_INCOGNITO, true)) settings.putSingle(KEY_INCOGNITO, false)
        AppContextProvider.setLocale(settings.getString(KEY_SET_LOCALE, ""))
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass.name.startsWith("org.videolan.")) full(app)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        lifecycle(app)
    }

    /** VLC's full start, the first time one of VLC's own screens is used */
    private fun full(app: Application) {
        synchronized(VlcSetup::class.java) { if (started) return; started = true }
        NotificationHelper.createNotificationChannels(app)
        AppScope.launch {
            VersionMigration.migrateVersion(app)
            Settings.initPostMigration(app)
            launch(Dispatchers.IO) {
                if (!VLCInstance.testCompatibleCPU(AppContextProvider.appContext)) return@launch
                Dialog.setCallbacks(VLCInstance.getInstance(app), DialogDelegate)
                VersionMigration.migrateVersionAfterLibVLC(app)
                FontCache.prepare(app)
            }
            NetworkConnectionManager.start(AppContextProvider.appContext)
        }
    }

    private fun lifecycle(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { AppContextProvider.currentActivity = activity }
            override fun onActivityPaused(activity: Activity) { AppContextProvider.currentActivity = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity.javaClass.name.startsWith("org.videolan.")) VlcLook.follow(activity)
                if (activity is org.videolan.vlc.gui.video.VideoPlayerActivity) VlcPlay.shown()
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** GroveMedia → VLC's real player. A TV episode plays with the rest of its show queued (VLC plays the next one). */
object VlcPlay {
    private val waiting = mutableListOf<() -> Unit>()
    fun whenShown(f: () -> Unit) = synchronized(waiting) { waiting += f }
    fun shown() = synchronized(waiting) { waiting.toList().also { waiting.clear() } }.forEach { runCatching { it() } }

    private fun wrap(v: Video, title: String?): MediaWrapper {
        val uri = v.path?.takeIf { java.io.File(it).canRead() }?.let { Uri.fromFile(java.io.File(it)) } ?: v.uri
        return MLServiceLocator.getAbstractMediaWrapper(uri).apply {
            setType(MediaWrapper.TYPE_VIDEO)
            setTitle(title ?: v.parsed.title.ifBlank { v.name.substringBeforeLast('.') })
        }
    }

    fun play(ctx: Context, v: Video, title: String) {
        runCatching { PlaybackService.pauseMusic() }
        val list = when {
            v.id in VideoQueue.playlist -> VideoQueue.playlist.mapNotNull { id -> VideoQueue.all.firstOrNull { it.id == id } }
            v.parsed.isEpisode -> VideoQueue.all.filter { it.parsed.isEpisode && it.parsed.title.equals(v.parsed.title, true) }
                .sortedWith(compareBy({ it.parsed.season }, { it.parsed.episode }))
            else -> listOf(v)
        }.ifEmpty { listOf(v) }
        val pos = list.indexOfFirst { it.id == v.id }.coerceAtLeast(0)
        open(ctx, list.map { wrap(it, if (it.id == v.id) title else null) }, pos)
    }

    private fun open(ctx: Context, l: List<MediaWrapper>, pos: Int) {
        android.util.Log.i("GroveVlc", "open ${l.size} at $pos: ${l.getOrNull(pos)?.uri} cpuOk=${runCatching { org.videolan.libvlc.util.VLCUtil.hasCompatibleCPU(ctx) }.getOrNull()}")
        VlcSetup.ensure(ctx)
        MediaUtils.openList(ctx, l, pos)
    }

    /** a file or link from another app: our own library entry when we know the file, otherwise just that one */
    fun playUri(ctx: Context, uri: Uri, title: String?) {
        val path = if (uri.scheme == "file") uri.path else null
        val known = path?.let { p -> VideoQueue.all.firstOrNull { it.path == p } }
        if (known != null) return play(ctx, known, title ?: known.name)
        runCatching { PlaybackService.pauseMusic() }
        val mw = MLServiceLocator.getAbstractMediaWrapper(uri).apply {
            setType(MediaWrapper.TYPE_VIDEO); title?.let { setTitle(it) } }
        open(ctx, listOf(mw), 0)
    }

    fun playUrl(ctx: Context, url: String) {
        VlcSetup.ensure(ctx)
        runCatching { PlaybackService.pauseMusic() }
        org.videolan.vlc.gui.video.VideoPlayerActivity.start(ctx, Uri.parse(url))
    }
}

/**
 * GroveMedia's look on VLC's screens, without touching VLC's code: VLC's orange becomes
 * the GroveMedia accent colour (whatever accent is chosen in GroveMedia), on every view VLC shows.
 */
object VlcLook {
    private val orange = intArrayOf(0xFFFF8800.toInt(), 0xFFFF7D00.toInt(), 0xFFFF7200.toInt(), 0xFFFF610A.toInt(),
        0xFFFFA11A.toInt(), 0xFFFF5014.toInt(), 0xFFFFB54C.toInt(), 0xFF9B14E8.toInt(), 0xFF7C0CC6.toInt(), 0xFF880FD2.toInt(), 0xFFA936FF.toInt())
    private fun isOrange(c: Int) = orange.any { (it and 0xFFFFFF) == (c and 0xFFFFFF) }

    fun follow(a: Activity) {
        val accent = Prefs(a).accent
        val root = a.window.decorView
        var last = 0L
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - last > 300) { last = now; runCatching { paint(root, accent) } }
        }
    }

    private fun fix(l: android.content.res.ColorStateList?, accent: Int): android.content.res.ColorStateList? {
        l ?: return null
        val d = l.defaultColor
        return if (isOrange(d)) android.content.res.ColorStateList.valueOf((d and 0xFF000000.toInt()) or (accent and 0xFFFFFF)) else null
    }

    private fun paint(v: android.view.View, accent: Int) {
        fix(v.backgroundTintList, accent)?.let { v.backgroundTintList = it }
        when (v) {
            is android.widget.SeekBar -> {
                val al = android.content.res.ColorStateList.valueOf(accent)
                if (v.progressTintList != al) { v.progressTintList = al; v.thumbTintList = al }
            }
            is android.widget.TextView -> fix(v.textColors, accent)?.let { v.setTextColor(it) }
            is android.widget.ImageView -> fix(v.imageTintList, accent)?.let { v.imageTintList = it }
        }
        if (v is android.widget.ProgressBar && v !is android.widget.SeekBar) fix(v.indeterminateTintList, accent)?.let { v.indeterminateTintList = it }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) paint(v.getChildAt(i), accent)
    }
}

/** A black screen that hands a video to VLC's player and stays until the player is up (VLC needs an app window to open it). */
class VlcOpen : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(android.graphics.Color.BLACK)
        // the very first play also prepares subtitles fonts, which can take a little while
        setContentView(android.widget.TextView(this).apply {
            text = "opening…"; setTextColor(0x99FFFFFF.toInt()); textSize = 16f; gravity = android.view.Gravity.CENTER })
        if (savedInstanceState == null && !open(intent)) { finish(); return }
        VlcPlay.whenShown { finish() }
        android.os.Handler(mainLooper).postDelayed({ if (!isFinishing) finish() }, 90_000)
    }

    private fun open(i: Intent): Boolean = runCatching {
        val id = i.getLongExtra("id", 0L)
        val title = i.getStringExtra("title")
        when {
            id != 0L -> (VideoQueue.all.firstOrNull { it.id == id } ?: return@runCatching false).let { VlcPlay.play(this, it, title ?: it.name) }
            i.getStringExtra("url") != null -> VlcPlay.playUrl(this, i.getStringExtra("url")!!)
            i.data != null -> VlcPlay.playUri(this, i.data!!, title)
            else -> return@runCatching false
        }
        true
    }.getOrDefault(false)
}
