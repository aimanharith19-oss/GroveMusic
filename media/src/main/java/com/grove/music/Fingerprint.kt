package com.grove.music

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Recognise a song by its sound: Chromaprint fingerprint of the first 2 minutes → AcoustID (MusicBrainz).
 * Needs a free AcoustID application key (settings). Works even when the file name and tags are wrong.
 */
object Fingerprint {
    private val loaded = runCatching { System.loadLibrary("grovefp") }.isSuccess
    @JvmStatic private external fun calc(pcm: ShortArray, len: Int, rate: Int, channels: Int): String?

    data class Hit(val title: String, val artist: String, val album: String, val year: String, val score: Double)

    /** 16-bit PCM of the first [seconds] of the song (any format Android can decode) */
    private fun decode(ctx: Context, uri: Uri, seconds: Int = 120): Triple<ShortArray, Int, Int>? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            val out = java.io.ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            val limit = { rate.toLong() * ch * 2 * seconds }
            val start = System.currentTimeMillis()
            while (!outDone && out.size() < limit() && System.currentTimeMillis() - start < 20_000) {
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    val arr = ByteArray(info.size); b.position(info.offset); b.get(arr); out.write(arr)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    codec.outputFormat.let { f -> rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                }
            }
            codec.stop(); codec.release()
            val bytes = out.toByteArray()
            val pcm = ShortArray(bytes.size / 2)
            java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
            return if (pcm.size > rate * ch * 10) Triple(pcm, rate, ch) else null
        } catch (e: Throwable) { return null } finally { ex.release() }
    }

    /** what the song really is, by its sound; null when there's no key, it can't be decoded, or AcoustID doesn't know it */
    fun identify(ctx: Context, s: Song): Hit? {
        val key = Prefs(ctx).acoustidKey
        if (key.isBlank() || !loaded) return null
        val (pcm, rate, ch) = decode(ctx, s.uri) ?: return null
        val fp = runCatching { calc(pcm, pcm.size, rate, ch) }.getOrNull() ?: return null
        val dur = (s.duration / 1000).coerceAtLeast(1)
        val body = "client=${enc(key)}&format=json&meta=recordings+releasegroups&duration=$dur&fingerprint=${enc(fp)}"
        val c = (URL("https://api.acoustid.org/v2/lookup").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded"); setRequestProperty("User-Agent", "GroveMedia/1.0")
        }
        return runCatching {
            c.outputStream.use { it.write(body.toByteArray()) }
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val results = j.optJSONArray("results") ?: return@runCatching null
            (0 until results.length()).map { results.getJSONObject(it) }.filter { it.optDouble("score") >= 0.6 }.firstNotNullOfOrNull { r ->
                val recs = r.optJSONArray("recordings") ?: return@firstNotNullOfOrNull null
                (0 until recs.length()).map { recs.getJSONObject(it) }.firstOrNull { it.has("title") }?.let { rec ->
                    val artists = rec.optJSONArray("artists")?.let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).optString("name") } }.orEmpty()
                    // the album: prefer a real album over singles / compilations
                    val rgs = rec.optJSONArray("releasegroups")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
                    val rg = rgs.firstOrNull { it.optString("type") == "Album" && it.optJSONArray("secondarytypes") == null } ?: rgs.firstOrNull()
                    Hit(rec.optString("title"), artists, rg?.optString("title").orEmpty(), "", r.optDouble("score"))
                }
            }
        }.getOrNull().also { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
