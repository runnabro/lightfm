package com.lightfm.radio

/**
 * ICY `StreamTitle` is supposed to be "Artist - Track". A lot of Icecast / Triton / iHeart
 * mounts stuff extra key=value fields into the same string (`iTunesTrackId="0"`, `song_spot="M"`,
 * `StreamUrl='…'`). Those should not marquee.
 *
 * Artist often lives in a sibling field (`artist="…"` / ID3 on the queue item) while `text` /
 * `title` is only the song. Join those so the bar does not drop the artist the lock screen shows.
 */
internal fun displayIcyTitle(
    raw: String?,
    station: Station? = null,
    itemArtist: String? = null,
): String? {
    if (isIcyAd(raw)) return null
    if (raw.isNullOrBlank() && itemArtist.isNullOrBlank()) return null
    val fromIcy = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { extractedTitle(it) }
        ?.let { stripKeyValues(it) }
        ?.replace(WHITESPACE, " ")
        ?.trim()
        ?.trim(*TITLE_TRIM_CHARS)
        ?.trim()
        ?.takeUnless { it.isEmpty() || isJunkToken(it) }
    return mergeArtist(fromIcy, itemArtist, station)
}

private val WHITESPACE = Regex("""\s+""")
private val TITLE_TRIM_CHARS = charArrayOf(' ', '-', '–', '—', '|', ';', ',', ':', '/', '\\')

/** `StreamTitle='…';` / `itunesTrackId="0"` / leftover machine fields after artist/title are taken. */
private val KEY_VALUE = Regex(
    """(?i)\b[A-Za-z_][\w.]*\s*=\s*(?:"[^"]*"|'[^']*'|[^\s;]+)[;\s]*""",
)

/** Triton/iHeart cart: `song_spot="A"`, `songtype=A`, or a title that is only an ad label. */
internal fun isIcyAd(raw: String?): Boolean {
    if (raw.isNullOrBlank()) return false
    val spot = icyField(raw, "song_spot") ?: icyField(raw, "songtype")
    if (spot.equals("A", ignoreCase = true)) return true
    val song = icyField(raw, "title") ?: icyField(raw, "text")
    val artist = icyField(raw, "artist")
    return isAdLabel(song) || isAdLabel(artist) || isAdLabel(extractedTitle(raw))
}

private fun isAdLabel(value: String?): Boolean {
    val folded = value?.let(::foldIcy)?.takeIf { it.isNotEmpty() } ?: return false
    return folded in AD_LABELS
}

private val AD_LABELS = setOf(
    "ad",
    "adbreak",
    "adbreakend",
    "adbreakstart",
    "advert",
    "advertisement",
    "commercial",
    "endbreak",
    "spotblock",
    "spotblockend",
)

private fun extractedTitle(source: String): String {
    val body = icyField(source, "StreamTitle") ?: source
    val artist = icyField(body, "artist")
    val song = icyField(body, "title") ?: icyField(body, "text")
    return when {
        !artist.isNullOrBlank() || !song.isNullOrBlank() ->
            mergeArtist(song, artist, station = null) ?: song ?: artist ?: body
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

private fun stripKeyValues(source: String): String = source.replace(KEY_VALUE, " ")

private fun mergeArtist(title: String?, artist: String?, station: Station?): String? {
    val cleanedTitle = title?.let { dropStationBranding(it, station) }
        ?.takeUnless { isJunkToken(it) }
    val cleanedArtist = artist?.trim()?.takeIf { it.isNotBlank() }
        ?.let { dropStationBranding(it, station) }
        ?.takeUnless { isJunkToken(it) }
    return when {
        cleanedArtist.isNullOrBlank() -> cleanedTitle
        cleanedTitle.isNullOrBlank() -> null
        titleAlreadyHasArtist(cleanedTitle, cleanedArtist) -> cleanedTitle
        else -> "$cleanedArtist - $cleanedTitle"
    }
}

/**
 * The queue item's metadata title is the station name, and a lot of mounts also send that
 * same string as StreamTitle until a song cue. Neither should marquee.
 */
private fun dropStationBranding(title: String, station: Station?): String? {
    if (station == null) return title
    val brands = listOfNotNull(
        station.name.takeIf { it.isNotBlank() },
        station.callSign?.takeIf { it.isNotBlank() },
    )
    var current = title
    for (brand in brands) {
        val foldedBrand = foldIcy(brand)
        if (foldedBrand.isEmpty()) continue
        if (foldIcy(current) == foldedBrand) return null
        val rest = stripBrandPrefix(current, brand) ?: continue
        val next = rest.trim().trim(*TITLE_TRIM_CHARS).trim()
        if (next.isEmpty() || foldIcy(next) == foldedBrand) return null
        current = next
    }
    return current
}

private fun titleAlreadyHasArtist(title: String, artist: String): Boolean {
    if (foldIcy(title) == foldIcy(artist)) return true
    return stripBrandPrefix(title, artist) != null
}

private fun stripBrandPrefix(title: String, brand: String): String? {
    if (!title.startsWith(brand, ignoreCase = true)) return null
    val rest = title.substring(brand.length)
    if (rest.isEmpty()) return ""
    val first = rest.first()
    if (!first.isWhitespace() && first !in TITLE_TRIM_CHARS) return null
    return rest
}

private fun foldIcy(value: String): String =
    value.filter { it.isLetterOrDigit() }.lowercase()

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
