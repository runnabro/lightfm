package com.lightfm.radio

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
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
    fun toStationOrNull(): Station? {
        val url = normalizeStreamUrl(urlResolved) ?: return null
        val title = name.trim()
        if (stationuuid.isBlank() || title.isBlank()) return null
        return Station(stationuuid, title, url, codec, bitrate, tags, geoLat, geoLon, parseFrequency(title))
    }
}

// A real FM frequency embedded in the station name ("88.5 KQED", "NHK 82.5FM", "95.0").
// Requires a decimal so "Live 105" and other bare integers don't produce false hits.
private val FREQ_RE = Regex("""(?<!\d)(7[6-9]|8\d|9\d|10[0-8])\.(\d)(?!\d)""")

/** 3–4 digit integer not part of a decimal ("810 KSFO", not the 94 in "94.9"). */
private val AM_KHZ_TOKEN = Regex("""(?<![\d.])(\d{3,4})(?![\d.])""")

/** "AM", "kHz", "NewsRadio"; not the AM inside FAMILY / WHAM. */
private val AM_CONTEXT = Regex("""(?<![A-Z])(?:AM|KHZ|NEWSRADIO)(?![A-Z])""")

/** North-American K/W call signs, optional -AM/-FM ("KSFO", "KFI", "WABC-AM"). */
private val AM_CALL_SIGN = Regex("""(?<![A-Z])[KW][A-Z]{2,3}(?:-[AF]M)?(?![A-Z])""")

private const val YEAR_MAX = 2099
private const val YEAR_MIN = 1900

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
): Boolean {
    if (state.isNullOrBlank()) return false
    if (extraQueries) return true
    return streamableCount < dialCap && stepMhz <= 0.1
}

internal fun parseFrequency(name: String): Double? {
    val m = FREQ_RE.find(name) ?: return null
    val f = m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
    return if (f in 76.0..108.0) f else null
}

/**
 * AM channel step/range for [parseAmKhz]. Local until a dedicated AmGrid type lands; same
 * 10 kHz Americas vs 9 kHz default split. Integer kHz, never 0.61 MHz.
 */
internal data class AmKhzGrid(
    val minKhz: Int,
    val stepKhz: Int,
    val maxKhz: Int,
) {
    fun contains(khz: Int): Boolean =
        khz in minKhz..maxKhz && (khz - minKhz) % stepKhz == 0

    companion object {
        /** ITU Region 1/3: 531–1602 kHz, 9 kHz steps (AU/JP/GB/IE and the default). */
        val REGION1 = AmKhzGrid(minKhz = 531, stepKhz = 9, maxKhz = 1602)

        /** ITU Region 2 (Americas): 540–1700 kHz, 10 kHz steps. */
        val REGION2 = AmKhzGrid(minKhz = 540, stepKhz = 10, maxKhz = 1700)
    }
}

/**
 * Integer kHz from an AM title ("810 KSFO", "KFI AM 640", "909 kHz").
 * FM decimals ("94.9"), compact FM ("949"), years, and street numbers without AM / kHz /
 * call-sign context are not AM. Does not write into [Station.frequency] (that field is MHz).
 */
internal fun parseAmKhz(name: String, amGrid: AmKhzGrid): Int? {
    val n = name.uppercase()
    val hasAmContext = AM_CONTEXT.containsMatchIn(n)
    val callRanges = AM_CALL_SIGN.findAll(n).map { it.range }.toList()
    for (m in AM_KHZ_TOKEN.findAll(n)) {
        val khz = m.groupValues[1].toInt()
        if (khz in YEAR_MIN..YEAR_MAX) continue
        if (!amGrid.contains(khz)) continue
        val nearCall = callRanges.any { rangesTouchOnlyBySeparator(n, m.range, it) }
        if (!hasAmContext && !nearCall) continue
        return khz
    }
    return null
}

/** True when only whitespace/punctuation sits between two spans ("810 KSFO", "KSFO-AM 810"). */
private fun rangesTouchOnlyBySeparator(text: String, a: IntRange, b: IntRange): Boolean {
    val (from, to) = if (a.last < b.first) {
        a.last + 1 to b.first
    } else if (b.last < a.first) {
        b.last + 1 to a.first
    } else {
        return true
    }
    if (from >= to) return true
    return text.substring(from, to).none { it.isLetterOrDigit() }
}

/** Icecast/HLS mounts are often `http://` in Radio Browser; ExoPlayer needs HTTPS. */
private val HTTP_UPGRADE_SUFFIXES = listOf(
    "abc.net.au",
    "akamaized.net",
    "audioxi.com",
    "bbcmedia.co.uk",
    "bbci.co.uk",
    "laut.fm",
    "nhk.or.jp",
    "radiojar.com",
    "rte.ie",
    "sharp-stream.com",
    "streamabc.net",
    "streamguys.com",
    "streamguys.net",
    "streamguys1.com",
    "streamtheworld.com",
    "tritondigital.com",
)

internal fun normalizeStreamUrl(raw: String): String? {
    val u = raw.trim()
    if (u.startsWith("https://")) {
        // BBC master playlists on HTTPS often point at http:// variants — use Akamai leaf URLs when possible.
        if (u.contains("bbci.co.uk") && u.contains("/cf/bbc_radio_") && u.endsWith(".m3u8")) {
            return null
        }
        return u
    }
    if (!u.startsWith("http://")) return null
    val host = u.substringAfter("://").substringBefore('/').substringBefore(':')
    if (HTTP_UPGRADE_SUFFIXES.none { host == it || host.endsWith(".$it") }) return null
    // Prefer Akamai HTTPS leaf playlists (stay on https through segments).
    if (host.contains("akamaized.net") && u.contains("isml/") && !u.contains("audio=") && !u.contains("audio%3d")) {
        return null
    }
    return "https://${u.removePrefix("http://")}"
}

/**
 * Radio Browser (radio-browser.info) — free, no key. Resolves a mirror once, sends a
 * descriptive User-Agent (set on the shared [HttpClient]), and returns stations whose URLs
 * upgrade to HTTPS (or already are).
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
     * known — reorders nearest-first. Optional extra name queries per ISO2 (BBC, RTÉ, …).
     */
    suspend fun stations(
        countryCode: String?,
        state: String?,
        userLat: Double? = null,
        userLon: Double? = null,
        limit: Int = POOL_LIMIT,
    ): List<Station> {
        val cc = countryCode?.uppercase()
        val extra = EXTRA_QUERIES[cc].orEmpty()
        val poolLimit = if (extra.isNotEmpty()) NAME_QUERY_POOL_LIMIT else limit
        val dialCap = if (DialGrid.forCountry(cc).step <= 0.1) FINE_DIAL_CAP else DIAL_CAP

        val merged = LinkedHashMap<String, StationDto>()
        fun absorb(batch: List<StationDto>) {
            for (s in batch) {
                if (s.stationuuid.isNotBlank()) merged.putIfAbsent(s.stationuuid, s)
            }
        }
        suspend fun safeAbsorb(fetch: suspend () -> List<StationDto>) {
            try {
                absorb(fetch())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        // HTTPS-first so un-upgradable Icecast cannot consume the whole popularity cap.
        // Then HTTP for CDNs we can rewrite. Extra-query markets also pull a national pool.
        suspend fun absorbPool(stateFilter: String?) {
            safeAbsorb { searchPool(cc, stateFilter, poolLimit, httpsOnly = true) }
            safeAbsorb { searchPool(cc, stateFilter, poolLimit, httpsOnly = false) }
        }
        absorbPool(state)
        if (shouldAbsorbCountryPool(
                state,
                extraQueries = extra.isNotEmpty(),
                streamableCount = merged.values.count { it.toStationOrNull() != null },
                dialCap = dialCap,
                stepMhz = DialGrid.forCountry(cc).step,
            )
        ) {
            absorbPool(null)
        }
        for (query in extra) {
            safeAbsorb { searchByNameRaw(query, limit = 20, httpsOnly = false, countryCode = cc) }
        }
        val pool = merged.values.mapNotNull { it.toStationOrNull() }
        return localFirst(pool, userLat, userLon).take(dialCap)
    }

    private suspend fun searchPool(
        countryCode: String?,
        state: String?,
        limit: Int,
        httpsOnly: Boolean,
    ): List<StationDto> {
        val params = buildList {
            if (!countryCode.isNullOrBlank()) add("countrycode=$countryCode")
            if (!state.isNullOrBlank()) add("state=${enc(state)}")
            add("hidebroken=true")
            if (httpsOnly) add("is_https=true")
            add("order=votes")
            add("reverse=true")
            add("limit=$limit")
        }.joinToString("&")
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
        private const val DIAL_CAP = 120     // stations shown on a 200 kHz dial
        private const val NAME_QUERY_POOL_LIMIT = 500
        private const val FINE_DIAL_CAP = 220 // 0.1 MHz dials have ~2× the slots
        private const val EARTH_RADIUS_KM = 6371.0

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

        /** Extra Radio Browser name lookups; the next country is a list, not a new fetch path. */
        private val EXTRA_QUERIES = mapOf(
            "GB" to BBC_NATIONAL_QUERIES,
            "IE" to IE_NATIONAL_QUERIES,
        )
    }
}
