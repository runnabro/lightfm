package com.lightfm.radio

import java.text.Normalizer

/** A known public stream (brand name + HTTPS URL) for a call sign, from the bundled override map. */
data class StreamOverride(val url: String, val name: String)

/**
 * Bundled call-sign → public-stream map (`iheart_streams.txt`, `CALL\turl\tname`). Resolved offline
 * from broadcaster catalogs; covers the big commercial FM brands (iHeart/Audacy/Cumulus) that the
 * open directories don't carry. These are the broadcasters' own public simulcast URLs.
 */
object StreamOverrides {

    private val AM_SUFFIX = Regex("""\s*\(AM\)\s*$""", RegexOption.IGNORE_CASE)
    private val COMBINING = Regex("\\p{M}+")
    private val FM_SUFFIX = Regex("""\s*\(FM\)\s*$""", RegexOption.IGNORE_CASE)
    private val NON_LETTER_OR_DIGIT = Regex("[^\\p{L}\\p{N}]")

    /** Keys for brand names and US call signs: strip accents/punctuation, keep letters in any script. */
    fun streamKey(raw: String): String {
        val folded = Normalizer.normalize(raw.uppercase(), Normalizer.Form.NFD).replace(COMBINING, "")
        return folded.replace(NON_LETTER_OR_DIGIT, "")
    }

    /** Like [streamKey] but strips Ofcom-style suffixes before matching Radio Browser titles. */
    fun matchKey(raw: String): String {
        var s = raw.trim()
        s = s.replace(FM_SUFFIX, "")
        s = s.replace(AM_SUFFIX, "")
        return streamKey(s)
    }

    fun parse(bytes: ByteArray?): Map<String, StreamOverride> {
        if (bytes == null) return emptyMap()
        val text = String(bytes, Charsets.UTF_8)
        val map = HashMap<String, StreamOverride>(text.length / 40 + 1)
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            parseLine(text, start, end)?.let { (key, override) -> map[key] = override }
            start = end + 1
        }
        return map
    }

    private fun parseLine(text: String, start: Int, endExclusive: Int): Pair<String, StreamOverride>? {
        val end = if (endExclusive > start && text[endExclusive - 1] == '\r') endExclusive - 1 else endExclusive
        val t1 = text.indexOf('\t', start, end) ?: return null
        if (t1 == start) return null
        val t2 = text.indexOf('\t', t1 + 1, end)
        val urlEnd = t2 ?: end
        val url = text.substring(t1 + 1, urlEnd).trim()
        if (!url.startsWith("https://")) return null
        val key = streamKey(text.substring(start, t1))
        if (key.isEmpty()) return null
        val name = if (t2 != null) text.substring(t2 + 1, end).trim() else text.substring(start, t1).trim()
        return key to StreamOverride(url, name)
    }
}
