package com.grove.music

/** Adult content is hidden everywhere, with no way to show it. */
object Adult {
    private val nameWords = Regex("""(?i)(^|[\s._\-\[(])(xxx|porn|porno|hentai|jav|nsfw|onlyfans|brazzers|bangbros|pornhub|xvideos|erotic|erotica|18\+)([\s._\-\])]|$)""")

    /** a file or folder name that says it's adult */
    fun isAdultName(name: String?): Boolean = name != null && nameWords.containsMatchIn(name)

}
