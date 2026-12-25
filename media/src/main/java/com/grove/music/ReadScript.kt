package com.grove.music

/** One breath of reading: what to say, who says it, and the quiet after it (ms). */
class Piece(val page: Int, val text: String, val pause: Int, val who: Who)
enum class Who { NARRATOR, HE, SHE }

/**
 * Turns a book's pages into [Piece]s the way a person would read them: whole sentences also across two pages, a breath after a sentence, longer after
 * a paragraph or a heading. The voice finds its own tone from the whole sentence, so sentences stay in one piece. With [voices] what "he" and "she" say is marked, so it can get its own voice.
 */
class ReadScript(private val pages: Int, from: Int, private val voices: Boolean, private val text: (Int) -> String) {
    val pieces = ArrayList<Piece>()
    private var page = from
    /** how much of the next page was already read with the page before */
    private var skip = 0

    /** the piece at [i]; null after the end of the book. Reads on in the book as needed. */
    @Synchronized fun at(i: Int): Piece? { while (pieces.size <= i && page < pages) more(); return pieces.getOrNull(i) }

    private fun raw(p: Int) = clean(text(p))

    private fun more() {
        val p = page++
        var t = raw(p); if (skip > 0) { t = t.drop(skip); skip = 0 }
        // a sentence that goes on over the page: its end comes along
        if (t.isNotBlank() && page < pages && !ENDS.containsMatchIn(t.trimEnd()) && t.trimEnd().length > 60) {
            val n = raw(page); val e = END.find(n)
            val cut = if (e != null && e.range.last < 600) e.range.last + 1 else -1
            if (cut > 0 && '\n' !in n.take(cut).trim()) { t = t.trimEnd() + " " + n.take(cut).trim(); skip = cut }
        }
        val paras = t.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        paras.forEach { para(p, it) }
    }

    private fun para(p: Int, s: String) {
        if (s.none { it.isLetterOrDigit() }) { pieces.removeLastOrNull()?.let { l -> pieces += Piece(l.page, l.text, 1700, l.who) }; return } // "* * *"
        if (s.length < 70 && !ENDS.containsMatchIn(s)) { pieces += Piece(p, say(s) + ".", 1000, Who.NARRATOR); return } // a heading
        val start = pieces.size
        val who = if (voices) speaker(s) else Who.NARRATOR
        var inside = false
        sentences(s).forEach { one ->
            val was = inside; if (one.count { it == '"' } % 2 == 1) inside = !inside
            val parts = if (('"' in one || was) && who != Who.NARRATOR) quotes(one, was) else listOf(one to false)
            parts.forEach { (x, spoken) ->
                val end = x.trimEnd().trimEnd('"')
                val rest = when { end.endsWith("...") -> 520; end.endsWith("?") -> 380; end.endsWith("!") -> 320; end.endsWith(".") -> 330; else -> 110 }
                short(x).let { l -> l.forEachIndexed { k, y -> if (y.any { it.isLetterOrDigit() }) pieces += Piece(p, say(y), if (k < l.size - 1) 90 else rest, if (spoken) who else Who.NARRATOR) } }
            }
        }
        if (pieces.size > start) pieces.removeAt(pieces.size - 1).let { l -> pieces += Piece(l.page, l.text, l.pause + 300, l.who) }
    }

    private fun speaker(s: String): Who { val m = SAID.find(s.replace(Regex("\"[^\"]*\""), " ")) ?: return Who.NARRATOR
        return if (m.value.lowercase().split(Regex("[^a-z]+")).any { it in setOf("he", "mr", "sir", "king", "father", "boy", "man") }) Who.HE else Who.SHE }

    private fun quotes(s: String, open: Boolean): List<Pair<String, Boolean>> { val out = ArrayList<Pair<String, Boolean>>(); var inside = open
        s.split('"').forEach { x -> if (x.any { it.isLetterOrDigit() }) out += x.trim() to inside; inside = !inside }; return out }

    /** very long sentences are cut where one would breathe */
    private fun short(s: String): List<String> {
        if (s.length <= 200) return listOf(s)
        val mid = s.length / 2
        val at = s.indices.filter { s[it] in ";:,-" && s.getOrNull(it + 1) == ' ' }.minByOrNull { kotlin.math.abs(it - mid) + if (s[it] == ',') 40 else 0 } ?: s.indexOf(' ', mid)
        if (at !in 20 until s.length - 20) return listOf(s)
        return short(s.take(at + 1).trim()) + short(s.drop(at + 1).trim())
    }

    companion object {
        private val ENDS = Regex("[.!?:][\"')\\]]*$")
        private val END = Regex("[.!?][\"')\\]]*(?=\\s|$)")
        private const val V = "(said|asked|replied|answered|whispered|murmured|muttered|shouted|yelled|cried|screamed|called|added|continued|snapped|laughed|sighed|began|told|agreed|exclaimed|demanded)"
        private const val N = "(he|she|(mr|mrs|ms|miss|sir|lady|king|queen)\\.? \\w+|(the|his|her) (man|woman|boy|girl|father|mother))"
        private val SAID = Regex("\\b($V $N|$N $V)\\b", RegexOption.IGNORE_CASE)
        private val SHORTS = setOf("mr", "mrs", "ms", "dr", "st", "prof", "jr", "sr", "vs", "etc", "e.g", "i.e", "no", "vol", "capt", "col", "gen", "lt", "sgt", "rev", "hon", "mt")
        private val ROMAN = Regex("\\b(chapter|part|book|volume|act|scene) ([IVXLC]+)\\b", RegexOption.IGNORE_CASE)

        /** paragraphs on one line each, the same quotation marks everywhere, no page numbers or note marks */
        fun clean(t: String): String {
            var s = t.replace("\r\n", "\n").replace("\u00AD", "").replace('\u00A0', ' ').replace("\uFFFC", "").replace(Regex("(\\p{L})-\n(\\p{Ll})"), "$1$2")
                .replace('\u201C', '"').replace('\u201D', '"').replace('\u201E', '"').replace('\u00AB', '"').replace('\u00BB', '"').replace("''", "\"")
                .replace(Regex("(?<=\\w)[\u2019\u2018](?=\\w)"), "'").replace('\u2018', '"').replace(Regex("(?<=[,.!?\u2026\u2014-])\u2019"), "\"").replace('\u2019', '\'')
                .replace("\u2026", "...").replace(". . .", "...").replace(Regex("\\[\\d+]"), "")
            s = s.split('\n').filterNot { l -> l.isNotBlank() && l.trim().let { x -> x.length < 12 && x.any { it.isDigit() } && x.none { it.isLetter() } } }.joinToString("\n")
            if (Regex("\n[ \t]*\n").containsMatchIn(s.trim())) return s.split(Regex("\n[ \t]*\n\\s*")).joinToString("\n") { it.replace(Regex("\\s+"), " ").trim() }
            // no empty lines (most PDFs): a line that ends early after a full stop ends the paragraph
            val lines = s.split('\n'); val wide = lines.maxOfOrNull { it.length } ?: 0
            return buildString { lines.forEach { l -> val x = l.trim(); append(x); append(if (x.isEmpty() || x.length < wide * 0.8f && ENDS.containsMatchIn(x)) '\n' else ' ') } }
        }

        fun sentences(p: String): List<String> {
            val out = ArrayList<String>(); var from = 0
            END.findAll(p).forEach { m ->
                val e = m.range.last + 1
                val next = p.drop(e).trimStart().trimStart('"', '\'', '(').firstOrNull()
                val word = p.take(m.range.first).takeLastWhile { !it.isWhitespace() }.trimStart('"', '(', '\'')
                val abbreviation = p[m.range.first] == '.' && (word.lowercase() in SHORTS || word.length == 1 && word[0].isUpperCase() && word != "I")
                if (next != null && !next.isLowerCase() && !abbreviation) { out += p.substring(from, e).trim(); from = e }
            }
            if (from < p.length) out += p.substring(from).trim()
            // tiny sentences sound better together with their neighbour
            val joined = ArrayList<String>()
            out.filter { it.isNotEmpty() }.forEach { s -> val l = joined.lastOrNull(); if (l != null && (l.length < 28 || s.length < 16) && l.length + s.length < 170) joined[joined.size - 1] = "$l $s" else joined += s }
            return joined
        }

        /** written signs as spoken ones */
        fun say(s: String): String = s.replace(ROMAN) { m -> m.groupValues[1] + " " + roman(m.groupValues[2].uppercase()) }
            .replace(Regex("\\bMrs\\."), "Missus").replace(Regex("\\bMr\\."), "Mister").replace(Regex("\\bDr\\."), "Doctor").replace(Regex("\\bProf\\."), "Professor").replace(Regex("\\bSt\\.(?= \\p{Lu})"), "Saint").replace(Regex("\\bMs\\."), "Ms")
            .replace(Regex("\\s*[\u2014\u2013]\\s*|\\s+-+\\s+|--+"), ", ").replace(" ,", ",").replace("&", " and ").replace(Regex("[*_#~|<>{}\\[\\]]"), "").replace("https://", "").let(Spoken::numbers).replace(Regex("\\s+"), " ").trim()
        private fun roman(r: String): Int { val v = r.map { mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100)[it] ?: 0 }; return v.indices.sumOf { i -> if (i + 1 < v.size && v[i] < v[i + 1]) -v[i] else v[i] } }
    }
}
