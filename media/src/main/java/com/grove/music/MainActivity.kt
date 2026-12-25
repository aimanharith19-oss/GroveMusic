package com.grove.music

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize

class MainActivity : ComponentActivity() {
    private val vm: MusicViewModel by viewModels()
    private lateinit var conn: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        useHighestRefreshRate()
        conn = PlayerConnection(this)
        val prefs = Prefs(this)
        BW.init(this); Webs.load(this)
        GroveFolders.ensure(this)
        // made before the first page is drawn: made by another thread while drawing, reading them crashed the app at start
        vm.playlists.lists.value.size; TvPick.version.intValue; MvPick.version.intValue
        VideoNow.stay = { floatUpdate(false) }
        VideoNow.turned = { side ->
            val want = if (side) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            if (requestedOrientation != want) requestedOrientation = want
        }
        setContent {
            androidx.compose.runtime.LaunchedEffect(VideoNow.audio.value, VideoNow.picture.value, VideoNow.playing.value, VideoNow.ratio.floatValue) { floatUpdate() }
            androidx.compose.foundation.layout.Box {
                GroveApp(vm, conn, prefs)
                if (VideoNow.floating.value) MiniPicture(androidx.compose.ui.Modifier.fillMaxSize(), true)
            }
        }
        if (savedInstanceState == null) handle(intent)
        Thread { runCatching { addShortcuts() } }.start()
    }

    /** long-press the app icon: for you, shuffle music, continue watching, comics, search */
    private fun addShortcuts() {
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
        fun sc(id: String, label: String, icon: Int, extra: String) = android.content.pm.ShortcutInfo.Builder(this, id)
            .setShortLabel(label).setLongLabel(label)
            .setIcon(android.graphics.drawable.Icon.createWithResource(this, icon))
            .setIntent(Intent(this, MainActivity::class.java).setAction("grove.SHORTCUT").putExtra("shortcut", extra)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)).build()
        val list = listOf(
            sc("foryou", "For you", R.drawable.sc_foryou, "foryou"),
            sc("shuffle", "Shuffle music", R.drawable.sc_shuffle, "shuffle"),
            sc("continue", "Continue watching", R.drawable.sc_continue, "continue"),
            sc("comics", "Comics", R.drawable.sc_comics, "comics"),
            sc("search", "Search", R.drawable.sc_search, "search"),
        ).take(sm.maxShortcutCountPerActivity.coerceAtLeast(4))
        sm.dynamicShortcuts = list
    }

    /** Ask the display for its fastest mode (90/120/144 Hz) at the current resolution. */
    @Suppress("DEPRECATION")
    private fun useHighestRefreshRate() = runCatching {
        val d = if (android.os.Build.VERSION.SDK_INT >= 30) display!! else windowManager.defaultDisplay
        val cur = d.mode
        val best = d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return@runCatching
        // only touch the window when the mode really changes: re-setting it on every return to the app made it stutter
        if (window.attributes.preferredDisplayModeId == best.modeId) return@runCatching
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId; preferredRefreshRate = best.refreshRate }
    }

    // ── leaving Mosaic while a video plays in the mini player: it floats over other apps ──
    private fun canFloat() = android.os.Build.VERSION.SDK_INT >= 26 && VideoNow.audio.value && VideoNow.picture.value && VideoNow.playing.value
    private fun floatParams(auto: Boolean): android.app.PictureInPictureParams {
        val b = android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational((VideoNow.ratio.floatValue * 1000).toInt(), 1000))
        fun act(icon: Int, t: String, a: String) = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, icon), t, t,
            android.app.PendingIntent.getBroadcast(this, a.hashCode() + 1, Intent(a).setPackage(packageName), android.app.PendingIntent.FLAG_IMMUTABLE))
        val on = VideoNow.playing.value
        b.setActions(listOf(act(if (on) R.drawable.ic_n_pause else R.drawable.ic_n_play, if (on) "Pause" else "Play", VideoService.ACT_TOGGLE)))
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(auto).setSeamlessResizeEnabled(false)
        return b.build()
    }
    /** keeps Android told whether leaving should float the video (called when that changes) */
    fun floatUpdate(auto: Boolean = canFloat()) {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        try { setPictureInPictureParams(floatParams(auto)) } catch (e: Exception) { android.util.Log.w("Mosaic", "floating window settings", e) }
    }
    /** back on the first page while a video plays: float it. False when there is nothing to float */
    fun floatNow(): Boolean = canFloat() && try { enterPictureInPictureMode(floatParams(true)) } catch (e: Exception) { android.util.Log.w("Mosaic", "couldn't float the video", e); false }

    override fun onResume() { super.onResume(); floatUpdate() }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        VideoNow.floating.value = isInPictureInPictureMode
        // closed with its X: stop the video
        if (!isInPictureInPictureMode && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) VideoNow.send(this, VideoActivity.ACT_STOP)
    }

    override fun onStart() { super.onStart(); VideoNow.under.incrementAndGet(); Webs.shown() }

    override fun onStop() {
        super.onStop()
        if (VideoNow.under.decrementAndGet() == 0) Webs.left()
        // switch the launcher icon to the current accent colour once the app is in the background
        val app = applicationContext
        Thread { runCatching { IconSwitcher.apply(app, Prefs(app).accent) } }.start()
    }

    /** a website's video fills the screen: no bars, and sideways */
    fun webFull(on: Boolean) {
        requestedOrientation = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(androidx.core.view.WindowInsetsCompat.Type.systemBars()) else show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        // from the comic widget / comic notification: go to the comics tab
        i?.getStringExtra("tab")?.let { HomeNav.goto.value = it }
        i?.getStringExtra("comicsSub")?.let { UiMemory.tabs["comics"] = it; BookBridge.comicsSub.value = it }
        i?.getLongExtra("mangaId", -1L)?.takeIf { it > 0 }?.let { BookBridge.openManga.value = it }
        // from Canopy's Media tab: a TV show's page, a movie's page, play a video, or the music player
        i?.getStringExtra("openShow")?.takeIf { it.isNotBlank() }?.let { HomeNav.screen.value = Screen.Show(it) }
        i?.getLongExtra("openVideo", 0L)?.takeIf { it != 0L }?.let { HomeNav.screen.value = Screen.VideoInfo(it) }
        if (i?.getBooleanExtra("openPlaying", false) == true) HomeNav.screen.value = Screen.Playing
        i?.getLongExtra("playVideo", 0L)?.takeIf { it != 0L }?.let { id ->
            Thread {
                val v = runCatching { VideoRepository.query(this).firstOrNull { it.id == id } }.getOrNull()
                runOnUiThread { if (v != null) VideoActivity.open(this, v, v.parsed.title) else HomeNav.goto.value = "videos" }
            }.start()
        }
        // app shortcuts (long-press the icon)
        when (i?.getStringExtra("shortcut")) {
            "foryou" -> { UiMemory.tabs["videos"] = "for you"; HomeNav.videoSub.value = "for you"; HomeNav.goto.value = "videos" }
            "shuffle" -> HomeNav.action.value = "shuffle"
            "continue" -> HomeNav.action.value = "continue"
            "comics" -> HomeNav.goto.value = "comics"
            "search" -> HomeNav.action.value = "search"
        }
        if (i?.action == Intent.ACTION_VIEW) i.data?.let { conn.playUri(it) }
        // "Play <song/artist> on Mosaic" from Google Assistant / system search
        if (i?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            val q = i.getStringExtra(android.app.SearchManager.QUERY).orEmpty().trim().lowercase()
            Thread {
                val all = runCatching { MusicRepository.query(this) }.getOrDefault(emptyList())
                val hit = if (q.isEmpty()) all else all.filter {
                    it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q)
                }
                runOnUiThread { if (hit.isNotEmpty()) conn.playSongs(hit, 0, shuffled = q.isEmpty()) }
            }.start()
        }
    }

    override fun onDestroy() {
        conn.release(); if (isFinishing) Webs.closeAll() else Webs.letGo(this); VideoNow.stay = {}; VideoNow.turned = {}; VideoNow.floating.value = false
        super.onDestroy()
    }
}
