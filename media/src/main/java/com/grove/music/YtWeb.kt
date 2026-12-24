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
                override fun onPageFinished(v: WebView, url: String?) { dress(v); watch(); CookieManager.getInstance().flush() }
                override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) { canBack.value = v.canGoBack() }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) { Log.w("Mosaic", "YouTube Music: ${e.description}"); failed.value = true } }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    // Android closed the web page to free memory: start it again instead of closing the app
                    Log.w("Mosaic", "YouTube Music page was closed by Android"); (v.parent as? ViewGroup)?.removeView(v); v.destroy(); YtNow.clear(v.context.applicationContext); view = null; made.intValue++; return true }
            }
            loadUrl(HOME)
        }
    }

    // ── what the page is playing, and its buttons, for Mosaic's own player ──
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private const val READ = "(function(){var v=document.querySelector('video');if(!v||!v.duration)return null;var b=document.querySelector('ytmusic-player-bar');" +
        "var p=document.getElementById('movie_player'),d={};try{d=p.getVideoData()||{}}catch(e){}" +
        "var q=function(s){var e=b&&b.querySelector(s);return e?e.textContent.trim():''};var i=b&&(b.querySelector('img.image')||b.querySelector('img'));" +
        "return {t:q('.title')||d.title||'',a:q('.byline')||d.author||'',i:(i&&i.src)||'',v:d.video_id||'',on:!v.paused&&!v.ended,p:v.currentTime,d:isFinite(v.duration)?v.duration:0}})()"
    private val look: Runnable = Runnable {
        val v = view ?: return@Runnable
        v.evaluateJavascript(READ) { r ->
            if (v !== view) return@evaluateJavascript
            if (r != null && r != "null") try {
                val o = org.json.JSONObject(r)
                val pic = o.optString("i").takeIf { it.startsWith("https") }?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544") ?: o.optString("v").takeIf { it.isNotEmpty() }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
                if (o.optString("t").isNotEmpty()) YtNow.set(v.context.applicationContext, o.optString("t"), o.optString("a").split("•").first().trim(), pic, o.optBoolean("on"),
                    (o.optDouble("p", 0.0) * 1000).toLong(), (o.optDouble("d", 0.0) * 1000).toLong())
            } catch (e: org.json.JSONException) { Log.w("Mosaic", "couldn't read what YouTube plays", e) }
            // nothing plays and Mosaic isn't on screen: no more looking (saves battery)
            if (YtNow.playing.value || VideoNow.under.get() > 0) soon(if (YtNow.playing.value) 1000 else 1500)
        }
    }
    private fun soon(ms: Long) { main.removeCallbacks(look); main.postDelayed(look, ms) }
    fun watch() { if (view != null) soon(300) }
    private fun js(s: String) { view?.evaluateJavascript(s, null); soon(250) }
    fun play() = js("(function(){var v=document.querySelector('video');if(v)v.play()})()")
    fun pause() { if (view != null) js("(function(){var v=document.querySelector('video');if(v)v.pause()})()") }
    fun toggle() = if (YtNow.playing.value) pause() else play()
    fun next() = js("(function(){var b=document.querySelector('ytmusic-player-bar .next-button');if(b)b.click()})()")
    fun previous() = js("(function(){var b=document.querySelector('ytmusic-player-bar .previous-button');if(b)b.click()})()")
    fun seek(ms: Long) { YtNow.pos.longValue = ms; js("(function(){var v=document.querySelector('video');if(v)v.currentTime=${ms / 1000.0}})()") }
    /** stop playing and put the controls away; the page itself stays */
    fun stop() { pause(); view?.let { YtNow.clear(it.context.applicationContext) } }
    /** the phone's own music or a video starts */
    fun yield(c: Context) { if (view != null && (YtNow.playing.value || YtNow.active.value)) { pause(); YtNow.clear(c.applicationContext) } }
    /** Mosaic's main screen goes away, the page goes on without it */
    fun letGo(c: Context) { host?.baseContext = c.applicationContext }

    fun back() { view?.goBack() }
    fun reload() { failed.value = false; view?.let { if (it.url.isNullOrBlank()) it.loadUrl(HOME) else it.reload() } }
    /** closes the page and its sound */
    fun close() { main.removeCallbacks(look); view?.let { YtNow.clear(it.context.applicationContext); (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; view = null; canBack.value = false }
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
