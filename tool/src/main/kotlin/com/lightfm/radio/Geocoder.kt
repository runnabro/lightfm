package com.lightfm.radio

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Location autocomplete. A 5-digit query is treated as a US ZIP (zippopotam.us); anything else is a
 * worldwide city-name search via the Light Phone cloud geocoder (the same endpoint the weather tool uses).
 * City hits include ISO `country_code` so [DialGrid.forCountry] can pick the FM band. ZIP stays US-only.
 */
class Geocoder(private val http: HttpClient) {

    @Serializable private data class CityResp(val results: List<CityDto> = emptyList())

    @Serializable private data class CityDto(
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val country: String? = null,
        @SerialName("country_code") val countryCode: String? = null,
        val admin1: String? = null,
    )

    @Serializable private data class ZipResp(
        val places: List<ZipPlace> = emptyList(),
    )

    @Serializable private data class ZipPlace(
        @SerialName("place name") val place: String? = null,
        val state: String? = null,
        @SerialName("state abbreviation") val stateAbbrev: String? = null,
        val latitude: String? = null,
        val longitude: String? = null,
    )

    suspend fun search(query: String): List<GeoChoice> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        return if (isUsZipQuery(q)) zip(q) else city(q)
    }

    private suspend fun city(q: String): List<GeoChoice> = runCatching {
        http.get("https://production.lightphonecloud.com/tools/weather/geolocation") {
            parameter("name", q)
            parameter("count", "8")
        }.body<CityResp>().results.map {
            val cc = it.countryCode?.trim()?.uppercase()?.takeIf { c -> c.length == 2 }
                ?: if (it.country?.contains("United States", true) == true) "US" else null
            GeoChoice(
                label = listOfNotNull(it.name, it.admin1, it.country?.takeIf { _ -> cc != "US" })
                    .joinToString(", "),
                countryCode = cc,
                state = it.admin1?.takeIf { s -> s.isNotBlank() },
                lat = it.latitude,
                lon = it.longitude,
            )
        }
    }.getOrDefault(emptyList())

    private suspend fun zip(z: String): List<GeoChoice> = runCatching {
        http.get("https://api.zippopotam.us/us/$z").body<ZipResp>().places.mapNotNull { p ->
            val lat = p.latitude?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = p.longitude?.toDoubleOrNull() ?: return@mapNotNull null
            GeoChoice(
                label = listOfNotNull(p.place, p.stateAbbrev).joinToString(", ").ifBlank { z } + " · $z",
                countryCode = "US",
                state = p.state,
                lat = lat,
                lon = lon,
            )
        }
    }.getOrDefault(emptyList())

    /** City label for transmitter coordinates so a recalled memory can retune the header. */
    suspend fun reverse(lat: Double, lon: Double): GeoChoice? = runCatching {
        val dto = http.get("https://nominatim.openstreetmap.org/reverse") {
            parameter("format", "json")
            parameter("lat", lat.toString())
            parameter("lon", lon.toString())
            parameter("zoom", "10")
        }.body<NominatimReverse>()
        val addr = dto.address ?: return@runCatching null
        val name = addr.city ?: addr.town ?: addr.village ?: addr.municipality ?: return@runCatching null
        val cc = addr.countryCode?.trim()?.uppercase()?.takeIf { it.length == 2 }
        GeoChoice(
            countryCode = cc,
            label = listOfNotNull(name, addr.state, addr.country?.takeIf { cc != "US" })
                .joinToString(", "),
            lat = lat,
            lon = lon,
            state = addr.state?.takeIf { it.isNotBlank() },
        )
    }.getOrNull()
}

@Serializable
private data class NominatimReverse(val address: NominatimAddress? = null)

@Serializable
private data class NominatimAddress(
    val city: String? = null,
    val country: String? = null,
    @SerialName("country_code") val countryCode: String? = null,
    val municipality: String? = null,
    val state: String? = null,
    val town: String? = null,
    val village: String? = null,
)

/** Five-digit queries are US ZIP only; other countries pick a city from autocomplete. */
internal fun isUsZipQuery(query: String): Boolean =
    query.length == 5 && query.all { it.isDigit() }
