package com.grove.music

import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import java.io.File

/**
 * One "Mosaic" folder on the phone storage and on the SD card, with a sub-folder per kind:
 *   Movies/GroveMedia/TV Shows/<show>/Season N/…, Movies, MTV/<artist>/…, Shorts, Others
 * A video inside one of these folders IS that kind; nothing to choose in the app.
 */
object GroveFolders {
    const val ROOT = "Movies/Mosaic"
    /** the folder's name before the app was renamed: still understood, and renamed to Mosaic when possible */
    private const val OLD = "Movies/GroveMedia"
    private val subs = listOf("TV Shows", "Movies", "MTV", "Shorts", "Others")

    /** make the folders on every storage (phone + SD card); safe to call at every start */
    fun ensure(ctx: Context) = Thread {
        roots(ctx).forEach { r ->
            val old = File(r, OLD); val new = File(r, ROOT)
            if (old.isDirectory && !new.exists() && old.renameTo(new))
                android.media.MediaScannerConnection.scanFile(ctx, new.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList().toTypedArray(), null, null)
            subs.forEach { s -> File(r, "$ROOT/$s").let { d -> if (!d.isDirectory && !d.mkdirs()) android.util.Log.w("Mosaic", "couldn't create folder $d") } }
        }
    }.start()

    private fun roots(ctx: Context): List<File> {
        val out = LinkedHashSet<File>()
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            ctx.getSystemService(StorageManager::class.java).storageVolumes.mapNotNullTo(out) { it.directory }
        }
        // older phones: …/Android/data/<pkg>/files → the storage root
        ctx.getExternalFilesDirs(null).filterNotNull().mapNotNullTo(out) { f ->
            f.absolutePath.substringBefore("/Android/data/", "").ifEmpty { null }?.let(::File)
        }
        return out.toList()
    }

    /** the path parts after ".../Movies/GroveMedia/", or null when the video is somewhere else */
    private fun parts(v: Video): List<String>? {
        val p = v.path ?: return null
        val root = listOf(ROOT, OLD).firstOrNull { p.contains("/$it/", ignoreCase = true) } ?: return null
        val i = p.indexOf("/$root/", ignoreCase = true)
        return p.substring(i + root.length + 2).split('/').filter { it.isNotBlank() }
    }

    /** "tv", "movie", "mtv", "short", "other" from the folder, or null */
    fun kindOf(v: Video): String? = when (parts(v)?.firstOrNull()?.lowercase()) {
        "tv shows", "tv show", "tv" -> "tv"
        "movies", "movie" -> "movie"
        "mtv", "music videos" -> "mtv"
        "shorts" -> "short"
        "others", "other" -> "other"
        else -> null
    }

    /** artist from MTV/<artist>/file (if the file sits in an artist folder) */
    fun artistOf(v: Video): String? = parts(v)?.takeIf { kindOf(v) == "mtv" && it.size >= 3 }?.get(1)

    private val seasonRx = Regex("""(?i)(?:season|series|s)\s*0*(\d{1,2})""")
    private val epRx = Regex("""(?i)(?:\be|ep|episode|\bx)\s*0*(\d{1,3})""")
    private val numRx = Regex("""(?<!\d)(\d{1,3})(?!\d)""")

    /** TV Shows/<show>/[Season N/]file → show, season, episode (from the name or its numbers) */
    fun tvParsed(v: Video, fromName: ParsedName): ParsedName? {
        val ps = parts(v) ?: return null
        if (kindOf(v) != "tv" || ps.size < 3) return null
        val show = ps[1]
        val seasonDir = ps.getOrNull(2)?.takeIf { ps.size >= 4 }
        val season = fromName.season ?: seasonDir?.let { seasonRx.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 1
        val base = v.name.substringBeforeLast('.').replace(show, "", ignoreCase = true)
        val ep = fromName.episode ?: epRx.find(base)?.groupValues?.get(1)?.toIntOrNull()
            ?: numRx.findAll(base).map { it.groupValues[1].toInt() }.firstOrNull { it in 1..999 } ?: 1
        return ParsedName(show, fromName.year, season, ep)
    }
}
