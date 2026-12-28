package com.lightfm.radio

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * Maps location → stations, caches the last dial for offline relaunch, and owns preset
 * read/write. DataStore keys share the tool's single "DEFAULT_DATASTORE" so they're namespaced.
 */
class StationRepository(
    private val dataStore: DataStore<Preferences>,
    private val clientProvider: () -> RadioBrowserClient,
    private val locationProvider: () -> LocationSource,
) {
    private val client by lazy(clientProvider)
    private val location by lazy(locationProvider)

    /** IP-geo only — no Radio Browser round-trip. */
    suspend fun resolveLocation(): StationQuery? = location.resolve()

    /** Online path: IP-geo → Radio Browser. null only if location can't be resolved at all. */
    suspend fun locateAndFetch(): LocatedStations? {
        val q = resolveLocation() ?: return null
        return fetch(q)
    }

    /** One DataStore read: prefs, saved location, Radio Browser cache, and last painted dial. */
    suspend fun loadLaunch(): LaunchSnapshot {
        val p = dataStore.data.first()
        val saved = p[K_USER_QUERY]?.let { runCatching { LightFmJson.decodeFromString<StationQuery>(it) }.getOrNull() }
        val dial = p[K_DIAL]?.let { runCatching { LightFmJson.decodeFromString<CachedDial>(it) }.getOrNull() }
            ?.takeIf { it.slots.isNotEmpty() || it.amSlots.isNotEmpty() }
            ?.takeIf { saved == null || dialMatches(it, saved) }
            ?.takeIf {
                it.slotsMatchGrid(DialGrid.forCountry(it.countryCode)) &&
                    it.amSlotsMatchGrid(AmGrid.forCountry(it.countryCode).toDialGrid())
            }
        val seed = if (dial != null) {
            null
        } else {
            val cache = cachedFrom(p)
            if (saved != null) {
                val hit = cache?.takeIf { samePlace(saved, it) }
                LocatedStations(
                    saved.label,
                    hit?.stations.orEmpty(),
                    saved.lat,
                    saved.lon,
                    saved.countryCode,
                    saved.state,
                    amStations = hit?.amStations.orEmpty(),
                )
            } else {
                cache
            }
        }
        val presetsJson = p[K_PRESETS]
        val savedPresets = presetsJson?.let {
            runCatching { LightFmJson.decodeFromString<List<RadioPreset>>(it) }.getOrDefault(emptyList())
        }.orEmpty()
        val presetSize = maxOf(PRESET_COUNT, (savedPresets.maxOfOrNull { it.slot } ?: -1) + 1)
        return LaunchSnapshot(
            cachedDial = dial,
            hapticFeedback = p[K_HAPTICS] ?: true,
            presets = List(presetSize) { slot -> savedPresets.firstOrNull { it.slot == slot } },
            saved = saved,
            seed = seed,
            showAm = p[K_SHOW_AM] ?: false,
            snapToStations = p[K_SNAP] ?: false,
            verticalDial = p[K_VERTICAL] ?: false,
            wheelTunes = p[K_WHEEL] ?: true,
        )
    }

    /** Fetch local stations for a resolved query (from IP-geo or picked location). */
    suspend fun fetch(q: StationQuery): LocatedStations {
        val prior = cached()
        val stations = fetchBand(q, am = false).ifEmpty {
            if (prior != null && samePlace(q, prior) && prior.stations.isNotEmpty()) prior.stations
            else emptyList()
        }
        val amStations = fetchBand(q, am = true).ifEmpty {
            if (prior != null && samePlace(q, prior) && prior.amStations.isNotEmpty()) prior.amStations
            else emptyList()
        }
        return LocatedStations(
            q.label,
            stations,
            q.lat,
            q.lon,
            q.countryCode,
            q.state,
            amStations = amStations,
        ).also {
            if (stations.isNotEmpty() || amStations.isNotEmpty() ||
                MarketCatalogs.hasBundledLicenseTable(q.countryCode)
            ) {
                cache(it)
            }
        }
    }

    /**
     * One Radio Browser pool. [am] = true parses integer kHz and raises the cap like 0.1 MHz FM;
     * only region-valid AM titles survive. Non-US state names often miss — retry country-wide.
     */
    private suspend fun fetchBand(q: StationQuery, am: Boolean): List<Station> {
        val byState = runCatching {
            client.stations(q.countryCode, q.state, q.lat, q.lon, am = am)
        }.onFailure {
            android.util.Log.w("LightFM", if (am) "AM station fetch failed" else "station fetch failed", it)
        }.getOrNull().orEmpty()
        if (byState.isNotEmpty()) return byState
        if (q.state == null) return emptyList()
        return runCatching {
            client.stations(q.countryCode, null, q.lat, q.lon, am = am)
        }.getOrNull().orEmpty()
    }

    private fun samePlace(q: StationQuery, cached: LocatedStations): Boolean {
        val lat = q.lat
        val lon = q.lon
        val cLat = cached.lat
        val cLon = cached.lon
        if (lat != null && lon != null && cLat != null && cLon != null) {
            return haversineKm(lat, lon, cLat, cLon) < 5.0
        }
        return q.label == cached.label
    }

    private fun dialMatches(dial: CachedDial, saved: StationQuery): Boolean {
        if (dial.label == saved.label) return true
        val lat = saved.lat
        val lon = saved.lon
        val dLat = dial.lat
        val dLon = dial.lon
        return lat != null && lon != null && dLat != null && dLon != null &&
            haversineKm(lat, lon, dLat, dLon) < 5.0
    }

    suspend fun cached(): LocatedStations? = cachedFrom(dataStore.data.first())

    private fun cachedFrom(prefs: Preferences): LocatedStations? {
        val json = prefs[K_STATIONS] ?: return null
        val label = prefs[K_LABEL] ?: return null
        val stations = runCatching { LightFmJson.decodeFromString<List<Station>>(json) }.getOrNull() ?: return null
        val amStations = prefs[K_AM_STATIONS]?.let {
            runCatching { LightFmJson.decodeFromString<List<Station>>(it) }.getOrNull()
        }.orEmpty()
        return LocatedStations(
            label,
            stations,
            prefs[K_LAT]?.toDoubleOrNull(),
            prefs[K_LON]?.toDoubleOrNull(),
            prefs[K_COUNTRY],
            amStations = amStations,
        )
    }

    private suspend fun cache(located: LocatedStations) {
        runCatching {
            dataStore.edit {
                it[K_AM_STATIONS] = LightFmJson.encodeToString(located.amStations)
                it[K_STATIONS] = LightFmJson.encodeToString(located.stations)
                it[K_LABEL] = located.label
                located.lat?.let { v -> it[K_LAT] = v.toString() }
                located.lon?.let { v -> it[K_LON] = v.toString() }
                located.countryCode?.let { v -> it[K_COUNTRY] = v } ?: it.remove(K_COUNTRY)
            }
        }
    }

    suspend fun saveCachedDial(dial: CachedDial) {
        runCatching { dataStore.edit { it[K_DIAL] = LightFmJson.encodeToString(dial) } }
    }

    suspend fun presets(): List<RadioPreset?> {
        val json = dataStore.data.first()[K_PRESETS] ?: return List(PRESET_COUNT) { null }
        val saved = runCatching { LightFmJson.decodeFromString<List<RadioPreset>>(json) }.getOrDefault(emptyList())
        // At least PRESET_COUNT slots, but grow to fit any the user added past that.
        val size = maxOf(PRESET_COUNT, (saved.maxOfOrNull { it.slot } ?: -1) + 1)
        return List(size) { slot -> saved.firstOrNull { it.slot == slot } }
    }

    suspend fun savePresets(presets: List<RadioPreset?>) {
        runCatching {
            dataStore.edit { it[K_PRESETS] = LightFmJson.encodeToString(presets.filterNotNull()) }
        }
    }

    /** The location the user explicitly picked, if any — preferred over IP-geo on next launch. */
    suspend fun savedQuery(): StationQuery? {
        val json = dataStore.data.first()[K_USER_QUERY] ?: return null
        return runCatching { LightFmJson.decodeFromString<StationQuery>(json) }.getOrNull()
    }

    suspend fun saveQuery(q: StationQuery) {
        runCatching { dataStore.edit { it[K_USER_QUERY] = LightFmJson.encodeToString(q) } }
    }

    suspend fun snapEnabled(): Boolean = dataStore.data.first()[K_SNAP] ?: false

    suspend fun saveSnap(enabled: Boolean) {
        runCatching { dataStore.edit { it[K_SNAP] = enabled } }
    }

    suspend fun wheelTunes(): Boolean = dataStore.data.first()[K_WHEEL] ?: true

    suspend fun saveWheelTunes(enabled: Boolean) {
        runCatching { dataStore.edit { it[K_WHEEL] = enabled } }
    }

    suspend fun verticalDial(): Boolean = dataStore.data.first()[K_VERTICAL] ?: false

    suspend fun saveVerticalDial(enabled: Boolean) {
        runCatching { dataStore.edit { it[K_VERTICAL] = enabled } }
    }

    suspend fun hapticFeedback(): Boolean = dataStore.data.first()[K_HAPTICS] ?: true

    suspend fun saveHapticFeedback(enabled: Boolean) {
        runCatching { dataStore.edit { it[K_HAPTICS] = enabled } }
    }

    suspend fun saveShowAm(enabled: Boolean) {
        runCatching { dataStore.edit { it[K_SHOW_AM] = enabled } }
    }

    companion object {
        private val K_AM_STATIONS = stringPreferencesKey("lightfm_am_stations")
        private val K_COUNTRY = stringPreferencesKey("lightfm_country")
        private val K_DIAL = stringPreferencesKey("lightfm_dial")
        private val K_HAPTICS = booleanPreferencesKey("lightfm_haptic_feedback")
        private val K_LABEL = stringPreferencesKey("lightfm_location_label")
        private val K_LAT = stringPreferencesKey("lightfm_lat")
        private val K_LON = stringPreferencesKey("lightfm_lon")
        private val K_PRESETS = stringPreferencesKey("lightfm_presets")
        private val K_SHOW_AM = booleanPreferencesKey("lightfm_show_am")
        private val K_SNAP = booleanPreferencesKey("lightfm_snap")
        private val K_STATIONS = stringPreferencesKey("lightfm_stations")
        private val K_USER_QUERY = stringPreferencesKey("lightfm_user_query")
        private val K_VERTICAL = booleanPreferencesKey("lightfm_vertical_dial")
        private val K_WHEEL = booleanPreferencesKey("lightfm_wheel_tunes")
    }
}

data class LaunchSnapshot(
    val cachedDial: CachedDial?,
    val hapticFeedback: Boolean,
    val presets: List<RadioPreset?>,
    val saved: StationQuery?,
    val seed: LocatedStations?,
    val showAm: Boolean,
    val snapToStations: Boolean,
    val verticalDial: Boolean,
    val wheelTunes: Boolean,
)
