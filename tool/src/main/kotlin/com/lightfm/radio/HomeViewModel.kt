package com.lightfm.radio

import android.view.KeyEvent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioItem
import com.thelightphone.sdk.audio.LightAudioPlayback
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.audio.LightPlayerSpec
import com.thelightphone.sdk.audio.LightAudioSource
import com.thelightphone.sdk.audio.LightAudioUsage
import com.thelightphone.sdk.audio.LightMediaMetadata
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

// LP3 hardware dimmer wheel, delivered as Android keycodes (see light-keyboard LightDeviceKeys).
private const val KEY_ROTARY_UP = 317      // one detent "up"   → next channel / station
private const val KEY_ROTARY_DOWN = 318    // one detent "down" → previous
private const val KEY_ROTARY_PRESS = 319   // press the wheel   → play / stop

private const val STREAM_WATCHDOG_MS = 7_000L // no error flow exists → infer a dead stream
private const val STATIC_LOOP = 120           // repeats of the ~6s static asset (~12 min)
private const val FCC_RADIUS_KM = 90.0        // FM reception radius for the local dial

class HomeViewModel(
    dataStore: DataStore<Preferences>,
    audio: LightAudio,
    private val fccCsv: ByteArray?,
    private val ofcomTsv: ByteArray?,
    private val overridesTsv: ByteArray?,
    private val nprTsv: ByteArray?,
    private val audacyTsv: ByteArray?,
    private val tritonTsv: ByteArray?,
    private val radioGardenTsv: ByteArray?,
    private val manualTsv: ByteArray?,
    private val bauerUkTsv: ByteArray?,
    private val globalUkTsv: ByteArray?,
) : LightViewModel<Unit>() {

    private val http = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(LightFmJson) }
        install(DefaultRequest) { header(HttpHeaders.UserAgent, "LightFM/0.0.1") }
    }
    private val client = RadioBrowserClient(http)
    private val repo = StationRepository(dataStore, client, IpGeoLocationSource(http))
    // Detached = streaming survives the screen going off / leaving the tool (SDK runs a foreground
    // MediaSessionService), the supported replacement for the old wake-mode hack.
    private val player: LightAudioPlayer = audio.newPlayer(
        LightPlayerSpec(usage = LightAudioUsage.Music, playback = LightAudioPlayback.Detached),
    )

    private val _ui = MutableStateFlow(HomeUiState())
    val ui: StateFlow<HomeUiState> = _ui.asStateFlow()

    // ViewModel → dial: move to a channel (wheel resolves By into a To respecting snap).
    private val _dialCommands = MutableSharedFlow<DialCommand>(extraBufferCapacity = 16)
    val dialCommands: SharedFlow<DialCommand> = _dialCommands.asSharedFlow()

    private var playIntent = false
    private var sessionCounter = 0
    private var watchdogJob: Job? = null
    private var wheelTarget = -1 // where the wheel is steering the dial; accumulates across a spin, -1 when idle
    private var fccStations: List<FccStation> = emptyList()
    private var ofcomStations: List<OfcomStation> = emptyList()
    private var usStreamOverrides: Map<String, StreamOverride> = emptyMap()
    private var ukStreamOverrides: Map<String, StreamOverride> = emptyMap()

    init {
        viewModelScope.launch {
            player.isPlaying.collect { playing ->
                _ui.update { it.copy(isPlaying = playing, tuning = if (playing) false else it.tuning) }
                if (playing) {
                    watchdogJob?.cancel()
                    _ui.update { it.copy(error = null) }
                }
            }
        }
        bootstrap()
    }

    private fun bootstrap() = viewModelScope.launch {
        _ui.update {
            it.copy(
                mode = HomeMode.Loading,
                presets = repo.presets(),
                snapToStations = repo.snapEnabled(),
                wheelTunes = repo.wheelTunes(),
                verticalDial = repo.verticalDial(),
            )
        }
        withContext(Dispatchers.Default) {
            fccStations = FccStations.parse(fccCsv)
            ofcomStations = OfcomStations.parse(ofcomTsv)
            // US + UK catalogs are separate — many UK brand keys (KISS, MAGIC) collide with US call signs.
            usStreamOverrides = StreamOverrides.parse(radioGardenTsv) +
                StreamOverrides.parse(tritonTsv) +
                StreamOverrides.parse(nprTsv) +
                StreamOverrides.parse(audacyTsv) +
                StreamOverrides.parse(overridesTsv) +
                StreamOverrides.parse(manualTsv)
            ukStreamOverrides = StreamOverrides.parse(bauerUkTsv) + StreamOverrides.parse(globalUkTsv)
        }
        // Prefer a location the user explicitly set; only IP-geo when they never picked one.
        // A live fetch can resolve location but come back with no stations (RB mirror hiccup / slow
        // network). Fall back to the last good cache on empty, not just on a null location.
        val saved = withContext(Dispatchers.IO) { repo.savedQuery() }
        val fresh = withContext(Dispatchers.IO) { if (saved != null) repo.fetch(saved) else repo.locateAndFetch() }
        val located = fresh?.takeIf(::locatedUsableForDial)
            ?: withContext(Dispatchers.IO) { repo.cached() }?.takeIf(::locatedUsableForDial)
            ?: fresh
        when {
            located == null -> _ui.update { it.copy(mode = HomeMode.Empty("Couldn't detect your location.\n\nTap the title to set it.")) }
            // The dial is built from bundled FCC + stream data using the location's lat/lon, so it
            // works fully offline (Radio Browser is only a bonus layer) — let showTuned decide.
            else -> showTuned(located)
        }
    }

    /** Ofcom/FCC dials only need coordinates; RB station list can be empty (offline / mirror hiccup). */
    private fun locatedUsableForDial(located: LocatedStations): Boolean {
        if (located.stations.isNotEmpty()) return true
        if (located.lat == null || located.lon == null) return false
        return when (located.countryCode?.uppercase()) {
            "GB", "US", null -> true
            else -> false
        }
    }

    private fun showTuned(located: LocatedStations) {
        val map = buildDial(located, located.countryCode)
        if (map.isEmpty()) {
            _ui.update { it.copy(mode = HomeMode.Empty("No stations found for ${located.label}")) }
            return
        }
        val initial = map.keys.firstOrNull() ?: 0
        _ui.update {
            it.copy(
                mode = HomeMode.Tuned(located.label),
                label = located.label,
                stationByChannel = map,
                currentChannel = initial,
                displayChannel = initial,
                error = null,
            )
        }
    }

    private fun buildDial(located: LocatedStations, countryCode: String?): Map<Int, Station> =
        when (countryCode?.uppercase()) {
            "GB" -> buildDialUk(located)
            "US", null -> buildDialUs(located)
            else -> buildDialInternational(located)
        }

    // US: FCC-backed dial + call-sign stream catalogs + Radio Browser.
    private fun buildDialUs(located: LocatedStations): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        val matchers = rbMatchers(rb)
        val lat = located.lat
        val lon = located.lon
        if (lat != null && lon != null && fccStations.isNotEmpty()) {
            for ((ch, f) in FccStations.near(fccStations, lat, lon, FCC_RADIUS_KM)) {
                val ov = usStreamOverrides[StreamOverrides.streamKey(f.callSign)]
                val m = if (ov == null) matchers.matchByToken(f.callSign) ?: matchers.matchByFreq(ch) else null
                dial[ch] = stationForLicensee(f.callSign, f.frequency, ov, m, f.callSign)
            }
        }
        fillRbByFrequency(dial, rb)
        return dial
    }

    // UK: Ofcom transmitter table + Bauer/Global bundles + Radio Browser (BBC locals, community).
    private fun buildDialUk(located: LocatedStations): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        val matchers = rbMatchers(rb)
        val lat = located.lat
        val lon = located.lon
        if (lat != null && lon != null && ofcomStations.isNotEmpty()) {
            for ((ch, t) in OfcomStations.near(ofcomStations, lat, lon, FCC_RADIUS_KM)) {
                val ov = ukStreamOverride(t.name)
                val m = if (ov == null) {
                    matchers.matchByToken(t.name) ?: matchers.matchByFreq(ch)
                } else null
                dial[ch] = stationForLicensee(t.name, t.frequency, ov, m, callSign = null)
            }
        }
        fillRbByFrequency(dial, rb)
        if (dial.isEmpty()) return buildDialInternational(located)
        return dial
    }

    // Other countries: RB stations on real frequencies when parseable; assign remaining streamable
    // stations to empty dial slots nearest-first (no local license table bundled).
    private fun buildDialInternational(located: LocatedStations): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        fillRbByFrequency(dial, rb)
        val lat = located.lat
        val lon = located.lon
        val ranked = rb.asSequence()
            .filter { it.hasStream }
            .sortedBy { s ->
                if (lat != null && lon != null && s.lat != null && s.lon != null) {
                    haversineKm(lat, lon, s.lat, s.lon)
                } else Double.MAX_VALUE
            }
            .toList()
        var i = 0
        for (ch in 0 until FM_CHANNEL_COUNT) {
            if (ch in dial) continue
            while (i < ranked.size) {
                val s = ranked[i++]
                if (s.frequency?.let(::channelForFrequency) != null) continue
                dial[ch] = s.copy(frequency = channelFrequency(ch))
                break
            }
        }
        return dial
    }

    private data class RbMatchers(
        val matchByToken: (String) -> Station?,
        val matchByFreq: (Int) -> Station?,
    )

    private fun rbMatchers(rb: List<Station>): RbMatchers {
        val rbTokens = rb.map { s ->
            s to (s.name + " " + (s.tags ?: "")).uppercase().split(Regex("[^A-Z0-9]+")).toHashSet()
        }
        return RbMatchers(
            matchByToken = { raw ->
                val c = StreamOverrides.streamKey(raw)
                rb.firstOrNull { StreamOverrides.streamKey(it.name) == c }
                    ?: rbTokens.firstOrNull { isLikelyUsCallSign(c) && c in it.second }?.first
            },
            matchByFreq = { ch -> rb.firstOrNull { it.frequency?.let(::channelForFrequency) == ch } },
        )
    }

    private fun fillRbByFrequency(dial: MutableMap<Int, Station>, rb: List<Station>) {
        for (s in rb) {
            val ch = s.frequency?.let(::channelForFrequency) ?: continue
            if (ch !in dial) dial[ch] = s
        }
    }

    private fun stationForLicensee(
        displayName: String,
        frequency: Double,
        override: StreamOverride?,
        rb: Station?,
        callSign: String?,
    ): Station = Station(
        uuid = override?.let { "ov_${StreamOverrides.streamKey(displayName)}" } ?: rb?.uuid ?: displayName,
        name = override?.name ?: rb?.name ?: displayName,
        url = override?.url ?: rb?.url.orEmpty(),
        frequency = frequency,
        callSign = callSign,
    )

    private fun isLikelyUsCallSign(key: String): Boolean =
        key.length in 3..7 && (key.startsWith("K") || key.startsWith("W")) && key.all { it.isLetterOrDigit() }

    /** Map Ofcom `Station` strings (and regional variants) onto bundled UK stream keys. */
    private fun ukStreamOverride(stationName: String): StreamOverride? {
        val key = StreamOverrides.streamKey(stationName)
        ukStreamOverrides[key]?.let { return it }
        val alias = when {
            key.contains("CAPITALXTRA") -> "CAPITALXTRAUK"
            key == "MAGIC" -> "MAGICRADIO"
            key.startsWith("MORAYFIRTH") -> "MFR"
            key.contains("GREATESTHITS") -> "GREATESTHITSRADIO"
            key.contains("HITSRADIO") || key == "HITS" -> "HITSRADIO"
            else -> null
        }
        alias?.let { ukStreamOverrides[it] }?.let { return it }
        val prefixes = listOf(
            "GREATESTHITSRADIO",
            "ABSOLUTERADIO",
            "ABSOLUTE",
            "RADIOX",
            "CLASSICFM",
            "SMOOTH",
            "CAPITAL",
            "HEART",
            "GOLD",
            "LBC",
            "TALKSPORT",
        )
        for (prefix in prefixes) {
            if (prefix == "CAPITAL" && key.contains("CAPITALXTRA")) continue
            if (key.startsWith(prefix)) ukStreamOverrides[prefix]?.let { return it }
        }
        if (key.startsWith("BBC")) return null
        return null
    }

    // ---- Dimmer wheel (delivered to the ViewModel; return true to consume) ----

    // When wheel-tuning is off, don't consume the rotary turns — they fall through to LightOS
    // (screen brightness). The press still toggles playback; volume keys remain system-controlled.
    // Consume down/multiple/up alike: anything we leave unconsumed gets forwarded to LightOS, which
    // steps the screen brightness off it — so a half-consumed detent tunes AND dims.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KEY_ROTARY_UP -> tuneByWheel(+1)
        KEY_ROTARY_DOWN -> tuneByWheel(-1)
        KEY_ROTARY_PRESS -> { togglePlayStop(); true }
        else -> false
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean = when (keyCode) {
        KEY_ROTARY_UP -> tuneByWheel(+1)
        KEY_ROTARY_DOWN -> tuneByWheel(-1)
        KEY_ROTARY_PRESS -> true
        else -> false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KEY_ROTARY_UP, KEY_ROTARY_DOWN -> _ui.value.wheelTunes
        KEY_ROTARY_PRESS -> true
        else -> false
    }

    private fun tuneByWheel(delta: Int): Boolean {
        if (!_ui.value.wheelTunes) return false
        // Accumulate from the running wheel target (not the lagging center) so a fast spin keeps
        // advancing; the dial chases the latest target continuously. Reset to -1 on settle.
        // The wheel steps channel-by-channel through everything (incl. the empties between stations) —
        // only a fling/swipe snaps to stations (see onSettled), so you can glide to any frequency.
        val base = wheelTarget.takeIf { it in 0 until FM_CHANNEL_COUNT } ?: _ui.value.displayChannel
        wheelTarget = (base + delta).coerceIn(0, FM_CHANNEL_COUNT - 1)
        _dialCommands.tryEmit(DialCommand.To(wheelTarget))
        return true
    }

    /** Play the tuned channel, or fully stop the stream (so it doesn't keep streaming when idle). */
    fun togglePlayStop() {
        if (_ui.value.isPlaying || _ui.value.tuning) stopPlayback() else playChannel(_ui.value.currentChannel)
    }


    // Snap only lands on channels that actually have a playable stream.
    private fun playableChannels(): List<Int> =
        _ui.value.stationByChannel.filterValues { it.hasStream }.keys.sorted()

    private fun nextInKeys(keys: List<Int>, from: Int, dir: Int): Int {
        if (keys.isEmpty()) return (from + dir).coerceIn(0, FM_CHANNEL_COUNT - 1)
        return if (dir > 0) keys.firstOrNull { it > from } ?: keys.first()
        else keys.lastOrNull { it < from } ?: keys.last()
    }

    /** The dial finished scrolling and landed on [channel]. Retune only now (never mid-scroll). */
    fun onSettled(channel: Int) {
        if (channel !in 0 until FM_CHANNEL_COUNT) return
        val byWheel = wheelTarget != -1 // wheel tunes precisely; only a fling/swipe snaps to stations
        wheelTarget = -1 // dial came to rest → next wheel spin starts from here

        if (_ui.value.snapToStations && !byWheel) {
            val snap = playableChannels()
            if (snap.isNotEmpty() && channel !in snap) {
                val nearest = snap.minByOrNull { abs(it - channel) }!!
                if (nearest != channel) { _dialCommands.tryEmit(DialCommand.To(nearest)); return }
            }
        }
        if (channel == _ui.value.currentChannel) return
        _ui.update { it.copy(currentChannel = channel, activePresetSlot = null) }
        if (playIntent) playChannel(channel) // only retune if actively listening
    }

    /** Live centered channel while scrolling — drives the header readout. */
    fun onCenterChanged(channel: Int) {
        if (channel !in 0 until FM_CHANNEL_COUNT) return
        // Header always follows the center. While idle (not actively listening), keep the play/save
        // target on it too, so both act on what's shown (they'd otherwise diverge on launch, before
        // any scroll fires onSettled). While playing, the station stays put as you browse.
        _ui.update {
            if (playIntent) it.copy(displayChannel = channel)
            else it.copy(displayChannel = channel, currentChannel = channel)
        }
    }

    /** Tap a channel on the dial: tune to it and play. */
    fun tuneAndPlay(channel: Int) {
        if (channel !in 0 until FM_CHANNEL_COUNT) return
        _ui.update { it.copy(currentChannel = channel, activePresetSlot = null) }
        playChannel(channel)
    }

    private fun playChannel(channel: Int) {
        val station = _ui.value.stationByChannel[channel]
        if (station != null && station.hasStream) playStation(station) else playStatic()
    }

    private fun playStation(station: Station) {
        playIntent = true
        _ui.update { it.copy(tuning = true, error = null) }
        player.setMediaQueue(
            listOf(LightAudioItem(LightAudioSource.UrlSource(station.url), LightMediaMetadata(title = station.name))),
            startIndex = 0,
        )
        player.play()
        startWatchdog()
    }

    // Empty channel → local static loop. Plays instantly (no network), so no watchdog.
    private fun playStatic() {
        playIntent = true
        watchdogJob?.cancel()
        _ui.update { it.copy(tuning = false, error = null) }
        val items = List(STATIC_LOOP) {
            LightAudioItem(LightAudioSource.AssetSource("static.bin"), LightMediaMetadata(title = "Static"))
        }
        player.setMediaQueue(items, startIndex = 0)
        player.play()
    }

    private fun stopPlayback() {
        playIntent = false
        watchdogJob?.cancel()
        player.stop()
        _ui.update { it.copy(tuning = false, activePresetSlot = null) }
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = viewModelScope.launch {
            delay(STREAM_WATCHDOG_MS)
            if (!playIntent) return@launch
            if (player.isPlaying.value) {
                // Reconcile the UI if playback began before the tuning state was set or its
                // isPlaying notification was missed while replacing the queue.
                _ui.update { it.copy(isPlaying = true, tuning = false, error = null) }
            } else {
                _ui.update { it.copy(tuning = false, error = "Station unavailable") }
                val playable = playableChannels()
                if (playable.size > 1) {
                    _dialCommands.tryEmit(DialCommand.To(nextInKeys(playable, _ui.value.currentChannel, +1)))
                }
            }
        }
    }

    // ---- Presets ----

    fun playPreset(slot: Int) {
        val preset = _ui.value.presets.getOrNull(slot) ?: return
        val channel = preset.station.frequency?.let(::channelForFrequency) ?: return
        _ui.update {
            it.copy(stationByChannel = it.stationByChannel + (channel to preset.station), currentChannel = channel, activePresetSlot = slot)
        }
        _dialCommands.tryEmit(DialCommand.To(channel)) // move the dial (map may be content-equal → no auto-scroll)
        playStation(preset.station)
    }

    /** Save the currently tuned station into a memory slot (only real, streamable stations). */
    fun savePreset(slot: Int) {
        val station = _ui.value.current?.takeIf { it.hasStream } ?: return
        val updated = _ui.value.presets.toMutableList().also { it[slot] = RadioPreset(slot, station) }
        _ui.update { it.copy(presets = updated) }
        viewModelScope.launch { repo.savePresets(updated) }
    }

    /** Append the tuned station as a new memory slot (the "+" button, once all slots are filled). */
    fun addPreset() {
        val station = _ui.value.current?.takeIf { it.hasStream } ?: return
        val slot = _ui.value.presets.size
        val updated = _ui.value.presets + RadioPreset(slot, station)
        _ui.update { it.copy(presets = updated) }
        viewModelScope.launch { repo.savePresets(updated) }
    }

    /** Clear a memory slot (the "keep holding to remove" gesture), trimming any trailing empties. */
    fun removePreset(slot: Int) {
        val list = _ui.value.presets.toMutableList()
        if (slot !in list.indices || list[slot] == null) return
        list[slot] = null
        while (list.size > PRESET_COUNT && list.last() == null) list.removeAt(list.lastIndex)
        _ui.update { it.copy(presets = list) }
        viewModelScope.launch { repo.savePresets(list) }
    }

    // ---- Overflow sheet + snap ----

    fun openSheet() = _ui.update { it.copy(sheetOpen = true) }
    fun closeSheet() = _ui.update { it.copy(sheetOpen = false) }

    fun toggleSnap() {
        val enabled = !_ui.value.snapToStations
        _ui.update { it.copy(snapToStations = enabled) }
        viewModelScope.launch { repo.saveSnap(enabled) }
    }

    fun toggleWheelTunes() {
        val enabled = !_ui.value.wheelTunes
        _ui.update { it.copy(wheelTunes = enabled) }
        viewModelScope.launch { repo.saveWheelTunes(enabled) }
    }

    fun toggleVerticalDial() {
        val enabled = !_ui.value.verticalDial
        _ui.update { it.copy(verticalDial = enabled) }
        viewModelScope.launch { repo.saveVerticalDial(enabled) }
    }

    // ---- Location (from autocomplete) ----

    fun applyLocation(query: StationQuery) {
        viewModelScope.launch {
            _ui.update { it.copy(mode = HomeMode.Loading, sheetOpen = false) }
            withContext(Dispatchers.IO) { repo.saveQuery(query) }
            val located = withContext(Dispatchers.IO) { repo.fetch(query) }
            stopPlayback()
            showTuned(located) // builds the FCC dial from lat/lon even if RB came back empty (offline)
        }
    }

    override fun onCleared() {
        watchdogJob?.cancel()
        player.release()
        http.close()
        super.onCleared()
    }
}
