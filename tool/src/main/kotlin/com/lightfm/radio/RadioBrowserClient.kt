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

// A real FM frequency embedded in the station name ("88.5 KQED", "KALX 90.7FM"). Requires a decimal
// so "Live 105" and other bare integers don't produce false hits.
private val FREQ_RE = Regex("""(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)""")

private fun parseFrequency(name: String): Double? {
    val m = FREQ_RE.find(name) ?: return null
    val f = m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
    return if (f in 87.5..108.0) f else null
}

/** BBC/Akamai HLS mounts are often `http://` in Radio Browser; ExoPlayer needs HTTPS. */
private val HTTP_UPGRADE_SUFFIXES = listOf(
    "akamaized.net",
    "audioxi.com",
    "bbcmedia.co.uk",
    "bbci.co.uk",
    "rte.ie",
    "sharp-stream.com",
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
 * descriptive User-Agent (set on the shared [HttpClient]), and returns HTTPS-only stations.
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
     * Local stations for a country/state, non-broken + HTTPS. Fetches a popularity-ordered pool,
     * then — when the user's coordinates are known — reorders nearest-first (stations with geo)
     * so results are actually local, not just statewide-popular. Capped to [DIAL_CAP].
     */
    suspend fun stations(
        countryCode: String?,
        state: String?,
        userLat: Double? = null,
        userLon: Double? = null,
        limit: Int = POOL_LIMIT,
    ): List<Station> {
        if (countryCode.equals("GB", ignoreCase = true)) {
            return stationsGb(state, userLat, userLon)
        }
        if (countryCode.equals("IE", ignoreCase = true)) {
            return stationsIe(state, userLat, userLon)
        }
        val pool = searchPool(countryCode, state, limit, httpsOnly = true)
            .mapNotNull { it.toStationOrNull() }
        return localFirst(pool, userLat, userLon).take(DIAL_CAP)
    }

    /** GB pool: include HTTP BBC HLS (upgraded to HTTPS) and explicit national service lookups. */
    private suspend fun stationsGb(state: String?, userLat: Double?, userLon: Double?): List<Station> {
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
        safeAbsorb { searchPool("GB", state, GB_POOL_LIMIT, httpsOnly = false) }
        if (state != null) safeAbsorb { searchPool("GB", null, GB_POOL_LIMIT, httpsOnly = false) }
        for (query in BBC_NATIONAL_QUERIES + GB_COMMUNITY_QUERIES) {
            safeAbsorb { searchByNameRaw(query, limit = 20, httpsOnly = false) }
        }
        val pool = merged.values.mapNotNull { it.toStationOrNull() }
        return localFirst(pool, userLat, userLon).take(GB_DIAL_CAP)
    }

    /** IE pool: include HTTP RTÉ Icecast (upgraded to HTTPS) and national service lookups. */
    private suspend fun stationsIe(state: String?, userLat: Double?, userLon: Double?): List<Station> {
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
        safeAbsorb { searchPool("IE", state, GB_POOL_LIMIT, httpsOnly = false) }
        if (state != null) safeAbsorb { searchPool("IE", null, GB_POOL_LIMIT, httpsOnly = false) }
        for (query in IE_NATIONAL_QUERIES) {
            safeAbsorb { searchByNameRaw(query, limit = 20, httpsOnly = false, countryCode = "IE") }
        }
        val pool = merged.values.mapNotNull { it.toStationOrNull() }
        return localFirst(pool, userLat, userLon).take(GB_DIAL_CAP)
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
        searchByNameRaw(name, limit, httpsOnly = true).mapNotNull { it.toStationOrNull() }

    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")

    companion object {
        private const val FALLBACK_MIRROR = "https://de1.api.radio-browser.info"
        private const val POOL_LIMIT = 400   // fetch a wide pool, then reorder locally
        private const val DIAL_CAP = 120     // stations shown on the dial
        private const val GB_POOL_LIMIT = 500
        private const val GB_DIAL_CAP = 220
        private const val EARTH_RADIUS_KM = 6371.0

        private val BBC_NATIONAL_QUERIES = listOf(
            "BBC Radio 1",
            "BBC Radio 2",
            "BBC Radio 3",
            "BBC Radio 4",
            "BBC Radio 5 live",
            "BBC Radio 6 Music",
            "BBC World Service",
        )

        /** Community / independent — often missing from the popularity-ordered GB pool. */
        private val GB_COMMUNITY_QUERIES = listOf(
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
    }
}
