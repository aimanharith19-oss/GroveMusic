package com.grove.music

import android.content.Context

/**
 * Comic reading kept by GroveMedia itself (the comic reader writes here), so stats never
 * have to wait on the comic library's database.
 * Keys in "grove_comics": time:<id>, title:<id>, cover:<id>, chs:<id> (chapter ids), last:<id>, chname:<id>, day:<yyyy-mm-dd>
 */
object ComicLog {
    private fun p(ctx: Context) = ctx.getSharedPreferences("grove_comics", Context.MODE_PRIVATE)

    @Synchronized
    fun add(ctx: Context, id: Long, title: String, cover: String?, chapterId: Long?, chapter: String?, ms: Long) {
        if (id <= 0) return
        val p = p(ctx)
        val day = java.time.LocalDate.now().toString()
        val chs = p.getStringSet("chs:$id", emptySet()).orEmpty().toMutableSet()
        if (chapterId != null && chapterId > 0) chs += chapterId.toString()
        p.edit().apply {
            putString("title:$id", title)
            if (cover != null) putString("cover:$id", cover)
            putStringSet("chs:$id", chs)
            putLong("last:$id", System.currentTimeMillis())
            if (chapter != null) putString("chname:$id", chapter)
            if (chapterId != null && chapterId > 0) putLong("lastch:$id", chapterId)
            if (ms > 0) {
                val m = ms.coerceAtMost(7_200_000L) // one sitting counts at most 2 h (screen left on)
                putLong("time:$id", p.getLong("time:$id", 0) + m)
                putLong("day:$day", p.getLong("day:$day", 0) + m)
            }
        }.apply()
    }
}

/** Comic reading time per period, most read comics. */
class ComicTime(ctx: Context) {
    data class Item(val id: Long, val title: String, val cover: String?, val ms: Long, val chapters: Int, val last: Long, val chapter: String?, val chapterId: Long = 0)
    private val p = ctx.getSharedPreferences("grove_comics", Context.MODE_PRIVATE).all
    private val days = p.filterKeys { it.startsWith("day:") }.mapNotNull { (k, v) -> runCatching { java.time.LocalDate.parse(k.drop(4)) to (v as Number).toLong() }.getOrNull() }
    private val now = java.time.LocalDate.now()
    val today = days.filter { it.first == now }.sumOf { it.second }
    val month = days.filter { it.first.year == now.year && it.first.month == now.month }.sumOf { it.second }
    val year = days.filter { it.first.year == now.year }.sumOf { it.second }
    val items = p.keys.filter { it.startsWith("title:") }.mapNotNull { k ->
        val id = k.drop(6).toLongOrNull() ?: return@mapNotNull null
        Item(id, p[k] as? String ?: "", p["cover:$id"] as? String, (p["time:$id"] as? Number)?.toLong() ?: 0,
            (p["chs:$id"] as? Set<*>)?.size ?: 0, (p["last:$id"] as? Number)?.toLong() ?: 0, p["chname:$id"] as? String, (p["lastch:$id"] as? Number)?.toLong() ?: 0)
    }
    val total = items.sumOf { it.ms }
    val chapters = items.sumOf { it.chapters }
    val comics = items.size
    fun of(period: String) = when (period) { "today" -> today; "month" -> month; "year" -> year; else -> total }
    val top = items.sortedWith(compareByDescending<Item> { it.ms }.thenByDescending { it.chapters }).take(10)
    /** last 14 days, oldest first */
    val daily = (13 downTo 0).map { now.minusDays(it.toLong()).let { d -> d to (days.firstOrNull { it.first == d }?.second ?: 0L) } }
}


/** What's being read right now: the last comic chapter or book opened (for home's "now reading" and continue reading). */
object Reading {
    data class Item(val title: String, val sub: String, val cover: Any?, val at: Long, val open: (Context) -> Unit)

    fun recent(ctx: Context, n: Int = 15): List<Item> {
        val out = ComicTime(ctx).items.filter { it.last > 0 }.map { c ->
            Item(c.title, c.chapter ?: "${c.chapters} chapters", c.cover, c.last) { x ->
                if (c.chapterId > 0) Books.openReader(x, BookRead(c.id, c.title, null, c.chapterId, c.chapter ?: "", c.last, 0)) else Books.openBook(x, c.id)
            }
        }.toMutableList()
        val b = ctx.getSharedPreferences("grove_offline", Context.MODE_PRIVATE)
        val uri = b.getString("lastbook", null)
        if (uri != null) {
            val pages = b.getInt("pages:$uri", 0); val page = b.getInt("page:$uri", 0)
            out += Item(b.getString("lastbook_title", null)?.ifBlank { null } ?: android.net.Uri.decode(uri).substringAfterLast('/').substringBeforeLast('.'),
                if (pages > 0) "book · ${((page + 1) * 100 / pages).coerceIn(0, 100)}% read" else "book", null, b.getLong("lastbook_at", 0)) { x ->
                runCatching {
                    x.startActivity(android.content.Intent().setClassName(x.packageName, "eu.kanade.tachiyomi.ui.offline.OfflineReaderActivity")
                        .setData(android.net.Uri.parse(uri)).putExtra("title", b.getString("lastbook_title", "")).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
        return out.sortedByDescending { it.at }.take(n)
    }
}
