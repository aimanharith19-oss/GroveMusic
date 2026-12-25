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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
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

    // One helper asks; the page never waits long for it. "Unstable": when Bastion is closed or updated, Android doesn't close Mosaic with it.
    private val asker = java.util.concurrent.ThreadPoolExecutor(0, 3, 20, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { r -> Thread(r, "bastion") }
    @Volatile private var client: android.content.ContentProviderClient? = null
    private val known = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Boolean>?) = size > 600 })
    /** set after the page broke: this time without Bastion */
    @Volatile var off = false

    private fun ask(c: Context, method: String, arg: String?, extras: Bundle?, wait: Long): Bundle? {
        if (off || System.currentTimeMillis() < retryAt) return null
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

/** YouTube Music's own website in a tab, on the web engine that is already part of Android. One view, so it goes on playing on other pages. */
object YtWeb {
    private const val HOME = "https://music.youtube.com/"
    private val ours = listOf("youtube.com", "google.com", "youtu.be", "gstatic.com", "googleusercontent.com", "google.com.my")
    private var view: WebView? = null
    private var host: MutableContextWrapper? = null
    val made = mutableIntStateOf(0)
    val progress = mutableIntStateOf(0)
    val failed = mutableStateOf(false)
    /** why the page couldn't be shown, in words for the screen */
    val why = mutableStateOf("")
    private val crashes = ArrayList<Long>()
    /** the page started but nothing came: once more without Bastion, then say so */
    private val stuck: Runnable = Runnable {
        val v = view ?: return@Runnable
        v.evaluateJavascript("(document.body?document.body.innerText.length:0)") { r ->
            if (v !== view || failed.value || (r?.toIntOrNull() ?: 0) > 40) return@evaluateJavascript
            if (!AdGuard.off) { Log.w("Mosaic", "YouTube Music stayed empty, loading it without Bastion"); AdGuard.off = true; v.loadUrl(HOME) }
            else { why.value = "The page stayed empty"; failed.value = true }
        }
    }
    val canBack = mutableStateOf(false)
    /** the YouTube tab was opened once: from then on the page stays in Mosaic's window */
    val wanted = mutableStateOf(false)
    /** where the YouTube tab is on screen, null while another page is shown */
    val slot = mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    @Volatile private var page: String? = null

    private const val CSS = "html,body,ytmusic-app,#nav-bar-background,ytmusic-player-bar,#player-bar-background{background-color:#000!important}" +
        "*{font-family:Roboto,sans-serif!important}" +
        "#progress-bar #primaryProgress,#sliderBar #primaryProgress,.slider-knob-inner{background:#fff!important;border-color:#fff!important}"

    private fun style(v: WebView, id: String, css: String) = v.evaluateJavascript("(function(){var s=document.getElementById('$id');if(!s){s=document.createElement('style');s.id='$id';" +
        "var r=document.head||document.documentElement;if(!r)return;r.appendChild(s)}s.textContent=${org.json.JSONObject.quote(css)}})()", null)

    /** Mosaic's black, and Bastion's scripts against ads (its long list of things to hide has nothing for this site, so it's left out) */
    private fun dress(v: WebView) {
        v.evaluateJavascript(WHO, null)
        style(v, "mosaic-look", CSS)
        val h = page ?: return; val c = v.context.applicationContext
        Thread {
            val b = AdGuard.page(c, h) ?: return@Thread
            v.post { if (v === view && page == h && !AdGuard.off) { b.getString("js")?.let { v.evaluateJavascript(it, null) }; } }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun get(ctx: Context): WebView {
        view?.let { host?.baseContext = ctx; (it.parent as? ViewGroup)?.removeView(it); it.layoutParams = ViewGroup.LayoutParams(-1, -1); return it }
        val w = MutableContextWrapper(ctx); host = w
        return WebView(w).apply {
            view = this
            // full size from the start: without this the page is sometimes laid out with no height and stays blank
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(android.graphics.Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false // Mosaic's own play and next buttons aren't taps on the page
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) // it keeps running while music plays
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
                override fun onPageStarted(v: WebView, url: String?, i: Bitmap?) { failed.value = false; main.removeCallbacks(stuck); main.postDelayed(stuck, 20_000); page = Uri.parse(url.orEmpty()).host; dress(v) }
                override fun onPageFinished(v: WebView, url: String?) { dress(v); watch(); main.postDelayed({ readDial() }, 5000); main.postDelayed({ readDial() }, 15_000); CookieManager.getInstance().flush() }
                override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) { canBack.value = v.canGoBack() }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) { Log.w("Mosaic", "YouTube Music: ${e.description}"); main.removeCallbacks(stuck); why.value = e.description.toString(); failed.value = true } }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    // the web page itself crashed, or Android closed it for memory: start it again instead of closing the app
                    val now = System.currentTimeMillis(); crashes.removeAll { now - it > 120_000 }; crashes += now
                    Log.w("Mosaic", "YouTube Music page was closed (crashed: ${d.didCrash()}, ${crashes.size} in 2 minutes)")
                    main.removeCallbacks(look); main.removeCallbacks(stuck); YtNow.clear(v.context.applicationContext)
                    (v.parent as? ViewGroup)?.removeView(v); v.destroy(); view = null
                    if (crashes.size == 2) AdGuard.off = true // maybe a rule breaks it: next try without Bastion
                    if (crashes.size >= 3) { why.value = if (d.didCrash()) "Android's web engine crashed. Updating Android System WebView in the Play Store may help" else "The phone is low on memory"; failed.value = true }
                    made.intValue++; return true }
            }
            loadUrl(first ?: HOME); first = null
        }
    }

    // ── what the page is playing, and its buttons, for Mosaic's own player ──
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** notes who paused the song: the website (it calls pause) or the web engine by itself, as it does with videos when an app is left. Changes nothing else. */
    private const val WHO = "(function(){if(window.__mosaicWho)return;window.__mosaicWho=1;var P=HTMLMediaElement.prototype,f=P.pause,at=0;P.pause=function(){at=Date.now();return f.apply(this,arguments)};" +
        "document.addEventListener('pause',function(){window.__mosaicBy=Date.now()-at<1000?'site':'engine'},true)})()"
    private const val READ = "(function(){var v=document.querySelector('video');if(!v||!v.duration)return null;var b=document.querySelector('ytmusic-player-bar');" +
        "var p=document.getElementById('movie_player'),d={};try{d=p.getVideoData()||{}}catch(e){}" +
        "var q=function(s){var e=b&&b.querySelector(s);return e?e.textContent.trim():''};var i=b&&(b.querySelector('img.image')||b.querySelector('img'));" +
        "return {t:q('.title')||d.title||'',a:q('.byline')||d.author||'',i:(i&&i.src)||'',v:d.video_id||'',on:!v.paused&&!v.ended,p:v.currentTime,d:isFinite(v.duration)?v.duration:0," +
        "w:window.__mosaicBy||'',b:q('.byline'),r:(b&&b.getAttribute('repeat-mode'))||'',l:(function(){var e=b&&b.querySelector('ytmusic-like-button-renderer');return (e&&e.getAttribute('like-status'))||''})()}})()"
    private val look: Runnable = Runnable {
        val v = view ?: return@Runnable
        soon(5000) // looks again even if the page doesn't answer this time
        v.evaluateJavascript(READ) { r ->
            if (v !== view) return@evaluateJavascript
            // a song chosen on Home is still loading: what the old page says doesn't count
            val want = opening
            if (want != null) {
                val here = r != null && r.contains("\"v\":\"$want\"")
                if (!here && android.os.SystemClock.elapsedRealtime() < openBy) { soon(700); return@evaluateJavascript }
                opening = null
                if (!here && !YtNow.playing.value) toast(v.context.applicationContext, "YouTube didn't start the song. Open the YouTube tab: it may want you to sign in", true)
                if (here && !r!!.contains("\"on\":true")) play()
            }
            if (r != null && r != "null") try {
                val o = org.json.JSONObject(r)
                val pic = o.optString("i").takeIf { it.startsWith("https") }?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544") ?: o.optString("v").takeIf { it.isNotEmpty() }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
                YtNow.extra(o.optString("b"), o.optString("l"), o.optString("r"))
                if (o.optString("t").isNotEmpty()) YtNow.set(v.context.applicationContext, o.optString("t"), o.optString("a").split("•").first().trim(), pic, o.optBoolean("on"),
                    (o.optDouble("p", 0.0) * 1000).toLong(), (o.optDouble("d", 0.0) * 1000).toLong())
            } catch (e: org.json.JSONException) { Log.w("Mosaic", "couldn't read what YouTube plays", e) }
            // nothing plays and Mosaic isn't on screen: no more looking (saves battery)
            val away = VideoNow.under.get() == 0
            if (YtNow.playing.value) { stay = true; quiet = 0L }
            else if (away && stay && YtNow.active.value && !YtNow.held.value) {
                val site = r?.contains("\"w\":\"site\"") == true
                val am = v.context.getSystemService(android.media.AudioManager::class.java)
                val now = android.os.SystemClock.elapsedRealtime(); if (quiet == 0L) quiet = now
                // the web engine pauses videos when the app is left, or when the next one starts: go on, once for each song.
                // Not when the website itself stopped it, in a call, or later on in a song (another app plays, headphones pulled out)
                val moment = quiet - leftAt < 3000 || YtNow.pos.longValue < 6000
                if (!site && moment && wentOn != YtNow.title.value && am.mode == android.media.AudioManager.MODE_NORMAL) {
                    wentOn = YtNow.title.value; Log.i("Mosaic", "the web engine paused YouTube in the background, going on"); play(); return@evaluateJavascript
                }
                if (now - quiet < 5000) { soon(400); return@evaluateJavascript } // between two songs it's quiet for a moment too
                Log.i("Mosaic", "YouTube Music stopped in the background, by the website: $site, ${quiet - leftAt} ms after leaving, at ${YtNow.pos.longValue} ms, sound mode ${am.mode}"); YtNow.bySite.value = site; YtNow.held.value = true; YtService.update(v.context.applicationContext) }
            if (YtNow.playing.value || !away) soon(if (YtNow.playing.value) 1000 else 1500) else main.removeCallbacks(look)
        }
    }
    private fun soon(ms: Long) { main.removeCallbacks(look); main.postDelayed(look, ms) }
    /** it should be playing: nobody pressed pause */
    private var stay = false
    /** the song that already went on by itself in the background */
    private var wentOn: String? = null
    /** Mosaic was left: look right away, so the music is hardly interrupted */
    private var leftAt = 0L
    private var quiet = 0L
    fun left() { wentOn = null; leftAt = android.os.SystemClock.elapsedRealtime(); quiet = 0L; if (view != null && YtNow.playing.value) soon(250) }
    fun watch() { if (view != null) soon(300) }
    /** back in Mosaic: a song that was paused because you left goes on */
    fun shown() { if (view == null) return; if (YtNow.held.value) { YtNow.held.value = false; play() } else watch() }
    private fun js(s: String) { view?.evaluateJavascript(s, null); soon(250) }
    fun play() { stay = true; YtNow.held.value = false; js("(function(){var v=document.querySelector('video');if(v)v.play()})()") }
    fun pause() { stay = false; if (view != null) js("(function(){var v=document.querySelector('video');if(v)v.pause()})()") }
    fun toggle() = if (YtNow.playing.value) pause() else play()
    fun next() = js("(function(){var b=document.querySelector('ytmusic-player-bar .next-button');if(b)b.click()})()")
    fun previous() = js("(function(){var b=document.querySelector('ytmusic-player-bar .previous-button');if(b)b.click()})()")
    private fun bar(sel: String) = js("(function(){var b=document.querySelector('ytmusic-player-bar');b=b&&b.querySelector('$sel');if(b)(b.querySelector('button')||b).click()})()")
    fun shuffle() = bar(".shuffle")
    fun repeat() = bar(".repeat")
    /** thumbs up or down, as the website's own buttons do (it asks you to sign in when you aren't) */
    fun like(up: Boolean) = bar(if (up) "ytmusic-like-button-renderer .like" else "ytmusic-like-button-renderer .dislike")
    // the website's own "up next" list: rows can be wrapped, and carry their video in .data
    private const val ROWS = "var rows=[],seen=[];document.querySelectorAll('ytmusic-player-queue #contents>*,ytmusic-player-queue #automix-contents>*').forEach(function(e){" +
        "var i=e.matches('ytmusic-player-queue-item')?e:(e.querySelector('#primary-renderer ytmusic-player-queue-item')||e.querySelector('ytmusic-player-queue-item'));if(i&&seen.indexOf(i)<0){seen.push(i);rows.push(i)}});" +
        "var tx=function(i,s){var e=i.querySelector(s);return e?e.textContent.trim():''};"
    /** reads what the website plays next into [YtNow.queue] */
    fun readQueue() {
        val v = view ?: return
        v.evaluateJavascript("(function(){$ROWS return rows.slice(0,200).map(function(i){var d=i.data||{};return {t:tx(i,'.song-title'),a:tx(i,'.byline'),v:d.videoId||''," +
            "n:i.hasAttribute('selected')||['playing','paused','loading'].indexOf(i.getAttribute('play-button-state'))>=0}})})()") { r ->
            if (v !== view || r == null || r == "null") return@evaluateJavascript
            try {
                val a = org.json.JSONArray(r)
                val l = (0 until a.length()).map { a.getJSONObject(it) }.map { o -> YtNext(o.optString("t"), o.optString("a").split("•").first().trim(),
                    o.optString("v").takeIf { it.isNotEmpty() }?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }, o.optBoolean("n")) }.filter { it.title.isNotEmpty() }
                if (l != YtNow.queue.value) YtNow.queue.value = l
            } catch (e: org.json.JSONException) { Log.w("Mosaic", "couldn't read YouTube's next songs", e) }
        }
    }
    /** the website's own speed dial (or "listen again" / "quick picks" when it has none), kept for Mosaic's Home */
    fun readDial() {
        val v = view ?: return
        v.evaluateJavascript("""(function(){
            var all=[].slice.call(document.querySelectorAll('ytmusic-section-list-renderer>#contents>*')),name=function(s){var h=s.data&&s.data.header,k=h&&Object.keys(h)[0],t=k&&h[k]&&h[k].title,e;if(t)return (t.runs||[]).map(function(x){return x.text}).join('')||t.simpleText||'';e=s.querySelector('.title');return e?e.textContent.trim():''};
            var best=null;[/speed dial|dail (pantas|laju)|panggilan (pantas|laju)/i,/listen again|dengar (lagi|semula)/i,/quick picks|pilihan (pantas|cepat|segera)/i].some(function(w){best=all.filter(function(s){return w.test(name(s))})[0];return !!best});
            if(!best)return null;
            var find=function(o,k,d){if(!o||typeof o!='object'||d>12)return null;if(o[k])return o[k];for(var x in o){var y=find(o[x],k,d+1);if(y)return y}return null};
            var out=[],had={};best.querySelectorAll('ytmusic-two-row-item-renderer,ytmusic-responsive-list-item-renderer,ytmusic-multi-row-list-item-renderer,ytmusic-speed-dial-item-renderer').forEach(function(e){
                var d=e.data||{},n=d.navigationEndpoint||{},w=n.watchEndpoint,b=n.browseEndpoint,t=e.querySelector('.title'),u=e.querySelector('.subtitle,.secondary-flex-columns'),g=e.querySelector('img');
                if(!w&&!b)w=(d.playlistItemData&&d.playlistItemData.videoId)?{videoId:d.playlistItemData.videoId}:find(d.overlay,'watchEndpoint',0);
                var to=w&&w.videoId?'watch?v='+w.videoId+(w.playlistId?'&list='+w.playlistId:''):b&&b.browseId?'browse/'+b.browseId:null;
                if(!to){var a=e.querySelector('a[href*="watch?v="],a[href*="playlist?list="]');if(a)to=(a.getAttribute('href')||'').replace(/^(https:..music.youtube.com)?.?\/?/,'')}
                var p=find(d,'thumbnails',0),i=p&&p.length?p[p.length-1].url:(g&&g.src)||'';
                if(!to||had[to]||!t)return;had[to]=1;out.push({t:t.textContent.trim(),a:u?u.textContent.trim().replace(/\s+/g,' '):'',i:i,to:to})});
            return out.slice(0,27)})()""") { r ->
            if (v !== view || r == null || r == "null" || r == "[]") return@evaluateJavascript
            YtDial.save(v.context.applicationContext, r)
        }
    }
    private var opening: String? = null
    private var openBy = 0L
    /** plays (or shows) something picked outside the website */
    fun open(c: Context, d: YtDial) {
        wanted.value = true; opening = if (d.plays) d.to.substringAfter("v=").substringBefore('&') else null; openBy = android.os.SystemClock.elapsedRealtime() + 25_000
        if (d.plays) { YtNow.queue.value = emptyList(); YtNow.title.value = d.title; YtNow.artist.value = d.artist; YtNow.art.value = d.art; YtNow.pos.longValue = 0; YtNow.dur.longValue = 0; YtNow.playing.value = false; YtNow.active.value = true
            PlaybackService.pauseMusic(); VideoNow.send(c, VideoActivity.ACT_PAUSE) }
        failed.value = false
        val v = view; if (v == null) first = HOME + d.to else v.loadUrl(HOME + d.to)
    }
    /** the page to begin with when the website isn't open yet */
    private var first: String? = null
    fun playFrom(i: Int, t: String) { val name = org.json.JSONObject.quote(t)
        js("(function(){$ROWS rows=rows.filter(function(i){return tx(i,'.song-title')});var i=rows[$i];if(!i||tx(i,'.song-title')!=$name)i=rows.filter(function(r){return tx(r,'.song-title')==$name})[0];if(i)(i.querySelector('ytmusic-play-button-renderer')||i).click()})()") }
    fun seek(ms: Long) { YtNow.pos.longValue = ms; js("(function(){var v=document.querySelector('video');if(v)v.currentTime=${ms / 1000.0}})()") }
    /** stop playing and put the controls away; the page itself stays */
    fun stop() { pause(); view?.let { YtNow.clear(it.context.applicationContext) } }
    /** the phone's own music or a video starts */
    fun yield(c: Context) { if (view != null && (YtNow.playing.value || YtNow.active.value)) { pause(); YtNow.clear(c.applicationContext) } }
    /** Mosaic's main screen goes away, the page goes on without it */
    fun letGo(c: Context) { host?.baseContext = c.applicationContext }

    fun alive() = view != null
    fun back() { view?.goBack() }
    fun reload() { failed.value = false; crashes.clear(); val v = view; if (v == null) made.intValue++ else v.loadUrl(HOME) }
    /** closes the page and its sound */
    fun close() { main.removeCallbacks(look); view?.let { YtNow.clear(it.context.applicationContext); (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; view = null; canBack.value = false }
}

/** one tile of YouTube Music's speed dial; [to] is its address on the website */
data class YtDial(val title: String, val artist: String, val art: String?, val to: String) {
    val plays get() = to.startsWith("watch")
    companion object {
        val list = mutableStateOf<List<YtDial>?>(null)
        private fun sp(c: Context) = c.getSharedPreferences("grove", Context.MODE_PRIVATE)
        private fun parse(s: String) = try { val a = org.json.JSONArray(s); (0 until a.length()).map { a.getJSONObject(it) }.map { YtDial(it.optString("t"), it.optString("a").substringAfter("Song • ").substringBefore(" • "),
            it.optString("i").takeIf { u -> u.startsWith("https") }?.replace(Regex("=w\\d+-h\\d+"), "=w400-h400"), it.optString("to")) } }
            catch (e: org.json.JSONException) { Log.w("Mosaic", "couldn't read YouTube's speed dial", e); emptyList() }
        fun load(c: Context): List<YtDial> = list.value ?: parse(sp(c).getString("yt_dial", "[]") ?: "[]").also { list.value = it }
        fun save(c: Context, s: String) { val l = parse(s); if (l.isEmpty() || l == list.value) return; list.value = l; sp(c).edit().putString("yt_dial", s).apply() }
        fun clear(c: Context) { list.value = emptyList(); sp(c).edit().remove("yt_dial").apply() }
    }
}

/** The YouTube tab: only its place on the page. The website itself lies over it ([YtHost]) and is never taken out of the window. */
@Composable
fun YoutubeTab() {
    BackHandler(YtWeb.canBack.value) { YtWeb.back() }
    LaunchedEffect(Unit) { YtWeb.wanted.value = true }
    DisposableEffect(Unit) { onDispose { YtWeb.slot.value = null; YtWeb.readDial() } }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        val p = YtWeb.progress.intValue
        Box(Modifier.fillMaxWidth().height(2.dp)) { if (p in 1..99) Box(Modifier.fillMaxWidth(p / 100f).height(2.dp).background(BW.fg)) }
        Box(Modifier.fillMaxSize().onGloballyPositioned { YtWeb.slot.value = it.boundsInRoot() }) {
            if (YtWeb.failed.value) Column(Modifier.fillMaxSize().background(BW.bg).padding(horizontal = Edge), Arrangement.Center, Alignment.CenterHorizontally) {
                T("Couldn't open YouTube Music", size = 17, bold = true); Sub(YtWeb.why.value.ifBlank { "Check your internet connection" }, Modifier.padding(top = 4.dp, bottom = 16.dp), max = 4)
                Btn("Try again", icon = Icons.Rounded.Refresh) { AdGuard.off = false; YtWeb.reload() }
                if (!AdGuard.off) Btn("Open without Bastion", Modifier.padding(top = 10.dp), main = false) { AdGuard.off = true; YtWeb.reload() }
            }
        }
    }
}

/**
 * The website, part of Mosaic's window all the time: over the YouTube tab while that is open ([here]), beside the screen otherwise.
 * Taking it out of the window on every tab change made the web engine treat it as closed: the song stopped and the page hung.
 */
@Composable
fun YtHost(here: Boolean) {
    if (!YtWeb.wanted.value) return
    val ctx = LocalContext.current
    val slot = YtWeb.slot.value
    var size by remember { mutableStateOf(IntSize.Zero) }
    if (slot != null && slot.width >= 1f && slot.height >= 1f) IntSize(slot.width.toInt(), slot.height.toInt()).let { if (size != it) size = it }
    // started from Home: the tab wasn't on screen yet, so the page gets the usual size of it
    if (size == IntSize.Zero) { val m = ctx.resources.displayMetrics; size = IntSize(m.widthPixels, m.heightPixels * 2 / 3) }
    if (YtWeb.failed.value && !YtWeb.alive()) return
    val show = here && slot != null && !YtWeb.failed.value
    key(YtWeb.made.intValue) {
        AndroidView({ YtWeb.get(ctx) }, Modifier.layout { m, _ ->
            val p = m.measure(Constraints.fixed(size.width, size.height))
            layout(p.width, p.height) { if (show) p.place(slot!!.left.toInt(), slot.top.toInt()) else p.place(20_000, 0) }
        }.clipToBounds())
    }
}
