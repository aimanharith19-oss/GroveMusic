package com.grove.music

/** numbers, money, dates and times as words, the British way */
object Spoken {
    private val ONES = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    fun words(n: Long): String = when {
        n < 20 -> ONES[n.toInt()]
        n < 100 -> TENS[(n / 10).toInt()] + if (n % 10 > 0) "-" + ONES[(n % 10).toInt()] else ""
        n < 1000 -> ONES[(n / 100).toInt()] + " hundred" + if (n % 100 > 0) " and " + words(n % 100) else ""
        n < 1_000_000 -> words(n / 1000) + " thousand" + tail(n % 1000)
        n < 1_000_000_000 -> words(n / 1_000_000) + " million" + tail(n % 1_000_000)
        n < 1_000_000_000_000 -> words(n / 1_000_000_000) + " billion" + tail(n % 1_000_000_000)
        else -> n.toString().map { ONES[it - '0'] }.joinToString(" ")
    }
    private fun tail(n: Long) = if (n == 0L) "" else (if (n < 100) " and " else " ") + words(n)
    private fun year(n: Int): String = if (n in 2000..2009 || n % 1000 == 0) words(n.toLong()) else words((n / 100).toLong()) + when { n % 100 == 0 -> " hundred"; n % 100 < 10 -> " oh " + ONES[n % 100]; else -> " " + words((n % 100).toLong()) }
    private fun nth(n: Long): String { val w = words(n); val cut = maxOf(w.lastIndexOf(' '), w.lastIndexOf('-')) + 1; val l = w.substring(cut)
        return w.take(cut) + (mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")[l] ?: if (l.endsWith("y")) l.dropLast(1) + "ieth" else l + "th") }
    private fun plain(s: String): String { val x = s.replace(",", ""); val whole = x.substringBefore('.'); val part = x.substringAfter('.', "")
        val w = whole.toLongOrNull()?.let(::words) ?: whole.map { ONES[it - '0'] }.joinToString(" ")
        return if (part.isEmpty()) w else w + " point " + part.map { ONES[it - '0'] }.joinToString(" ") }
    private fun one(w: String) = w == "one"

    private const val NUM = "\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?"
    private val MONEY = Regex("(RM|[\u00A3$\u20AC])\\s?($NUM)( (?:million|billion|thousand))?")
    private val TIME = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val NTH = Regex("\\b(\\d{1,6})(?:st|nd|rd|th)\\b", RegexOption.IGNORE_CASE)
    private val DECADE = Regex("\\b(1[1-9]|20)(\\d)0'?s\\b")
    private val YEAR = Regex("(?<![\\d,.])(1[1-9]\\d\\d|20\\d\\d)(?![\\d]|[,.]\\d)")
    private val ANY = Regex(NUM)

    fun numbers(t: String): String {
        if (t.none { it.isDigit() }) return t
        return t.replace(MONEY) { m ->
            val v = m.groupValues[2].replace(",", ""); val big = m.groupValues[3]
            val (unit, small) = when (m.groupValues[1]) { "\u00A3" -> "pound" to "pence"; "$" -> "dollar" to "cents"; "\u20AC" -> "euro" to "cents"; else -> "ringgit" to "sen" }
            val whole = v.substringBefore('.'); val part = v.substringAfter('.', "")
            val w = plain(whole); val name = if (one(w) && big.isEmpty() || unit == "ringgit") unit else unit + "s"
            if (big.isNotEmpty()) plain(v) + big + " " + name else w + " " + name + if (part.length == 2 && part != "00") " and " + words(part.toLong()) + " " + small else ""
        }.replace(TIME) { m -> val h = m.groupValues[1].toLong(); val q = m.groupValues[2].toLong(); words(h) + when { q == 0L -> " o'clock"; q < 10 -> " oh " + words(q); else -> " " + words(q) } }
            .replace(NTH) { nth(it.groupValues[1].toLong()) }
            .replace(DECADE) { m -> val y = year((m.groupValues[1] + m.groupValues[2] + "0").toInt()); if (y.endsWith("y")) y.dropLast(1) + "ies" else y + "s" }
            .replace(YEAR) { year(it.value.toInt()) }.replace("%", " per cent").replace(ANY) { plain(it.value) }
    }
}
