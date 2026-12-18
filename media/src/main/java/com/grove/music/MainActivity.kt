package com.grove.music

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels

class MainActivity : ComponentActivity() {
    private val vm: MusicViewModel by viewModels()
    private lateinit var conn: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        useHighestRefreshRate()
        conn = PlayerConnection(this)
        val prefs = Prefs(this)
        Look.init(this)
        GroveFolders.ensure(this)
        setContent { GroveApp(vm, conn, prefs) }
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

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        miniToPip(this)
    }

    override fun onStop() {
        super.onStop()
        // switch the launcher icon to the current accent colour once the app is in the background
        val app = applicationContext
        Thread { runCatching { IconSwitcher.apply(app, Prefs(app).accent) } }.start()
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
        // comics from Canopy's Mosaic page: continue a chapter, or open a comic
        i?.getLongExtra("readManga", 0L)?.takeIf { it != 0L }?.let { m ->
            Books.openReader(this, BookRead(m, "", null, i?.getLongExtra("readChapter", 0L) ?: 0L, "", 0, 0))
        }
        i?.getLongExtra("openManga", 0L)?.takeIf { it != 0L }?.let { Books.openBook(this, it) }
        i?.getStringExtra("openBooks")?.let { Books.open(this, it.ifBlank { null }) }
        i?.getStringExtra("openTab")?.let { HomeNav.goto.value = it }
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
        conn.release()
        super.onDestroy()
    }
}
