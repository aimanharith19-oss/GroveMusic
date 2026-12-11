package com.grove.music

import android.content.Context

/**
 * Decides by itself, by searching the internet (TMDB / TVmaze), which videos are TV show episodes even when
 * the file names have no S01E02: a folder named after a show ("Friends", "Friends/Season 2"), or files like
 * "Show Name Episode 5". Each folder / name is looked up once. Your own choice (••• → TV show) always wins.
 */
object TvAuto {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    private val epWord = Regex("""(?i)^(.*?)[\s._-]*(?:\bep(?:isode)?|\be)[\s._-]*\d{1,4}""")

    suspend fun run(ctx: Context, videos: List<Video>) {
        val p = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE)
        val cand = videos.filter { !it.parsed.isEpisode && TvPick.choice(it.id) == null }
        val found = ArrayList<Pair<Video, Triple<String, Int, Int>>>()

        suspend fun isShow(name: String): String? {
            val n = norm(name)
            if (n.length < 2) return null
            val seen = p.getString("tvauto_q:$n", null)
            if (seen != null) return seen.ifBlank { null }
            val t = runCatching { VideoMeta.show(ctx, name) }.getOrNull()
            val tn = t?.name?.let(::norm)
            // only an exact (or "the …") name match counts, so movies don't become shows
            val ok = tn != null && (tn == n || tn == "the $n" || "the $tn" == n)
            p.edit().putString("tvauto_q:$n", if (ok) t!!.name else "").apply()
            return if (ok) t!!.name else null
        }

        // 1. folders named after a show (2+ videos), or "Show/Season 2"
        cand.groupBy { it.folder }.filter { it.value.size >= 2 }.forEach { (folder, vs) ->
            val leaf = folder.trimEnd('/').substringAfterLast('/')
            val season = TvPick.seasonOf(leaf)
            val showName = if (season != null && leaf.replace(Regex("""(?i)(season|\bs)[\s._-]*\d{1,2}"""), "").isBlank())
                folder.trimEnd('/').substringBeforeLast('/').substringAfterLast('/') else leaf.replace(Regex("""(?i)[\s._-]*(season|\bs)[\s._-]*\d{1,2}\b.*"""), "")
            val show = isShow(ParsedName.of("$showName.x").title) ?: return@forEach
            found += TvPick.guessFolder(vs, show, season ?: 1)
        }
        // 2. single files named "Show Name Episode 5"
        val done = found.mapTo(HashSet()) { it.first.id }
        cand.filter { it.id !in done }.forEach { v ->
            val m = epWord.find(v.name.substringBeforeLast('.')) ?: return@forEach
            val ep = TvPick.epNumber(v.name) ?: return@forEach
            val show = isShow(ParsedName.of(m.groupValues[1] + ".x").title) ?: return@forEach
            found += v to Triple(show, TvPick.seasonOf(v.name) ?: TvPick.seasonOf(v.folder) ?: 1, ep)
        }
        TvPick.setAuto(ctx, found)
    }
}
