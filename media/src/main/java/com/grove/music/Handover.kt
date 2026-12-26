package com.grove.music

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Comics and books left Mosaic for their own app, Folio. What they had saved here (library, progress, sources, covers)
 * stays untouched until Folio has copied it; then Folio asks Mosaic to clear it.
 */
class Handover : ContentProvider() {
    override fun onCreate() = true

    /** only Folio, signed with the same key as Mosaic */
    private fun check(): Context {
        val ctx = context ?: throw IllegalStateException("not ready")
        val who = callingPackage
        if (who != FOLIO || ctx.packageManager.checkSignatures(who, ctx.packageName) != android.content.pm.PackageManager.SIGNATURE_MATCH) throw SecurityException("only for Folio")
        return ctx
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = check()
        return when (method) {
            "info" -> Bundle().apply { putBoolean("has", ctx.getDatabasePath(DB).exists()); putLong("bytes", parts(ctx).sumOf { it.second.length() }) }
            "done" -> Bundle().apply { putBoolean("ok", clear(ctx)) }
            else -> throw IllegalArgumentException(method)
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = check()
        // everything written so far goes into the one database file
        SQLiteDatabase.openDatabase(ctx.getDatabasePath(DB).path, null, SQLiteDatabase.OPEN_READWRITE).use { db -> db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread {
            try {
                ZipOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(write).buffered(1 shl 16)).use { z ->
                    z.setLevel(Deflater.NO_COMPRESSION)
                    parts(ctx).forEach { (name, f) -> z.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(z, 1 shl 16) }; z.closeEntry() }
                    z.putNextEntry(ZipEntry("end")); z.closeEntry() // Folio only accepts a copy that arrived whole
                }
            } catch (e: Exception) { Log.w("Mosaic", "copying to Folio stopped", e) }
        }.start()
        return read
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri) = "application/zip"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val FOLIO = "com.grove.book"
        private const val DB = "tachiyomi.db"
        private val PREFS = setOf("grove_comics", "grove_offline", "grove_rack", "book_info", "active_downloads", "chapters_to_delete", "tracking_queue")

        fun any(ctx: Context) = ctx.getDatabasePath(DB).exists()

        /** (name in the copy, file) */
        private fun parts(ctx: Context): List<Pair<String, File>> = buildList {
            val sp = File(ctx.dataDir, "shared_prefs")
            ctx.getDatabasePath(DB).takeIf { it.exists() }?.let { add("db" to it) }
            sp.listFiles().orEmpty().filter { f -> f.extension == "xml" && f.nameWithoutExtension.let { it in PREFS || it.startsWith("source_") } }.forEach { add("prefs/${it.name}" to it) }
            File(sp, "${ctx.packageName}_preferences.xml").takeIf { it.exists() }?.let { add("prefs/main.xml" to it) }
            fun tree(name: String, d: File?) = d?.walkTopDown()?.filter { it.isFile }?.forEach { add("$name/${it.relativeTo(d).path}" to it) }
            tree("exts", File(ctx.filesDir, "exts"))
            tree("covers", ctx.getExternalFilesDir("covers"))
        }

        /** the reading voices are gone from both apps: gives their space back, once */
        fun dropVoices(ctx: Context) {
            val d = File(ctx.filesDir, "voice3")
            if (d.exists() && !d.deleteRecursively()) Log.w("Mosaic", "couldn't remove the old reading voices")
        }

        /** removes the old comics and books data from Mosaic */
        fun clear(ctx: Context): Boolean {
            val files = parts(ctx).map { it.second }
            ctx.deleteDatabase(DB)
            val ok = files.fold(true) { all, f -> (!f.exists() || f.delete()) && all }
            listOf(File(ctx.filesDir, "exts"), File(ctx.filesDir, "webgpu_shaders"), ctx.getExternalFilesDir("covers")).forEach { it?.deleteRecursively() }
            ctx.deleteDatabase("grovemedia_shelf.db"); ctx.deleteSharedPreferences("web")
            return ok
        }
    }
}
