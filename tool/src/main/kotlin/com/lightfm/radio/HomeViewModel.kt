package com.lightfm.radio

import android.os.SystemClock
import android.view.KeyEvent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightVibrator
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioItem
import com.thelightphone.sdk.audio.LightAudioPlayback
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.audio.LightPlayerSpec
import com.thelightphone.sdk.audio.LightAudioSource
import com.thelightphone.sdk.audio.LightAudioUsage
import com.thelightphone.sdk.audio.LightMediaMetadata
import com.thelightphone.sdk.audio.LightPlaybackState
import com.thelightphone.sdk.audio.LightStreamDisplay
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

// LP3 hardware dimmer wheel, delivered as Android keycodes (see light-keyboard LightDeviceKeys).
private const val KEY_ROTARY_UP = 317      // one detent "up"   → next channel / station
private const val KEY_ROTARY_DOWN = 318    // one detent "down" → previous
private const val KEY_ROTARY_PRESS = 319   // press the wheel   → play / stop

/** Detents absorbed before the dial moves; avoids accidental nudges on the dimmer wheel. */
private const val WHEEL_ENGAGE_DETENTS = 2
/** Sub-threshold detents reset after this idle gap so stray bumps do not stack across minutes. */
private const val WHEEL_PENDING_IDLE_MS = 600L

private const val STREAM_WATCHDOG_MS = 12_000L // HLS mounts (BBC) can be slow to buffer; no error flow exists
/** After talk-to-text, wait to see if ExoPlayer actually resumed before reconnecting the live URL. */
private const val FOCUS_RESUME_MS = 1_500L
private const val STATIC_LOOP = 120           // repeats of the ~6s static asset (~12 min)
private const val FCC_RADIUS_KM = 90.0        // FM reception radius for the local dial

class HomeViewModel(
    private val dataStore: DataStore<Preferences>,
    private val audioFactory: () -> LightAudio,
    vibrator: LightVibrator,
    private val readAsset: (String) -> ByteArray?,
) : LightViewModel<Unit>() {

    // Built in [bootstrap] after the first frame. createViewModel() used to construct OkHttp,
    // a detached ExoPlayer, and ~1MB of bundled catalogs on the main thread — LightOS stays on
    // "Loading…" until that returns, which trips the wait/quit ANR dialog on cold start.
    private var http: HttpClient? = null
    private lateinit var repo: StationRepository
    private lateinit var player: LightAudioPlayer

    private val _ui = MutableStateFlow(HomeUiState())
    val ui: StateFlow<HomeUiState> = _ui.asStateFlow()

    // ViewModel → dial: move to a channel (wheel resolves By into a To respecting snap).
    private val _dialCommands = MutableSharedFlow<DialCommand>(extraBufferCapacity = 16)
    val dialCommands: SharedFlow<DialCommand> = _dialCommands.asSharedFlow()
    // Recalls stay off the wheel queue so a full buffer cannot drop them.
    private val _presetCommands = MutableSharedFlow<DialCommand.ToPreset>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val presetCommands: SharedFlow<DialCommand.ToPreset> = _presetCommands.asSharedFlow()
    /** Bumped on every preset recall so a late wheel settle cannot undo it. */
    private var dialMoveEpoch = 0

    private var playIntent = false
    /** Audio actually started for this playIntent (so a later pause is a resume candidate). */
    private var audibleThisIntent = false
    /** Wanted playback was interrupted (lock-screen pause or transient focus). */
    private var pausedWhileWantingPlay = false
    /** User fling that snap redirected; next settle should still leave preset playback. */
    private var takeNextSettleAsUserDial = false
    private var sessionCounter = 0
    private var watchdogJob: Job? = null
    private var focusResumeJob: Job? = null
    private var wheelTarget = -1 // where the wheel is steering the dial; accumulates across a spin, -1 when idle
    private var wheelPendingDetents = 0 // signed detents until [WHEEL_ENGAGE_DETENTS] before first scroll
    private var wheelPendingAtMs = 0L
    private var wheelGestureActive = false // hardware wheel drove the in-flight scroll (not touch)
    private val dialHaptics = DialHaptics(vibrator)
    private var lastTouchHapticChannel = -1
    private var touchScrollHapticsArmed = false
    private val overlays = ConcurrentHashMap<String, MarketOverlay>()
    /** Bumped on an explicit location pick so a stale Radio Browser refresh cannot clobber it. */
    private var locationEpoch = 0
    private var lastCountryCode: String? = null
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastState: String? = null
    private val persistMutex = Mutex()

    private var systemHapticsEnabled = false

    fun setSystemHapticsEnabled(enabled: Boolean) {
        systemHapticsEnabled = enabled
        syncDialHapticsEnabled()
    }

    private fun syncDialHapticsEnabled() {
        dialHaptics.enabled = systemHapticsEnabled && _ui.value.hapticFeedback
    }

    /** Touch scroll on the tuner band — arms per-channel ticks in [onCenterChanged]. */
    fun onDialTouchScrollStarted() {
        wheelGestureActive = false
        touchScrollHapticsArmed = true
        lastTouchHapticChannel = -1
        if (!_ui.value.dialPreviewing) _ui.update { it.copy(dialPreviewing = true) }
    }

    init {
        bootstrap()
    }

    private fun bootstrap() = viewModelScope.launch {
        // viewModelScope is Main.immediate — yield so createViewModel() can return and LightOS
        // can paint "Tuning in…" instead of sitting on the system Loading splash.
        yield()
        val start = withContext(Dispatchers.IO) {
            repo = StationRepository(
                dataStore,
                { RadioBrowserClient(ensureHttp()) },
                { IpGeoLocationSource(ensureHttp()) },
            )
            repo.loadLaunch()
        }
        val epoch = locationEpoch
        val country = start.cachedDial?.countryCode ?: start.seed?.countryCode ?: start.saved?.countryCode
        val cached = start.cachedDial
        if (cached != null) {
            showCachedDial(cached, start)
            // Snapshot is already a painted dial — warm Media3 on the next loop so first play
            // isn't cold, without competing with this TunerDial composition. Catalog/RB refresh
            // waits until after that so it doesn't fight Media3 for CPU.
            launch {
                yield()
                ensurePlayer()
                refreshStations(start.saved ?: cached.toQuery(), country, epoch)
            }
            return@launch
        }
        // No snapshot: Tuning in… is a static label, so Main is idle for Media3 while catalogs load.
        launch {
            yield()
            ensurePlayer()
        }
        _ui.update {
            it.copy(
                mode = HomeMode.Loading,
                presets = start.presets,
                hapticFeedback = start.hapticFeedback,
                showAm = start.showAm,
                snapToStations = start.snapToStations,
                wheelTunes = start.wheelTunes,
                verticalDial = start.verticalDial,
            )
        }
        syncDialHapticsEnabled()
        val immediate = start.seed?.takeIf(::locatedUsableForDial)
        if (immediate != null) {
            withContext(Dispatchers.IO) { ensureCatalogs(country) }
            showTuned(immediate)
            launch { refreshStations(start.saved, country, epoch) }
            return@launch
        }
        val saved = start.saved
        if (saved != null) {
            withContext(Dispatchers.IO) { ensureCatalogs(saved.countryCode) }
            val coordsOnly = LocatedStations(saved.label, emptyList(), saved.lat, saved.lon, saved.countryCode, saved.state)
            if (locatedUsableForDial(coordsOnly)) showTuned(coordsOnly)
            launch { refreshStations(saved, saved.countryCode, epoch) }
            return@launch
        }
        // First-ever launch: IP-geo for coordinates, paint the bundled dial, then Radio Browser.
        val query = withContext(Dispatchers.IO) { repo.resolveLocation() }
        if (query == null) {
            _ui.update { it.copy(mode = HomeMode.Empty("Couldn't detect your location.\n\nTap the title to set it.")) }
            return@launch
        }
        withContext(Dispatchers.IO) { ensureCatalogs(query.countryCode) }
        val coordsOnly = LocatedStations(query.label, emptyList(), query.lat, query.lon, query.countryCode, query.state)
        if (locatedUsableForDial(coordsOnly)) showTuned(coordsOnly)
        launch { refreshStations(query, query.countryCode, epoch) }
    }

    private fun ensureHttp(): HttpClient {
        http?.let { return it }
        synchronized(this) {
            http?.let { return it }
            val created = HttpClient(OkHttp) {
                engine {
                    config {
                        callTimeout(15, TimeUnit.SECONDS)
                        connectTimeout(8, TimeUnit.SECONDS)
                        readTimeout(8, TimeUnit.SECONDS)
                    }
                }
                install(ContentNegotiation) { json(LightFmJson) }
                install(DefaultRequest) { header(HttpHeaders.UserAgent, "LightFM/0.0.1") }
            }
            http = created
            return created
        }
    }

    private suspend fun refreshStations(saved: StationQuery?, countryCode: String?, epoch: Int) {
        val fresh = withContext(Dispatchers.IO) {
            val located = if (saved != null) repo.fetch(saved) else repo.locateAndFetch()
            if (epoch != locationEpoch) return@withContext located
            ensureCatalogs(located?.countryCode ?: countryCode ?: saved?.countryCode)
            located
        }
        if (epoch != locationEpoch) return
        val located = fresh?.takeIf(::locatedUsableForDial) ?: fresh
        when {
            located != null -> showTuned(located)
            _ui.value.mode !is HomeMode.Tuned -> _ui.update {
                it.copy(mode = HomeMode.Empty("Couldn't detect your location.\n\nTap the title to set it."))
            }
        }
    }

    /** Bundled overlays are disjoint; only parse the market we need (the others load on demand). */
    private fun overlayKey(countryCode: String?): String = countryCode?.uppercase() ?: "US"

    private fun ensureCatalogs(countryCode: String?) {
        overlays.computeIfAbsent(overlayKey(countryCode)) {
            MarketCatalogs.load(countryCode, readAsset)
        }
    }

    private fun overlay(countryCode: String?): MarketOverlay =
        overlays[overlayKey(countryCode)] ?: MarketOverlay(countryCode = overlayKey(countryCode))

    private fun ensurePlayer(): LightAudioPlayer {
        if (::player.isInitialized) return player
        player = audioFactory().newPlayer(
            LightPlayerSpec(
                playback = LightAudioPlayback.Detached,
                // Off: lock/home keep the queue item (station name). IcyTitle would project
                // raw StreamTitle (iTunesTrackId, ad carts) and the tool cannot rewrite it.
                streamDisplay = LightStreamDisplay.Off,
                // Speech, not Music: duckable interruptions (talk-to-text, nav prompts)
                // pause and resume, matching the stock podcast tool. Music would keep
                // mixing the stream under dictation.
                usage = LightAudioUsage.Speech,
            ),
        )
        viewModelScope.launch {
            player.isPlaying.collect { playing ->
                _ui.update { it.copy(isPlaying = playing, tuning = if (playing) false else it.tuning) }
                if (playing) {
                    audibleThisIntent = true
                    pausedWhileWantingPlay = false
                    focusResumeJob?.cancel()
                    watchdogJob?.cancel()
                    _ui.update { it.copy(error = null) }
                }
            }
        }
        // Live mounts drop when paused. playWhenReady false→true is lock-screen play.
        // Transient focus keeps playWhenReady true; playbackSuppressed flips for dictation/nav.
        viewModelScope.launch {
            player.playWhenReady.collect { ready ->
                if (!playIntent) return@collect
                if (!ready) {
                    focusResumeJob?.cancel()
                    if (playIntent && audibleThisIntent) pausedWhileWantingPlay = true
                    return@collect
                }
                if (!pausedWhileWantingPlay || player.isPlaying.value) return@collect
                scheduleFocusResume()
            }
        }
        viewModelScope.launch {
            player.playbackSuppressed.collect { suppressed ->
                if (!playIntent || !audibleThisIntent) return@collect
                if (suppressed) {
                    pausedWhileWantingPlay = true
                    focusResumeJob?.cancel()
                    return@collect
                }
                if (!pausedWhileWantingPlay || player.isPlaying.value || !player.playWhenReady.value) {
                    return@collect
                }
                scheduleFocusResume()
            }
        }
        viewModelScope.launch {
            combine(
                player.streamMetadata,
                player.queue,
                player.currentMediaItemIndex,
            ) { meta, queue, index -> Triple(meta, queue, index) }
                .collect { (meta, queue, index) ->
                    val itemArtist = queue.getOrNull(index)?.metadata?.artist
                    _ui.update { current ->
                        // URL-only ICY updates have a non-null snapshot with a null title; keep
                        // the last title and re-merge artist so ID3/lock-screen artist is not lost.
                        val icyTitle = meta?.title
                        val next = when {
                            meta == null -> null
                            isIcyAd(icyTitle) -> null
                            icyTitle == null ->
                                displayIcyTitle(current.streamTitle, current.playbackStation, itemArtist)
                            else -> displayIcyTitle(icyTitle, current.playbackStation, itemArtist)
                                ?: current.streamTitle
                        }
                        current.copy(streamTitle = next)
                    }
                }
        }
        return player
    }

    /** License-table dials only need coordinates; RB station list can be empty (offline / mirror hiccup). */
    private fun locatedUsableForDial(located: LocatedStations): Boolean {
        if (located.stations.isNotEmpty() || located.amStations.isNotEmpty()) return true
        if (located.lat == null || located.lon == null) return false
        val market = overlay(located.countryCode)
        return market.hasLicenseTable ||
            market.hasAmLicenseTable ||
            MarketCatalogs.hasBundledLicenseTable(located.countryCode)
    }

    private fun showCachedDial(dial: CachedDial, start: LaunchSnapshot) {
        val grid = DialGrid.forCountry(dial.countryCode)
        val amGrid = AmGrid.forCountry(dial.countryCode).toDialGrid()
        val map = dial.toChannelMap()
        val amMap = dial.toAmChannelMap()
        val fmChannel = dial.currentChannel.takeIf { it in 0..grid.lastChannel } ?: map.keys.minOrNull() ?: 0
        val amChannel = dial.amChannel.coerceIn(0, amGrid.lastChannel)
        val band = if (start.showAm) dial.activeBand else RadioBand.FM
        val channel = if (band == RadioBand.AM) amChannel else fmChannel
        lastCountryCode = dial.countryCode
        lastLat = dial.lat
        lastLon = dial.lon
        lastState = dial.state
        _ui.update {
            it.copy(
                activeBand = band,
                amGrid = amGrid,
                amStationByChannel = amMap,
                currentChannel = channel,
                dialGrid = grid,
                displayChannel = channel,
                error = null,
                hapticFeedback = start.hapticFeedback,
                label = dial.label,
                mode = HomeMode.Tuned(dial.label),
                parkedAmChannel = amChannel,
                parkedFmChannel = fmChannel,
                presets = start.presets,
                showAm = start.showAm,
                snapToStations = start.snapToStations,
                stationByChannel = map,
                verticalDial = start.verticalDial,
                wheelTunes = start.wheelTunes,
            )
        }
        syncDialHapticsEnabled()
    }

    private suspend fun showTuned(located: LocatedStations) {
        val epoch = locationEpoch
        val grid = DialGrid.forCountry(located.countryCode)
        val amGrid = AmGrid.forCountry(located.countryCode).toDialGrid()
        val lastAmSnapshot = usFccAmSnapshotToReuse(lastCountryCode, _ui.value.amStationByChannel)
        val (map, amMap) = withContext(Dispatchers.Default) {
            buildDial(located, located.countryCode, grid) to
                buildAmDial(located, located.countryCode, amGrid, lastAmSnapshot)
        }
        if (epoch != locationEpoch) return
        if (map.isEmpty() && amMap.isEmpty()) {
            if (_ui.value.mode is HomeMode.Tuned) return
            _ui.update { it.copy(mode = HomeMode.Empty("No stations found for ${located.label}")) }
            return
        }
        val prior = _ui.value
        val samePlace = prior.mode is HomeMode.Tuned && prior.label == located.label
        if (samePlace &&
            sameDialSlots(prior.stationByChannel, map) &&
            sameDialSlots(prior.amStationByChannel, amMap)
        ) {
            val metadataChanged =
                lastCountryCode != located.countryCode ||
                    lastLat != located.lat ||
                    lastLon != located.lon ||
                    lastState != located.state
            if (metadataChanged) {
                lastCountryCode = located.countryCode
                lastLat = located.lat
                lastLon = located.lon
                lastState = located.state
                persistDial(
                    located.label,
                    located.lat,
                    located.lon,
                    located.countryCode,
                    map,
                    prior.currentChannel,
                    located.state,
                    amMap = amMap,
                )
            }
            return
        }
        val last = grid.lastChannel
        val keepFm = when {
            !samePlace -> null
            prior.activeBand == RadioBand.FM -> prior.currentChannel
            else -> prior.parkedFmChannel
        }?.takeIf { it in 0..last }
        val keepAm = when {
            !samePlace -> 0
            prior.activeBand == RadioBand.AM -> prior.currentChannel
            else -> prior.parkedAmChannel
        }.coerceIn(0, amGrid.lastChannel)
        val band = if (samePlace) prior.activeBand else RadioBand.FM
        val fmChannel = keepFm ?: map.keys.minOrNull() ?: 0
        val initial = if (band == RadioBand.AM) keepAm else fmChannel
        val keepDisplay = prior.displayChannel.takeIf {
            samePlace && prior.activeBand == band && it in 0..prior.activeGrid.lastChannel
        }
        val priorUrl = prior.activeStations[prior.currentChannel]?.takeIf { it.hasStream }?.url
        lastCountryCode = located.countryCode
        lastLat = located.lat
        lastLon = located.lon
        lastState = located.state
        _ui.update {
            it.copy(
                activeBand = band,
                amGrid = amGrid,
                amStationByChannel = amMap,
                currentChannel = initial,
                dialGrid = grid,
                displayChannel = keepDisplay ?: initial,
                error = null,
                label = located.label,
                mode = HomeMode.Tuned(located.label),
                parkedAmChannel = keepAm,
                parkedFmChannel = fmChannel,
                stationByChannel = map,
            )
        }
        persistDial(
            located.label,
            located.lat,
            located.lon,
            located.countryCode,
            map,
            initial,
            located.state,
            amMap = amMap,
        )
        if (playIntent && samePlace && prior.activePresetSlot == null) {
            val nowStation = if (band == RadioBand.AM) amMap[initial] else map[initial]
            val nowUrl = nowStation?.takeIf { it.hasStream }?.url
            if (nowUrl != priorUrl) playChannel(initial)
        }
    }

    private fun sameDialSlots(a: Map<Int, Station>, b: Map<Int, Station>): Boolean {
        if (a.size != b.size) return false
        for ((ch, s) in a) {
            val t = b[ch] ?: return false
            if (s.url != t.url || s.name != t.name || s.callSign != t.callSign) return false
        }
        return true
    }

    private fun persistDial(
        label: String,
        lat: Double?,
        lon: Double?,
        countryCode: String?,
        map: Map<Int, Station>,
        currentChannel: Int,
        state: String? = lastState,
        amMap: Map<Int, Station> = _ui.value.amStationByChannel,
    ) {
        if (!::repo.isInitialized) return
        if (map.isEmpty() && amMap.isEmpty()) return
        val ui = _ui.value
        val fmChannel = if (ui.activeBand == RadioBand.FM) currentChannel else ui.parkedFmChannel
        val amChannel = if (ui.activeBand == RadioBand.AM) currentChannel else ui.parkedAmChannel
        val snapshot = CachedDial(
            activeBand = ui.activeBand,
            amChannel = amChannel,
            amSlots = amMap.entries.map { DialSlot(it.key, it.value) },
            countryCode = countryCode,
            currentChannel = fmChannel,
            label = label,
            lat = lat,
            lon = lon,
            slots = map.entries.map { DialSlot(it.key, it.value) },
            state = state,
        )
        viewModelScope.launch(Dispatchers.IO) {
            persistMutex.withLock { repo.saveCachedDial(snapshot) }
        }
    }

    private fun buildAmDial(
        located: LocatedStations,
        countryCode: String?,
        grid: DialGrid,
        lastAmSnapshot: Map<Int, Station> = emptyMap(),
    ): Map<Int, Station> {
        val ov = overlay(countryCode)
        val pins = ov.streamOverrides + ov.bbcStreamOverrides + ov.rteStreamOverrides +
            ov.amStreamOverrides
        return DialAssembly.buildAmDial(
            rb = located.amStations,
            grid = grid,
            lat = located.lat,
            lon = located.lon,
            amLicenseStations = ov.amLicenseStations,
            countryCode = countryCode,
            fccAmStations = ov.fccAmStations,
            lastAmSnapshot = lastAmSnapshot,
            pins = pins,
            usStreamCatalog = ov.usStreamCatalog,
        )
    }

    private fun buildDial(located: LocatedStations, countryCode: String?, grid: DialGrid): Map<Int, Station> {
        val ov = overlay(countryCode)
        val locatedPinned = if (usesLicenseePins(ov)) located else {
            located.copy(stations = DialAssembly.applyPins(located.stations, ov.streamOverrides))
        }
        return when {
            ov.fccStations.isNotEmpty() -> buildDialUs(locatedPinned, grid, ov)
            ov.licenseStations.isNotEmpty() -> buildDialWithOverlay(locatedPinned, grid, ov)
            else -> buildDialInternational(locatedPinned, grid)
        }
    }

    /** GB/IE/US attach pins via licensee matching; generic overlays pin Radio Browser by name. */
    private fun usesLicenseePins(market: MarketOverlay): Boolean =
        market.countryCode == "GB" || market.countryCode == "IE" || market.fccStations.isNotEmpty()

    // US overlay: FCC-backed dial + call-sign stream catalogs + Radio Browser.
    private fun buildDialUs(located: LocatedStations, grid: DialGrid, market: MarketOverlay): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        val rbTokens = rbNameTokens(rb)
        val lat = located.lat
        val lon = located.lon
        val catalog = market.usStreamCatalog ?: UsStreamCatalog.from(null, null, null, null, null, null)
        if (lat != null && lon != null) {
            for ((ch, f) in FccStations.near(market.fccStations, lat, lon, FCC_RADIUS_KM, grid)) {
                val pin = catalog.overrideFor(f.callSign, f.frequency)
                val m = if (pin == null) {
                    matchRbByName(f.callSign, rb, rbTokens, f.frequency)
                        ?: matchRbByFreqForFcc(f.callSign, ch, rb, grid)
                } else {
                    null
                }
                dial[ch] = stationForLicensee(f.callSign, f.frequency, pin, m, f.callSign)
            }
        }
        fillRbByFrequency(dial, rb, grid, usFmLicenseeGuard = true)
        return dial
    }

    // Name/freq/lat/lon overlay (GB, IE, and later pin files) + Radio Browser.
    private fun buildDialWithOverlay(
        located: LocatedStations,
        grid: DialGrid,
        market: MarketOverlay,
    ): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        val lat = located.lat
        val lon = located.lon
        if (lat != null && lon != null) {
            for ((ch, t) in OfcomStations.near(market.licenseStations, lat, lon, FCC_RADIUS_KM, grid)) {
                val pin = overlayStreamOverride(market, t.name, t.frequency)
                val m = if (pin == null) matchRbForLicensee(t.name, ch, rb, grid) else null
                dial[ch] = stationForLicensee(t.name, t.frequency, pin, m, callSign = null)
            }
        }
        fillRbByFrequency(dial, rb, grid)
        attachRbStreamsToLicensees(dial, rb, grid)
        if (dial.isEmpty()) return buildDialInternational(located, grid)
        // Sparse generic tables should augment Radio Browser, not replace the geo-fill path.
        if (!usesLicenseePins(market)) {
            DialAssembly.fillEmptySlots(dial, rb, grid, located.lat, located.lon)
        }
        return dial
    }

    // Other countries: RB stations on real frequencies when parseable; assign remaining streamable
    // stations to empty dial slots nearest-first (no local license table bundled).
    private fun buildDialInternational(located: LocatedStations, grid: DialGrid): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val rb = located.stations
        fillRbByFrequency(dial, rb, grid)
        DialAssembly.fillEmptySlots(dial, rb, grid, located.lat, located.lon)
        return dial
    }

    private data class RbMatchers(
        val matchByToken: (String) -> Station?,
        val matchByFreq: (Int) -> Station?,
    )

    private fun rbMatchers(rb: List<Station>, grid: DialGrid): RbMatchers {
        val rbTokens = rb.map { s ->
            s to (s.name + " " + (s.tags ?: "")).uppercase().split(Regex("[^A-Z0-9]+")).toHashSet()
        }
        return RbMatchers(
            matchByToken = { raw -> matchRbByName(raw, rb, rbTokens, frequencyMHz = null) },
            matchByFreq = { ch -> rbOnChannel(ch, rb, grid, licenseeName = null).firstOrNull() },
        )
    }

    private fun matchRbForLicensee(name: String, ch: Int, rb: List<Station>, grid: DialGrid): Station? {
        val freq = grid.channelFrequency(ch)
        matchRbByName(name, rb, rbNameTokens(rb), freq)?.let { return it }
        return rbOnChannel(ch, rb, grid, name)
            .filter { it.hasStream }
            .maxByOrNull { rbNameAffinity(name, it.name) }
            ?.takeIf { rbNameAffinity(name, it.name) > 0 }
    }

    private fun rbNameTokens(rb: List<Station>) = rb.map { s ->
        s to (s.name + " " + (s.tags ?: "")).uppercase().split(Regex("[^A-Z0-9]+")).toHashSet()
    }

    private fun matchRbByName(
        raw: String,
        rb: List<Station>,
        rbTokens: List<Pair<Station, HashSet<String>>>,
        frequencyMHz: Double?,
    ): Station? {
        val c = StreamOverrides.matchKey(raw)
        rb.firstOrNull {
            StreamOverrides.matchKey(it.name) == c && usRbOkForFmDial(c, frequencyMHz, it)
        }?.let { return it }
        matchBbcNational(raw, rb)?.let { return it }
        matchRteNational(raw, rb)?.let { return it }
        rbTokens.firstOrNull {
            isLikelyUsCallSign(c) && c in it.second && usRbOkForFmDial(c, frequencyMHz, it.first)
        }?.first?.let { return it }
        if (frequencyMHz != null && !isLikelyUsCallSign(c)) {
            return rb.mapNotNull { station ->
                val aff = rbNameAffinity(raw, station.name)
                if (aff < 40) return@mapNotNull null
                val parsed = station.frequency ?: return@mapNotNull null
                if (abs(parsed - frequencyMHz) > 0.2) return@mapNotNull null
                aff to station
            }.maxByOrNull { it.first }?.second
        }
        return null
    }

    private fun usRbOkForFmDial(callSign: String, frequencyMHz: Double?, station: Station): Boolean {
        if (frequencyMHz == null || !isLikelyUsCallSign(StreamOverrides.streamKey(callSign))) return true
        if (UsFmStreamRules.amBrandingWrongForFm(station.name, frequencyMHz)) return false
        if (UsFmStreamRules.fmFrequenciesInTitle(station.name).isNotEmpty()) return true
        station.frequency?.let { parsed ->
            if (abs(parsed - frequencyMHz) > 0.2) return false
        }
        return true
    }

    private fun matchRbByFreqForFcc(callSign: String, ch: Int, rb: List<Station>, grid: DialGrid): Station? {
        val freq = grid.channelFrequency(ch)
        return rbOnChannel(ch, rb, grid, callSign)
            .firstOrNull { usRbOkForFmDial(callSign, freq, it) }
    }

    /** Ofcom/RB pairing for BBC nationals and regional services. */
    private fun matchBbcNational(ofcomName: String, rb: List<Station>): Station? {
        val key = StreamOverrides.matchKey(ofcomName)
        if (!key.startsWith("BBC")) return null
        val bbcNum = Regex("""BBCRADIO(\d)""").find(key)?.groupValues?.get(1)
        if (bbcNum != null) {
            val want = "BBCRADIO$bbcNum"
            return rb.firstOrNull { candidate ->
                val k = StreamOverrides.matchKey(candidate.name)
                k.contains(want) && !isBbcVariantNoise(k) &&
                    (bbcNum != "5" || k.contains("5") || k.contains("LIVE"))
            }
        }
        if (key.contains("6MUSIC")) {
            return rb.firstOrNull { StreamOverrides.matchKey(it.name).contains("6MUSIC") }
        }
        if (key.contains("WORLDSERVICE") || key.contains("WORLD")) {
            return rb.firstOrNull { StreamOverrides.matchKey(it.name).contains("WORLDSERVICE") }
        }
        return null
    }

    private fun matchRteNational(licensee: String, rb: List<Station>): Station? {
        val want = rteBundleKey(StreamOverrides.matchKey(licensee)) ?: return null
        return rb.firstOrNull { rteBundleKey(StreamOverrides.matchKey(it.name)) == want }
    }

    private fun isBbcVariantNoise(key: String): Boolean =
        listOf("DANCE", "ANTHEM", "NEWS", "HD").any { key.contains(it) }

    private fun rbOnChannel(ch: Int, rb: List<Station>, grid: DialGrid, licenseeName: String?): List<Station> =
        rb.filter { it.frequency?.let(grid::channelForFrequency) == ch }

    private fun rbNameAffinity(licensee: String, candidate: String): Int {
        val a = StreamOverrides.matchKey(licensee)
        val b = StreamOverrides.matchKey(candidate)
        if (a == b) return 100
        if (a.startsWith("BBC") && b.startsWith("BBC")) {
            val an = Regex("""\d""").find(a)?.value
            val bn = Regex("""\d""").find(b)?.value
            if (an != null && an == bn) return 80
        }
        if (a.startsWith("RTE") && b.contains("RTE")) {
            if (a.contains("2FM") && b.contains("2FM")) return 80
            if (a.contains("LYRIC") && b.contains("LYRIC")) return 80
            if (a.contains("GAELTACHTA") && b.contains("GAELTACHTA")) return 80
            if (a.contains("RADIO1") && b.contains("RADIO1")) return 80
        }
        if (a.length >= 6 && (b.contains(a) || a.contains(b))) return 40
        return 0
    }

    private fun fillRbByFrequency(
        dial: MutableMap<Int, Station>,
        rb: List<Station>,
        grid: DialGrid,
        usFmLicenseeGuard: Boolean = false,
    ) {
        for (s in rb) {
            val ch = s.frequency?.let(grid::channelForFrequency) ?: continue
            val dialFreq = grid.channelFrequency(ch)
            if (ch !in dial) {
                if (usFmLicenseeGuard && !usRbOkForFmDial(s.name, dialFreq, s)) continue
                dial[ch] = s
                continue
            }
            val existing = dial[ch]!!
            val licensee = existing.callSign ?: existing.name
            if (!existing.hasStream && s.hasStream && rbNameAffinity(existing.name, s.name) > 0) {
                if (usFmLicenseeGuard && !usRbOkForFmDial(licensee, dialFreq, s)) continue
                dial[ch] = mergeRbStream(existing, s)
            }
        }
    }

    private fun attachRbStreamsToLicensees(dial: MutableMap<Int, Station>, rb: List<Station>, grid: DialGrid) {
        for ((ch, existing) in dial.toList()) {
            if (existing.hasStream) continue
            val existingKey = StreamOverrides.matchKey(existing.name)
            if (bbcBundleKey(existingKey) != null || rteBundleKey(existingKey) != null) continue
            matchRbForLicensee(existing.name, ch, rb, grid)?.takeIf { it.hasStream }?.let {
                dial[ch] = mergeRbStream(existing, it)
            }
        }
    }

    private fun mergeRbStream(licensee: Station, rb: Station): Station =
        licensee.copy(
            uuid = rb.uuid,
            url = rb.url,
        )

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

    private fun overlayStreamOverride(
        market: MarketOverlay,
        stationName: String,
        frequency: Double,
    ): StreamOverride? = when (market.countryCode) {
        "GB" -> ukStreamOverride(market, stationName, frequency)
        "IE" -> ieStreamOverride(market, stationName)
        else -> market.streamOverrides[StreamOverrides.matchKey(stationName)]
    }

    /** Map Ofcom `Station` strings (and regional variants) onto bundled UK stream keys. */
    private fun ukStreamOverride(
        market: MarketOverlay,
        stationName: String,
        frequency: Double,
    ): StreamOverride? {
        val key = StreamOverrides.matchKey(stationName)
        val ukStreamOverrides = market.streamOverrides
        bbcBundleKey(key)?.let { market.bbcStreamOverrides[it] }?.let { return it }
        ukStreamOverrides[key]?.let { return it }
        val alias = when {
            key.contains("CAPITALXTRA") -> "CAPITALXTRAUK"
            key.contains("COOLFMDOWNTOWN") -> if (frequency <= 97.6) "COOLFM" else "DOWNTOWNRADIO"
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
        return null
    }

    private fun ieStreamOverride(market: MarketOverlay, stationName: String): StreamOverride? {
        val key = StreamOverrides.matchKey(stationName)
        val ieStreamOverrides = market.streamOverrides
        rteBundleKey(key)?.let { market.rteStreamOverrides[it] }?.let { return it }
        ieStreamOverrides[key]?.let { return it }
        val alias = when {
            key.contains("SPINSOUTHWEST") || key.contains("SPINSW") -> "SPINSOUTHWEST"
            key.contains("SPIN") -> "SPIN1038"
            key.contains("CLASSICHITS") || key == "4FM" -> "CLASSICHITS"
            key.contains("NEWSTALK") -> "NEWSTALK"
            key.contains("TODAYFM") || key == "TODAY" -> "TODAYFM"
            key.contains("BEAT") -> "BEAT102103"
            key.contains("IRADIO") -> "IRADIO"
            key.contains("GALWAYBAY") -> "GALWAYBAYFM"
            key.contains("SUNSHINE") -> "SUNSHINE1068"
            key.contains("FM104") -> "FM104"
            key.contains("Q102") -> "Q102"
            key.contains("98FM") || key.contains("DUBLINS98") -> "98FM"
            key.contains("RADIONOVA") || key == "NOVA" -> "RADIONOVA"
            key.contains("LIVE95") -> "LIVE95"
            key.contains("NORTHERNSOUND") -> "NORTHERNSOUND"
            key.contains("REDFM") || (key.contains("RED") && key.contains("CORK")) -> "REDFM"
            key.contains("CORK") && key.contains("96") -> "CORKS96FM"
            key.contains("UCC") -> "UCC983FM"
            key.contains("WIRED") -> "WIREDFM"
            key.contains("WLR") -> "WLRFM"
            else -> null
        }
        alias?.let { ieStreamOverrides[it] }?.let { return it }
        val prefixes = listOf(
            "SPINSOUTHWEST",
            "HIGHLANDRADIO",
            "MIDWESTRADIO",
            "SHANNONSIDE",
            "EASTCOAST",
            "NORTHERNSOUND",
            "RADIOKERRY",
            "GALWAYBAY",
            "CLASSICHITS",
            "NEWSTALK",
            "TODAYFM",
        )
        for (prefix in prefixes) {
            if (key.startsWith(prefix) || key.contains(prefix)) ieStreamOverrides[prefix]?.let { return it }
        }
        return null
    }

    private fun rteBundleKey(key: String): String? {
        if (!key.contains("RTE") && !key.contains("RAIDIONAGAELTACHTA") && !key.contains("RNAG")) return null
        return when {
            key.contains("2FM") -> "RTE2FM"
            key.contains("LYRIC") -> "RTELYRICFM"
            key.contains("GAELTACHTA") || key.contains("RNAG") -> "RTERAIDIONAGAELTACHTA"
            key.contains("RADIO1") || key == "RTE1" -> "RTERADIO1"
            else -> null
        }
    }

    private fun bbcBundleKey(key: String): String? {
        if (!key.startsWith("BBC")) {
            return if (key.contains("WORLDSERVICE")) "WORLDSERVICE" else null
        }
        Regex("""BBCRADIO(\d)""").find(key)?.let { return "BBCRADIO${it.groupValues[1]}" }
        if (key.contains("6MUSIC")) return "BBCRADIO6MUSIC"
        if (key.contains("5LIVE") || key.contains("RADIO5")) return "BBCRADIO5LIVE"
        if (key.contains("WORLDSERVICE")) return "WORLDSERVICE"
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
        val grid = _ui.value.activeGrid
        val scrolling = wheelTarget in 0..grid.lastChannel
        val movement = if (scrolling) {
            delta
        } else {
            val now = SystemClock.uptimeMillis()
            if (wheelPendingDetents != 0 && now - wheelPendingAtMs > WHEEL_PENDING_IDLE_MS) {
                wheelPendingDetents = 0
            }
            wheelPendingAtMs = now
            wheelPendingDetents += delta
            if (abs(wheelPendingDetents) < WHEEL_ENGAGE_DETENTS) return true
            wheelPendingDetents = 0
            delta // engage on this detent only — don't apply the absorbed detent too
        }
        // Accumulate from the running wheel target (not the lagging center) so a fast spin keeps
        // advancing; the dial chases the latest target continuously. Reset to -1 on settle.
        // The wheel steps channel-by-channel through everything (incl. the empties between stations) —
        // only a fling/swipe snaps to stations (see onSettled), so you can glide to any frequency.
        val base = wheelTarget.takeIf { it in 0..grid.lastChannel } ?: _ui.value.displayChannel
        val next = (base + movement).coerceIn(0, grid.lastChannel)
        if (next == base) return true // at band edge — consume wheel, no tune / haptic
        wheelGestureActive = true
        wheelTarget = next
        if (!_ui.value.dialPreviewing) _ui.update { it.copy(dialPreviewing = true) }
        dialHaptics.pulseWheel()
        _dialCommands.tryEmit(DialCommand.To(wheelTarget, epoch = dialMoveEpoch, userGesture = true))
        return true
    }

    /** Play the tuned channel, or fully stop the stream (so it doesn't keep streaming when idle). */
    fun togglePlayStop() {
        if (_ui.value.mode is HomeMode.Loading) return
        if (_ui.value.isPlaying || _ui.value.tuning) {
            stopPlayback()
        } else {
            val channel = _ui.value.displayChannel
            commitChannel(channel)
            playChannel(channel)
        }
    }


    // Snap only lands on channels that actually have a playable stream.
    private fun playableChannels(): List<Int> =
        _ui.value.activeStations.filterValues { it.hasStream }.keys.sorted()

    private fun nextInKeys(keys: List<Int>, from: Int, dir: Int): Int {
        val last = _ui.value.activeGrid.lastChannel
        if (keys.isEmpty()) return (from + dir).coerceIn(0, last)
        return if (dir > 0) keys.firstOrNull { it > from } ?: keys.first()
        else keys.lastOrNull { it < from } ?: keys.last()
    }

    /** The dial finished scrolling and landed on [channel]. Retune only now (never mid-scroll). */
    fun onSettled(channel: Int, fromUserGesture: Boolean, band: RadioBand, epoch: Int) {
        if (ignoreDialSettle(_ui.value.activeBand, dialMoveEpoch, band, epoch)) return
        if (channel !in 0.._ui.value.activeGrid.lastChannel) return
        val byWheel = wheelGestureActive
        wheelGestureActive = false
        wheelTarget = -1 // dial came to rest → next wheel spin starts from here
        wheelPendingDetents = 0
        wheelPendingAtMs = 0L
        if (fromUserGesture) {
            touchScrollHapticsArmed = false
            lastTouchHapticChannel = -1
        }

        if (fromUserGesture && _ui.value.snapToStations && !byWheel) {
            val snap = playableChannels()
            if (snap.isNotEmpty() && channel !in snap) {
                val nearest = snap.minByOrNull { abs(it - channel) }!!
                if (nearest != channel) {
                    // Snap's follow-up settle is programmatic; keep the user's intent to take the dial.
                    takeNextSettleAsUserDial = _ui.value.activePresetSlot != null
                    _dialCommands.tryEmit(DialCommand.To(nearest, epoch = dialMoveEpoch, userGesture = false))
                    return
                }
            }
        }
        val userWantsDial = fromUserGesture || takeNextSettleAsUserDial
        takeNextSettleAsUserDial = false
        if (_ui.value.dialPreviewing) _ui.update { it.copy(dialPreviewing = false) }
        if (channel == _ui.value.currentChannel &&
            !(userWantsDial && _ui.value.activePresetSlot != null)
        ) {
            return
        }
        commitChannel(channel)
        if (playIntent) playChannel(channel) // only retune if actively listening
    }

    /** Live centered channel while scrolling — drives the header readout and touch haptics. */
    fun onCenterChanged(channel: Int) {
        if (channel !in 0.._ui.value.activeGrid.lastChannel) return
        if (channel == _ui.value.displayChannel) return
        _ui.update { it.copy(displayChannel = channel) }
        if (!touchScrollHapticsArmed || wheelScrollDrivingList() || channel == lastTouchHapticChannel) return
        lastTouchHapticChannel = channel
        dialHaptics.pulseTouch()
    }

    /** True only while a wheel detent is still animating the band — not after the wheel has settled. */
    private fun wheelScrollDrivingList(): Boolean {
        if (!wheelGestureActive) return false
        val last = _ui.value.activeGrid.lastChannel
        return wheelTarget in 0..last
    }

    private fun stationAtDisplay(): Station? = _ui.value.activeStations[_ui.value.displayChannel]

    /** Tap a channel on the active scale: tune to it and play. */
    fun tuneAndPlay(channel: Int) {
        if (channel !in 0.._ui.value.activeGrid.lastChannel) return
        commitChannel(channel)
        playChannel(channel)
    }

    /** Tap the dim scale: that band becomes live and its parked channel sits under the needle. */
    fun activateBand(band: RadioBand) {
        val prior = _ui.value
        if (band == prior.activeBand) return
        val leaving = prior.displayChannel.coerceIn(0, prior.activeGrid.lastChannel)
        val restore = prior.parkedChannel(band).coerceIn(0, prior.gridFor(band).lastChannel)
        wheelTarget = -1
        wheelPendingDetents = 0
        wheelGestureActive = false
        _ui.update {
            it.copy(
                activeBand = band,
                activePresetSlot = null,
                currentChannel = restore,
                displayChannel = restore,
                dialPreviewing = false,
                parkedAmChannel = if (prior.activeBand == RadioBand.AM) leaving else it.parkedAmChannel,
                parkedFmChannel = if (prior.activeBand == RadioBand.FM) leaving else it.parkedFmChannel,
            )
        }
        persistCurrentDial(restore)
        if (playIntent) playChannel(restore)
    }

    private fun commitChannel(channel: Int, activePresetSlot: Int? = null) {
        _ui.update {
            it.copy(
                activePresetSlot = activePresetSlot,
                currentChannel = channel,
                parkedAmChannel = if (it.activeBand == RadioBand.AM) channel else it.parkedAmChannel,
                parkedFmChannel = if (it.activeBand == RadioBand.FM) channel else it.parkedFmChannel,
            )
        }
        persistCurrentDial(channel)
    }

    private fun persistCurrentDial(channel: Int = _ui.value.currentChannel) {
        persistDial(
            _ui.value.label,
            lastLat,
            lastLon,
            lastCountryCode,
            _ui.value.stationByChannel,
            channel,
            amMap = _ui.value.amStationByChannel,
        )
    }

    private fun playChannel(channel: Int) {
        val station = _ui.value.activeStations[channel]
        if (station != null && station.hasStream) playStation(station) else playStatic(station)
    }

    private fun playStation(station: Station) {
        playIntent = true
        pausedWhileWantingPlay = false
        focusResumeJob?.cancel()
        _ui.update {
            it.copy(
                error = null,
                playbackStation = station,
                streamTitle = null,
                tuning = true,
            )
        }
        val playback = ensurePlayer()
        playback.setMediaQueue(
            listOf(LightAudioItem(LightAudioSource.UrlSource(station.url), LightMediaMetadata(title = station.name))),
            startIndex = 0,
        )
        playback.play()
        startWatchdog()
    }

    // Empty channel → local static loop. Plays instantly (no network), so no watchdog.
    private fun playStatic(station: Station? = null) {
        playIntent = true
        pausedWhileWantingPlay = false
        focusResumeJob?.cancel()
        watchdogJob?.cancel()
        _ui.update {
            it.copy(
                error = null,
                playbackStation = station,
                streamTitle = null,
                tuning = false,
            )
        }
        val items = List(STATIC_LOOP) {
            LightAudioItem(LightAudioSource.AssetSource("static.bin"), LightMediaMetadata(title = "Static"))
        }
        val playback = ensurePlayer()
        playback.setMediaQueue(items, startIndex = 0)
        playback.play()
    }

    private fun stopPlayback() {
        playIntent = false
        audibleThisIntent = false
        pausedWhileWantingPlay = false
        focusResumeJob?.cancel()
        watchdogJob?.cancel()
        if (::player.isInitialized) player.stop()
        _ui.update {
            it.copy(
                activePresetSlot = null,
                playbackStation = null,
                streamTitle = null,
                tuning = false,
            )
        }
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = viewModelScope.launch {
            delay(STREAM_WATCHDOG_MS)
            if (!playIntent || !::player.isInitialized) return@launch
            if (player.isPlaying.value) {
                // Reconcile the UI if playback began before the tuning state was set or its
                // isPlaying notification was missed while replacing the queue.
                _ui.update { it.copy(isPlaying = true, tuning = false, error = null) }
            } else {
                _ui.update { it.copy(tuning = false, error = "Station unavailable") }
            }
        }
    }

    // ---- Presets ----

    fun playPreset(slot: Int) {
        val preset = _ui.value.presets.getOrNull(slot) ?: return
        if (!preset.station.hasStream) return
        val hit = presetOnCurrentDial(_ui.value, preset.station)
        val epoch = invalidatePendingDialMove()
        if (hit != null) jumpDialToPreset(hit, slot, epoch) else {
            _ui.update {
                it.copy(
                    activePresetSlot = slot,
                    dialMoveEpoch = epoch,
                    dialPreviewing = false,
                )
            }
        }
        playStation(preset.station)
    }

    /** Drop in-flight wheel/fling settles so they cannot undo this recall. */
    private fun invalidatePendingDialMove(): Int {
        wheelTarget = -1
        wheelPendingDetents = 0
        wheelGestureActive = false
        takeNextSettleAsUserDial = false
        dialMoveEpoch += 1
        return dialMoveEpoch
    }

    /** Move the visible scale under the needle. Off-market memories do not call this. */
    private fun jumpDialToPreset(hit: PresetDialHit, slot: Int, epoch: Int) {
        val prior = _ui.value
        val leaving = prior.displayChannel.coerceIn(0, prior.activeGrid.lastChannel)
        val channel = hit.channel.coerceIn(0, prior.gridFor(hit.band).lastChannel)
        _ui.update {
            it.copy(
                activeBand = hit.band,
                activePresetSlot = slot,
                currentChannel = channel,
                dialMoveEpoch = epoch,
                dialPreviewing = false,
                displayChannel = channel,
                parkedAmChannel = when {
                    prior.activeBand == RadioBand.AM && hit.band != RadioBand.AM -> leaving
                    hit.band == RadioBand.AM -> channel
                    else -> it.parkedAmChannel
                },
                parkedFmChannel = when {
                    prior.activeBand == RadioBand.FM && hit.band != RadioBand.FM -> leaving
                    hit.band == RadioBand.FM -> channel
                    else -> it.parkedFmChannel
                },
            )
        }
        persistCurrentDial(channel)
        if (hit.band == prior.activeBand) {
            _presetCommands.tryEmit(DialCommand.ToPreset(channel, epoch = epoch))
        }
    }

    /** Save the currently tuned station into a memory slot (only real, streamable stations). */
    fun savePreset(slot: Int) {
        val station = stationAtDisplay()?.takeIf { it.hasStream } ?: return
        val updated = _ui.value.presets.toMutableList().also { it[slot] = RadioPreset(slot, station) }
        _ui.update { it.copy(presets = updated) }
        viewModelScope.launch { repo.savePresets(updated) }
    }

    /** Append the tuned station as a new memory slot (the "+" button, once all slots are filled). */
    fun addPreset() {
        val station = stationAtDisplay()?.takeIf { it.hasStream } ?: return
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

    fun toggleHapticFeedback() {
        val enabled = !_ui.value.hapticFeedback
        _ui.update { it.copy(hapticFeedback = enabled) }
        syncDialHapticsEnabled()
        viewModelScope.launch { repo.saveHapticFeedback(enabled) }
    }

    fun toggleShowAm() {
        val prior = _ui.value
        val enabled = !prior.showAm
        if (!enabled && prior.activeBand == RadioBand.AM) activateBand(RadioBand.FM)
        _ui.update { it.copy(showAm = enabled) }
        viewModelScope.launch { repo.saveShowAm(enabled) }
    }

    // ---- Location (from autocomplete) ----

    fun applyLocation(query: StationQuery) {
        viewModelScope.launch {
            val epoch = ++locationEpoch
            _ui.update { it.copy(mode = HomeMode.Loading, sheetOpen = false) }
            stopPlayback()
            withContext(Dispatchers.IO) {
                repo.saveQuery(query)
                ensureCatalogs(query.countryCode)
            }
            val coordsOnly = LocatedStations(query.label, emptyList(), query.lat, query.lon, query.countryCode, query.state)
            if (locatedUsableForDial(coordsOnly)) showTuned(coordsOnly)
            val located = withContext(Dispatchers.IO) { repo.fetch(query) }
            if (epoch != locationEpoch) return@launch
            showTuned(located)
        }
    }

    private fun scheduleFocusResume() {
        focusResumeJob?.cancel()
        focusResumeJob = viewModelScope.launch {
            delay(FOCUS_RESUME_MS)
            if (!canFocusResume()) return@launch
            if (player.playbackState.value == LightPlaybackState.Buffering) {
                // Service already re-prepared; wait it out and only steal if it dies.
                player.playbackState.first { it != LightPlaybackState.Buffering }
                if (!canFocusResume()) return@launch
                if (
                    player.playbackState.value != LightPlaybackState.Idle &&
                    player.playbackState.value != LightPlaybackState.Ended
                ) return@launch
            }
            reconnectPlayback()
        }
    }

    private fun canFocusResume(): Boolean =
        playIntent &&
            pausedWhileWantingPlay &&
            ::player.isInitialized &&
            !player.isPlaying.value &&
            player.playWhenReady.value &&
            !player.playbackSuppressed.value

    private fun reconnectPlayback() {
        val station = _ui.value.playbackStation
        if (station != null && station.hasStream) {
            playStation(station)
        } else {
            playChannel(_ui.value.currentChannel)
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        if (
            playIntent &&
            audibleThisIntent &&
            ::player.isInitialized &&
            player.playWhenReady.value &&
            !player.playbackSuppressed.value &&
            !player.isPlaying.value
        ) {
            reconnectPlayback()
        }
    }

    override fun onCleared() {
        focusResumeJob?.cancel()
        watchdogJob?.cancel()
        if (::player.isInitialized) player.release()
        http?.close()
        super.onCleared()
    }
}
