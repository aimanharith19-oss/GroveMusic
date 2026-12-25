package com.grove.music

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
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
interface Voice { fun make(p: Piece): Sound; fun close() }

/** a narrator: how the voice sounds comes from a short recording of a real person, given for this use */
class Narrator(val id: String, val name: String, val file: String, val bytes: Int,
               /** seconds of the recording up to a natural pause; stopped in the middle of a word, the voice would swallow the start of each sentence */ val until: Float)

/**
 * The human voices: Pocket TTS, a speech model that runs on the phone itself, with volunteers' recordings from the VCTK collection (CC BY 4.0).
 * A small speech recogniser comes along, so Mosaic hears when a word went missing. Downloaded once from their makers, nothing is sent anywhere.
 */
object VoicePack {
    val narrators = listOf(Narrator("vera", "Vera", "p229", 691416, 8.02f), Narrator("anna", "Anna", "p228", 804630, 9.46f), Narrator("eponine", "Eponine", "p262", 716330, 8.32f))
    /** for what "he" says */
    val man = Narrator("paul", "Paul", "p259", 717182, 8.1f)
    const val SIZE = "210 MB"
    private const val TTS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2"
    private const val EAR = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27.tar.bz2"
    /** the one in the package above hears only the first second of a recording; this is its makers' complete one */
    private const val LISTENER = "https://huggingface.co/KevinAHM/pocket-tts-onnx/resolve/main/onnx/mimi_encoder.onnx"
    private const val LISTENER_SHA = "360f050cd0b1e1c9e92e25584391a2214cb7574ba16c67ac5f471f9dce8588e4"
    private const val PEOPLE = "https://huggingface.co/kyutai/tts-voices/resolve/main/vctk/"
    private const val ENGINE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.2/sherpa-onnx-1.13.2.aar"
    /** the two parts of the engine for this kind of phone: where they are in the file, and what they must be */
    private class Part(val name: String, val at: Long, val size: Int, val sha: String)
    private val parts = listOf(Part("libonnxruntime.so", 216575, 9448665, "4d2318b3849abb8862133d3068fc7e807ed8b2671cc6d83657fff2fcb9e1caad"),
        Part("libsherpa-onnx-jni.so", 11609675, 1884192, "fc072f201dc1923ee98b594eb61c796b538ef087f7f18d08dcfdf0565167a8bd"))

    /** 0..1 while it's being fetched; -1: not */
    val progress = mutableFloatStateOf(-1f)
    val problem = mutableStateOf<String?>(null)
    val ready = mutableStateOf(false)
    fun dir(c: Context) = File(c.filesDir, "voice3")
    fun check(c: Context): Boolean = File(dir(c), "ok").exists().also { ready.value = it }
    /** the first, computer-like voice gives its space back */
    fun tidy(c: Context) { listOf("voice1", "voice2", "voice2.new").map { File(c.filesDir, it) }.forEach { if (it.exists()) it.deleteRecursively() } }

    fun fetch(ctx: Context, done: () -> Unit) {
        if (progress.floatValue >= 0f) return
        val c = ctx.applicationContext; progress.floatValue = 0f; problem.value = null
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            val a = File(c.cacheDir, "voice.part"); val b = File(c.cacheDir, "ear.part"); val l = File(c.cacheDir, "listener.part")
            fun at(f: Float) = ui.post { progress.floatValue = f }
            try {
                tidy(c)
                if (c.filesDir.usableSpace < 560_000_000) throw IOException("Free up about 560 MB on the phone first")
                val to = File(c.filesDir, "voice3.new"); to.deleteRecursively(); to.mkdirs()
                parts.forEach { engine(it, to) }; at(0.05f)
                (narrators + man).forEach { person(it, to) }; at(0.06f)
                download(TTS, a) { f -> at(0.06f + 0.36f * f) }
                download(LISTENER, l) { f -> at(0.42f + 0.29f * f) }
                download(EAR, b) { f -> at(0.71f + 0.14f * f) }
                l.copyTo(File(to, "encoder.onnx"), true)
                if (sha(File(to, "encoder.onnx")) != LISTENER_SHA) { l.delete(); throw IOException("The download was damaged. Try again") }
                unpack(a, to, listOf("decoder.int8.onnx", "lm_flow.int8.onnx", "lm_main.int8.onnx", "text_conditioner.onnx", "vocab.json", "token_scores.json", "LICENSE"), "") { f -> at(0.86f + 0.1f * f) }
                unpack(b, to, listOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"), "ear_") { f -> at(0.96f + 0.03f * f) }
                File(to, "ok").writeText("1"); dir(c).deleteRecursively()
                if (!to.renameTo(dir(c))) throw IOException("Couldn't store the voices")
                a.delete(); b.delete(); l.delete()
                ui.post { progress.floatValue = -1f; ready.value = true; done() }
            } catch (e: Exception) {
                Log.w("Mosaic", "fetching the reading voice", e)
                ui.post { progress.floatValue = -1f; problem.value = if (e is java.net.UnknownHostException || e is java.net.SocketException) "No internet connection. What was downloaded is kept" else e.message ?: "The download stopped" }
            }
        }, "voice download").start()
    }

    private fun sha(f: File): String { val d = java.security.MessageDigest.getInstance("SHA-256"); f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) } }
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

    private fun person(n: Narrator, to: File) {
        val con = open("$PEOPLE${n.file}_023_enhanced.wav", null)
        try {
            if (con.responseCode != 200) throw IOException("The voice's website answered ${con.responseCode}")
            val b = con.inputStream.use { it.readBytes() }; if (b.size != n.bytes) throw IOException("The download was damaged. Try again")
            File(to, n.id + ".wav").writeBytes(b)
        } finally { con.disconnect() }
    }

    /** goes on where it stopped last time */
    private fun download(from: String, f: File, tell: (Float) -> Unit) {
        val have = f.length(); val con = open(from, if (have > 0) "bytes=$have-" else null)
        try {
            val code = con.responseCode
            if (code == 416) return // it was complete already
            if (code != 200 && code != 206) throw IOException("The voice's website answered $code")
            val start = if (code == 206) have else 0L; val all = start + con.contentLengthLong
            java.io.FileOutputStream(f, code == 206).use { o -> con.inputStream.use { i -> val b = ByteArray(1 shl 16); var n = start; var last = 0L
                while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); n += k; if (n - last > 1_000_000) { last = n; tell(n.toFloat() / all) } }
                if (n < all) throw IOException("The download stopped. Try again") } }
        } finally { con.disconnect() }
    }

    private fun unpack(f: File, to: File, want: List<String>, prefix: String, tell: (Float) -> Unit) {
        val size = f.length().toFloat(); var read = 0L; var last = 0L; val left = want.toMutableSet()
        val counted = object : java.io.FilterInputStream(f.inputStream()) {
            override fun read(b: ByteArray, o: Int, l: Int) = super.read(b, o, l).also { if (it > 0) { read += it; if (read - last > 2_000_000) { last = read; tell(read / size) } } } }
        try {
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(counted.buffered(1 shl 16), true)).use { tar ->
                while (left.isNotEmpty()) {
                    val e = tar.nextEntry ?: break; val n = e.name.substringAfterLast('/')
                    if (e.isDirectory || !left.remove(n)) continue
                    File(to, prefix + n).outputStream().use { tar.copyTo(it) }
                }
            }
            if (left.isNotEmpty()) throw IOException("The voice is incomplete. Try again")
        } catch (e: IOException) { f.delete(); throw e }
    }
}

/** [narrator] reads; not on the main thread */
class HumanVoice(c: Context, private val narrator: Narrator) : Voice {
    private val tts: OfflineTts
    private val ear: OfflineRecognizer
    private val sounds = HashMap<String, Sound>()
    private val dir = VoicePack.dir(c)
    /** sentences read, and how many had to be read again */
    var read = 0; var again = 0

    init {
        val d = dir.path; loadEngine(d); val cores = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        tts = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(pocket = OfflineTtsPocketModelConfig(lmFlow = "$d/lm_flow.int8.onnx", lmMain = "$d/lm_main.int8.onnx", encoder = "$d/encoder.onnx",
            decoder = "$d/decoder.int8.onnx", textConditioner = "$d/text_conditioner.onnx", vocabJson = "$d/vocab.json", tokenScoresJson = "$d/token_scores.json"), numThreads = cores)))
        ear = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(moonshine = OfflineMoonshineModelConfig(encoder = "$d/ear_encoder_model.ort", mergedDecoder = "$d/ear_decoder_model_merged.ort"),
            tokens = "$d/ear_tokens.txt", numThreads = 2)))
    }

    /** the first take when it says what is written; otherwise the best of up to three */
    override fun make(p: Piece): Sound {
        val who = when (p.who) { Who.HE -> VoicePack.man; Who.SHE -> VoicePack.narrators.first { it != narrator }; else -> narrator }
        val ref = sounds.getOrPut(who.id) { wav(java.io.File(dir, who.id + ".wav").inputStream()).let { w -> Sound(w.samples.copyOf((w.rate * who.until).toInt()) + FloatArray(w.rate / 4), w.rate) } }
        val text = p.text.replace("\"", "").trim() // the engine cuts at every mark, and tries to read a quotation mark that is left alone
        val want = plain(text); var best: Sound? = null; var least = Int.MAX_VALUE; read++
        for (take in 1..3) {
            if (take > 1) again++
            val a = tts.generateWithConfig(text, GenerationConfig(silenceScale = 1f, /* squeezing quiet moments also swallows soft first sounds */ sid = 0, referenceAudio = ref.samples, referenceSampleRate = ref.rate, numSteps = 5,
                // never much longer than the sentence can take: a lone "No." could otherwise go on for half a minute
                extra = mapOf("temperature" to "0.6", "seed" to "${(p.text.hashCode() and 0xFFFF) + take * 7919}", "max_frames" to "${(16 + text.length * 1.5f).toInt()}")))
            val s = Sound(a.samples, a.sampleRate); if (s.samples.isEmpty()) continue
            val heard = hear(s)
            // now and then the recogniser hears nothing in a long sentence that was read well: then its length tells
            val miss = if (heard.isBlank()) (if (s.samples.size.toFloat() / s.rate in text.length * 0.035f..text.length * 0.095f + 0.8f) 0 else 50) else missed(want, plain(Spoken.numbers(heard)))
            if (miss > 0) android.util.Log.i("Mosaic", "reading take $take: \"${p.text}\" was heard as \"$heard\" ($miss)")
            if (miss < least) { least = miss; best = s }
            // names are heard in many ways: a few differences are fine
            if (miss <= maxOf(if (want.size < 4) 0 else 1, want.size / 9)) break
        }
        return best ?: throw IOException("The voice made no sound")
    }

    private fun hear(s: Sound): String { val st = ear.createStream(); try { st.acceptWaveform(s.samples, s.rate); ear.decode(st); return ear.getResult(st).text } finally { st.release() } }

    override fun close() { android.util.Log.i("Mosaic", "reading voice: $again of $read sentences were read again"); tts.free(); ear.release() }

    companion object {
        private var loaded = false
        @SuppressLint("UnsafeDynamicallyLoadedCode")
        @Synchronized private fun loadEngine(d: String) { if (loaded) return; System.load("$d/libonnxruntime.so"); System.load("$d/libsherpa-onnx-jni.so"); loaded = true }

        private val SAME = mapOf("altogether" to "all together", "missus" to "mrs", "mister" to "mr", "doctor" to "dr", "ok" to "okay", "oclock" to "", "all right" to "alright")
        fun plain(t: String): List<String> = t.lowercase().replace("'", "").replace(Regex("[^\\p{L}\\d]+"), " ").trim().split(' ').flatMap { (SAME[it] ?: it).split(' ') }.filter { it.isNotEmpty() }
        /** how much differs: 1 for a word heard differently or added, 2 for one that is missing ("Don't turn around" must never become "Turn around") */
        fun missed(a: List<String>, b: List<String>): Int {
            if (a.joinToString("") == b.joinToString("")) return 0 // "altogether", "all together"
            val d = Array(a.size + 1) { i -> IntArray(b.size + 1) { j -> if (i == 0) j else i * 2 } }
            for (i in 1..a.size) for (j in 1..b.size) {
                var x = minOf(d[i - 1][j] + 2, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1] || near(a[i - 1], b[j - 1])) 0 else 1)
                if (j > 1 && a[i - 1] == b[j - 2] + b[j - 1]) x = minOf(x, d[i - 1][j - 2]) // "today", "to day"
                if (i > 1 && b[j - 1] == a[i - 2] + a[i - 1]) x = minOf(x, d[i - 2][j - 1])
                d[i][j] = x
            }
            return d[a.size][b.size]
        }
        private fun near(x: String, y: String) = x.length > 4 && y.length > 4 && x.take(3) == y.take(3) && kotlin.math.abs(x.length - y.length) < 3
    }
}

private fun wav(i: InputStream): Sound = i.use {
    val b = java.nio.ByteBuffer.wrap(it.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN); var rate = 22050; var at = 12
    while (at + 8 <= b.limit()) {
        val id = b.getInt(at); val n = b.getInt(at + 4)
        if (id == 0x20746d66) rate = b.getInt(at + 12)
        if (id == 0x61746164) { val s = minOf(if (n <= 0) Int.MAX_VALUE else n, b.limit() - at - 8) / 2; return Sound(FloatArray(s) { k -> b.getShort(at + 8 + k * 2) / 32768f }, rate) }
        at += 8 + n
    }
    throw IOException("There was no sound in the file")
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
    override fun make(p: Piece): Sound {
        val end = CountDownLatch(1); var bad = false
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = end.countDown()
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { bad = true; end.countDown() }
        })
        tts.synthesizeToFile(p.text, Bundle(), file, "p")
        if (!end.await(40, TimeUnit.SECONDS) || bad) throw IOException("The phone's voice stopped working")
        return wav(file.inputStream())
    }
    override fun close() = tts.shutdown()
}
