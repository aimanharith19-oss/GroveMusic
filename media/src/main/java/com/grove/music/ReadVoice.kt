package com.grove.music

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** sound of one piece, and its sample rate */
class Sound(val samples: FloatArray, val rate: Int)
interface Voice { fun make(p: Piece, pace: Float): Sound; fun close() }

/** a narrator; [he] and [she] speak for the others when characters have their own voice */
class Narrator(val id: String, val name: String, val sid: Int, val he: Int, val she: Int)

/** The natural voice: Kokoro, a speech model that runs on the phone itself. Downloaded once from its makers, nothing is sent anywhere. */
object VoicePack {
    val narrators = listOf(Narrator("emma", "Emma", 21, 26, 22), Narrator("isabella", "Isabella", 22, 26, 21), Narrator("alice", "Alice", 20, 24, 21), Narrator("lily", "Lily", 23, 24, 21),
        Narrator("george", "George", 26, 24, 21), Narrator("fable", "Fable", 25, 26, 21))
    const val SIZE = "145 MB"
    private const val MODEL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
    private const val ENGINE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.2/sherpa-onnx-1.13.2.aar"
    /** the two parts of the engine for this kind of phone: where they are in the file, and what they must be */
    private class Part(val name: String, val at: Long, val size: Int, val sha: String)
    private val parts = listOf(Part("libonnxruntime.so", 216575, 9448665, "4d2318b3849abb8862133d3068fc7e807ed8b2671cc6d83657fff2fcb9e1caad"),
        Part("libsherpa-onnx-jni.so", 11609675, 1884192, "fc072f201dc1923ee98b594eb61c796b538ef087f7f18d08dcfdf0565167a8bd"))

    /** 0..1 while it's being fetched; -1: not */
    val progress = mutableFloatStateOf(-1f)
    val problem = mutableStateOf<String?>(null)
    val ready = mutableStateOf(false)
    fun dir(c: Context) = File(c.filesDir, "voice1")
    fun check(c: Context): Boolean = File(dir(c), "ok").exists().also { ready.value = it }
    fun remove(c: Context) { dir(c).deleteRecursively(); ready.value = false }

    fun fetch(ctx: Context, done: () -> Unit) {
        if (progress.floatValue >= 0f) return
        val c = ctx.applicationContext; progress.floatValue = 0f; problem.value = null
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            val zip = File(c.cacheDir, "voice.part")
            try {
                if (c.filesDir.usableSpace < 450_000_000) throw IOException("Free up about 450 MB on the phone first")
                val to = File(c.filesDir, "voice1.new"); to.deleteRecursively(); to.mkdirs()
                parts.forEachIndexed { i, p -> engine(p, to); ui.post { progress.floatValue = 0.04f * (i + 1) } }
                download(zip) { f -> ui.post { progress.floatValue = 0.08f + 0.77f * f } }
                unpack(zip, to) { f -> ui.post { progress.floatValue = 0.85f + 0.14f * f } }
                File(to, "ok").writeText("1"); dir(c).deleteRecursively()
                if (!to.renameTo(dir(c))) throw IOException("Couldn't store the voice")
                zip.delete()
                ui.post { progress.floatValue = -1f; ready.value = true; done() }
            } catch (e: Exception) {
                Log.w("Mosaic", "fetching the reading voice", e)
                ui.post { progress.floatValue = -1f; problem.value = if (e is java.net.UnknownHostException || e is java.net.SocketException) "No internet connection. What was downloaded is kept" else e.message ?: "The download stopped" }
            }
        }, "voice download").start()
    }

    private fun open(u: String, range: String?): HttpURLConnection = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 20_000; readTimeout = 30_000; if (range != null) setRequestProperty("Range", range) }

    private fun engine(p: Part, to: File) {
        val con = open(ENGINE, "bytes=${p.at}-${p.at + p.size - 1}")
        try {
            if (con.responseCode != 206) throw IOException("The voice's website answered ${con.responseCode}")
            val out = java.util.zip.InflaterInputStream(con.inputStream, java.util.zip.Inflater(true)).use { it.readBytes() }
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(out).joinToString("") { "%02x".format(it) }
            if (sha != p.sha) throw IOException("The download was damaged. Try again")
            File(to, p.name).apply { writeBytes(out); setReadOnly() }
        } finally { con.disconnect() }
    }

    /** goes on where it stopped last time */
    private fun download(f: File, tell: (Float) -> Unit) {
        val have = f.length(); val con = open(MODEL, if (have > 0) "bytes=$have-" else null)
        try {
            val code = con.responseCode
            if (code == 416) { f.delete(); throw IOException("The download was damaged. Try again") }
            if (code != 200 && code != 206) throw IOException("The voice's website answered $code")
            val from = if (code == 206) have else 0L; val all = from + con.contentLengthLong
            java.io.FileOutputStream(f, code == 206).use { o -> con.inputStream.use { i -> val b = ByteArray(1 shl 16); var n = from; var last = 0L
                while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); n += k; if (n - last > 1_000_000) { last = n; tell(n.toFloat() / all) } }
                if (n < all) throw IOException("The download stopped. Try again") } }
        } finally { con.disconnect() }
    }

    private fun unpack(f: File, to: File, tell: (Float) -> Unit) {
        val size = f.length().toFloat(); var read = 0L; var last = 0L
        val counted = object : java.io.FilterInputStream(f.inputStream()) {
            override fun read(b: ByteArray, o: Int, l: Int) = super.read(b, o, l).also { if (it > 0) { read += it; if (read - last > 2_000_000) { last = read; tell(read / size) } } } }
        try {
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(counted.buffered(1 shl 16), true)).use { tar ->
                val root = to.canonicalPath + File.separator
                while (true) {
                    val e = tar.nextEntry ?: break
                    val n = e.name.removePrefix("./").substringAfter('/')
                    val wanted = n in setOf("model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-gb-en.txt", "LICENSE") || n.startsWith("espeak-ng-data/") && ("_dict" !in n || n.endsWith("/en_dict"))
                    if (!wanted || e.isDirectory) continue
                    val o = File(to, n); if (!o.canonicalPath.startsWith(root)) throw IOException("Unexpected file in the voice")
                    o.parentFile?.mkdirs(); o.outputStream().use { tar.copyTo(it) }
                }
            }
            if (File(to, "model.int8.onnx").length() < 50_000_000 || !File(to, "espeak-ng-data/en_dict").exists()) throw IOException("The voice is incomplete. Try again")
        } catch (e: IOException) { f.delete(); throw e }
    }
}

/** [narrator] reads; not on the main thread */
class NaturalVoice(c: Context, private val narrator: Narrator) : Voice {
    private val tts: OfflineTts
    init {
        val d = VoicePack.dir(c).path; loadEngine(d)
        tts = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(model = "$d/model.int8.onnx", voices = "$d/voices.bin", tokens = "$d/tokens.txt",
            dataDir = "$d/espeak-ng-data", lexicon = "$d/lexicon-gb-en.txt", lang = "en-gb-x-rp"), numThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4))))
    }
    override fun make(p: Piece, pace: Float): Sound {
        val sid = when (p.who) { Who.HE -> narrator.he; Who.SHE -> narrator.she; else -> narrator.sid }
        // a person never reads two sentences at exactly the same pace
        val a = tts.generate(p.text, sid, pace * p.pace * (0.98f + 0.04f * (p.text.hashCode() and 63) / 63f))
        return Sound(a.samples, a.sampleRate)
    }
    override fun close() = tts.free()
    companion object {
        private var loaded = false
        @SuppressLint("UnsafeDynamicallyLoadedCode")
        @Synchronized private fun loadEngine(d: String) { if (loaded) return; System.load("$d/libonnxruntime.so"); System.load("$d/libsherpa-onnx-jni.so"); loaded = true }
    }
}

/** The phone's own voice, for books that aren't in English. */
class PhoneVoice(private val c: Context, lang: Locale) : Voice {
    private val tts: TextToSpeech
    private val file = File(c.cacheDir, "say.wav")
    init {
        val up = CountDownLatch(1); var ok = false
        tts = TextToSpeech(c) { ok = it == TextToSpeech.SUCCESS; up.countDown() }
        if (!up.await(15, TimeUnit.SECONDS) || !ok) { tts.shutdown(); throw IOException("The phone has no reading voice") }
        if (tts.setLanguage(lang) < TextToSpeech.LANG_AVAILABLE) { tts.shutdown(); throw IOException("The phone has no ${lang.getDisplayLanguage(Locale.ENGLISH)} voice. Add one in Android's text-to-speech settings") }
    }
    override fun make(p: Piece, pace: Float): Sound {
        val end = CountDownLatch(1); var bad = false
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = end.countDown()
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { bad = true; end.countDown() }
        })
        tts.setSpeechRate(pace * p.pace); tts.synthesizeToFile(p.text, Bundle(), file, "p")
        if (!end.await(40, TimeUnit.SECONDS) || bad) throw IOException("The phone's voice stopped working")
        return wav(file.inputStream())
    }
    private fun wav(i: InputStream): Sound = i.use {
        val b = java.nio.ByteBuffer.wrap(it.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN); var rate = 22050; var at = 12
        while (at + 8 <= b.limit()) {
            val id = b.getInt(at); val n = b.getInt(at + 4)
            if (id == 0x20746d66) rate = b.getInt(at + 12)
            if (id == 0x61746164) { val s = minOf(if (n <= 0) Int.MAX_VALUE else n, b.limit() - at - 8) / 2; return Sound(FloatArray(s) { k -> b.getShort(at + 8 + k * 2) / 32768f * 0.55f }, rate) }
            at += 8 + n
        }
        throw IOException("The phone's voice made no sound")
    }
    override fun close() = tts.shutdown()
}
