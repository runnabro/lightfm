package com.lightfm.radio

/**
 * ICY `StreamTitle` is supposed to be "Artist - Track". A lot of Icecast / Triton / iHeart
 * mounts stuff extra key=value fields into the same string (`iTunesTrackId="0"`, `song_spot="M"`,
 * `StreamUrl='…'`). Those should not marquee.
 */
internal fun displayIcyTitle(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val source = raw.trim()
    val extracted = quotedField(source, "StreamTitle")
        ?: quotedField(source, "text")
        ?: artistAndTitle(source)
        ?: source
    val cleaned = stripKeyValues(extracted)
        .replace(WHITESPACE, " ")
        .trim()
        .trim(*TITLE_TRIM_CHARS)
        .trim()
    if (cleaned.isEmpty() || isJunkToken(cleaned)) return null
    return cleaned
}

private val WHITESPACE = Regex("""\s+""")
private val TITLE_TRIM_CHARS = charArrayOf(' ', '-', '–', '—', '|', ';', ',', ':', '/', '\\')

/** `StreamTitle='…';` / `itunesTrackId="0"` / `artist=Beatles` */
private val KEY_VALUE = Regex(
    """(?i)\b[A-Za-z_][\w.]*\s*=\s*(?:"[^"]*"|'[^']*'|[^\s;]+)[;\s]*""",
)

private fun quotedField(source: String, name: String): String? {
    val match = Regex(
        """(?i)\b${Regex.escape(name)}\s*=\s*(['"])(.*?)\1""",
        RegexOption.DOT_MATCHES_ALL,
    ).find(source) ?: return null
    val value = match.groupValues[2].trim()
    return value.ifEmpty { null }
}

private fun artistAndTitle(source: String): String? {
    val artist = quotedField(source, "artist")
    val title = quotedField(source, "title")
    return when {
        !artist.isNullOrBlank() && !title.isNullOrBlank() -> "$artist - $title"
        !title.isNullOrBlank() -> title
        !artist.isNullOrBlank() -> artist
        else -> null
    }
}

private fun stripKeyValues(source: String): String = source.replace(KEY_VALUE, " ")

private fun isJunkToken(value: String): Boolean {
    val compact = value.filter { it.isLetterOrDigit() }
    if (compact.isEmpty()) return true
    val lower = compact.lowercase()
    return lower.contains("itunes") ||
        lower.contains("trackid") ||
        lower.contains("mediabase") ||
        lower.contains("amgtrack") ||
        lower.contains("amgartist") ||
        lower.contains("streamurl") ||
        lower.contains("songspot")
}
