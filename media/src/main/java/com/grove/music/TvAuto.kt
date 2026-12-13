package com.grove.music

import android.content.Context

/**
 * Decides by itself, by searching the internet (TMDB / TVmaze), which videos are TV show episodes even when
 * the file names have no S01E02: a folder named after a show ("Friends", "Friends/Season 2"), or files like
 * "Show Name Episode 5". Each folder / name is looked up once. Your own choice (••• → TV show) always wins.
 */
object TvAuto {
    private fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        .lowercase().replace(Regex("['’`]"), "").replace("&", " and ").replace(Regex("[^a-z0-9]+"), " ").trim()
    private val epWord = Regex("""(?i)^(.*?)[\s._-]*(?:\bep(?:isode)?|\be)[\s._-]*\d{1,4}""")
    // anime style: "[Group] Show Name - 05 [1080p]" / "Show Name - 105v2"
    private val anime = Regex("""^(?:\[[^\]]*]\s*)?(.+?)\s+-\s+(\d{1,4})(?:v\d)?\s*(?:[\[(].*)?$""")
    // "Show Name Season 1 Episode 2" / "Show S1 - 02"
    private val seasonEp = Regex("""(?i)^(.*?)[\s._-]*(?:season|\bs)[\s._-]*(\d{1,2})[\s._-]+(?:episode|ep|e|-)?[\s._-]*(\d{1,4})\b""")

    /** common short names people give show folders and files */
    private val short = mapOf("iasip" to "It's Always Sunny in Philadelphia", "himym" to "How I Met Your Mother", "got" to "Game of Thrones",
        "twd" to "The Walking Dead", "tbbt" to "The Big Bang Theory", "b99" to "Brooklyn Nine-Nine", "bb" to "Breaking Bad",
        "bcs" to "Better Call Saul", "aot" to "Attack on Titan", "snk" to "Attack on Titan", "op" to "One Piece", "hxh" to "Hunter x Hunter",
        "fmab" to "Fullmetal Alchemist: Brotherhood", "jjk" to "Jujutsu Kaisen", "mha" to "My Hero Academia", "bnha" to "My Hero Academia",
        "tlou" to "The Last of Us", "hotd" to "House of the Dragon", "lotr" to "The Lord of the Rings: The Rings of Power",
        "tng" to "Star Trek: The Next Generation", "ds9" to "Star Trek: Deep Space Nine", "sg1" to "Stargate SG-1", "xf" to "The X-Files",
        "fotc" to "Flight of the Conchords", "aitc" to "Arrested Development", "ad" to "Arrested Development", "sp" to "South Park")

    private val plainFolders = setOf("movies", "movie", "films", "film", "videos", "video", "music", "music videos", "mtv", "clips", "download", "downloads",
        "camera", "dcim", "whatsapp video", "whatsapp", "telegram", "telegram video", "screenrecorder", "screen recordings", "youtube", "snaptube", "vidmate",
        "tiktok", "instagram", "facebook", "bluetooth", "shared", "temp", "new folder", "others", "other", "trailers", "documents", "pictures", "movies hd",
        "0", "emulated", "sdcard", "storage", "media", "recordings", "edited", "export", "exports", "capcut", "inshot", "concerts", "concert", "karaoke")

    /** "Police Squad! Series (1982) Complete 720p" → "Police Squad!" */
    private fun clean(name: String): String = ParsedName.of(
        name.replace(Regex("""(?i)\b(the\s+)?(complete|series|tv\s*series|tv\s*show|collection|full|all\s+seasons?|seasons?\s*\d+(\s*-\s*\d+)?|s\d{1,2}(\s*-\s*s?\d{1,2})?|box\s*set)\b"""), " ")
            .replace(Regex("\\s+"), " ").trim() + ".x").title

    suspend fun run(ctx: Context, videos: List<Video>) {
        val p = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE)
        // judged on the file name itself (not on an earlier guess); never videos you sorted yourself or music videos
        fun yours(v: Video) = TvPick.choice(v.id) != null || KindPick.of(ctx, v.id) != null || MvPick.of(ctx, v.id) != null
        val cand = videos.filter { !ParsedName.of(it.name).isEpisode && !yours(it) }
        val found = ArrayList<Pair<Video, Triple<String, Int, Int>>>()

        suspend fun isShow(name: String): String? {
            val n = norm(name)
            if (n.length < 2) return null
            val seen = p.getString("tvauto4_q:$n", null)
            if (seen != null) return seen.ifBlank { null }
            val t = runCatching { VideoMeta.show(ctx, name) }.getOrNull()
            val tn = t?.name?.let(::norm)
            // the show's name must match closely (word for word, ignoring "the", accents, a year or a country), so movies don't become shows
            fun core(x: String) = x.removePrefix("the ").replace(Regex("""\b(19|20)\d{2}\b|\b(us|uk)\b"""), "").replace(Regex("\\s+"), " ").trim()
            val ok = tn != null && (core(tn) == core(n) || (core(n).length >= 5 && (core(tn).startsWith(core(n) + " ") || core(n).startsWith(core(tn) + " "))))
            p.edit().putString("tvauto4_q:$n", if (ok) t!!.name else "").apply()
            return if (ok) t!!.name else null
        }

        // 0. episodes whose show name online can't find ("iasip", "Police Squad! - Original 1982 … [Complete]"):
        //    try the name cleaned up, the part before " - ", then the folder names, and put them under the show's real name
        videos.filter { ParsedName.of(it.name).isEpisode && !yours(it) }.groupBy { ParsedName.of(it.name).title }.forEach { (title, eps) ->
            if (isShow(title) != null) return@forEach
            val folders = eps.map { it.folder.trimEnd('/') }.distinct()
            val tries = (listOfNotNull(short[norm(title).replace(" ", "")], clean(title), clean(title.substringBefore(" - ")), clean(title.replace(Regex("""[\[(].*?[\])]"""), " "))) +
                folders.flatMap { f -> listOf(f.substringAfterLast('/'), f.substringBeforeLast('/').substringAfterLast('/')) }
                    .map { leaf -> clean(leaf.replace(Regex("""(?i)[\s._-]*(season|\bs)[\s._-]*\d{1,2}\b.*"""), "")) })
                .map { it.trim() }.filter { it.length >= 2 && !it.equals(title, true) }.distinct().take(6)
            val show = tries.firstNotNullOfOrNull { isShow(it) } ?: return@forEach
            eps.forEach { v -> val f = ParsedName.of(v.name); found += v to Triple(show, f.season ?: 1, f.episode ?: 1) }
        }

        // 1. folders named after a show (2+ videos), or "Show/Season 2"
        cand.groupBy { it.folder }.filter { it.value.size >= 2 }.forEach { (folder, vs) ->
            val leaf = folder.trimEnd('/').substringAfterLast('/')
            // everyday folders ("Movies", "Download", "Camera", "WhatsApp Video"…) are never a show, even if a show has that name
            if (norm(leaf) in plainFolders || norm(leaf).startsWith("screen")) return@forEach
            // the files must look like episodes: most carry an episode number, none look like movies (a year) or music videos
            val numbered = vs.count { TvPick.epNumber(it.name) != null }
            val movies = vs.count { ParsedName.of(it.name).year != null }
            val clips = vs.count { mvNamesOf(it.name.substringBeforeLast('.')).first.isNotBlank() && TvPick.epNumber(it.name) == null }
            if (numbered * 2 < vs.size || movies * 3 >= vs.size || clips * 3 >= vs.size) return@forEach
            val season = TvPick.seasonOf(leaf)
            val showName = if (season != null && leaf.replace(Regex("""(?i)(season|\bs)[\s._-]*\d{1,2}"""), "").isBlank())
                folder.trimEnd('/').substringBeforeLast('/').substringAfterLast('/') else leaf.replace(Regex("""(?i)[\s._-]*(season|\bs)[\s._-]*\d{1,2}\b.*"""), "")
            val show = isShow(clean(showName)) ?: return@forEach
            found += TvPick.guessFolder(vs, show, season ?: 1)
        }
        // 2. single files: "Show Season 1 Episode 2", "Show Name Episode 5", "[Group] Show - 05"
        val done = found.mapTo(HashSet()) { it.first.id }
        cand.filter { it.id !in done }.forEach { v ->
            val base = v.name.substringBeforeLast('.').replace('_', ' ')
            seasonEp.find(base)?.let { m ->
                val show = isShow(clean(m.groupValues[1]))
                if (show != null) { found += v to Triple(show, m.groupValues[2].toInt(), m.groupValues[3].toInt()); return@forEach }
            }
            epWord.find(base)?.let { m ->
                val ep = TvPick.epNumber(v.name)
                val show = if (ep != null) isShow(clean(m.groupValues[1])) else null
                if (show != null) { found += v to Triple(show, TvPick.seasonOf(v.name) ?: TvPick.seasonOf(v.folder) ?: 1, ep!!); return@forEach }
            }
            if (ParsedName.of(v.name).year != null) return@forEach // "Name (2015)" is a movie
            anime.find(base)?.let { m ->
                val show = isShow(clean(m.groupValues[1]))
                if (show != null) found += v to Triple(show, TvPick.seasonOf(v.folder) ?: 1, m.groupValues[2].toInt())
            }
        }
        TvPick.setAuto(ctx, found)
    }

    /**
     * You typed the show's name: look it up online for its proper name, then gather this video, the rest of its folder
     * and every other video whose name has the show's name, and give each its season / episode. Returns (show, count).
     */
    suspend fun combine(ctx: Context, v: Video, typed: String, all: List<Video>): Pair<String, Int> {
        val t = runCatching { VideoMeta.show(ctx, typed) }.getOrNull()
        val official = t?.name?.takeIf { norm(it).contains(norm(typed)) || norm(typed).contains(norm(it)) } ?: typed.trim()
        val keys = setOf(norm(typed), norm(official)).filter { it.length >= 2 }
        fun named(x: Video) = keys.any { k -> norm(x.name.substringBeforeLast('.')).contains(k) || norm(x.parsed.title) == k }
        val pick = all.filter { x -> x.id == v.id || (x.folder == v.folder && (!x.parsed.isEpisode || named(x))) || named(x) }
            .filter { MvPick.of(ctx, it.id) != true }
        val items = pick.groupBy { it.folder }.flatMap { (folder, vs) ->
            val season = TvPick.seasonOf(folder.trimEnd('/').substringAfterLast('/'))
            val sorted = vs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            sorted.mapIndexed { i, x ->
                val f = ParsedName.of(x.name)
                x to when {
                    f.isEpisode -> Triple(official, f.season!!, f.episode!!)
                    else -> Triple(official, TvPick.seasonOf(x.name) ?: season ?: 1, TvPick.epNumber(x.name) ?: (i + 1))
                }
            }
        }
        TvPick.setShow(ctx, items)
        // forget earlier "not a show" answers for this name
        ctx.getSharedPreferences("grove", Context.MODE_PRIVATE).edit().remove("tvauto4_q:${norm(typed)}").apply()
        return official to items.size
    }
}
