package com.lightfm.radio

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
private data class ServerDto(val name: String? = null)

@Serializable
private data class StationDto(
    val stationuuid: String = "",
    val name: String = "",
    @SerialName("url_resolved") val urlResolved: String = "",
    val codec: String? = null,
    val bitrate: Int = 0,
    val tags: String? = null,
    @SerialName("geo_lat") val geoLat: Double? = null,
    @SerialName("geo_long") val geoLon: Double? = null,
) {
    fun toStationOrNull(am: Boolean = false, countryCode: String? = null): Station? {
        val url = normalizeStreamUrl(urlResolved, am = am) ?: return null
        val title = name.trim()
        if (stationuuid.isBlank() || title.isBlank()) return null
        if (am) {
            // Parsed kHz only, plus overlay MW brands that omit kHz (talkSPORT).
            // Unparsed rows never fill empty AM ticks. Sibling services (talkSPORT 2,
            // 5 Live Sports Extra) are dropped even when a kHz token is present.
            if (amMwBrandIsSibling(title, tags)) return null
            val khz = parseAmKhz(title, countryCode, tags)
            if (khz != null) {
                return Station(
                    stationuuid, title, url, codec, bitrate, tags, geoLat, geoLon,
                    frequency = khz.toDouble(),
                    frequencyKhz = khz,
                )
            }
            if (!amKeepUnparsedMwBrand(title, tags)) return null
            return Station(stationuuid, title, url, codec, bitrate, tags, geoLat, geoLon)
        }
        return Station(
            stationuuid, title, url, codec, bitrate, tags, geoLat, geoLon,
            parseFrequency(title),
        )
    }
}

// A real FM frequency embedded in the station name ("88.5 KQED", "NHK 82.5FM", "95.0").
// Requires a decimal so "Live 105" and other bare integers don't produce false hits.
private val FREQ_RE = Regex("""(?<!\d)(7[6-9]|8\d|9\d|10[0-8])\.(\d)(?!\d)""")

/** 3–4 digit integer not part of a decimal ("810 KSFO", not the 94 in "94.9"). */
private val AM_KHZ_TOKEN = Regex("""(?<![\d.])(\d{3,4})(?![\d.])""")

/** "AM", "kHz", "MW", "NewsRadio"; not the AM inside FAMILY / WHAM. */
private val AM_STRONG_CONTEXT = Regex("""(?<![A-Z])(?:AM|KHZ|MW|NEWSRADIO)(?![A-Z])""")

/** "News/Talk" / "City News" parse context; not enough to override an `fm` tag on compact FM digits. */
private val AM_NEWS_CONTEXT = Regex("""(?<![A-Z])(?:NEWSTALK|NEWS)(?![A-Z])""")

/** Optional -AM only. -FM is not AM evidence ("3MBS-FM 1035"). Space/en-dash + FM is handled in [callHasAttachedFm]. */
private const val AM_CALL_SUFFIX = """(?:-AM)?(?!-FM)"""

/** Conflict detection still sees -FM / compact FM calls (WXXI-FM, WXXIFM vs WLID). */
private const val AM_CALL_SUFFIX_ANY = """(?:-AM|-FM|AM|FM)?"""

/**
 * US-style K/W calls. Left lookbehind is letters only so digit-prefixed titles
 * ("810KSFO") still parse. Complete tokens only (KJR, not the KJR inside KJRG).
 */
private val AM_KW_CALL = Regex("""(?<![A-Z])[KW][A-Z]{2,3}$AM_CALL_SUFFIX(?![A-Z])""")

/**
 * Canadian prefixes CF/CH/CJ/CK/CB plus CI except CITY. Stricter left boundary
 * so digits cannot glue a C-word onto a kHz. Market-scoped to CA.
 */
private val AM_CA_CALL = Regex("""(?<![A-Z0-9])C(?:B|F|H|J|K|I(?!TY))[A-Z]{1,2}$AM_CALL_SUFFIX(?![A-Z])""")

/** Mexican XE calls. Market-scoped to MX. */
private val AM_MX_CALL = Regex("""(?<![A-Z0-9])XE[A-Z]{0,3}$AM_CALL_SUFFIX(?![A-Z])""")

/** Japanese JO calls (JOAK). Market-scoped to JP. */
private val AM_JP_CALL = Regex("""(?<![A-Z0-9])JO[A-Z]{2,3}$AM_CALL_SUFFIX(?![A-Z])""")

/** Australian numeric calls (2GB, 3AW). Market-scoped to AU. */
private val AM_AU_CALL = Regex("""(?<![A-Z0-9])[2-8][A-Z]{2,3}$AM_CALL_SUFFIX(?![A-Z])""")

private val AM_KW_CALL_ANY = Regex("""(?<![A-Z])[KW][A-Z]{2,3}$AM_CALL_SUFFIX_ANY(?![A-Z])""")
private val AM_CA_CALL_ANY = Regex("""(?<![A-Z0-9])C(?:B|F|H|J|K|I(?!TY))[A-Z]{1,2}$AM_CALL_SUFFIX_ANY(?![A-Z])""")
private val AM_MX_CALL_ANY = Regex("""(?<![A-Z0-9])XE[A-Z]{0,3}$AM_CALL_SUFFIX_ANY(?![A-Z])""")
private val AM_JP_CALL_ANY = Regex("""(?<![A-Z0-9])JO[A-Z]{2,3}$AM_CALL_SUFFIX_ANY(?![A-Z])""")
private val AM_AU_CALL_ANY = Regex("""(?<![A-Z0-9])[2-8][A-Z]{2,3}$AM_CALL_SUFFIX_ANY(?![A-Z])""")

/** KHZ matches the K/W call pattern; it is a unit, not a licensee. */
private val AM_NOT_CALL_TOKENS = setOf("KHZ", "KHZAM", "KHZFM")

/**
 * Known Region 1 MW brands next to on-grid kHz ("Talksport 1089", "LBC 1152",
 * "Lyca Gold 1035"). Not FM/POP/any letters.
 */
private val AM_MW_BRAND = Regex(
    """(?<![A-Z0-9])(?:TALKSPORT|LBC|LYCA(?:\s+GOLD)?|BBC\s+RADIO\s+5\s+LIVE|NHK\s+(?:RADIO\s+1|AM)|ABC(?:\s+RADIO)?\s+SYDNEY)(?![A-Z0-9])""",
)

/**
 * Overlay MW brands that still stream when Radio Browser omits kHz ("talkSPORT",
 * "BBC Radio 5 Live (128k)"). Not talkSPORT 2 / BBC Radio 5 Live Sports Extra.
 * Bitrate/codec decorations such as (128k) are allowed; (2) and (Sports Extra) are not.
 */
private const val AM_UNPARSED_DECORATION =
    """(?:\s*\((?:\d+\s*K(?:BPS)?|AAC|MP3|OGG|OPUS)(?:\s+(?:AAC|MP3|OGG|OPUS))?\))?"""
private val AM_UNPARSED_TALKSPORT = Regex("""^TALKSPORT$AM_UNPARSED_DECORATION\s*$""")
private val AM_UNPARSED_BBC5 = Regex("""^BBC\s+RADIO\s+5\s+LIVE$AM_UNPARSED_DECORATION\s*$""")
private const val AM_NHKR1_PLACE =
    """(?:JO[A-Z]{2,3}(?:-AM|AM)?|TOKYO|SAPPORO|SENDAI|NAGOYA|OSAKA|HIROSHIMA|MATSUYAMA|FUKUOKA|東京|札幌|仙台|名古屋|大阪|広島|松山|福岡)"""
private val AM_UNPARSED_NHKR1 = Regex(
    """^NHK\s+(?:RADIO\s+1|AM)(?![A-Z0-9])(?:\s+$AM_NHKR1_PLACE){0,2}(?:\s+WEB)?$AM_UNPARSED_DECORATION\s*$""",
)

/**
 * Sibling MW services that must not attach to the primary overlay licensee.
 * talkSPORT 2 / (2) / XTRA, not talkSPORT 1089 (on-grid kHz). BBC 5 Live Sports Extra,
 * including parenthesized and kHz-prefixed titles.
 */
private val AM_MW_SIBLING = Regex(
    """TALKSPORT\s*(?:\(\s*\d{1,2}\s*\)|\d{1,2}(?!\d)|XTRA)|BBC\s+RADIO\s+5\s+LIVE\s*(?:SPORTS\s+EXTRA|\(\s*SPORTS\s+EXTRA\s*\))""",
)

internal fun amMwBrandIsSibling(name: String, tags: String? = null): Boolean {
    val n = name.uppercase()
    val tagText = tags?.uppercase().orEmpty()
    return AM_MW_SIBLING.containsMatchIn(n) || AM_MW_SIBLING.containsMatchIn(tagText)
}

/** "FM" next to a kHz token; that number is a compact/FM label, not AM. */
private val FM_LABEL = Regex("""(?<![A-Z])FM(?![A-Z])""")

private const val YEAR_MAX = 2099
private const val YEAR_MIN = 1900

/** Compact FM branding digits (87.5–108.0) that also sit on MW grids (1035 = 103.5 / 1035 kHz). */
private val COMPACT_FM_DIGITS = 875..1080

/** `/` and `|` split simulcast titles so an FM label does not veto the AM segment. */
private val FM_SEGMENT_BREAKS = charArrayOf('/', '|')

/**
 * Merge a nationwide Radio Browser pool after a state filter when:
 * - GB/IE (and any market with extra name queries) always need nationals alongside locals, or
 * - a 0.1 MHz dial got too few *streamable* state hits to cover the band (Tokyo ≈ 40 HTTPS
 *   streams packed from 76.0, so 80.0 is empty/static). Raw Radio Browser rows include HTTP
 *   Icecast that [normalizeStreamUrl] drops — those must not inflate the threshold. US 200 kHz
 *   markets stay state-only.
 */
internal fun shouldAbsorbCountryPool(
    state: String?,
    extraQueries: Boolean,
    streamableCount: Int,
    dialCap: Int,
    stepMhz: Double,
    thinGrid: Boolean = stepMhz <= 0.1,
): Boolean {
    if (state.isNullOrBlank()) return false
    if (extraQueries) return true
    return streamableCount < dialCap && thinGrid
}

internal fun parseFrequency(name: String): Double? {
    val m = FREQ_RE.find(name) ?: return null
    val f = m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
    return if (f in 76.0..108.0) f else null
}

/**
 * Integer kHz from an AM title ("810 KSFO", "CJOB 680", "Talksport 1089", "909 kHz").
 * A complete call anywhere in the title is enough ("CFTR City News 680") — kHz
 * need not touch the call. FM decimals ("94.9"), compact FM ("949", "FM 999"),
 * years, -FM calls, numbers labeled FM ("3MBS 1035 FM", "1035 3MBS FM",
 * "1035 3MBS–FM"), and street numbers without AM / kHz / call-sign / News
 * (or a known Region 1 MW brand) context are not AM. Compact-FM-range kHz
 * with an `fm` tag need independent AM evidence (`mw` / `AM`), not a call
 * sign alone. New call patterns are market-scoped; K/W stays global. Does
 * not write AM as 0.61 into [Station.frequency].
 */
internal fun parseAmKhz(
    name: String,
    amGrid: AmGrid,
    countryCode: String? = null,
    tags: String? = null,
): Int? {
    if (amMwBrandIsSibling(name, tags)) return null
    val n = name.uppercase()
    val tagText = tags?.uppercase().orEmpty()
    val hasStrongAmContext =
        AM_STRONG_CONTEXT.containsMatchIn(n) || AM_STRONG_CONTEXT.containsMatchIn(tagText)
    val hasNewsContext =
        AM_NEWS_CONTEXT.containsMatchIn(n) || AM_NEWS_CONTEXT.containsMatchIn(tagText)
    val hasAmContext = hasStrongAmContext || hasNewsContext
    val tagHasFm = FM_LABEL.containsMatchIn(tagText)
    val callRanges = amCallRanges(n, countryCode)
    val amEvidenceCalls = callRanges.filterNot { callHasAttachedFm(n, it) }
    val hasCall = amEvidenceCalls.isNotEmpty()
    val brandRanges = if (amGrid.stepKhz == 9) {
        AM_MW_BRAND.findAll(n).map { it.range }.toList()
    } else {
        emptyList()
    }
    val tagHasBrand = amGrid.stepKhz == 9 && AM_MW_BRAND.containsMatchIn(tagText)
    val fmRanges = FM_LABEL.findAll(n).map { it.range }.toList()
    for (m in AM_KHZ_TOKEN.findAll(n)) {
        val khz = m.groupValues[1].toInt()
        if (khz in YEAR_MIN..YEAR_MAX) continue
        if (!amGrid.contains(khz)) continue
        if (fmRanges.any { fmLabelVetoesKhz(n, m.range, it, callRanges) }) continue
        val nearBrand = brandRanges.any { rangesTouchOnlyBySeparator(n, m.range, it) } || tagHasBrand
        if (!hasAmContext && !hasCall && !nearBrand) continue
        if (khz in COMPACT_FM_DIGITS && tagHasFm && !hasStrongAmContext) continue
        return khz
    }
    return null
}

internal fun parseAmKhz(name: String, countryCode: String?, tags: String? = null): Int? =
    parseAmKhz(name, AmGrid.forCountry(countryCode), countryCode, tags)

/** talkSPORT / BBC Radio 5 Live titles with no kHz stay in the AM pool for overlay attach. */
internal fun amKeepUnparsedMwBrand(name: String, tags: String? = null): Boolean {
    if (amMwBrandIsSibling(name, tags)) return false
    val n = name.uppercase().trim()
    val tagText = tags?.uppercase()?.trim().orEmpty()
    if (AM_UNPARSED_TALKSPORT.matches(n) || AM_UNPARSED_BBC5.matches(n) ||
        AM_UNPARSED_NHKR1.matches(n)
    ) {
        return true
    }
    return AM_UNPARSED_TALKSPORT.matches(tagText) || AM_UNPARSED_BBC5.matches(tagText) ||
        AM_UNPARSED_NHKR1.matches(tagText)
}

/**
 * Complete AM call tokens in a Radio Browser title. Used to refuse unique-on-channel
 * attach when the row names a different licensee (WXXI vs WLID, KJRG vs KJR).
 * Includes -FM and compact FM calls (WXXIFM); excludes the unit KHZ.
 */
internal fun amCompleteCallTokens(text: String): Set<String> {
    val n = text.uppercase()
    val out = LinkedHashSet<String>()
    fun add(re: Regex) {
        for (m in re.findAll(n)) {
            val base = UsFmStreamRules.callBase(m.value)
            if (base.length >= 3 && base !in AM_NOT_CALL_TOKENS) out.add(base)
        }
    }
    add(AM_KW_CALL_ANY)
    add(AM_CA_CALL_ANY)
    add(AM_MX_CALL_ANY)
    add(AM_JP_CALL_ANY)
    add(AM_AU_CALL_ANY)
    return out
}

/** K/W everywhere; CA/MX/JP/AU calls only in those markets. */
private fun amCallRanges(text: String, countryCode: String?): List<IntRange> {
    val cc = countryCode?.uppercase()
    val ranges = mutableListOf<IntRange>()
    AM_KW_CALL.findAll(text).mapTo(ranges) { it.range }
    when (cc) {
        "CA" -> AM_CA_CALL.findAll(text).mapTo(ranges) { it.range }
        "MX" -> AM_MX_CALL.findAll(text).mapTo(ranges) { it.range }
        "JP" -> AM_JP_CALL.findAll(text).mapTo(ranges) { it.range }
        "AU" -> AM_AU_CALL.findAll(text).mapTo(ranges) { it.range }
    }
    return ranges
}

/** Characters strictly between two ranges, or null when they overlap. */
private fun spanBetween(a: IntRange, b: IntRange): IntRange? = when {
    a.last < b.first -> (a.last + 1) until b.first
    b.last < a.first -> (b.last + 1) until a.first
    else -> null
}

/** True when only whitespace/punctuation sits between two spans ("810 KSFO", "KSFO-AM 810"). */
private fun rangesTouchOnlyBySeparator(text: String, a: IntRange, b: IntRange): Boolean {
    val gap = spanBetween(a, b) ?: return true
    if (gap.isEmpty()) return true
    return text.substring(gap.first, gap.last + 1).none { it.isLetterOrDigit() }
}

/** `/` and `|` split AM/FM simulcast titles into separate labels. */
private fun sameFmSegment(text: String, a: IntRange, b: IntRange): Boolean {
    val gap = spanBetween(a, b) ?: return true
    if (gap.isEmpty()) return true
    return text.substring(gap.first, gap.last + 1).indexOfAny(FM_SEGMENT_BREAKS) < 0
}

/** FM glued to a call with a dash, en-dash, em-dash, or space ("3MBS FM", "3MBS–FM"). */
internal fun callHasAttachedFm(text: String, call: IntRange): Boolean =
    FM_LABEL.findAll(text).any { fm ->
        sameFmSegment(text, call, fm.range) && rangesTouchOnlyBySeparator(text, call, fm.range)
    }

/**
 * FM veto stays in the same `/` or `|` segment so `AM 810 / FM 99.9` and
 * `AM 810 | FM 99.9` still yield 810. A call between the number and `FM`
 * (`1035 3MBS FM`) still counts as FM evidence.
 */
private fun fmLabelVetoesKhz(
    text: String,
    khzRange: IntRange,
    fmRange: IntRange,
    callRanges: List<IntRange>,
): Boolean {
    if (!sameFmSegment(text, khzRange, fmRange)) return false
    if (rangesTouchOnlyBySeparator(text, khzRange, fmRange)) return true
    val gap = spanBetween(khzRange, fmRange) ?: return true
    return callRanges.any { call ->
        call.first >= gap.first && call.last <= gap.last &&
            rangesTouchOnlyBySeparator(text, call, fmRange)
    }
}

/** Dial cap for the Radio Browser pool: 200 kHz FM, 0.1 MHz FM, or AM MW. */
internal fun radioBrowserDialCap(countryCode: String?, am: Boolean = false): Int {
    if (am) return RadioBrowserClient.AM_DIAL_CAP
    return if (DialGrid.forCountry(countryCode).step <= 0.1) {
        RadioBrowserClient.FINE_DIAL_CAP
    } else {
        RadioBrowserClient.DIAL_CAP
    }
}

internal fun extraQueriesFor(countryCode: String?, am: Boolean = false): List<String> =
    RadioBrowserClient.extraQueries(countryCode, am)

/** Radio Browser `tag` values that mean medium-wave AM. Exact match so "dreamwave" is not MW. */
internal val AM_RADIO_BROWSER_TAGS = listOf("mw", "am")

/** One Radio Browser pool search: HTTPS then HTTP, tagged AM before mixed. */
internal data class RadioBrowserPoolFetch(
    val httpsOnly: Boolean,
    val tag: String? = null,
)

/** Pool searches in precedence order. AM: mw/am tags then untagged popularity. */
internal fun radioBrowserPoolFetches(am: Boolean): List<RadioBrowserPoolFetch> = buildList {
    if (am) {
        for (tag in AM_RADIO_BROWSER_TAGS) {
            add(RadioBrowserPoolFetch(httpsOnly = true, tag = tag))
            add(RadioBrowserPoolFetch(httpsOnly = false, tag = tag))
        }
    }
    add(RadioBrowserPoolFetch(httpsOnly = true))
    add(RadioBrowserPoolFetch(httpsOnly = false))
}

/** In-flight pool GETs after the mirror is resolved. */
internal const val RADIO_BROWSER_POOL_FETCH_CONCURRENCY = 4

internal fun radioBrowserSearchParams(
    countryCode: String?,
    state: String?,
    limit: Int,
    httpsOnly: Boolean,
    tag: String? = null,
): String = buildList {
    if (!countryCode.isNullOrBlank()) add("countrycode=$countryCode")
    if (!state.isNullOrBlank()) add("state=${URLEncoder.encode(state.trim(), "UTF-8")}")
    add("hidebroken=true")
    if (httpsOnly) add("is_https=true")
    if (!tag.isNullOrBlank()) {
        add("tag=${URLEncoder.encode(tag.trim(), "UTF-8")}")
        add("tagExact=true")
    }
    add("order=votes")
    add("reverse=true")
    add("limit=$limit")
}.joinToString("&")

internal fun amKhzRange(countryCode: String?): Triple<Int, Int, Int> {
    val grid = AmGrid.forCountry(countryCode)
    return Triple(grid.minFreqKhz, grid.maxFreqKhz, grid.stepKhz)
}

/** Icecast/HLS mounts are often `http://` in Radio Browser; rewrite to HTTPS when the host speaks TLS. */
private val HTTP_UPGRADE_SUFFIXES = listOf(
    "abc.net.au",
    "akamaized.net",
    "audioxi.com",
    "bbcmedia.co.uk",
    "bbci.co.uk",
    "laut.fm",
    "leanstream.co",
    "musicradio.com",
    "drdi.st.nhk",
    "nhk.or.jp",
    "radiojar.com",
    "rte.ie",
    "securenetsystems.net",
    "sharp-stream.com",
    "streamabc.net",
    "streamguys.com",
    "streamguys.net",
    "streamguys1.com",
    "streamon.fm",
    "streamtheworld.com",
    "tritondigital.com",
)

/**
 * AM Icecast that still streams on HTTP only (no working TLS). Kept as `http://` when [am]
 * so HTTPS-first Radio Browser attach can use them; FM still drops these. Not a leftover pack.
 */
private val AM_HTTP_ICECAST_SUFFIXES = listOf(
    "serverroom.us",
    "shoutca.st",
)

private fun hostMatchesSuffix(host: String, suffixes: List<String>): Boolean =
    suffixes.any { host == it || host.endsWith(".$it") }

/** Host only — userinfo (`http://allowlisted@evil/`) must not spoof the suffix lists. */
private fun httpStreamHost(raw: String): String? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    return uri.host?.lowercase()?.takeIf { it.isNotEmpty() }
}

internal fun normalizeStreamUrl(raw: String, am: Boolean = false): String? {
    val u = raw.trim()
    if (u.startsWith("https://")) {
        // BBC master playlists on HTTPS often point at http:// variants — use Akamai leaf URLs when possible.
        if (u.contains("bbci.co.uk") && u.contains("/cf/bbc_radio_") && u.endsWith(".m3u8")) {
            return null
        }
        return u
    }
    if (!u.startsWith("http://")) return null
    val host = httpStreamHost(u) ?: return null
    if (hostMatchesSuffix(host, HTTP_UPGRADE_SUFFIXES)) {
        // Prefer Akamai HTTPS leaf playlists (stay on https through segments).
        if (host.contains("akamaized.net") && u.contains("isml/") && !u.contains("audio=") && !u.contains("audio%3d")) {
            return null
        }
        return "https://${u.removePrefix("http://")}"
    }
    if (am && hostMatchesSuffix(host, AM_HTTP_ICECAST_SUFFIXES)) return u
    return null
}

/**
 * Radio Browser (radio-browser.info) — free, no key. Resolves a mirror once, sends a
 * descriptive User-Agent (set on the shared [HttpClient]), and returns stations whose URLs
 * upgrade to HTTPS (or already are). AM may also keep HTTP Icecast on a TLS-broken allowlist.
 */
class RadioBrowserClient(private val http: HttpClient) {

    @Volatile private var mirror: String? = null

    private suspend fun mirror(): String {
        mirror?.let { return it }
        val resolved = runCatching {
            http.get("https://all.api.radio-browser.info/json/servers")
                .body<List<ServerDto>>()
                .mapNotNull { it.name }
                .map { "https://$it" }
                .randomOrNull()
        }.getOrNull() ?: FALLBACK_MIRROR
        mirror = resolved
        return resolved
    }

    /**
     * Local stations for a country/state. Fetches a popularity-ordered pool (including HTTP
     * Icecast that [normalizeStreamUrl] can upgrade), then — when the user's coordinates are
     * known — reorders nearest-first. AM also searches `tag=mw` / `tag=am` (exact) and MW name
     * extras (Talksport, BBC 5 Live, NHK Radio 1, 3AW, CJOB). Pass [am] to parse integer
     * kHz. FM extras (BBC 1–6, RTÉ) stay on the FM fetch.
     */
    suspend fun stations(
        countryCode: String?,
        state: String?,
        userLat: Double? = null,
        userLon: Double? = null,
        limit: Int = POOL_LIMIT,
        am: Boolean = false,
    ): List<Station> {
        val cc = countryCode?.uppercase()
        val extra = extraQueries(cc, am)
        val poolLimit = if (extra.isNotEmpty()) NAME_QUERY_POOL_LIMIT else limit
        val dialCap = radioBrowserDialCap(cc, am)
        mirror()

        val merged = LinkedHashMap<String, StationDto>()
        fun absorb(batch: List<StationDto>) {
            for (s in batch) {
                if (s.stationuuid.isNotBlank()) merged.putIfAbsent(s.stationuuid, s)
            }
        }
        // HTTPS-first so un-upgradable Icecast cannot consume the whole popularity cap.
        // Then HTTP for CDNs we can rewrite. Extra-query markets also pull a national pool.
        // AM adds exact mw/am tags before the mixed popularity list so MW rows are not
        // crowded out by FM titles that later fail parseAmKhz. Fetches run concurrently
        // after the mirror; results merge in request order so precedence is unchanged.
        suspend fun absorbPool(stateFilter: String?) {
            val fetches = radioBrowserPoolFetches(am)
            val batches = fetchConcurrent(fetches.size) { i ->
                val spec = fetches[i]
                searchPool(cc, stateFilter, poolLimit, spec.httpsOnly, spec.tag)
            }
            for (batch in batches) absorb(batch)
        }
        absorbPool(state)
        if (shouldAbsorbCountryPool(
                state,
                extraQueries = extra.isNotEmpty(),
                streamableCount = merged.values.count { it.toStationOrNull(am, cc) != null },
                dialCap = dialCap,
                stepMhz = DialGrid.forCountry(cc).step,
                thinGrid = am || DialGrid.forCountry(cc).step <= 0.1,
            )
        ) {
            absorbPool(null)
        }
        val extraBatches = fetchConcurrent(extra.size) { i ->
            searchByNameRaw(extra[i], limit = 20, httpsOnly = false, countryCode = cc)
        }
        for (batch in extraBatches) absorb(batch)
        val pool = merged.values.mapNotNull { it.toStationOrNull(am, cc) }
        return localFirst(pool, userLat, userLon).take(dialCap)
    }

    private suspend fun fetchConcurrent(
        count: Int,
        fetch: suspend (Int) -> List<StationDto>,
    ): List<List<StationDto>> {
        if (count == 0) return emptyList()
        return coroutineScope {
            val gate = Semaphore(RADIO_BROWSER_POOL_FETCH_CONCURRENCY)
            val jobs = List(count) { i ->
                async {
                    gate.withPermit {
                        try {
                            fetch(i)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }
            }
            jobs.map { it.await() }
        }
    }

    private suspend fun searchPool(
        countryCode: String?,
        state: String?,
        limit: Int,
        httpsOnly: Boolean,
        tag: String? = null,
    ): List<StationDto> {
        val params = radioBrowserSearchParams(countryCode, state, limit, httpsOnly, tag)
        return http.get("${mirror()}/json/stations/search?$params").body()
    }

    private suspend fun searchByNameRaw(
        name: String,
        limit: Int,
        httpsOnly: Boolean,
        countryCode: String? = null,
    ): List<StationDto> {
        val country = if (!countryCode.isNullOrBlank()) "&countrycode=$countryCode" else ""
        val https = if (httpsOnly) "&is_https=true" else ""
        return http.get(
            "${mirror()}/json/stations/search?name=${enc(name)}&hidebroken=true$https$country" +
                "&order=votes&reverse=true&limit=$limit",
        ).body()
    }

    // Stations with coordinates sorted nearest-first; the rest keep their popularity order after.
    private fun localFirst(stations: List<Station>, lat: Double?, lon: Double?): List<Station> {
        if (lat == null || lon == null) return stations
        val (located, unlocated) = stations.partition { it.lat != null && it.lon != null }
        return located.sortedBy { haversineKm(lat, lon, it.lat!!, it.lon!!) } + unlocated
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_KM * asin(min(1.0, sqrt(a)))
    }

    /** Free-text station name search — the typed-location fallback path. */
    suspend fun searchByName(name: String, limit: Int = DIAL_CAP): List<Station> =
        searchByNameRaw(name, limit, httpsOnly = false).mapNotNull { it.toStationOrNull() }

    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")

    companion object {
        private const val FALLBACK_MIRROR = "https://de1.api.radio-browser.info"
        private const val POOL_LIMIT = 400   // fetch a wide pool, then reorder locally
        internal const val DIAL_CAP = 120     // stations shown on a 200 kHz dial
        private const val NAME_QUERY_POOL_LIMIT = 500
        internal const val FINE_DIAL_CAP = 220 // 0.1 MHz dials have ~2× the slots
        /** After tag=mw/am + MW extras, keep more parsed AM than the mixed-FM leftover cap. */
        internal const val AM_DIAL_CAP = 320
        private const val EARTH_RADIUS_KM = 6371.0

        internal fun extraQueries(countryCode: String?, am: Boolean = false): List<String> {
            val cc = countryCode?.uppercase() ?: return emptyList()
            return if (am) AM_EXTRA_QUERIES[cc].orEmpty() else EXTRA_QUERIES[cc].orEmpty()
        }

        private val BBC_NATIONAL_QUERIES = listOf(
            "BBC Radio 1",
            "BBC Radio 2",
            "BBC Radio 3",
            "BBC Radio 4",
            "BBC Radio 5 live",
            "BBC Radio 6 Music",
            "BBC World Service",
            "Resonance FM",
        )

        private val IE_NATIONAL_QUERIES = listOf(
            "RTÉ Radio 1",
            "RTE Radio 1",
            "RTÉ 2FM",
            "RTE 2FM",
            "lyric fm",
            "Raidió na Gaeltachta",
            "Today FM",
            "Newstalk",
            "SPIN 1038",
            "SPIN South West",
        )

        /** Extra Radio Browser name lookups for FM (BBC, RTÉ). AM uses [AM_EXTRA_QUERIES]. */
        private val EXTRA_QUERIES = mapOf(
            "GB" to BBC_NATIONAL_QUERIES,
            "IE" to IE_NATIONAL_QUERIES,
        )

        /** MW name lookups — titles that are actually AM, not BBC 1–6 / RTÉ FM. */
        private val AM_EXTRA_QUERIES = mapOf(
            "AU" to listOf(
                "2GB",
                "3AW",
                "ABC Radio Sydney",
                "ABC Sydney",
            ),
            "CA" to listOf(
                "CFRB",
                "CFTR",
                "CHUM",
                "CJOB",
                "City News",
            ),
            "GB" to listOf(
                "BBC Radio 5 Live",
                "BBC Radio 5 live",
                "Lyca Gold",
                "Talksport",
                "talkSPORT",
            ),
            "JP" to listOf("NHK AM", "NHK Radio 1"),
        )
    }
}
