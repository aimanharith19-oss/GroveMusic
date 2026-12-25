package com.grove.music

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** a website you added. [keep]: it goes on playing when you leave it, because it's told that it's still on screen */
data class Site(val id: String, val name: String, val url: String, val icon: String? = null, val keep: Boolean = true)

/** Your websites, each open in its own page on the web engine that is part of Android. */
object Webs {
    val sites = mutableStateOf<List<Site>>(emptyList())
    /** the pages that are open now, the last used one at the end */
    val open = mutableStateListOf<WebTab>()
    /** the website on screen in the Web tab; null: the list */
    val current = mutableStateOf<String?>(null)
    /** where the website is on screen; null while another page is shown */
    val slot = mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    /** a video the website shows full screen */
    val full = mutableStateOf<View?>(null)
    var endFull: (() -> Unit)? = null
    /** the page asks for a photo or file */
    var pick: ((Intent) -> Unit)? = null
    var picked: ValueCallback<Array<Uri>>? = null
    /** Mosaic isn't on screen */
    var away = false
        private set
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    private const val MOST = 4

    private fun sp(c: Context) = c.getSharedPreferences("grove", Context.MODE_PRIVATE)
    fun load(c: Context) {
        val s = sp(c).getString("web_sites", null) ?: return
        try { val a = JSONArray(s); sites.value = (0 until a.length()).map { a.getJSONObject(it) }.map { Site(it.getString("id"), it.getString("n"), it.getString("u"), it.optString("i").ifEmpty { null }, it.optBoolean("k", true)) } }
        catch (e: JSONException) { Log.w("Mosaic", "couldn't read your websites", e) }
    }
    private fun save(c: Context) = sp(c).edit().putString("web_sites", JSONArray(sites.value.map { JSONObject().put("id", it.id).put("n", it.name).put("u", it.url).put("i", it.icon ?: "").put("k", it.keep) }).toString()).apply()

    fun site(id: String?) = sites.value.firstOrNull { it.id == id }
    fun tab(id: String?) = open.firstOrNull { it.id == id }

    /** "facebook" → https://facebook.com; null when it isn't an address */
    fun address(typed: String): String? {
        val t = typed.trim(); if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val u = when { t.startsWith("http://") || t.startsWith("https://") -> t; "://" in t -> return null; '.' in t.substringBefore('/') || t.startsWith("localhost") -> "https://$t"; '/' in t || ':' in t -> return null; else -> "https://$t.com" }
        return if (Uri.parse(u).host.isNullOrEmpty()) null else u
    }
    /** "https://m.music.example.co.uk" → "Example music" */
    fun nameOf(url: String): String {
        val p = Uri.parse(url).host.orEmpty().split('.').filter { it !in setOf("www", "m", "mobile") }.toMutableList()
        if (p.size > 1) p.removeAt(p.size - 1)
        if (p.size > 1 && p.last() in setOf("co", "com", "net", "org", "gov", "edu")) p.removeAt(p.size - 1)
        return cap(p.reversed().filterIndexed { i, x -> i == 0 || x.length > 2 }.joinToString(" ")).ifEmpty { url } // (without "en.", "my."…)
    }
    fun add(c: Context, name: String, url: String): Site {
        val s = Site("w" + System.currentTimeMillis().toString(36), name.trim().ifEmpty { nameOf(url) }, url); sites.value = sites.value + s; save(c); return s
    }
    fun change(c: Context, s: Site) { sites.value = sites.value.map { if (it.id == s.id) s else it }; save(c) }
    fun remove(c: Context, id: String) { close(id); sites.value = sites.value.filter { it.id != id }; save(c) }

    fun show(id: String) {
        val s = site(id) ?: return
        val t = tab(id)
        if (t == null) {
            while (open.size >= MOST) close((open.firstOrNull { !it.playing } ?: break).id) // the oldest one makes room, never one that plays
            open += WebTab(id, s.url)
        } else if (open.last() !== t) { open.remove(t); open += t }
        current.value = id
    }
    fun close(id: String) { if (current.value == id) current.value = null; tab(id)?.let { open.remove(it); it.destroy() } }
    fun closeAll() { open.toList().forEach { close(it.id) } }

    // ── Mosaic comes and goes ──
    fun shown() { away = false; main.removeCallbacks(rest); open.forEach { if (it.id == current.value) it.wake() } }
    fun left() { away = true; main.removeCallbacks(rest); main.postDelayed(rest, 60_000) }
    /** pages where nothing plays sleep after a while, so they don't use the battery */
    private val rest: Runnable = Runnable { open.forEach { if (!it.playing && (away || it.id != current.value || slot.value == null)) it.sleep() } }
    fun restSoon() { main.removeCallbacks(rest); main.postDelayed(rest, 60_000) }
    /** Mosaic's window goes away, the pages go on without it */
    fun letGo(c: Context) { open.forEach { it.host?.baseContext = c.applicationContext }; pick = null }
    /** the phone's own music or a video starts */
    fun yield(c: Context) { open.forEach { if (it.playing) it.pause() }; if (WebNow.active.value) WebNow.clear() }
}

/** One open website. */
class WebTab(val id: String, private var start: String) {
    private fun site() = Webs.site(id)
    var view: Page? = null
        private set
    var host: MutableContextWrapper? = null
        private set
    /** goes up when the view had to be made again */
    val made = mutableIntStateOf(0)
    val progress = mutableIntStateOf(0)
    val failed = mutableStateOf(false)
    /** why the page couldn't be shown, in words for the screen */
    val why = mutableStateOf("")
    val canBack = mutableStateOf(false)
    /** this page works better without blocking */
    val noGuard = mutableStateOf(false)
    @Volatile private var page: String? = null
    /** something with sound plays */
    @Volatile var playing = false
    private var asleep = false
    private val crashes = ArrayList<Long>()

    /** Told that the window is gone only when nothing plays, or when "keep playing" is off for this website. The same way as in Canopy. */
    inner class Page(c: Context) : WebView(c) {
        override fun onWindowVisibilityChanged(v: Int) { if (v != VISIBLE && playing && site()?.keep == true) return; super.onWindowVisibilityChanged(v) }
        fun gone() = super.onWindowVisibilityChanged(GONE)
    }
    private inner class Bridge {
        /** only the state of the page's player comes in here */
        @JavascriptInterface fun update(json: String) { Webs.main.post { if (view != null && this@WebTab in Webs.open) report(json) } }
    }

    fun sleep() { if (asleep) return; asleep = true; view?.let { if (Webs.away) it.gone(); it.onPause() } }
    fun wake() { if (asleep) { asleep = false; view?.onResume() } }

    private var early = false
    /** for older web engines that can't do it earlier */
    private fun dress(v: WebView) {
        if (early) return
        v.evaluateJavascript(MEDIA, null)
        if (site()?.keep == true) v.evaluateJavascript(STAY, null)
    }
    /** Bastion's scripts against ads for this website */
    private fun guard(v: WebView) {
        val h = page ?: return; if (noGuard.value) return; val c = v.context.applicationContext
        Thread { val js = AdGuard.page(c, h)?.getString("js") ?: return@Thread; v.post { if (v === view && page == h) v.evaluateJavascript(js, null) } }.start()
    }
    /** the page started but nothing came: once more without blocking, then say so */
    private val stuck: Runnable = Runnable {
        val v = view ?: return@Runnable
        v.evaluateJavascript("(document.body?document.body.innerText.length+document.body.querySelectorAll('img,video,canvas,input,iframe').length*50:0)") { r ->
            if (v !== view || failed.value || (r?.toIntOrNull() ?: 0) > 20) return@evaluateJavascript
            if (!noGuard.value) { Log.w("Mosaic", "$page stayed empty, loading it without blocking"); noGuard.value = true; v.reload() }
            else { why.value = "The page stayed empty"; failed.value = true }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    fun get(ctx: Context): WebView {
        view?.let { host?.baseContext = ctx; (it.parent as? ViewGroup)?.removeView(it); it.layoutParams = ViewGroup.LayoutParams(-1, -1); return it }
        val w = MutableContextWrapper(ctx); host = w; val app = ctx.applicationContext
        return Page(w).apply {
            view = this; asleep = false
            layoutParams = ViewGroup.LayoutParams(-1, -1) // full size from the start: otherwise a page is sometimes laid out with no height and stays blank
            setBackgroundColor(if (BW.light) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true; useWideViewPort = true; loadWithOverviewMode = true
                setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false
                allowFileAccess = false; allowContentAccess = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = false // the buttons in Mosaic's player aren't taps on the page
            }
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) // it keeps running while something plays
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) // some sign-in pages need them
            addJavascriptInterface(Bridge(), "MosaicMedia")
            // before the page's own scripts, also in players that are embedded in a page
            early = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)
            if (early) androidx.webkit.WebViewCompat.addDocumentStartJavaScript(this, MEDIA + if (site()?.keep == true) ";$STAY" else "", setOf("*"))
            setDownloadListener { url, ua, cd, mime, _ -> download(app, url, ua, cd, mime) }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(v: WebView, p: Int) { this@WebTab.progress.intValue = p }
                override fun onReceivedTouchIconUrl(v: WebView, url: String, pre: Boolean) { site()?.let { s -> if (s.icon != url && Webs.nameOf(s.url) == Webs.nameOf("https://$page")) Webs.change(app, s.copy(icon = url)) } }
                override fun onReceivedIcon(v: WebView, b: Bitmap) {
                    val s = site() ?: return; if (s.icon != null) return
                    try { val f = java.io.File(app.filesDir, "web_${this@WebTab.id}.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; Webs.change(app, s.copy(icon = Uri.fromFile(f).toString())) }
                    catch (e: java.io.IOException) { Log.w("Mosaic", "couldn't keep a website's picture", e) }
                }
                override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                    Webs.picked?.onReceiveValue(null); Webs.picked = null
                    val go = Webs.pick ?: return false
                    Webs.picked = cb
                    return try { go(p.createIntent()); true } catch (e: ActivityNotFoundException) { Log.w("Mosaic", "no app to choose files", e); Webs.picked = null; toast(app, "No app to choose files with"); false }
                }
                override fun onShowCustomView(v: View, cb: CustomViewCallback) { Webs.endFull?.invoke(); Webs.endFull = { Webs.endFull = null; Webs.full.value = null; cb.onCustomViewHidden() }; Webs.full.value = v }
                override fun onHideCustomView() { Webs.full.value = null; Webs.endFull = null }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                    if (!r.isForMainFrame && !noGuard.value && AdGuard.blocks(app, r.url, page)) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    if (r.url.scheme == "https" || r.url.scheme == "http") return false
                    if (r.hasGesture()) outside(app, r.url) // "open in the app", mail and phone links; never by themselves
                    return true
                }
                override fun onPageStarted(v: WebView, url: String?, i: Bitmap?) { failed.value = false; Webs.main.removeCallbacks(stuck); Webs.main.postDelayed(stuck, 20_000); page = Uri.parse(url.orEmpty()).host; silent(); dress(v); guard(v) }
                override fun onPageCommitVisible(v: WebView, url: String?) = dress(v)
                override fun onPageFinished(v: WebView, url: String?) { dress(v); CookieManager.getInstance().flush() }
                override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) { canBack.value = v.canGoBack() }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) { Log.w("Mosaic", "${r.url.host}: ${e.description}"); Webs.main.removeCallbacks(stuck)
                        why.value = if (e.errorCode == ERROR_HOST_LOOKUP) "Check the address and your internet connection" else e.description.toString(); failed.value = true } }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    // the page itself crashed, or Android closed it for memory: start it again instead of closing the app
                    val now = System.currentTimeMillis(); crashes.removeAll { now - it > 120_000 }; crashes += now
                    Log.w("Mosaic", "$page was closed (crashed: ${d.didCrash()}, ${crashes.size} in 2 minutes)")
                    drop(); if (crashes.size == 2) noGuard.value = true
                    if (crashes.size >= 3) { why.value = if (d.didCrash()) "Android's web engine crashed. Updating Android System WebView in the Play Store may help" else "The phone is low on memory"; failed.value = true }
                    made.intValue++; return true
                }
            }
            loadUrl(start)
        }
    }

    private fun outside(c: Context, u: Uri) {
        try {
            val i = if (u.scheme == "intent") Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, u)
            i.addCategory(Intent.CATEGORY_BROWSABLE); i.component = null; i.selector = null
            i.flags = Intent.FLAG_ACTIVITY_NEW_TASK // nothing else: a page can't give itself access to files
            if (i.data?.scheme != "file") c.startActivity(i)
        } catch (e: Exception) { Log.w("Mosaic", "no app for a ${u.scheme} link", e); toast(c, "No app for this link") }
    }
    private fun download(c: Context, url: String, ua: String?, cd: String?, mime: String?) {
        if (!url.startsWith("http")) { toast(c, "This kind of file can't be downloaded here"); return }
        try {
            val name = android.webkit.URLUtil.guessFileName(url, cd, mime)
            val r = android.app.DownloadManager.Request(Uri.parse(url)).setMimeType(mime).setTitle(name).setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name)
            ua?.let { r.addRequestHeader("User-Agent", it) }; CookieManager.getInstance().getCookie(url)?.let { r.addRequestHeader("Cookie", it) }
            c.getSystemService(android.app.DownloadManager::class.java).enqueue(r); toast(c, "Downloading $name")
        } catch (e: Exception) { Log.w("Mosaic", "download from a website", e); toast(c, "Couldn't download this file") }
    }

    // ── what the page plays, for Mosaic's own player ──
    private fun report(json: String) {
        val o = try { JSONObject(json) } catch (e: JSONException) { Log.w("Mosaic", "couldn't read what a website plays", e); return }
        val v = view ?: return; val on = o.optBoolean("on")
        playing = on; if (!on && Webs.away) Webs.restSoon()
        val dur = (o.optDouble("d", 0.0) * 1000).toLong()
        // short clips in a feed stay in the page; songs and longer videos get Mosaic's player and notification
        val real = o.optBoolean("m") || dur >= 60_000 || on && dur == 0L
        if (WebNow.tab == id || on && real) WebNow.set(v.context.applicationContext, id, o.optString("t").ifBlank { site()?.name.orEmpty() }, o.optString("a").ifBlank { site()?.name.orEmpty() },
            o.optString("i").takeIf { it.startsWith("https") }, on, (o.optDouble("p", 0.0) * 1000).toLong(), dur)
    }
    private fun silent() { playing = false; if (WebNow.tab == id) WebNow.playing.value = false }
    private fun cmd(a: String, x: Double = 0.0) { wake(); view?.evaluateJavascript("window.__mosaicCmd&&window.__mosaicCmd('$a',$x)", null) }
    fun play() = cmd("play")
    fun pause() = cmd("pause")
    fun next() = cmd("next")
    fun previous() = cmd("prev")
    fun seek(ms: Long) = cmd("seek", ms / 1000.0)

    fun back() { view?.goBack() }
    fun reload() { failed.value = false; crashes.clear(); val v = view; if (v == null) made.intValue++ else if (v.url.isNullOrEmpty()) v.loadUrl(start) else v.reload() }
    fun url() = view?.url ?: start
    /** the page is made again, at the same place */
    fun again() { start = url(); drop(); made.intValue++ }
    private fun drop() { Webs.main.removeCallbacks(stuck); playing = false; if (WebNow.tab == id) WebNow.clear(); view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; view = null; canBack.value = false }
    fun destroy() = drop()

    private companion object {
        /** the website is told it's still on screen, so it doesn't stop when you leave it */
        const val STAY = "(function(){if(window.__mosaicStay)return;window.__mosaicStay=1;try{Object.defineProperty(document,'hidden',{get:function(){return false},configurable:true});" +
            "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible'},configurable:true})}catch(e){}" +
            "['visibilitychange','pagehide'].forEach(function(t){window.addEventListener(t,function(e){e.stopImmediatePropagation()},true)})})()"
        /** from Canopy: reports the page's main video or sound, and remembers the site's own next / previous buttons */
        const val MEDIA = "(function(){if(window.__mosaicCmd)return;var H={},upd=function(){};" +
            // Android's web engine lacks the part where websites tell the song's name and their own buttons: here it is
            "if(!navigator.mediaSession)try{var M=null;Object.defineProperty(navigator,'mediaSession',{configurable:true,value:{playbackState:'none',get metadata(){return M},set metadata(m){M=m;setTimeout(function(){upd()},50)}," +
            "setActionHandler:function(){},setPositionState:function(){}}});window.MediaMetadata=function(o){o=o||{};this.title=o.title||'';this.artist=o.artist||'';this.album=o.album||'';this.artwork=o.artwork||[]}}catch(e){}" +
            "try{var ms=navigator.mediaSession,o=ms.setActionHandler.bind(ms);ms.setActionHandler=function(a,h){H[a]=h;try{o(a,h)}catch(e){}}}catch(e){}" +
            "var main=function(){var b=null,z=-1;document.querySelectorAll('video,audio').forEach(function(e){var s=(!e.paused?1e9:0)+(!e.muted?1e8:0)+(e.duration>0?1e7:0)+(e.videoWidth||1)*(e.videoHeight||1);if(s>z){z=s;b=e}});return b};" +
            "var had=0;upd=function(){var e=main();if(!e&&!had)return;had=1;var d={on:!!e&&!e.paused&&!e.ended&&!e.muted&&e.volume>0,p:e?e.currentTime:0,d:e&&isFinite(e.duration)?e.duration:0};" +
            "try{var m=navigator.mediaSession.metadata;if(m&&m.title){d.m=true;d.t=m.title;d.a=m.artist||m.album;if(m.artwork&&m.artwork.length)d.i=m.artwork[m.artwork.length-1].src}}catch(x){}" +
            "if(!d.t)d.t=document.title;if(!d.i){var g=document.querySelector('meta[property=\"og:image\"]');d.i=(g&&g.content)||(e&&e.poster)||''}" +
            "MosaicMedia.update(JSON.stringify(d))};" +
            "['play','playing','pause','ended','emptied','seeked','loadedmetadata','durationchange','volumechange'].forEach(function(t){document.addEventListener(t,upd,true)});" +
            "setInterval(function(){var e=main();if(e&&!e.paused&&!e.muted)upd()},1000);if(window!==top)window.addEventListener('message',function(e){if(e.data&&e.data.__mosaic)window.__mosaicCmd(e.data.__mosaic,e.data.v)});" +
            "window.__mosaicCmd=function(a,v){var e=main(),h=H[{play:'play',pause:'pause',next:'nexttrack',prev:'previoustrack'}[a]];" +
            "if(a=='seek'&&e){e.currentTime=v}else if(h)h({action:a});else if(!e){document.querySelectorAll('iframe').forEach(function(f){f.contentWindow.postMessage({__mosaic:a,v:v},'*')});return}else if(a=='play')e.play();else if(a=='pause')e.pause();else if(a=='next')e.currentTime=Math.min(e.duration||1e9,e.currentTime+10);else if(a=='prev')e.currentTime=Math.max(0,e.currentTime-10);" +
            "setTimeout(upd,300)};upd()})()"
    }
}
