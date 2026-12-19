package com.thelightphone.sdk.audio

/**
 * LightFM overlay: one now-playing line for the lock screen and [LightStreamMetadata.title].
 * Strips Triton/iHeart machine fields and joins artist + song so those surfaces cannot diverge.
 */
internal fun icyNowPlayingLine(raw: String?, itemArtist: String? = null): String? {
    if (raw.isNullOrBlank() && itemArtist.isNullOrBlank()) return null
    val fromIcy = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { extractedTitle(it) }
        ?.let { stripKeyValues(it) }
        ?.replace(ICY_WHITESPACE, " ")
        ?.trim()
        ?.trim(*ICY_TRIM)
        ?.trim()
        ?.takeUnless { it.isEmpty() || isIcyJunkToken(it) }
    return mergeIcyArtist(fromIcy, itemArtist)
}

private val ICY_WHITESPACE = Regex("""\s+""")
private val ICY_TRIM = charArrayOf(' ', '-', '–', '—', '|', ';', ',', ':', '/', '\\')
private val ICY_KEY_VALUE = Regex(
    """(?i)\b[A-Za-z_][\w.]*\s*=\s*(?:"[^"]*"|'[^']*'|[^\s;]+)[;\s]*""",
)

private fun extractedTitle(source: String): String {
    val body = icyField(source, "StreamTitle") ?: source
    val artist = icyField(body, "artist")
    val song = icyField(body, "title") ?: icyField(body, "text")
    return when {
        !artist.isNullOrBlank() || !song.isNullOrBlank() ->
            mergeIcyArtist(song, artist) ?: song ?: artist ?: body
        else -> body
    }
}

private fun icyField(source: String, name: String): String? {
    Regex(
        """(?i)\b${Regex.escape(name)}\s*=\s*(['"])(.*?)\1""",
        RegexOption.DOT_MATCHES_ALL,
    ).find(source)?.groupValues?.get(2)?.trim()?.ifEmpty { null }?.let { return it }
    Regex("""(?i)<${Regex.escape(name)}>([^<]+)</${Regex.escape(name)}>""")
        .find(source)?.groupValues?.get(1)?.trim()?.ifEmpty { null }?.let { return it }
    return Regex(
        """(?i)\b${Regex.escape(name)}\s*=\s*([^"';<\s][^;]*?)(?=[;,]|\s+[A-Za-z_][\w.]*\s*=|\s*$)""",
    ).find(source)?.groupValues?.get(1)?.trim()?.ifEmpty { null }
}

private fun stripKeyValues(source: String): String = source.replace(ICY_KEY_VALUE, " ")

private fun mergeIcyArtist(title: String?, artist: String?): String? {
    val cleanedTitle = title?.trim()?.takeIf { it.isNotEmpty() && !isIcyJunkToken(it) }
    val cleanedArtist = artist?.trim()?.takeIf { it.isNotEmpty() && !isIcyJunkToken(it) }
    return when {
        cleanedArtist == null -> cleanedTitle
        cleanedTitle == null -> null
        titleAlreadyHasArtist(cleanedTitle, cleanedArtist) -> cleanedTitle
        else -> "$cleanedArtist - $cleanedTitle"
    }
}

private fun titleAlreadyHasArtist(title: String, artist: String): Boolean {
    if (foldIcy(title) == foldIcy(artist)) return true
    if (!title.startsWith(artist, ignoreCase = true)) return false
    val rest = title.substring(artist.length)
    if (rest.isEmpty()) return true
    val first = rest.first()
    return first.isWhitespace() || first in ICY_TRIM
}

private fun foldIcy(value: String): String =
    value.filter { it.isLetterOrDigit() }.lowercase()

private fun isIcyJunkToken(value: String): Boolean {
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
