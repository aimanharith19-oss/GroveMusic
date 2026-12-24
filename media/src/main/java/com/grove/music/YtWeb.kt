package com.grove.music

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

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

    private fun ask(c: Context, method: String, arg: String?, extras: Bundle? = null): Bundle? {
        if (System.currentTimeMillis() < retryAt) return null
        return try { c.contentResolver.call(uri, method, arg, extras).also { linked.value = it != null } }
        catch (e: Exception) { // not installed, or it only answers the launcher
            Log.i("Mosaic", "Bastion doesn't answer Mosaic, using the short ad list: ${e.message}")
            linked.value = false; retryAt = System.currentTimeMillis() + 300_000; null
        }
    }

    /** not on the main thread */
    fun blocks(c: Context, url: Uri, page: String?): Boolean {
        val host = url.host?.lowercase() ?: return false
        val a = ask(c, "checkRequest", url.toString(), Bundle().apply { putString("page", page); putBoolean("main", false) })
        return a?.getBoolean("block") ?: ads.any { host == it || host.endsWith(".$it") }
    }

    /** what Bastion's lists hide on this site; not on the main thread */
    fun page(c: Context, host: String): Bundle? = ask(c, "cosmetic", host)
}

/** YouTube Music's own website in a tab, on the web engine that is already part of Android. One view, so it goes on playing on other pages. */
object YtWeb {
    private const val HOME = "https://music.youtube.com/"
    private val ours = listOf("youtube.com", "google.com", "youtu.be", "gstatic.com", "googleusercontent.com", "google.com.my")
    private var view: WebView? = null
    private var host: MutableContextWrapper? = null
    val made = mutableIntStateOf(0)
    val progress = mutableIntStateOf(0)
    val failed = mutableStateOf(false)
    val canBack = mutableStateOf(false)
    @Volatile private var page: String? = null

    private const val CSS = "html,body,ytmusic-app,#nav-bar-background,ytmusic-player-bar,#player-bar-background{background-color:#000!important}" +
        "*{font-family:Roboto,sans-serif!important}" +
        "#progress-bar #primaryProgress,#sliderBar #primaryProgress,.slider-knob-inner{background:#fff!important;border-color:#fff!important}"

    private fun style(v: WebView, id: String, css: String) = v.evaluateJavascript("(function(){var s=document.getElementById('$id');if(!s){s=document.createElement('style');s.id='$id';" +
        "(document.head||document.documentElement).appendChild(s)}s.textContent=${org.json.JSONObject.quote(css)}})()", null)

    /** Bastion's rules for the page, then Mosaic's black */
    private fun dress(v: WebView) {
        style(v, "mosaic-look", CSS)
        val h = page ?: return; val c = v.context.applicationContext
        Thread {
            val b = AdGuard.page(c, h) ?: return@Thread
            v.post { if (v === view && page == h) { b.getString("js")?.let { v.evaluateJavascript(it, null) }; b.getString("css")?.let { style(v, "bastion", it) } } }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun get(ctx: Context): WebView {
        view?.let { host?.baseContext = ctx; (it.parent as? ViewGroup)?.removeView(it); return it }
        val w = MutableContextWrapper(ctx); host = w; failed.value = false
        return WebView(w).apply {
            view = this
            setBackgroundColor(android.graphics.Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() { override fun onProgressChanged(v: WebView, p: Int) { YtWeb.progress.intValue = p } }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                    if (!r.isForMainFrame && AdGuard.blocks(ctx.applicationContext, r.url, page)) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val u = r.url; val h = u.host.orEmpty()
                    if (u.scheme != "https" && u.scheme != "http") return true // "open in the app" links
                    if (!r.isForMainFrame || ours.any { h == it || h.endsWith(".$it") }) return false
                    try { v.context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Log.w("Mosaic", "no browser for $h", e) }
                    return true
                }
                override fun onPageStarted(v: WebView, url: String?, i: Bitmap?) { failed.value = false; page = Uri.parse(url.orEmpty()).host; dress(v) }
                override fun onPageFinished(v: WebView, url: String?) { dress(v); CookieManager.getInstance().flush() }
                override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) { canBack.value = v.canGoBack() }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) { Log.w("Mosaic", "YouTube Music: ${e.description}"); failed.value = true } }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    // Android closed the web page to free memory: start it again instead of closing the app
                    Log.w("Mosaic", "YouTube Music page was closed by Android"); (v.parent as? ViewGroup)?.removeView(v); v.destroy(); view = null; made.intValue++; return true }
            }
            loadUrl(HOME)
        }
    }
    fun back() { view?.goBack() }
    fun reload() { failed.value = false; view?.let { if (it.url.isNullOrBlank()) it.loadUrl(HOME) else it.reload() } }
    /** closes the page and its sound */
    fun close() { view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; view = null; canBack.value = false }
}

@Composable
fun YoutubeTab() {
    val ctx = LocalContext.current
    BackHandler(YtWeb.canBack.value) { YtWeb.back() }
    // clipped: the website draws over its edges otherwise, and cut the tab names in half
    Box(Modifier.fillMaxSize().clipToBounds().background(Color.Black)) {
        key(YtWeb.made.intValue) { AndroidView({ YtWeb.get(ctx) }, Modifier.fillMaxSize()) }
        val p = YtWeb.progress.intValue
        if (p in 1..99) Box(Modifier.fillMaxWidth(p / 100f).height(2.dp).background(BW.fg))
        if (YtWeb.failed.value) Column(Modifier.fillMaxSize().background(BW.bg).padding(horizontal = Edge), Arrangement.Center, Alignment.CenterHorizontally) {
            T("Couldn't open YouTube Music", size = 17, bold = true); Sub("Check your internet connection", Modifier.padding(top = 4.dp, bottom = 16.dp))
            Btn("Try again", icon = Icons.Rounded.Refresh) { YtWeb.reload() }
        }
    }
}
