package com.grove.music

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Subtitles from the internet (Podnapisi, no account needed). Turned on in the video player itself;
 * found files are kept so the same video never asks twice.
 */
object Subs {
    /** "off", "en" (English) or "ms" (Malay) */
    fun lang(ctx: Context) = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).getString("subs_auto", "off") ?: "off"
    fun setLang(ctx: Context, l: String) = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).edit().putString("subs_auto", l).apply()

    private fun get(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 20_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "GroveMedia/1.0")
    }

    private class Hit(val pid: String, val release: String)

    private fun search(title: String, year: Int?, season: Int?, episode: Int?, lang: String): List<Hit> {
        val q = StringBuilder("https://www.podnapisi.net/subtitles/search/old?sXML=1&sL=$lang&sK=").append(URLEncoder.encode(title, "UTF-8"))
        if (year != null) q.append("&sY=$year")
        if (season != null && episode != null) q.append("&sTS=$season&sTE=$episode")
        val c = get(q.toString())
        if (c.responseCode != 200) return emptyList()
        val p = android.util.Xml.newPullParser()
        p.setInput(c.inputStream, "UTF-8")
        val out = ArrayList<Hit>()
        var inSub = false; var pid = ""; var rel = ""; var tag = ""
        while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> { tag = p.name; if (tag == "subtitle") { inSub = true; pid = ""; rel = "" } }
                org.xmlpull.v1.XmlPullParser.TEXT -> if (inSub) when (tag) { "pid" -> pid += p.text.trim(); "release" -> rel += p.text.trim() }
                org.xmlpull.v1.XmlPullParser.END_TAG -> { if (p.name == "subtitle") { inSub = false; if (pid.isNotBlank()) out += Hit(pid, rel) }; tag = "" }
            }
        }
        c.disconnect()
        return out
    }

    /** the .srt (or .ass / .sub) inside Podnapisi's zip */
    private fun download(pid: String, to: File): Boolean {
        val c = get("https://www.podnapisi.net/subtitles/$pid/download")
        if (c.responseCode != 200) return false
        java.util.zip.ZipInputStream(c.inputStream).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val n = e.name.lowercase()
                if (!e.isDirectory && (n.endsWith(".srt") || n.endsWith(".ass") || n.endsWith(".ssa") || n.endsWith(".sub"))) {
                    to.parentFile?.mkdirs()
                    to.outputStream().use { z.copyTo(it) }
                    return to.length() > 0
                }
            }
        }
        return false
    }

    /** finds (or reuses) a subtitle file for this video; null if none online. Runs on a background thread. */
    fun find(ctx: Context, fileName: String, parsed: ParsedName, lang: String): File? {
        val dir = File(ctx.filesDir, "subs")
        val key = (parsed.title + "_" + (parsed.season ?: "") + "_" + (parsed.episode ?: "") + "_" + (parsed.year ?: "") + "_" + lang)
            .replace(Regex("[^A-Za-z0-9_]+"), "_").take(120)
        dir.listFiles()?.firstOrNull { it.nameWithoutExtension == key && it.length() > 0 }?.let { return it }
        return runCatching {
            var hits = search(parsed.title, parsed.year, parsed.season, parsed.episode, lang)
            if (hits.isEmpty() && parsed.year != null) hits = search(parsed.title, null, parsed.season, parsed.episode, lang)
            if (hits.isEmpty()) return@runCatching null
            // the release that shares the most words with the file name (same cut / same timing)
            val words = fileName.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 1 }.toSet()
            val best = hits.sortedByDescending { h -> h.release.lowercase().split(Regex("[^a-z0-9]+")).count { it in words } }
            for (h in best.take(3)) {
                val f = File(dir, "$key.srt")
                if (download(h.pid, f)) return@runCatching f
            }
            null
        }.getOrNull()
    }
}
