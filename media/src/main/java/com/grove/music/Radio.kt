package com.grove.music

import java.util.Calendar
import kotlin.random.Random

/** "Radio": a random mix that leans toward songs related to a seed song (same singer, genre, album). */
object Radio {
    private fun artistKeys(s: Song) = ArtistRepository.split(s.artist).map { ArtistRepository.key(it) }.toSet()

    /** seed first, then up to [size]-1 songs: ~40% related, the rest random, all shuffled */
    fun build(seed: Song, all: List<Song>, size: Int = 50, rnd: Random = Random.Default): List<Song> {
        val others = all.filter { it.id != seed.id }
        if (others.isEmpty()) return listOf(seed)
        val keys = artistKeys(seed)
        val related = others.filter { s ->
            artistKeys(s).any { it in keys } || (seed.genre.isNotBlank() && s.genre.equals(seed.genre, true)) || s.albumId == seed.albumId
        }.shuffled(rnd)
        val nRel = minOf(related.size, ((size - 1) * 0.3).toInt())
        val picked = related.take(nRel).toMutableList()
        val rest = others.filter { it !in picked }.shuffled(rnd)
        picked += rest.take(size - 1 - picked.size)
        return listOf(seed) + picked.shuffled(rnd)
    }

    /** 3 radio mixes of up to 20 songs, new every day (or when [salt] changes), seeded from favourite singers */
    fun dailyMixes(all: List<Song>, liked: List<Long>, salt: Int = 0,
                   genreOf: (Song) -> String = { it.genre.lowercase() }, countryOf: (Song) -> String? = { null }): List<Pair<String, List<Song>>> {
        if (all.size < 5) return emptyList()
        val day = Calendar.getInstance().run { get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR) }
        val rnd = Random(day * 31 + salt)
        val byId = all.associateBy { it.id }
        val likedSongs = liked.mapNotNull { byId[it] }
        // seeds: prefer liked songs, then anything; one per main singer
        val pool = (likedSongs.shuffled(rnd) + all.shuffled(rnd))
        val seeds = pool.distinctBy { ArtistRepository.key(ArtistRepository.primary(it.artist)) }.take(4)
        val mixes = seeds.map { seed ->
            "${ArtistRepository.primary(seed.artist)} radio" to build(seed, all, 30, rnd)
        }.toMutableList()
        // genre mixes: two of your genres with enough songs
        all.groupBy(genreOf).filter { it.key != "other" && it.key != "unknown genre" && it.key.isNotBlank() }
            .filter { it.value.size >= 8 }.entries.shuffled(rnd).take(3)
            .forEach { (g, l) -> mixes += "$g mix" to l.shuffled(rnd).take(30) }
        // decade + single-year mixes
        val dated = all.filter { it.year > 0 }
        dated.groupBy { it.year / 10 * 10 }.filter { it.value.size >= 8 }.entries.shuffled(rnd).take(2)
            .forEach { (d, l) -> mixes += "${d}s mix" to l.shuffled(rnd).take(30) }
        dated.groupBy { it.year }.filter { it.value.size >= 8 }.entries.shuffled(rnd).firstOrNull()
            ?.let { (y, l) -> mixes += "best of $y" to l.shuffled(rnd).take(30) }
        // country mixes
        all.groupBy { countryOf(it) }.filterKeys { it != null }.filter { it.value.size >= 8 }.entries.shuffled(rnd).take(2)
            .forEach { (c, l) -> mixes += "${c!!.lowercase()} mix" to l.shuffled(rnd).take(30) }
        // a pure shuffle of everything to fill up
        if (mixes.size < 10) mixes += "anything goes" to all.shuffled(rnd).take(30)
        return mixes.take(10).map { (n, l) -> cap(n) to l }
    }
}
