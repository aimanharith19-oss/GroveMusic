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
    override fun onCreate(): Boolean {
        val app = context?.applicationContext as? Application ?: return true
        runCatching { setup(app) }
        return true
    }

    private fun setup(app: Application) {
        AppContextProvider.init(app)
        NotificationHelper.createNotificationChannels(app)
        FactoryManager.registerFactory(IMediaFactory.factoryId, MediaFactory())
        FactoryManager.registerFactory(ILibVLCFactory.factoryId, LibVLCFactory())
        val settings = Settings.getInstance(app)
        if (!settings.getBoolean(KEY_PERSISTENT_INCOGNITO, true)) settings.putSingle(KEY_INCOGNITO, false)
        AppContextProvider.setLocale(settings.getString(KEY_SET_LOCALE, ""))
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
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { AppContextProvider.currentActivity = activity }
            override fun onActivityPaused(activity: Activity) { AppContextProvider.currentActivity = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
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
        MediaUtils.openList(ctx, list.map { wrap(it, if (it.id == v.id) title else null) }, pos)
    }

    fun playUrl(ctx: Context, url: String) {
        runCatching { PlaybackService.pauseMusic() }
        org.videolan.vlc.gui.video.VideoPlayerActivity.start(ctx, Uri.parse(url))
    }
}
