package com.lightfm.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Limits fling speed so scroll offset updates (and haptics) keep up; still feels brisk. */
private const val MAX_TUNER_FLING_VELOCITY_PX_PER_SEC = 4_500f
private const val SCROLL_POLL_IDLE_MS = 48L
private const val SCROLL_POLL_ACTIVE_MS = 16L
/** Ignore brief isScrollInProgress=false gaps so slow drags don't disarm haptics mid-gesture. */
private const val SCROLL_SETTLE_DEBOUNCE_MS = 72L

/**
 * Retro tuner (top half). A header shows the tuned frequency + station name (flipping live as you
 * scroll); below is a Sony-style two-sided scale: AM on one side of the rail, FM on the other.
 * The inactive column is a parked ghost — dim, not scrolling — and a tap makes that band live.
 * Wheel / fling / channel taps stay on the active grid; bands never wrap into each other.
 * AM/FM is labeled on the scale, not a header chip. Stations with a stream play (▶ LIVE), known
 * stations with none show static ("no stream"), empties are static.
 * The band renders horizontally (car-radio faceplate) or vertically (hi-fi scale) per state.verticalDial.
 */
@Composable
fun TunerDial(
    state: HomeUiState,
    commands: SharedFlow<DialCommand>,
    modifier: Modifier = Modifier,
    onActivateBand: (RadioBand) -> Unit,
    onDialTouchScrollStarted: () -> Unit = {},
    onSettled: (Int, Boolean) -> Unit,
    onTapChannel: (Int) -> Unit,
    onCenter: (Int) -> Unit,
) {
    val fmListState = rememberLazyListState()
    val amListState = rememberLazyListState()
    val listState = if (state.activeBand == RadioBand.AM) amListState else fmListState
    val scope = rememberCoroutineScope()
    val grid = state.activeGrid
    var scrollFromCommand by remember { mutableStateOf(false) }
    var awaitUserSettle by remember { mutableStateOf(false) }
    // Step through every channel index when center jumps (fast fling / wheel animation).
    var stepCenterChannels by remember { mutableStateOf(false) }
    var fingerOnBand by remember { mutableStateOf(false) }
    val fingerOnBandLatest by rememberUpdatedState(fingerOnBand)
    val channels = remember(grid) { (0..grid.lastChannel).toList() }
    val snap = rememberSnapFlingBehavior(remember(listState) { SnapLayoutInfoProvider(listState, SnapPosition.Center) })
    val scrollFromCommandLatest by rememberUpdatedState(scrollFromCommand)
    val lastChannelLatest by rememberUpdatedState(grid.lastChannel)
    val armTouchDialScroll = {
        awaitUserSettle = true
        stepCenterChannels = true
        onDialTouchScrollStarted()
    }
    val armTouchDialScrollLatest by rememberUpdatedState(armTouchDialScroll)

    val centered by remember { derivedStateOf { listState.centeredIndex() } }

    LaunchedEffect(state.stationByChannel, state.amStationByChannel, grid, state.activeBand) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        listState.scrollToItem(state.currentChannel.coerceIn(0, grid.lastChannel))
    }
    // Re-center when the dial flips orientation (the LazyRow ↔ LazyColumn swap shares this listState):
    // jump the new list to the channel that was showing so the tuned frequency stays under the needle.
    LaunchedEffect(state.verticalDial, state.activeBand) {
        listState.scrollToItem(state.displayChannel.coerceIn(0, grid.lastChannel))
    }
    // collectLatest: a new tick cancels the in-flight animation and chases the newest target, so a
    // fast spin scrolls smoothly forward instead of queuing one full animation per detent.
    LaunchedEffect(listState) {
        commands.collectLatest { cmd ->
            val userGesture = when (cmd) {
                is DialCommand.By -> cmd.userGesture
                is DialCommand.To -> cmd.userGesture
            }
            if (userGesture) {
                awaitUserSettle = true
                stepCenterChannels = true
            }
            scrollFromCommand = true
            val target = when (cmd) {
                is DialCommand.By -> listState.centeredIndex() + cmd.delta
                is DialCommand.To -> cmd.index
            }.coerceIn(0, lastChannelLatest)
            try {
                listState.animateScrollToItem(target)
            } finally {
                scrollFromCommand = false
            }
        }
    }
    LaunchedEffect(listState) {
        var wasActive = false
        snapshotFlow { listState.isScrollInProgress || fingerOnBand }.collect { active ->
            if (active) {
                if (!wasActive) {
                    if (scrollFromCommand) {
                        scrollFromCommand = false
                    } else if (!fingerOnBand) {
                        armTouchDialScrollLatest()
                    }
                }
                wasActive = true
            } else if (wasActive) {
                delay(SCROLL_SETTLE_DEBOUNCE_MS)
                if (listState.isScrollInProgress || fingerOnBand) return@collect
                val user = awaitUserSettle
                awaitUserSettle = false
                stepCenterChannels = false
                wasActive = false
                onSettled(listState.centeredIndex(), user)
            }
        }
    }
    val onCenterLatest by rememberUpdatedState(onCenter)
    LaunchedEffect(listState, grid) {
        val lastCh = grid.lastChannel
        var lastReported = listState.scrollCenterChannel(lastCh)
        while (isActive) {
            if (!listState.isScrollInProgress && !fingerOnBandLatest) {
                delay(SCROLL_POLL_IDLE_MS)
                val idleChannel = listState.scrollCenterChannel(lastCh)
                if (idleChannel != lastReported) {
                    onCenterLatest(idleChannel)
                    lastReported = idleChannel
                }
                continue
            }
            delay(SCROLL_POLL_ACTIVE_MS)
            val channel = listState.scrollCenterChannel(lastCh)
            if (channel == lastReported) continue
            onCenterLatest(channel)
            lastReported = channel
        }
    }

    val onTap: (Int) -> Unit = { ch ->
        onTapChannel(ch)
        scope.launch { listState.animateScrollToItem(ch) }
    }
    val listPointerModifier = Modifier.pointerInput(state.activeBand) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            fingerOnBand = true
            if (!scrollFromCommandLatest) armTouchDialScrollLatest()
            waitForUpOrCancellation()
            fingerOnBand = false
        }
    }
    val bandModifier = modifier.cappedTunerFlingScroll(vertical = state.verticalDial)
    val listModifier = Modifier.fillMaxSize().then(listPointerModifier)
    if (state.verticalDial) {
        VerticalDualBand(bandModifier, listModifier, state, listState, snap, channels, centered, onTap, onActivateBand)
    } else {
        HorizontalDualBand(bandModifier, listModifier, state, listState, snap, channels, centered, onTap, onActivateBand)
    }
}

private val RailThickness = 1.5.dp
/** Short axis of every tick — same on AM and FM, active and parked. */
private val TickThickness = 1.dp
/** Longest tick (playable). The needle is a hairline of this length on each side of the rail. */
private const val MaxTickDepthGu = 1.8f
/** Previous FM needle: 4.dp on the live scale's ticks only, not a bar through both sides. */
private val NeedleThickness = 4.dp

// Horizontal: AM labels + ticks above the rail, FM ticks + labels below. Inactive side is a parked
// ghost; the live LazyRow is the only thing that flings. Needle is a center hairline.
@Composable
private fun HorizontalDualBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
    onActivateBand: (RadioBand) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxMaxWidth = maxWidth
        val itemWidth = 4.2f.gridUnitsAsDp()
        val sidePad = ((boxMaxWidth - itemWidth) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 1.7f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        val needleLen = MaxTickDepthGu.gridUnitsAsDp()
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                HorizontalScale(
                    aboveRail = true,
                    band = RadioBand.AM,
                    channels = channels,
                    centered = centered,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listModifier = listModifier,
                    listState = listState,
                    maxWidth = boxMaxWidth,
                    onActivateBand = onActivateBand,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
            Box(
                Modifier.fillMaxWidth().height(RailThickness)
                    .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
            )
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                HorizontalScale(
                    aboveRail = false,
                    band = RadioBand.FM,
                    channels = channels,
                    centered = centered,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listModifier = listModifier,
                    listState = listState,
                    maxWidth = boxMaxWidth,
                    onActivateBand = onActivateBand,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            if (state.activeBand == RadioBand.AM) {
                Box(Modifier.width(NeedleThickness).height(needleLen).background(LightThemeTokens.colors.content))
            } else {
                Spacer(Modifier.height(needleLen))
            }
            Spacer(Modifier.height(RailThickness))
            if (state.activeBand == RadioBand.FM) {
                Box(Modifier.width(NeedleThickness).height(needleLen).background(LightThemeTokens.colors.content))
            } else {
                Spacer(Modifier.height(needleLen))
            }
        }
        EdgeFades(vertical = false, size = 6f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
        ScaleBandCaptions(
            amActive = state.activeBand == RadioBand.AM,
            fmActive = state.activeBand == RadioBand.FM,
            onActivateAm = { onActivateBand(RadioBand.AM) },
            onActivateFm = { onActivateBand(RadioBand.FM) },
            vertical = false,
        )
    }
}

@Composable
private fun HorizontalScale(
    aboveRail: Boolean,
    band: RadioBand,
    channels: List<Int>,
    centered: Int,
    gap: Dp,
    itemWidth: Dp,
    labelSlot: Dp,
    listModifier: Modifier,
    listState: LazyListState,
    maxWidth: Dp,
    onActivateBand: (RadioBand) -> Unit,
    onTap: (Int) -> Unit,
    sidePad: Dp,
    snap: FlingBehavior,
    state: HomeUiState,
) {
    val active = state.activeBand == band
    val grid = if (active) state.activeGrid else state.gridFor(band)
    val stations = state.stationsFor(band)
    if (active) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = sidePad),
            flingBehavior = snap,
            modifier = listModifier,
            state = listState,
            verticalAlignment = if (aboveRail) Alignment.Bottom else Alignment.Top,
        ) {
            itemsIndexed(channels, key = { _, ch -> "${band}_$ch" }) { _, channel ->
                val t = tickStyle(grid, stations[channel], channel == centered, dimmed = false)
                HorizontalTick(
                    aboveRail = aboveRail,
                    channel = channel,
                    gap = gap,
                    grid = grid,
                    haptic = state.hapticFeedback,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    onTap = onTap,
                    t = t,
                )
            }
        }
    } else {
        ParkedHorizontalScale(
            aboveRail = aboveRail,
            gap = gap,
            grid = grid,
            haptic = state.hapticFeedback,
            itemWidth = itemWidth,
            labelSlot = labelSlot,
            maxWidth = maxWidth,
            onActivate = { onActivateBand(band) },
            parked = state.parkedChannel(band).coerceIn(0, grid.lastChannel),
            stations = stations,
        )
    }
}

@Composable
private fun HorizontalTick(
    aboveRail: Boolean,
    channel: Int,
    gap: Dp,
    grid: DialGrid,
    haptic: Boolean,
    itemWidth: Dp,
    labelSlot: Dp,
    onTap: ((Int) -> Unit)?,
    t: TickStyle,
) {
    Column(
        modifier = Modifier
            .width(itemWidth)
            .fillMaxHeight()
            .then(
                if (onTap != null) Modifier.lightClickable(hapticsEnabled = haptic) { onTap(channel) }
                else Modifier,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (aboveRail) Arrangement.Bottom else Arrangement.Top,
    ) {
        if (aboveRail) {
            Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                if (t.showLabel(channel)) {
                    LightText(grid.channelLabel(channel), variant = LightTextVariant.Fine, color = t.labelColor)
                }
            }
            Spacer(Modifier.height(gap))
            Box(Modifier.width(t.thickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
        } else {
            Box(Modifier.width(t.thickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
            Spacer(Modifier.height(gap))
            Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                if (t.showLabel(channel)) {
                    LightText(grid.channelLabel(channel), variant = LightTextVariant.Fine, color = t.labelColor)
                }
            }
        }
    }
}

@Composable
private fun ParkedHorizontalScale(
    aboveRail: Boolean,
    gap: Dp,
    grid: DialGrid,
    haptic: Boolean,
    itemWidth: Dp,
    labelSlot: Dp,
    maxWidth: Dp,
    onActivate: () -> Unit,
    parked: Int,
    stations: Map<Int, Station>,
) {
    val visible = (maxWidth / itemWidth).toInt().coerceAtLeast(1)
    val center = visible / 2
    Row(
        Modifier.fillMaxSize().lightClickable(hapticsEnabled = haptic, onClick = onActivate),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = if (aboveRail) Alignment.Bottom else Alignment.Top,
    ) {
        repeat(visible) { i ->
            val channel = parked + (i - center)
            if (channel in 0..grid.lastChannel) {
                val t = tickStyle(grid, stations[channel], selected = channel == parked, dimmed = true)
                HorizontalTick(
                    aboveRail = aboveRail,
                    channel = channel,
                    gap = gap,
                    grid = grid,
                    haptic = haptic,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    onTap = null,
                    t = t,
                )
            } else {
                Spacer(Modifier.width(itemWidth))
            }
        }
    }
}

// Vertical: AM ticks/labels left of the rail, FM right. Needle is a center hairline. Tiny AM / FM
// captions sit at the foot of each column (not a header chip). Inactive column is a parked ghost.
@Composable
private fun VerticalDualBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
    onActivateBand: (RadioBand) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxMaxHeight = maxHeight
        val itemHeight = 2.1f.gridUnitsAsDp()
        val sidePad = ((boxMaxHeight - itemHeight) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 3.8f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        val needleLen = MaxTickDepthGu.gridUnitsAsDp()
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                VerticalScale(
                    band = RadioBand.AM,
                    channels = channels,
                    centered = centered,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = true,
                    listModifier = listModifier,
                    listState = listState,
                    maxHeight = boxMaxHeight,
                    onActivateBand = onActivateBand,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
            Box(
                Modifier.fillMaxHeight().width(RailThickness)
                    .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
            )
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                VerticalScale(
                    band = RadioBand.FM,
                    channels = channels,
                    centered = centered,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = false,
                    listModifier = listModifier,
                    listState = listState,
                    maxHeight = boxMaxHeight,
                    onActivateBand = onActivateBand,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
        }
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
            if (state.activeBand == RadioBand.AM) {
                Box(Modifier.width(needleLen).height(NeedleThickness).background(LightThemeTokens.colors.content))
            } else {
                Spacer(Modifier.width(needleLen))
            }
            Spacer(Modifier.width(RailThickness))
            if (state.activeBand == RadioBand.FM) {
                Box(Modifier.width(needleLen).height(NeedleThickness).background(LightThemeTokens.colors.content))
            } else {
                Spacer(Modifier.width(needleLen))
            }
        }
        EdgeFades(vertical = true, size = 3.5f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
        ScaleBandCaptions(
            amActive = state.activeBand == RadioBand.AM,
            fmActive = state.activeBand == RadioBand.FM,
            onActivateAm = { onActivateBand(RadioBand.AM) },
            onActivateFm = { onActivateBand(RadioBand.FM) },
            vertical = true,
        )
    }
}

@Composable
private fun VerticalScale(
    band: RadioBand,
    channels: List<Int>,
    centered: Int,
    gap: Dp,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    listModifier: Modifier,
    listState: LazyListState,
    maxHeight: Dp,
    onActivateBand: (RadioBand) -> Unit,
    onTap: (Int) -> Unit,
    sidePad: Dp,
    snap: FlingBehavior,
    state: HomeUiState,
) {
    val active = state.activeBand == band
    val grid = if (active) state.activeGrid else state.gridFor(band)
    val stations = state.stationsFor(band)
    if (active) {
        LazyColumn(
            contentPadding = PaddingValues(top = sidePad, bottom = sidePad),
            flingBehavior = snap,
            horizontalAlignment = if (labelsTowardStart) Alignment.End else Alignment.Start,
            modifier = listModifier,
            state = listState,
        ) {
            itemsIndexed(channels, key = { _, ch -> "${band}_$ch" }) { _, channel ->
                val t = tickStyle(grid, stations[channel], channel == centered, dimmed = false)
                VerticalTick(
                    channel = channel,
                    gap = gap,
                    grid = grid,
                    haptic = state.hapticFeedback,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = labelsTowardStart,
                    onTap = onTap,
                    t = t,
                )
            }
        }
    } else {
        ParkedVerticalScale(
            gap = gap,
            grid = grid,
            haptic = state.hapticFeedback,
            itemHeight = itemHeight,
            labelSlot = labelSlot,
            labelsTowardStart = labelsTowardStart,
            maxHeight = maxHeight,
            onActivate = { onActivateBand(band) },
            parked = state.parkedChannel(band).coerceIn(0, grid.lastChannel),
            stations = stations,
        )
    }
}

@Composable
private fun VerticalTick(
    channel: Int,
    gap: Dp,
    grid: DialGrid,
    haptic: Boolean,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    onTap: ((Int) -> Unit)?,
    t: TickStyle,
) {
    val label = @Composable {
        Box(Modifier.width(labelSlot), contentAlignment = if (labelsTowardStart) Alignment.CenterEnd else Alignment.CenterStart) {
            if (t.showLabel(channel)) {
                LightText(grid.channelLabel(channel), variant = LightTextVariant.Fine, color = t.labelColor, maxLines = 1)
            }
        }
    }
    val tick = @Composable {
        Box(Modifier.width(t.depth.gridUnitsAsDp()).height(t.thickness).background(t.tickColor))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(itemHeight)
            .then(
                if (onTap != null) Modifier.lightClickable(hapticsEnabled = haptic) { onTap(channel) }
                else Modifier,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (labelsTowardStart) Arrangement.End else Arrangement.Start,
    ) {
        if (labelsTowardStart) {
            label()
            Spacer(Modifier.width(gap))
            tick()
        } else {
            tick()
            Spacer(Modifier.width(gap))
            label()
        }
    }
}

@Composable
private fun ParkedVerticalScale(
    gap: Dp,
    grid: DialGrid,
    haptic: Boolean,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    maxHeight: Dp,
    onActivate: () -> Unit,
    parked: Int,
    stations: Map<Int, Station>,
) {
    val visible = (maxHeight / itemHeight).toInt().coerceAtLeast(1)
    val center = visible / 2
    Column(
        Modifier.fillMaxSize().lightClickable(hapticsEnabled = haptic, onClick = onActivate),
        horizontalAlignment = if (labelsTowardStart) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.Center,
    ) {
        repeat(visible) { i ->
            val channel = parked + (i - center)
            if (channel in 0..grid.lastChannel) {
                val t = tickStyle(grid, stations[channel], selected = channel == parked, dimmed = true)
                VerticalTick(
                    channel = channel,
                    gap = gap,
                    grid = grid,
                    haptic = haptic,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = labelsTowardStart,
                    onTap = null,
                    t = t,
                )
            } else {
                Spacer(Modifier.height(itemHeight))
            }
        }
    }
}

/**
 * Sony-style AM/FM names at the foot of each scale — not a header chip.
 * Vertical: AM left / FM right, captions at the column feet.
 * Horizontal: AM above / FM below, captions at the left of each side.
 * Dual-scale passes [amActive]/[fmActive] from the selected band; tap activates that band.
 */
@Composable
internal fun BoxScope.ScaleBandCaptions(
    amActive: Boolean = false,
    fmActive: Boolean = true,
    onActivateAm: (() -> Unit)? = null,
    onActivateFm: (() -> Unit)? = null,
    vertical: Boolean,
) {
    val pad = 0.6f.gridUnitsAsDp()
    val amColor = scaleCaptionColor(amActive)
    val fmColor = scaleCaptionColor(fmActive)
    val amMod = Modifier.align(if (vertical) Alignment.BottomStart else Alignment.TopStart).padding(pad)
        .then(if (onActivateAm != null) Modifier.lightClickable(onClick = onActivateAm) else Modifier)
    val fmMod = Modifier.align(if (vertical) Alignment.BottomEnd else Alignment.BottomStart).padding(pad)
        .then(if (onActivateFm != null) Modifier.lightClickable(onClick = onActivateFm) else Modifier)
    LightText("AM", color = amColor, modifier = amMod, variant = LightTextVariant.Fine)
    LightText("FM", color = fmColor, modifier = fmMod, variant = LightTextVariant.Fine)
}

@Composable
private fun scaleCaptionColor(active: Boolean): Color {
    val base = LightThemeTokens.colors.contentSecondary
    return if (active) base else base.copy(alpha = 0.35f)
}

// Fades the band into the background at the two edges it scrolls toward (top/bottom vertical,
// left/right horizontal), so channels dissolve out near the ends instead of hard-clipping.
@Composable
private fun BoxScope.EdgeFades(vertical: Boolean, size: Dp, color: Color) {
    if (vertical) {
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(size).background(Brush.verticalGradient(listOf(color, Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(size).background(Brush.verticalGradient(listOf(Color.Transparent, color))))
    } else {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(size).background(Brush.horizontalGradient(listOf(color, Color.Transparent))))
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(size).background(Brush.horizontalGradient(listOf(color, Color.Transparent))))
    }
}

// Shared per-channel styling. depth = tick's long axis (grid units); short-axis thickness is the same
// on both scales. Active vs parked is alpha only. The selected channel's label brightens to full
// content; ticks stay faint (number + needle carry the dial). A known station we can't stream dims
// so streamable ones pop. Parked scales use the same dim language as unstreamable ticks.
private class TickStyle(
    val depth: Float,
    val thickness: Dp,
    val tickColor: Color,
    val labelColor: Color,
    private val grid: DialGrid,
    private val hasStation: Boolean,
    private val selected: Boolean,
) {
    // Sparse labels, dense ticks: show a number only for stations, the selected channel, or majors.
    fun showLabel(channel: Int): Boolean = hasStation || selected || grid.showMajorLabel(channel)
}

@Composable
private fun tickStyle(grid: DialGrid, entry: Station?, selected: Boolean, dimmed: Boolean): TickStyle {
    val hasStation = entry != null
    val playable = entry?.hasStream == true
    val depth = when {
        playable -> MaxTickDepthGu
        hasStation -> 1.3f
        else -> 0.8f
    }
    val base = if (selected && !dimmed) LightThemeTokens.colors.content else LightThemeTokens.colors.contentSecondary
    // A known station we can't stream (call sign only → static) reads clearly dimmer so streamable
    // ones pop; the selected channel still lifts a bit (via base) so the tuned frequency stays legible.
    val unstreamable = hasStation && !playable
    val labelColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = if (selected) 0.45f else 0.3f)
        unstreamable -> base.copy(alpha = 0.3f)
        else -> base
    }
    val tickColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = 0.15f)
        unstreamable -> base.copy(alpha = 0.15f)
        else -> base.copy(alpha = 0.45f)
    }
    return TickStyle(depth, TickThickness, tickColor, labelColor, grid, hasStation, selected)
}

private fun LazyListState.centeredIndex(): Int {
    val info = layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return firstVisibleItemIndex
    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo.minByOrNull { abs((it.offset + it.size / 2) - viewportCenter) }?.index
        ?: firstVisibleItemIndex
}

/** Uniform-channel estimate from pixel scroll — finer than [centeredIndex] during flings. */
private fun LazyListState.scrollCenterChannel(lastChannel: Int): Int {
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return firstVisibleItemIndex.coerceIn(0, lastChannel)
    val itemSize = visible.first().size
    if (itemSize <= 0) return centeredIndex().coerceIn(0, lastChannel)
    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    val scrolled = firstVisibleItemIndex * itemSize + firstVisibleItemScrollOffset
    val ch = (scrolled + viewportCenter - itemSize / 2f) / itemSize
    return ch.roundToInt().coerceIn(0, lastChannel)
}

@Composable
private fun Modifier.cappedTunerFlingScroll(vertical: Boolean): Modifier {
    val connection = remember(vertical) {
        object : NestedScrollConnection {
            override suspend fun onPreFling(available: Velocity): Velocity {
                val cap = MAX_TUNER_FLING_VELOCITY_PX_PER_SEC
                return if (!vertical) {
                    val excess = when {
                        available.x > cap -> available.x - cap
                        available.x < -cap -> available.x + cap
                        else -> 0f
                    }
                    Velocity(excess, 0f)
                } else {
                    val excess = when {
                        available.y > cap -> available.y - cap
                        available.y < -cap -> available.y + cap
                        else -> 0f
                    }
                    Velocity(0f, excess)
                }
            }
        }
    }
    return nestedScroll(connection)
}
