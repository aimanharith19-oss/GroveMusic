package com.grove.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import java.util.Locale
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/** Reads books aloud. One thread makes the sound a little ahead, another plays it; it goes on with the screen off. */
object ReadAloud {
    /** [text] gives a page's words; [onPage]: the reading got to a page; [open] opens the book in the reader */
    class Book(val id: String, val title: String, val pages: Int, val text: (Int) -> String, val onPage: (Int) -> Unit, val open: Intent)

    val book = mutableStateOf<Book?>(null)
    val playing = mutableStateOf(false)
    val page = mutableIntStateOf(0)
    /** what it's busy with, when nothing is heard yet; or what went wrong */
    val note = mutableStateOf<String?>(null)
    /** the book is English and the natural voice isn't on the phone yet */
    val needVoice = mutableStateOf(false)
    val narrator = mutableStateOf(VoicePack.narrators[0])
    val pace = mutableFloatStateOf(1f)
    val voices = mutableStateOf(false)
    /** minutes until it stops by itself; 0: never */
    val sleep = mutableIntStateOf(0)
    val natural = mutableStateOf(true)
    /** the phone needs longer to make the sound than to play it */
    val tooSlow = mutableStateOf(false)

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var script: ReadScript? = null
    private var lang: Locale = Locale.UK
    /** the piece being heard */
    @Volatile private var heard = 0
    /** goes up with every new start; work for an older one is thrown away */
    @Volatile private var run = 0
    @Volatile private var paused = false
    private class Ready(val run: Int, val i: Int, val p: Piece, val s: Sound)
    private val queue = LinkedBlockingDeque<Ready>()
    @Volatile private var ended = false
    private var focus: AudioFocusRequest? = null
    private var resumeLater = false
    private var wake: PowerManager.WakeLock? = null
    private fun sp(c: Context) = c.getSharedPreferences("grove", Context.MODE_PRIVATE)

    fun start(c: Context, b: Book, from: Int) {
        app = c.applicationContext; stop(); Thread { VoicePack.tidy(app) }.start()
        sp(app).let { s -> narrator.value = VoicePack.narrators.firstOrNull { it.id == s.getString("read_voice", null) } ?: VoicePack.narrators[0]; pace.floatValue = s.getFloat("read_pace", 1f); voices.value = s.getBoolean("read_cast", false) }
        book.value = b; page.intValue = from; note.value = "Opening the book"; needVoice.value = false; val r = ++run
        Thread({
            // enough words from here on to know the language, and that there are words at all
            val taste = StringBuilder(); var p = from
            try { while (p < b.pages && p < from + 12 && taste.length < 1500) taste.append(b.text(p++)).append(' ') } catch (e: Exception) { Log.w("Mosaic", "a book's words", e) }
            val l = if (taste.count { it.isLetter() } < 20) null else language(taste.toString())
            ui.post {
                if (r != run) return@post
                if (l == null) { note.value = "There are no words to read on these pages, only pictures"; return@post }
                lang = l; natural.value = l.language == "en"
                if (natural.value && !VoicePack.check(app)) { note.value = null; needVoice.value = true } else begin(from)
            }
        }, "read language").start()
    }

    /** the voice arrived */
    fun ready() { if (needVoice.value) { needVoice.value = false; begin(page.intValue) } }

    private fun begin(from: Int) { val b = book.value ?: return; script = ReadScript(b.pages, from, voices.value && natural.value, b.text); heard = 0; go(0) }

    fun readFrom(p: Int) { if (book.value != null && !needVoice.value) { page.intValue = p; begin(p) } }

    private fun go(i: Int) {
        val r = ++run; val s = script ?: return; queue.clear(); ended = false; paused = false; heard = i; playing.value = true; note.value = "Getting ready to read"
        if (!takeFocus()) { playing.value = false; note.value = "Another app is using the sound"; return }
        PlaybackService.pauseMusic(); Webs.yield(app); VideoNow.send(app, VideoActivity.ACT_PAUSE)
        awake(true); ReadService.update(app)
        Thread({ make(r, s, i) }, "read maker").apply { priority = Thread.MAX_PRIORITY }.start()
        Thread({ play(r) }, "read player").start()
    }

    // ── making ──
    private val makeLock = Any()
    private var voice: Voice? = null
    private var voiceFor: String? = null
    private fun make(r: Int, s: ReadScript, from: Int) = synchronized(makeLock) {
        if (r != run) return@synchronized
        try {
            val want = if (natural.value) narrator.value.id else lang.toLanguageTag()
            if (voiceFor != want) { voice?.close(); voice = null; voice = if (natural.value) HumanVoice(app, narrator.value) else PhoneVoice(app, lang); voiceFor = want }
            val v = voice ?: return@synchronized
            var i = from; var took = 0L; var made = 0L; var told = false
            while (r == run) {
                if (queue.sumOf { it.s.samples.size.toDouble() / it.s.rate } > 45) { Thread.sleep(200); continue } // far enough ahead
                val p = s.at(i); if (p == null) { ended = true; break }
                val t = SystemClock.elapsedRealtime(); val a = v.make(p)
                took += SystemClock.elapsedRealtime() - t; made += a.samples.size * 1000L / a.rate; slow = if (made > 0) took.toFloat() / made else 0f
                if (!told && made > 6000) { told = true; Log.i("Mosaic", "reading voice: ${"%.2f".format(Locale.ROOT, slow)} s of work for a second of sound") }
                if (made > 15_000) ui.post { tooSlow.value = slow * pace.floatValue > 1f }
                if (r == run) queue.put(Ready(r, i, p, tidy(a))); i++
            }
        } catch (e: Throwable) { // also a missing part of the engine
            Log.w("Mosaic", "reading aloud", e); ui.post { if (r == run) fail(e.message ?: "The voice stopped working") }
        }
    }
    /** seconds of work for one second of sound */
    @Volatile private var slow = 0f

    /** quiet at both ends cut off, and every sentence about equally loud */
    private fun tidy(s: Sound): Sound {
        val a = s.samples; val edge = s.rate / 25; val top = a.maxOfOrNull { kotlin.math.abs(it) } ?: 0f; if (top < 0.004f) return s
        val low = top * 0.03f; val b = a.indexOfFirst { kotlin.math.abs(it) > low }; val e = a.indexOfLast { kotlin.math.abs(it) > low }
        val from = (b - edge).coerceAtLeast(0); val to = (e + edge * 2).coerceAtMost(a.size)
        var sum = 0.0; var n = 0; for (k in b..e) { val x = kotlin.math.abs(a[k]); if (x > low) { sum += x * x; n++ } }
        val g = (0.13f / kotlin.math.sqrt(sum / n.coerceAtLeast(1)).toFloat()).coerceIn(0.5f, 5f)
        return Sound(FloatArray(to - from) { k -> val x = a[from + k] * g; if (x > 0.75f) 0.75f + (x - 0.75f) * 0.25f else if (x < -0.75f) -0.75f + (x + 0.75f) * 0.25f else x }.also { o -> for (k in o.indices) o[k] = o[k].coerceIn(-1f, 1f) }, s.rate)
    }

    // ── playing ──
    private fun play(r: Int) {
        var t: AudioTrack? = null; var rate = 0
        try {
            // a slow phone gets more of a head start, so it doesn't stop between sentences
            val lead = SystemClock.elapsedRealtime()
            while (r == run && !ended) { val have = queue.sumOf { it.s.samples.size.toDouble() / it.s.rate }; if (have > (if (slow * pace.floatValue > 0.85f) 20 else if (slow * pace.floatValue > 0.6f) 8 else 2) || have > 0 && SystemClock.elapsedRealtime() - lead > 30_000) break; Thread.sleep(50) }
            while (r == run) {
                val x = queue.poll(300, TimeUnit.MILLISECONDS) ?: if (ended && queue.isEmpty()) break else continue
                if (x.run != r) continue
                if (t == null || x.s.rate != rate) { t?.release(); rate = x.s.rate; t = track(rate); live = t; speed(); t.play() }
                heard = x.i; ui.post { if (r == run) { note.value = null; if (page.intValue != x.p.page) { page.intValue = x.p.page; book.value?.onPage?.invoke(x.p.page); ReadService.update(app) } } }
                if (!write(t, x.s.samples, r) || !write(t, FloatArray(x.p.pause * rate / 1000), r)) break
            }
            if (r == run && ended) { t?.stop(); Thread.sleep(700); ui.post { if (r == run) { stop(); toast(app, "End of the book") } } }
        } catch (e: Exception) { Log.w("Mosaic", "playing the reading voice", e); ui.post { if (r == run) fail("The sound couldn't be played") } }
        finally { if (live === t) live = null; t?.let { try { it.pause(); it.flush() } catch (e: IllegalStateException) { Log.i("Mosaic", "sound already closed: $e") }; it.release() } }
    }
    @Volatile private var live: AudioTrack? = null
    /** faster or slower without a higher or lower voice */
    private fun speed() { try { live?.let { it.playbackParams = android.media.PlaybackParams().setSpeed(pace.floatValue).setPitch(1f) } } catch (e: Exception) { Log.w("Mosaic", "changing the reading speed", e) } }
    private fun track(rate: Int) = AudioTrack.Builder().setAudioAttributes(SOUND).setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), rate * 4 / 3)).build()
    private fun write(t: AudioTrack, a: FloatArray, r: Int): Boolean {
        var i = 0
        while (i < a.size) {
            if (r != run) return false
            if (paused) { t.pause(); while (paused && r == run) Thread.sleep(40); if (r != run) return false; t.play() }
            val n = t.write(a, i, minOf(2400, a.size - i), AudioTrack.WRITE_BLOCKING); if (n < 0) throw java.io.IOException("sound error $n"); i += n
        }
        return true
    }

    // ── controls ──
    fun toggle() = if (playing.value) pause() else resume()
    fun pause() { paused = true; playing.value = false; resumeLater = false; awake(false); if (book.value != null) ReadService.update(app) }
    fun resume() {
        if (book.value == null || needVoice.value || script == null) return
        if (note.value != null && !paused) { go(heard); return } // after a problem
        if (!takeFocus()) return
        PlaybackService.pauseMusic(); Webs.yield(app); paused = false; playing.value = true; awake(true); ReadService.update(app)
    }
    fun next() { val s = script ?: return; Thread { if (s.at(heard + 1) != null) ui.post { go(heard + 1) } }.start() }
    /** back to the start of the sentence, or the one before */
    fun previous() { if (script != null) go((heard - 1).coerceAtLeast(0)) }
    fun setNarrator(n: Narrator) { narrator.value = n; sp(app).edit().putString("read_voice", n.id).apply(); if (script != null) go(heard) }
    fun setPace(p: Float) { pace.floatValue = p; sp(app).edit().putFloat("read_pace", p).apply(); speed() }
    fun setVoices(on: Boolean) { voices.value = on; sp(app).edit().putBoolean("read_cast", on).apply(); if (script != null) begin(page.intValue) }
    private val bedtime = Runnable { sleep.intValue = 0; pause() }
    fun setSleep(min: Int) { sleep.intValue = min; ui.removeCallbacks(bedtime); if (min > 0) ui.postDelayed(bedtime, min * 60_000L) }

    private fun fail(why: String) { run++; queue.clear(); playing.value = false; paused = false; note.value = why; awake(false); ReadService.stop() }
    fun stop() {
        run++; queue.clear(); script = null; book.value = null; playing.value = false; paused = false; note.value = null; needVoice.value = false; sleep.intValue = 0; ui.removeCallbacks(bedtime)
        if (!::app.isInitialized) return
        awake(false); focus?.let { app.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }; focus = null; ReadService.stop()
        // the voice takes a lot of memory: given back when nothing new starts
        val r = run; Thread({ Thread.sleep(3000); synchronized(makeLock) { if (r == run) { voice?.close(); voice = null; voiceFor = null } } }, "read end").start()
    }

    private val SOUND = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private fun takeFocus(): Boolean {
        if (focus != null) return true
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(SOUND).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener({ ch ->
            when (ch) {
                AudioManager.AUDIOFOCUS_LOSS -> { pause(); focus = null }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (playing.value) { pause(); resumeLater = true }
                AudioManager.AUDIOFOCUS_GAIN -> if (resumeLater) resume()
            } }, ui).build()
        return (app.getSystemService(AudioManager::class.java).requestAudioFocus(f) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED).also { if (it) focus = f }
    }
    private fun awake(on: Boolean) {
        val w = wake ?: app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mosaic:read").apply { setReferenceCounted(false) }.also { wake = it }
        if (on) w.acquire(6 * 3600_000L) else if (w.isHeld) w.release()
    }

    // ── language ──
    private val EN = setOf("the", "and", "of", "to", "was", "he", "she", "in", "that", "it", "his", "her", "you", "is", "with", "for", "had", "not")
    private val MS = setOf("yang", "dan", "di", "itu", "dengan", "tidak", "ini", "untuk", "dia", "aku", "saya", "kepada", "dalam", "akan", "pada", "mereka")
    private fun language(t: String): Locale {
        val w = t.lowercase().split(Regex("[^\\p{L}']+")).filter { it.isNotEmpty() }; if (w.isEmpty()) return Locale.UK
        if (w.count { it in MS } > w.size * 0.1) return Locale.forLanguageTag("ms-MY")
        if (w.count { it in EN } > w.size * 0.1) return Locale.UK
        return try {
            val k = app.getSystemService(android.view.textclassifier.TextClassificationManager::class.java).textClassifier
            val l = k.detectLanguage(android.view.textclassifier.TextLanguage.Request.Builder(t.take(600)).build())
            if (l.localeHypothesisCount == 0) Locale.UK else l.getLocale(0).toLocale().let { if (it.language == "en") Locale.UK else it }
        } catch (e: Exception) { Log.w("Mosaic", "a book's language", e); Locale.UK }
    }
    fun languageName(): String = lang.getDisplayLanguage(Locale.ENGLISH)
}

/** Goes on reading while you use other apps or the screen is off, with the phone's usual media controls. */
class ReadService : Service() {
    private lateinit var session: MediaSession
    private var seen = false
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { if (ReadAloud.playing.value) ReadAloud.pause() } }
    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate(); live = this
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED)
        session = MediaSession(this, "Mosaic reading").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = ReadAloud.resume()
                override fun onPause() = ReadAloud.pause()
                override fun onStop() = ReadAloud.pause()
                override fun onSkipToNext() = ReadAloud.next()
                override fun onSkipToPrevious() = ReadAloud.previous()
            })
            isActive = true
        }
    }
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) { PLAY -> ReadAloud.resume(); PAUSE -> ReadAloud.pause(); NEXT -> ReadAloud.next(); PREV -> ReadAloud.previous(); CLOSE -> ReadAloud.stop() }
        show(); seen = true
        if (ReadAloud.book.value == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        return START_NOT_STICKY
    }
    private fun show() {
        val b = ReadAloud.book.value; val on = ReadAloud.playing.value
        val line = if (b == null) "" else "Page ${ReadAloud.page.intValue + 1} of ${b.pages}"
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, b?.title.orEmpty()).putString(MediaMetadata.METADATA_KEY_ARTIST, line).build())
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (on) 1f else 0f).build())
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "Reading aloud", NotificationManager.IMPORTANCE_LOW))
        fun act(icon: Int, name: String, a: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), name, PendingIntent.getService(this, a.hashCode(), Intent(this, ReadService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_n_play).setContentTitle(b?.title ?: "Reading aloud").setContentText(line).setOngoing(on)
            .apply { b?.let { setContentIntent(PendingIntent.getActivity(this@ReadService, 3, Intent(it.open).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) } }
            .addAction(act(R.drawable.ic_n_prev, "Previous", PREV)).addAction(if (on) act(R.drawable.ic_n_pause, "Pause", PAUSE) else act(R.drawable.ic_n_play, "Play", PLAY))
            .addAction(act(R.drawable.ic_n_next, "Next", NEXT)).addAction(act(R.drawable.ic_n_close, "Close", CLOSE))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
        try { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) } catch (e: Exception) { Log.w("Mosaic", "reading controls couldn't be shown", e) }
    }
    override fun onDestroy() { live = null; unregisterReceiver(unplugged); session.release(); super.onDestroy() }
    companion object {
        private const val CH = "read"; private const val ID = 7703
        const val PLAY = "grove.read.PLAY"; const val PAUSE = "grove.read.PAUSE"; const val NEXT = "grove.read.NEXT"; const val PREV = "grove.read.PREV"; const val CLOSE = "grove.read.CLOSE"
        fun update(c: Context) { try { c.startForegroundService(Intent(c, ReadService::class.java)) } catch (e: Exception) { Log.w("Mosaic", "reading can't go on in the background", e) } }
        private var live: ReadService? = null
        /** a start that is still on its way ends itself (stopping it from outside at that moment would crash the app) */
        fun stop() { live?.let { it.stopForeground(STOP_FOREGROUND_REMOVE); if (it.seen) it.stopSelf() } }
    }
}
