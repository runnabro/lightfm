package com.lightfm.radio

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Shared JSON — tolerant of Radio Browser's extra fields and our own schema drift. */
val LightFmJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** A playable station. `url` is Radio Browser's resolved (HTTPS) stream URL. */
@Serializable
data class Station(
    val uuid: String,
    val name: String,
    val url: String,
    val codec: String? = null,
    val bitrate: Int = 0,
    val tags: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val frequency: Double? = null, // FM MHz only (FCC, or parsed from the name). Never AM as 0.61.
    val callSign: String? = null,  // FCC call sign when this channel is FCC-backed
    val frequencyKhz: Int? = null, // AM, integer kHz (610 not 0.61). Null on FM rows.
)

// Formats the stock SDK's ExoPlayer can't play — DASH/SmoothStreaming (no modules) and raw playlists
// (.pls/.m3u aren't media sources). HLS (.m3u8) IS playable via the media3-exoplayer-hls dep added by
// install-into-sdk.sh. Guarding here keeps a stray unsupported URL (e.g. from Radio Browser) from
// crashing the player — it just shows the call sign and plays static instead.
private val UNPLAYABLE_STREAM = Regex("""\.(pls|m3u|mpd|ism|isml)(\?.*)?$""", RegexOption.IGNORE_CASE)
private val PRESET_FREQ_IN_NAME = Regex("""(?<!\d)(7[6-9]|8\d|9\d|10[0-8])\.\d(?!\d)""")
private val PRESET_SKIP_WORDS = setOf("AM", "FM", "MHZ", "THE")
private val PRESET_WHITESPACE = Regex("""\s+""")

/** Whether this dial entry has a playable stream (vs a real station we know of but can't stream). */
val Station.hasStream: Boolean
    get() = (url.startsWith("https://") || url.startsWith("http://")) &&
        !UNPLAYABLE_STREAM.containsMatchIn(url)

/**
 * Compact preset-tile caption. Frequency is a poor discriminator across countries (88.5
 * everywhere); a call sign or the first 3–4 letters of the name reads as the station.
 */
fun Station.presetLabel(): String {
    callSign?.trim()?.takeIf { it.isNotEmpty() }?.let { sign ->
        val core = sign.substringBefore('-').filter { it.isLetterOrDigit() }
        if (core.length >= 3) return core.take(4)
    }
    val stripped = name.replace(PRESET_FREQ_IN_NAME, " ").replace(PRESET_WHITESPACE, " ").trim()
    for (token in stripped.split(' ')) {
        val core = token.filter { it.isLetterOrDigit() }
        if (core.none { it.isLetter() }) continue
        if (core.uppercase() in PRESET_SKIP_WORDS) continue
        return if (core.length <= 4) core else core.take(4)
    }
    frequency?.let { return "%.1f".format(it) }
    return stripped.take(4).ifBlank { "—" }
}

fun Station.presetFrequencyLabel(): String? =
    frequencyKhz?.let { frequencyReadout(it.toDouble(), RadioBand.AM) }
        ?: frequency?.let { frequencyReadout(it) }

/** A saved memory slot (0..5) holding a whole station so it plays even off the current dial. */
@Serializable
data class RadioPreset(val slot: Int, val station: Station)

/** Tick on this location's dial that a memory should jump to, if any. */
data class PresetDialHit(val band: RadioBand, val channel: Int)

/**
 * A memory jumps the needle only when that station is on this location's visible dial.
 * Same frequency in another market is not a match. AM ticks count only while the AM scale is shown.
 */
internal fun presetOnCurrentDial(state: HomeUiState, station: Station): PresetDialHit? {
    val fm = channelMatchingPreset(state.stationByChannel, station)?.let { PresetDialHit(RadioBand.FM, it) }
    val am = if (state.showAm) {
        channelMatchingPreset(state.amStationByChannel, station)?.let { PresetDialHit(RadioBand.AM, it) }
    } else {
        null
    }
    val preferAm = station.frequencyKhz != null
    return when {
        preferAm && am != null -> am
        !preferAm && fm != null -> fm
        state.activeBand == RadioBand.AM && am != null -> am
        fm != null -> fm
        else -> am
    }
}

private fun channelMatchingPreset(map: Map<Int, Station>, preset: Station): Int? =
    map.entries.firstOrNull { stationsMatchForPreset(it.value, preset) }?.key

/**
 * Identity, not frequency. Same band first; known conflicting calls never match, even when a
 * shared overlay uuid (`ov_KJR`) or stream URL (KBVM/KMME) would otherwise collide.
 */
internal fun stationsMatchForPreset(dial: Station, preset: Station): Boolean {
    if (!sameBroadcastBand(dial, preset)) return false
    val dialCall = presetCallCore(dial.callSign)
    val presetCall = presetCallCore(preset.callSign)
    if (dialCall != null && presetCall != null && dialCall != presetCall) return false
    if (preset.uuid.isNotBlank() && dial.uuid == preset.uuid) return true
    if (preset.url.isNotBlank() && dial.url == preset.url) return true
    return dialCall != null && dialCall == presetCall
}

private fun presetCallCore(callSign: String?): String? {
    val core = callSign?.uppercase()?.substringBefore('-')?.filter { it.isLetterOrDigit() }
    return core?.takeIf { it.length >= 3 }
}

private fun sameBroadcastBand(a: Station, b: Station): Boolean =
    (a.frequencyKhz != null) == (b.frequencyKhz != null)

/** Location resolved to a Radio Browser query + a human label for the top bar. */
@Serializable
data class StationQuery(
    val countryCode: String?,
    val state: String?,
    val label: String,
    val lat: Double? = null,
    val lon: Double? = null,
)

/** ViewModel → dial: move the tuner by a delta (wheel) or to a channel (recall/tap). */
sealed interface DialCommand {
    data class By(val delta: Int, val epoch: Int = 0, val userGesture: Boolean = true) : DialCommand
    data class To(val index: Int, val epoch: Int = 0, val userGesture: Boolean = false) : DialCommand
    /** Same-band memory recall. Clears a pending wheel settle so it cannot undo the jump. */
    data class ToPreset(val index: Int, val epoch: Int = 0) : DialCommand
}

internal val DialCommand.dialEpoch: Int
    get() = when (this) {
        is DialCommand.By -> epoch
        is DialCommand.To -> epoch
        is DialCommand.ToPreset -> epoch
    }

/**
 * Whether this command should arm (`true`), clear (`false`), or leave (`null`) a pending
 * user settle. Snap follow-up uses [DialCommand.To] with `userGesture = false` so an
 * in-flight user settle still counts; [DialCommand.ToPreset] clears it.
 */
internal fun DialCommand.pendingUserSettleAfter(): Boolean? = when (this) {
    is DialCommand.By -> if (userGesture) true else null
    is DialCommand.To -> if (userGesture) true else null
    is DialCommand.ToPreset -> false
}

internal fun DialCommand.targetIndex(current: Int): Int = when (this) {
    is DialCommand.By -> current + delta
    is DialCommand.To -> index
    is DialCommand.ToPreset -> index
}

/** True when a late settle belongs to a previous band or a move that a preset already replaced. */
internal fun ignoreDialSettle(
    activeBand: RadioBand,
    liveEpoch: Int,
    settleBand: RadioBand,
    settleEpoch: Int,
): Boolean = settleBand != activeBand || settleEpoch != liveEpoch

/** Wheel commands older than the latest recall must not enter the shared dial queue. */
internal fun dialCommandIsLive(cmd: DialCommand, liveEpoch: Int): Boolean =
    cmd is DialCommand.ToPreset || cmd.dialEpoch >= liveEpoch

/** Epoch a replacement move should report, even when the list never emits a fresh scroll start. */
internal fun settleEpochWhenMoveTakesControl(
    fromCommand: Boolean,
    commandEpoch: Int,
    publishedEpoch: Int,
): Int = if (fromCommand) commandEpoch else publishedEpoch

/**
 * Epoch to keep after the settle debounce if input resumed. A command uses its epoch,
 * a new drag uses the published epoch, and a stationary press leaves the previous
 * epoch so a recall still rejects the old scroll.
 */
internal fun settleEpochAfterDebounceResume(
    commandEpoch: Int,
    fromCommand: Boolean,
    previousEpoch: Int,
    publishedEpoch: Int,
    scrolling: Boolean,
): Int = when {
    fromCommand -> commandEpoch
    scrolling -> publishedEpoch
    else -> previousEpoch
}

/** A press during debounce must not arm; a real drag in that window must. */
internal fun shouldArmUserSettleAfterDebounceResume(
    fromCommand: Boolean,
    scrolling: Boolean,
): Boolean = scrolling && !fromCommand

/** A location the user picked from autocomplete (city or ZIP). */
data class GeoChoice(
    val label: String,
    val countryCode: String?,
    val state: String?,
    val lat: Double,
    val lon: Double,
) {
    fun toQuery() = StationQuery(countryCode, state, label, lat, lon)
}

/** Stations plus the label + coords they were fetched for; cached for offline relaunch. */
data class LocatedStations(
    val label: String,
    val stations: List<Station>,
    val lat: Double? = null,
    val lon: Double? = null,
    val countryCode: String? = null,
    val state: String? = null,
    val amStations: List<Station> = emptyList(),
)

/** One painted dial channel, persisted so relaunch does not reparse FCC/Ofcom catalogs. */
@Serializable
data class DialSlot(
    val channel: Int,
    val station: Station,
)

/** Which scale is live on the two-sided dial. Captions live on the dial, not in the header. */
@Serializable
enum class RadioBand { AM, FM }

/** Last fully built dial. Returning launches paint this, then refresh in the background. */
@Serializable
data class CachedDial(
    val activeBand: RadioBand = RadioBand.FM,
    val amChannel: Int = 0,
    val amSlots: List<DialSlot> = emptyList(),
    val countryCode: String? = null,
    val currentChannel: Int = 0,
    val label: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val slots: List<DialSlot> = emptyList(),
    val state: String? = null,
) {
    fun toChannelMap(): Map<Int, Station> = slots.toChannelMap()

    fun toAmChannelMap(): Map<Int, Station> = amSlots.toChannelMap()

    fun toQuery() = StationQuery(
        countryCode = countryCode,
        label = label,
        lat = lat,
        lon = lon,
        state = state,
    )

    /** False when slot indices were painted on a different band (e.g. IE on the US 0.2 MHz grid). */
    fun slotsMatchGrid(grid: DialGrid): Boolean = slotsMatch(grid, currentChannel, slots) { it.frequency }

    /** Same check for the AM scale; empty [amSlots] (older snapshots) still match. */
    fun amSlotsMatchGrid(grid: DialGrid): Boolean =
        slotsMatch(grid, amChannel, amSlots) { it.frequencyKhz?.toDouble() ?: it.frequency }
}

private fun List<DialSlot>.toChannelMap(): Map<Int, Station> {
    val map = LinkedHashMap<Int, Station>(size)
    for (slot in this) map[slot.channel] = slot.station
    return map
}

private fun slotsMatch(
    grid: DialGrid,
    currentChannel: Int,
    slots: List<DialSlot>,
    frequencyOf: (Station) -> Double?,
): Boolean {
    if (currentChannel !in 0..grid.lastChannel) return false
    for (slot in slots) {
        if (slot.channel !in 0..grid.lastChannel) return false
        val freq = frequencyOf(slot.station) ?: continue
        val expected = grid.channelForFrequency(freq) ?: return false
        if (expected != slot.channel) return false
    }
    return true
}

sealed interface HomeMode {
    data object Loading : HomeMode
    data class Tuned(val label: String) : HomeMode
    data class Empty(val message: String) : HomeMode
}

data class HomeUiState(
    val mode: HomeMode = HomeMode.Loading,
    val label: String = "",
    val activeBand: RadioBand = RadioBand.FM,
    val dialGrid: DialGrid = DialGrid.US,
    val amGrid: DialGrid = DialGrid.US_AM,
    val stationByChannel: Map<Int, Station> = emptyMap(),
    val amStationByChannel: Map<Int, Station> = emptyMap(),
    val currentChannel: Int = 0,
    val displayChannel: Int = 0, // live centered channel (header); currentChannel commits on settle
    val parkedAmChannel: Int = 0,
    val parkedFmChannel: Int = 0,
    val dialMoveEpoch: Int = 0, // latest memory-jump generation; TunerUi captures this on a new gesture
    val dialPreviewing: Boolean = false, // finger/wheel still moving; header follows the tick even on the original channel
    val isPlaying: Boolean = false,
    val tuning: Boolean = false,
    val playbackStation: Station? = null, // what's in the player; not the preview tick or an editable slot
    val presets: List<RadioPreset?> = List(PRESET_COUNT) { null },
    val activePresetSlot: Int? = null, // which preset was recalled (highlight only that one, not dupes)
    val error: String? = null,
    val hapticFeedback: Boolean = true,
    val snapToStations: Boolean = false,
    val streamTitle: String? = null, // live ICY StreamTitle while a station is playing
    val wheelTunes: Boolean = true,
    val verticalDial: Boolean = false,
    val sheetOpen: Boolean = false,
    val showAm: Boolean = true,
) {
    val activeGrid: DialGrid get() = if (activeBand == RadioBand.AM) amGrid else dialGrid
    val activeStations: Map<Int, Station>
        get() = if (activeBand == RadioBand.AM) amStationByChannel else stationByChannel
    val current: Station? get() = activeStations[currentChannel]
    val hasStations: Boolean get() = stationByChannel.isNotEmpty()
    /**
     * Header readout: the preview tick while scrolling, otherwise the station actually playing
     * (a memory can play without moving the needle).
     */
    val heardStation: Station?
        get() {
            if (dialPreviewing) return activeStations[displayChannel]
            return playbackStation ?: activeStations[displayChannel]
        }

    fun gridFor(band: RadioBand): DialGrid = if (band == RadioBand.AM) amGrid else dialGrid

    fun parkedChannel(band: RadioBand): Int = when {
        band == activeBand -> displayChannel
        band == RadioBand.AM -> parkedAmChannel
        else -> parkedFmChannel
    }

    fun stationsFor(band: RadioBand): Map<Int, Station> =
        if (band == RadioBand.AM) amStationByChannel else stationByChannel
    // Offer "+" (add another slot) only once every existing slot is filled.
    val canAddPreset: Boolean get() = presets.isNotEmpty() && presets.all { it != null }
}

const val PRESET_COUNT = 6 // minimum memory slots; grows past this via the + button
