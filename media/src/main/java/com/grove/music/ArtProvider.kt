package com.grove.music

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader

/**
 * Serves cover art and artist photos to Android Auto (which can't read MediaStore or web URLs itself).
 * content://com.grove.music.art/album/<albumId>   → MediaStore album art
 * content://com.grove.music.art/url/<encoded url> → picture from Grove's offline image cache
 */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true

    @OptIn(ExperimentalCoilApi::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        val seg = uri.pathSegments
        return when (seg.firstOrNull()) {
            "album" -> {
                val id = seg.getOrNull(1)?.toLongOrNull() ?: return null
                val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), id)
                runCatching { ctx.contentResolver.openFileDescriptor(art, "r") }.getOrNull()
            }
            "url" -> {
                val url = Uri.decode(seg.getOrNull(1) ?: return null)
                ctx.imageLoader.diskCache?.openSnapshot(url)?.use { return ParcelFileDescriptor.open(it.data.toFile(), ParcelFileDescriptor.MODE_READ_ONLY) }
                // not seen in Mosaic yet (e.g. a poster for Canopy's Media tab): fetch it once into Mosaic's cache folder
                if (!url.startsWith("https://") || !canopy()) return null
                val f = java.io.File(ctx.cacheDir, "art/" + Integer.toHexString(url.hashCode()) + "_" + url.length)
                if (!f.exists()) runCatching {
                    f.parentFile?.mkdirs()
                    val con = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    con.connectTimeout = 10000; con.readTimeout = 15000
                    try { if (con.responseCode == 200) con.inputStream.use { i -> java.io.File(f.path + ".part").outputStream().use { o -> i.copyTo(o) } } } finally { con.disconnect() }
                    java.io.File(f.path + ".part").renameTo(f)
                }.onFailure { android.util.Log.w("MosaicArt", "poster download failed: $url", it) }
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            }
            "photo", "photofull" -> { // your photos, small or whole, for Canopy's Mosaic page only
                if (!canopy()) return null
                val id = seg.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                val img = ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                if (seg[0] == "photofull") return ctx.contentResolver.openFileDescriptor(img, "r")
                val f = java.io.File(ctx.cacheDir, "art/p$id.jpg")
                if (!f.exists()) runCatching {
                    f.parentFile?.mkdirs()
                    val bmp = ctx.contentResolver.loadThumbnail(img, android.util.Size(360, 360), null)
                    f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }
                }.onFailure { android.util.Log.w("MosaicArt", "photo thumbnail failed: $id", it) }
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            }
            "stream" -> { // a video file itself, for Canopy's own player
                if (!canopy()) return null
                val id = seg.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                ctx.contentResolver.openFileDescriptor(ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), "r")
            }
            "cover" -> { // a comic cover Mosaic saved
                val name = seg.getOrNull(1)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return null
                val dir = ctx.getExternalFilesDir("covers") ?: java.io.File(ctx.filesDir, "covers")
                val f = java.io.File(dir, name)
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            }
            "video" -> { // a frame from a video on the phone (MediaStore thumbnail), for Canopy's Media tab
                if (!canopy()) return null // your own videos: only for Canopy, not any app
                val id = seg.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                val f = java.io.File(ctx.cacheDir, "art/v$id.jpg")
                if (!f.exists()) runCatching {
                    f.parentFile?.mkdirs()
                    val bmp = ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), android.util.Size(512, 288), null)
                    f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
                }.onFailure { android.util.Log.w("MosaicArt", "video thumbnail failed: $id", it) }
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            }
            else -> null
        }
    }

    private fun canopy() = callingPackage.let { it == "org.canopy.launcher" || it == context?.packageName }

    override fun getType(uri: Uri) = "image/*"
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        private const val AUTH = "com.grove.music.art"
        fun album(id: Long): Uri = Uri.parse("content://$AUTH/album/$id")
        fun url(u: String): Uri = Uri.parse("content://$AUTH/url/" + Uri.encode(u))
        fun video(id: Long): Uri = Uri.parse("content://$AUTH/video/$id")
        fun cover(name: String): Uri = Uri.parse("content://$AUTH/cover/$name")
    }
}
