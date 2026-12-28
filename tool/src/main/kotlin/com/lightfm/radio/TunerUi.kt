package com.lightfm.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.filter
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
 * Retro tuner (top half). Overflow **Show AM band** (default on). Off paints the original FM-only scale.
 * When on: AM left of the rail, FM right (horizontal: AM above, FM below). Pointer-down on
 * a side makes that band live at its parked last-channel; the same gesture can scroll that
 * list. A tap does not tune under the finger. Overflow still toggles the AM scale.
 */
@Composable
fun TunerDial(
    state: HomeUiState,
    commands: SharedFlow<DialCommand>,
    presetCommands: SharedFlow<DialCommand.ToPreset>,
    modifier: Modifier = Modifier,
    onActivateBand: (RadioBand) -> Unit = {},
    onCenter: (Int) -> Unit,
    onDialTouchScrollStarted: () -> Unit = {},
    onSettled: (Int, Boolean, RadioBand, Int) -> Unit,
    onTapChannel: (Int) -> Unit,
) {
    val fmListState = rememberLazyListState()
    val amListState = rememberLazyListState()
    val amLive = state.showAm && state.activeBand == RadioBand.AM
    val listState = if (amLive) amListState else fmListState
    val scope = rememberCoroutineScope()
    val grid = if (amLive) state.amGrid else state.dialGrid
    var scrollFromCommand by remember { mutableStateOf(false) }
    var awaitUserSettle by remember { mutableStateOf(false) }
    var settleEpoch by remember { mutableStateOf(0) }
    var gestureEpoch by remember { mutableStateOf(0) }
    val liveEpochLatest by rememberUpdatedState(state.dialMoveEpoch)
    val settleBand = if (amLive) RadioBand.AM else RadioBand.FM
    // Step through every channel index when center jumps (fast fling / wheel animation).
    var stepCenterChannels by remember { mutableStateOf(false) }
    var fingerOnBand by remember { mutableStateOf(false) }
    val fingerOnBandLatest by rememberUpdatedState(fingerOnBand)
    val channels = remember(grid) { (0..grid.lastChannel).toList() }
    val snap = rememberSnapFlingBehavior(remember(listState) { SnapLayoutInfoProvider(listState, SnapPosition.Center) })
    val lastChannelLatest by rememberUpdatedState(grid.lastChannel)
    val armTouchDialScroll = {
        awaitUserSettle = true
        stepCenterChannels = true
        settleEpoch = liveEpochLatest
        onDialTouchScrollStarted()
    }
    val armTouchDialScrollLatest by rememberUpdatedState(armTouchDialScroll)

    val centered by remember(listState) { derivedStateOf { listState.centeredIndex() } }

    LaunchedEffect(state.activeStations, grid, state.activeBand) {
        if (listState.isScrollInProgress || fingerOnBand) return@LaunchedEffect
        listState.scrollToItem(state.currentChannel.coerceIn(0, grid.lastChannel))
    }
    // Re-center when the dial flips orientation or band (LazyRow ↔ LazyColumn / AM ↔ FM).
    LaunchedEffect(state.verticalDial, state.activeBand, state.showAm) {
        if (fingerOnBand) return@LaunchedEffect
        listState.scrollToItem(state.displayChannel.coerceIn(0, grid.lastChannel))
    }
    // Wheel and preset are separate flows. Stale wheel commands are dropped before the shared
    // queue so they cannot overwrite a recall or cancel its animation via collectLatest.
    LaunchedEffect(listState) {
        coroutineScope {
            val incoming = Channel<DialCommand>(Channel.CONFLATED)
            fun liveEpoch() = maxOf(settleEpoch, liveEpochLatest)
            val wheelJob = launch {
                commands.collect { cmd ->
                    if (!dialCommandIsLive(cmd, liveEpoch())) return@collect
                    incoming.send(cmd)
                }
            }
            val presetJob = launch {
                presetCommands.collect { cmd ->
                    if (cmd.epoch > settleEpoch) settleEpoch = cmd.epoch
                    incoming.send(cmd)
                }
            }
            try {
                incoming.consumeAsFlow()
                    .filter { dialCommandIsLive(it, liveEpoch()) }
                    .collectLatest { cmd ->
                        settleEpoch = cmd.dialEpoch
                        gestureEpoch = cmd.dialEpoch
                        when (val pending = cmd.pendingUserSettleAfter()) {
                            true -> {
                                awaitUserSettle = true
                                stepCenterChannels = true
                            }
                            false -> awaitUserSettle = false
                            null -> {}
                        }
                        scrollFromCommand = true
                        val target = cmd.targetIndex(listState.centeredIndex()).coerceIn(0, lastChannelLatest)
                        try {
                            listState.animateScrollToItem(target)
                        } finally {
                            scrollFromCommand = false
                        }
                    }
            } finally {
                wheelJob.cancel()
                presetJob.cancel()
                incoming.close()
            }
        }
    }
    LaunchedEffect(listState, settleBand) {
        var wasActive = false
        var wasScrolling = false
        snapshotFlow { listState.isScrollInProgress to fingerOnBand }.collect { (scrolling, finger) ->
            val active = scrolling || finger
            if (active) {
                // Arm settle-snap only when the list actually moves. A stationary press
                // (band switch) must not retune the parked channel.
                if (scrollFromCommand) {
                    scrollFromCommand = false
                    gestureEpoch = settleEpochWhenMoveTakesControl(
                        fromCommand = true,
                        commandEpoch = settleEpoch,
                        publishedEpoch = liveEpochLatest,
                    )
                } else if (scrolling && !wasScrolling) {
                    gestureEpoch = settleEpochWhenMoveTakesControl(
                        fromCommand = false,
                        commandEpoch = settleEpoch,
                        publishedEpoch = liveEpochLatest,
                    )
                    armTouchDialScrollLatest()
                }
                wasScrolling = scrolling
                wasActive = true
            } else if (wasActive) {
                delay(SCROLL_SETTLE_DEBOUNCE_MS)
                val scrollingNow = listState.isScrollInProgress
                val fingerNow = fingerOnBand
                if (scrollingNow || fingerNow) {
                    // snapshotFlow may not emit a fresh scroll-start edge. A press must
                    // not adopt the recall epoch; a new drag must arm a user settle.
                    gestureEpoch = settleEpochAfterDebounceResume(
                        commandEpoch = settleEpoch,
                        fromCommand = scrollFromCommand,
                        previousEpoch = gestureEpoch,
                        publishedEpoch = liveEpochLatest,
                        scrolling = scrollingNow,
                    )
                    if (shouldArmUserSettleAfterDebounceResume(
                            fromCommand = scrollFromCommand,
                            scrolling = scrollingNow,
                        )
                    ) {
                        armTouchDialScrollLatest()
                    }
                    if (scrollFromCommand) scrollFromCommand = false
                    wasScrolling = scrollingNow
                    wasActive = true
                    return@collect
                }
                val user = awaitUserSettle
                awaitUserSettle = false
                stepCenterChannels = false
                wasActive = false
                wasScrolling = false
                onSettled(listState.centeredIndex(), user, settleBand, gestureEpoch)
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
    val onFingerDown = { fingerOnBand = true }
    val onFingerUp = { fingerOnBand = false }
    val listPointerModifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            onFingerDown()
            waitForUpOrCancellation()
            onFingerUp()
        }
    }
    val bandModifier = modifier.cappedTunerFlingScroll(vertical = state.verticalDial)
    val listModifier = Modifier.fillMaxSize().then(listPointerModifier)
    if (!state.showAm) {
        if (state.verticalDial) {
            FmOnlyVerticalBand(bandModifier, listModifier, state, grid, listState, snap, channels, centered, onTap)
        } else {
            FmOnlyHorizontalBand(bandModifier, listModifier, state, grid, listState, snap, channels, centered, onTap)
        }
    } else if (state.verticalDial) {
        DualVerticalBand(
            amListState = amListState,
            fmListState = fmListState,
            modifier = bandModifier,
            onActivateBand = onActivateBand,
            onFingerDown = onFingerDown,
            onFingerUp = onFingerUp,
            onTap = onTap,
            state = state,
        )
    } else {
        DualHorizontalBand(
            amListState = amListState,
            fmListState = fmListState,
            modifier = bandModifier,
            onActivateBand = onActivateBand,
            onFingerDown = onFingerDown,
            onFingerUp = onFingerUp,
            onTap = onTap,
            state = state,
        )
    }
}

private val RailThickness = 1.5.dp
/** Short axis of every tick — same on AM and FM, live and parked. */
private val TickThickness = 1.dp
private const val MaxTickDepthGu = 1.4f
private const val OriginalNeedleLengthGu = 2.8f
private val OriginalNeedleThickness = 4.dp
/** FM-only notch sits slightly on the rail instead of flush against its edge. */
private val FmOnlyNeedleRailOverlap = 1.dp
/** Dual scale: thicker rail, rectangle marker on the rail (not a bar through labels). */
private val DualRailThickness = 4.dp
private val DualMarkerAcrossRail = DualRailThickness
private const val DualMarkerAlongRailGu = 1.5f

// Original FM-only chrome (Show AM off): ticks up from a bottom rail, labels below, 4.dp × 2.8gu needle.
@Composable
private fun FmOnlyHorizontalBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    grid: DialGrid,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val itemWidth = 4.2f.gridUnitsAsDp()
        val sidePad = ((maxWidth - itemWidth) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 1.7f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        val stations = state.stationByChannel
        LazyRow(
            contentPadding = PaddingValues(horizontal = sidePad),
            flingBehavior = snap,
            modifier = listModifier,
            state = listState,
            verticalAlignment = Alignment.Bottom,
        ) {
            itemsIndexed(channels, key = { _, ch -> ch }) { _, channel ->
                val t = fmOnlyTickStyle(grid, stations[channel], channel == centered)
                Column(
                    modifier = Modifier
                        .width(itemWidth)
                        .fillMaxHeight()
                        .lightClickable(hapticsEnabled = state.hapticFeedback) { onTap(channel) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Box(Modifier.width(t.thickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
                    Spacer(Modifier.height(gap + RailThickness))
                    Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                        if (t.showLabel(channel)) {
                            LightText(grid.channelLabel(channel), color = t.labelColor, variant = LightTextVariant.Fine)
                        }
                    }
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomCenter)
                .offset(y = -(labelSlot + gap))
                .fillMaxWidth()
                .height(RailThickness)
                .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .offset(y = -(labelSlot + gap + RailThickness - FmOnlyNeedleRailOverlap))
                .width(OriginalNeedleThickness)
                .height(OriginalNeedleLengthGu.gridUnitsAsDp())
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = false, size = 6f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

@Composable
private fun FmOnlyVerticalBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    grid: DialGrid,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val itemHeight = 2.1f.gridUnitsAsDp()
        val sidePad = ((maxHeight - itemHeight) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 3.8f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        val groupWidth = labelSlot + gap + RailThickness + 1.8f.gridUnitsAsDp()
        val leftInset = ((maxWidth - groupWidth) / 2f).coerceAtLeast(0.dp)
        val stations = state.stationByChannel
        LazyColumn(
            contentPadding = PaddingValues(start = leftInset, top = sidePad, bottom = sidePad),
            flingBehavior = snap,
            horizontalAlignment = Alignment.Start,
            modifier = listModifier,
            state = listState,
        ) {
            itemsIndexed(channels, key = { _, ch -> ch }) { _, channel ->
                val t = fmOnlyTickStyle(grid, stations[channel], channel == centered)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .lightClickable(hapticsEnabled = state.hapticFeedback) { onTap(channel) },
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(labelSlot), contentAlignment = Alignment.CenterEnd) {
                        if (t.showLabel(channel)) {
                            LightText(grid.channelLabel(channel), color = t.labelColor, maxLines = 1, variant = LightTextVariant.Fine)
                        }
                    }
                    Spacer(Modifier.width(gap + RailThickness))
                    Box(Modifier.width(t.depth.gridUnitsAsDp()).height(t.thickness).background(t.tickColor))
                }
            }
        }
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = leftInset + labelSlot + gap)
                .fillMaxHeight()
                .width(RailThickness)
                .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
        )
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = leftInset + labelSlot + gap + RailThickness - FmOnlyNeedleRailOverlap)
                .height(OriginalNeedleThickness)
                .width(OriginalNeedleLengthGu.gridUnitsAsDp())
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = true, size = 3.5f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

// Show AM on: AM above the rail, FM below. Both sides stay LazyLists so a pointer-down
// band switch can continue as a scroll on the same gesture.
@Composable
private fun DualHorizontalBand(
    amListState: LazyListState,
    fmListState: LazyListState,
    modifier: Modifier,
    onActivateBand: (RadioBand) -> Unit,
    onFingerDown: () -> Unit,
    onFingerUp: () -> Unit,
    onTap: (Int) -> Unit,
    state: HomeUiState,
) {
    var suppressTickTap by remember { mutableStateOf(false) }
    val amSnap = rememberSnapFlingBehavior(remember(amListState) { SnapLayoutInfoProvider(amListState, SnapPosition.Center) })
    val fmSnap = rememberSnapFlingBehavior(remember(fmListState) { SnapLayoutInfoProvider(fmListState, SnapPosition.Center) })
    BoxWithConstraints(modifier.fillMaxSize()) {
        val itemWidth = 4.2f.gridUnitsAsDp()
        val sidePad = ((maxWidth - itemWidth) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 1.7f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .activateBandOnPointerDown(
                        active = state.activeBand == RadioBand.AM,
                        band = RadioBand.AM,
                        onActivateBand = onActivateBand,
                        onSwitchGesture = { suppressTickTap = it },
                    ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                HorizontalScale(
                    aboveRail = true,
                    band = RadioBand.AM,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listState = amListState,
                    onFingerDown = onFingerDown,
                    onFingerUp = onFingerUp,
                    onTap = onTap.takeIf { state.activeBand == RadioBand.AM && !suppressTickTap },
                    sidePad = sidePad,
                    snap = amSnap,
                    state = state,
                )
            }
            Box(
                Modifier.fillMaxWidth().height(DualRailThickness)
                    .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
            )
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .activateBandOnPointerDown(
                        active = state.activeBand == RadioBand.FM,
                        band = RadioBand.FM,
                        onActivateBand = onActivateBand,
                        onSwitchGesture = { suppressTickTap = it },
                    ),
                contentAlignment = Alignment.TopCenter,
            ) {
                HorizontalScale(
                    aboveRail = false,
                    band = RadioBand.FM,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listState = fmListState,
                    onFingerDown = onFingerDown,
                    onFingerUp = onFingerUp,
                    onTap = onTap.takeIf { state.activeBand == RadioBand.FM && !suppressTickTap },
                    sidePad = sidePad,
                    snap = fmSnap,
                    state = state,
                )
            }
        }
        Box(
            Modifier.align(Alignment.Center)
                .width(DualMarkerAlongRailGu.gridUnitsAsDp())
                .height(DualMarkerAcrossRail)
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = false, size = 6f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

@Composable
private fun HorizontalScale(
    aboveRail: Boolean,
    band: RadioBand,
    gap: Dp,
    itemWidth: Dp,
    labelSlot: Dp,
    listState: LazyListState,
    onFingerDown: () -> Unit,
    onFingerUp: () -> Unit,
    onTap: ((Int) -> Unit)?,
    sidePad: Dp,
    snap: FlingBehavior,
    state: HomeUiState,
) {
    val active = state.activeBand == band
    val grid = state.gridFor(band)
    val stations = state.stationsFor(band)
    val channels = remember(grid) { (0..grid.lastChannel).toList() }
    val centered by remember(listState) { derivedStateOf { listState.centeredIndex() } }
    val parked = state.parkedChannel(band).coerceIn(0, grid.lastChannel)
    val onFingerDownLatest = rememberUpdatedState(onFingerDown)
    val onFingerUpLatest = rememberUpdatedState(onFingerUp)
    LaunchedEffect(active, parked) {
        if (!active) listState.scrollToItem(parked)
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = sidePad),
        flingBehavior = snap,
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                onFingerDownLatest.value()
                waitForUpOrCancellation()
                onFingerUpLatest.value()
            }
        },
        state = listState,
        verticalAlignment = if (aboveRail) Alignment.Bottom else Alignment.Top,
    ) {
        itemsIndexed(channels, key = { _, ch -> "${band}_$ch" }) { _, channel ->
            val t = tickStyle(grid, stations[channel], channel == centered, dimmed = !active)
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
        val label = @Composable {
            Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                if (t.showLabel(channel)) {
                    LightText(grid.channelLabel(channel), color = t.labelColor, variant = LightTextVariant.Fine)
                }
            }
        }
        val tick = @Composable {
            RailTick(
                railAlignment = if (aboveRail) Alignment.BottomCenter else Alignment.TopCenter,
                t = t,
                vertical = false,
            )
        }
        if (aboveRail) {
            label()
            Spacer(Modifier.height(gap))
            tick()
        } else {
            tick()
            Spacer(Modifier.height(gap))
            label()
        }
    }
}

// Show AM on: AM labels/ticks left of the rail, FM right. Both sides stay LazyLists so a
// pointer-down band switch can continue as a scroll on the same gesture.
@Composable
private fun DualVerticalBand(
    amListState: LazyListState,
    fmListState: LazyListState,
    modifier: Modifier,
    onActivateBand: (RadioBand) -> Unit,
    onFingerDown: () -> Unit,
    onFingerUp: () -> Unit,
    onTap: (Int) -> Unit,
    state: HomeUiState,
) {
    var suppressTickTap by remember { mutableStateOf(false) }
    val amSnap = rememberSnapFlingBehavior(remember(amListState) { SnapLayoutInfoProvider(amListState, SnapPosition.Center) })
    val fmSnap = rememberSnapFlingBehavior(remember(fmListState) { SnapLayoutInfoProvider(fmListState, SnapPosition.Center) })
    BoxWithConstraints(modifier.fillMaxSize()) {
        val itemHeight = 2.1f.gridUnitsAsDp()
        val sidePad = ((maxHeight - itemHeight) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 3.8f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .activateBandOnPointerDown(
                        active = state.activeBand == RadioBand.AM,
                        band = RadioBand.AM,
                        onActivateBand = onActivateBand,
                        onSwitchGesture = { suppressTickTap = it },
                    ),
                contentAlignment = Alignment.CenterEnd,
            ) {
                VerticalScale(
                    band = RadioBand.AM,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = true,
                    listState = amListState,
                    onFingerDown = onFingerDown,
                    onFingerUp = onFingerUp,
                    onTap = onTap.takeIf { state.activeBand == RadioBand.AM && !suppressTickTap },
                    sidePad = sidePad,
                    snap = amSnap,
                    state = state,
                )
            }
            Box(
                Modifier.fillMaxHeight().width(DualRailThickness)
                    .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
            )
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .activateBandOnPointerDown(
                        active = state.activeBand == RadioBand.FM,
                        band = RadioBand.FM,
                        onActivateBand = onActivateBand,
                        onSwitchGesture = { suppressTickTap = it },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                VerticalScale(
                    band = RadioBand.FM,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = false,
                    listState = fmListState,
                    onFingerDown = onFingerDown,
                    onFingerUp = onFingerUp,
                    onTap = onTap.takeIf { state.activeBand == RadioBand.FM && !suppressTickTap },
                    sidePad = sidePad,
                    snap = fmSnap,
                    state = state,
                )
            }
        }
        Box(
            Modifier.align(Alignment.Center)
                .width(DualMarkerAcrossRail)
                .height(DualMarkerAlongRailGu.gridUnitsAsDp())
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = true, size = 3.5f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

@Composable
private fun VerticalScale(
    band: RadioBand,
    gap: Dp,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    listState: LazyListState,
    onFingerDown: () -> Unit,
    onFingerUp: () -> Unit,
    onTap: ((Int) -> Unit)?,
    sidePad: Dp,
    snap: FlingBehavior,
    state: HomeUiState,
) {
    val active = state.activeBand == band
    val grid = state.gridFor(band)
    val stations = state.stationsFor(band)
    val channels = remember(grid) { (0..grid.lastChannel).toList() }
    val centered by remember(listState) { derivedStateOf { listState.centeredIndex() } }
    val parked = state.parkedChannel(band).coerceIn(0, grid.lastChannel)
    val onFingerDownLatest = rememberUpdatedState(onFingerDown)
    val onFingerUpLatest = rememberUpdatedState(onFingerUp)
    LaunchedEffect(active, parked) {
        if (!active) listState.scrollToItem(parked)
    }
    LazyColumn(
        contentPadding = PaddingValues(top = sidePad, bottom = sidePad),
        flingBehavior = snap,
        horizontalAlignment = if (labelsTowardStart) Alignment.End else Alignment.Start,
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                onFingerDownLatest.value()
                waitForUpOrCancellation()
                onFingerUpLatest.value()
            }
        },
        state = listState,
    ) {
        itemsIndexed(channels, key = { _, ch -> "${band}_$ch" }) { _, channel ->
            val t = tickStyle(grid, stations[channel], channel == centered, dimmed = !active)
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
        Box(
            Modifier.width(labelSlot),
            contentAlignment = if (labelsTowardStart) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            if (t.showLabel(channel)) {
                LightText(grid.channelLabel(channel), color = t.labelColor, maxLines = 1, variant = LightTextVariant.Fine)
            }
        }
    }
    val tick = @Composable {
        RailTick(
            railAlignment = if (labelsTowardStart) Alignment.CenterEnd else Alignment.CenterStart,
            t = t,
            vertical = true,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(itemHeight)
            .then(
                if (onTap != null) Modifier.lightClickable(hapticsEnabled = haptic) { onTap(channel) }
                else Modifier,
            ),
        horizontalArrangement = if (labelsTowardStart) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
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

/**
 * Ticks sit in a MaxTickDepthGu slot against the rail so shorter no-stream ticks do not pull
 * the frequency numbers inward.
 */
@Composable
private fun RailTick(railAlignment: Alignment, t: TickStyle, vertical: Boolean) {
    val slot = MaxTickDepthGu.gridUnitsAsDp()
    if (vertical) {
        Box(Modifier.width(slot), contentAlignment = railAlignment) {
            Box(Modifier.width(t.depth.gridUnitsAsDp()).height(TickThickness).background(t.tickColor))
        }
    } else {
        Box(Modifier.height(slot), contentAlignment = railAlignment) {
            Box(Modifier.width(TickThickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
        }
    }
}

/**
 * Inactive side: pointer-down activates without consuming, so the same gesture can scroll.
 * TalkBack and keyboard get a labeled, focusable switch action; they do not use pointer-down.
 */
@Composable
private fun Modifier.activateBandOnPointerDown(
    active: Boolean,
    band: RadioBand,
    onActivateBand: (RadioBand) -> Unit,
    onSwitchGesture: (Boolean) -> Unit,
): Modifier {
    val activeLatest = rememberUpdatedState(active)
    val onActivateLatest = rememberUpdatedState(onActivateBand)
    val onSwitchLatest = rememberUpdatedState(onSwitchGesture)
    val name = if (band == RadioBand.AM) "AM" else "FM"
    val switchLabel = "Switch to $name"
    val interactionSource = remember { MutableInteractionSource() }
    return pointerInput(band) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val switching = !activeLatest.value
            if (switching) {
                onSwitchLatest.value(true)
                onActivateLatest.value(band)
            }
            waitForUpOrCancellation()
            if (switching) onSwitchLatest.value(false)
        }
    }
        .semantics(mergeDescendants = !active) {
            if (!active) {
                contentDescription = name
                onClick(label = switchLabel) {
                    onActivateLatest.value(band)
                    true
                }
                role = Role.Button
            }
        }
        .indication(interactionSource, null)
        .focusable(enabled = !active, interactionSource = interactionSource)
        .onKeyEvent { event ->
            if (activeLatest.value) return@onKeyEvent false
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val activate = event.key == Key.DirectionCenter ||
                event.key == Key.Enter ||
                event.key == Key.NumPadEnter ||
                event.key == Key.Spacebar
            if (!activate) return@onKeyEvent false
            onActivateLatest.value(band)
            true
        }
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
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(size).background(Brush.horizontalGradient(listOf(Color.Transparent, color))))
    }
}

// Shared per-channel styling. depth = tick's long axis (grid units). Short-axis thickness is always
// the hairline — a real selected station brightens the number, never a thicker bar. Empty ticks
// (no station) stay unlabeled except cadence majors, and never take the selected highlight.
// Parked (dimmed) uses the same even ticks at lower alpha. AM left / FM right.
private data class TickStyle(
    val depth: Float,
    val thickness: Dp = TickThickness,
    val tickColor: Color,
    val labelColor: Color,
    private val grid: DialGrid,
    private val hasStation: Boolean,
) {
    fun showLabel(channel: Int): Boolean = grid.showScaleLabel(channel, hasStation)
}

@Composable
private fun fmOnlyTickStyle(grid: DialGrid, entry: Station?, selected: Boolean): TickStyle {
    val hasStation = entry != null
    val playable = entry?.hasStream == true
    val depth = when {
        playable -> 1.8f
        hasStation -> 1.3f
        else -> 0.8f
    }
    val highlight = selected && hasStation
    val base = if (highlight) LightThemeTokens.colors.content else LightThemeTokens.colors.contentSecondary
    val labelColor = if (hasStation && !playable) base.copy(alpha = 0.3f) else base
    val tickColor = base.copy(alpha = if (hasStation && !playable) 0.15f else 0.45f)
    return TickStyle(depth, if (hasStation) 2.dp else 1.dp, tickColor, labelColor, grid, hasStation)
}

@Composable
private fun tickStyle(grid: DialGrid, entry: Station?, selected: Boolean, dimmed: Boolean): TickStyle {
    val hasStation = entry != null
    val playable = entry?.hasStream == true
    val depth = when {
        playable -> MaxTickDepthGu
        hasStation -> 1.05f
        else -> 0.6f
    }
    val highlight = selected && hasStation
    val base = if (highlight && !dimmed) LightThemeTokens.colors.content else LightThemeTokens.colors.contentSecondary
    val unstreamable = hasStation && !playable
    val labelColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = if (highlight) 0.45f else 0.28f)
        unstreamable -> base.copy(alpha = 0.3f)
        else -> base
    }
    val tickColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = 0.18f)
        unstreamable -> base.copy(alpha = 0.15f)
        else -> base.copy(alpha = 0.4f)
    }
    return TickStyle(depth, TickThickness, tickColor, labelColor, grid, hasStation)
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
