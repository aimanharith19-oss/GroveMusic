package com.grove.music

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.mutableStateOf

/**
 * Bastion (Grove Guard) decides what is blocked, with its own lists, the same way it does for the launcher's browser.
 * Until it knows Mosaic, or when it isn't installed, a short list of ad and tracking servers is used instead.
 */
object AdGuard {
    private val uri = Uri.parse("content://org.grove.guard.status")
    @Volatile private var retryAt = 0L
    /** Bastion is answering */
    val linked = mutableStateOf(false)

    private val ads = listOf("doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "adservice.google.com", "imasdk.googleapis.com", "ads.youtube.com", "2mdn.net", "moatads.com", "scorecardresearch.com")

    // One helper asks; the page never waits long for it. "Unstable": when Bastion is closed or updated, Android doesn't close Mosaic with it.
    private val asker = java.util.concurrent.ThreadPoolExecutor(0, 3, 20, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { r -> Thread(r, "bastion") }
    @Volatile private var client: android.content.ContentProviderClient? = null
    private val known = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Boolean>?) = size > 600 })

    private fun ask(c: Context, method: String, arg: String?, extras: Bundle?, wait: Long): Bundle? {
        if (System.currentTimeMillis() < retryAt) return null
        return try {
            asker.submit(java.util.concurrent.Callable {
                try { (client ?: c.contentResolver.acquireUnstableContentProviderClient(uri)?.also { client = it })?.call(method, arg, extras) }
                catch (e: android.os.DeadObjectException) { Log.i("Mosaic", "Bastion was just closed"); client = null; null }
            }).get(wait, java.util.concurrent.TimeUnit.MILLISECONDS).also { linked.value = it != null; if (it == null) retryAt = System.currentTimeMillis() + 5_000 }
        } catch (e: java.util.concurrent.RejectedExecutionException) { null } // all helpers are busy: don't wait
        catch (e: Exception) { // asleep, not installed, or it doesn't know Mosaic
            val why = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
            Log.i("Mosaic", "Bastion doesn't answer, using the short ad list: $why")
            linked.value = false; retryAt = System.currentTimeMillis() + if (e is java.util.concurrent.TimeoutException) 30_000 else 300_000; null
        }
    }

    /** not on the main thread */
    fun blocks(c: Context, url: Uri, page: String?): Boolean {
        val host = url.host?.lowercase() ?: return false
        if (ads.any { host == it || host.endsWith(".$it") }) return true
        val k = host + url.path
        known[k]?.let { return it }
        val a = ask(c, "checkRequest", url.toString(), Bundle().apply { putString("page", page); putBoolean("main", false) }, 400) ?: return false
        return a.getBoolean("block").also { known[k] = it }
    }

    /** what Bastion's lists hide on this site; not on the main thread */
    fun page(c: Context, host: String): Bundle? = ask(c, "cosmetic", host, null, 3000)
}
