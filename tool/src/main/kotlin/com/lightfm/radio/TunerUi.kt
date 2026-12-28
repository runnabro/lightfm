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
 * Retro tuner (top half). One bar: AM labels/ticks left of the rail, FM right (horizontal: AM
 * above, FM below). Hairline even ticks. Overflow "AM band" still chooses which grid is live;
 * the other band is a dim parked ghost under the needle (independent last-channel — the needle
 * is not analog-mapped across bands).
 */
@Composable
fun TunerDial(
    state: HomeUiState,
    commands: SharedFlow<DialCommand>,
    modifier: Modifier = Modifier,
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

    val centered by remember(listState) { derivedStateOf { listState.centeredIndex() } }

    LaunchedEffect(state.activeStations, grid, state.activeBand) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        listState.scrollToItem(state.currentChannel.coerceIn(0, grid.lastChannel))
    }
    // Re-center when the dial flips orientation or band (LazyRow ↔ LazyColumn / AM ↔ FM).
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
        VerticalBand(bandModifier, listModifier, state, listState, snap, channels, centered, onTap)
    } else {
        HorizontalBand(bandModifier, listModifier, state, listState, snap, channels, centered, onTap)
    }
}

private val RailThickness = 1.5.dp
/** Short axis of every tick — same on AM and FM, live and parked. */
private val TickThickness = 1.dp
private val NeedleThickness = TickThickness
private const val MaxTickDepthGu = 1.4f

// Horizontal: AM above the rail, FM below. Inactive side is a parked ghost. Hairline needle.
@Composable
private fun HorizontalBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxMaxWidth = maxWidth
        val itemWidth = 4.2f.gridUnitsAsDp()
        val sidePad = ((boxMaxWidth - itemWidth) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 1.7f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                HorizontalScale(
                    aboveRail = true,
                    band = RadioBand.AM,
                    boxMaxWidth = boxMaxWidth,
                    centered = centered,
                    channels = channels,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listModifier = listModifier,
                    listState = listState,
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
                    boxMaxWidth = boxMaxWidth,
                    centered = centered,
                    channels = channels,
                    gap = gap,
                    itemWidth = itemWidth,
                    labelSlot = labelSlot,
                    listModifier = listModifier,
                    listState = listState,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
        }
        Box(
            Modifier.align(Alignment.Center)
                .fillMaxHeight()
                .width(NeedleThickness)
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = false, size = 6f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

@Composable
private fun HorizontalScale(
    aboveRail: Boolean,
    band: RadioBand,
    boxMaxWidth: Dp,
    centered: Int,
    channels: List<Int>,
    gap: Dp,
    itemWidth: Dp,
    labelSlot: Dp,
    listModifier: Modifier,
    listState: LazyListState,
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
            boxMaxWidth = boxMaxWidth,
            gap = gap,
            grid = grid,
            itemWidth = itemWidth,
            labelSlot = labelSlot,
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
        val label = @Composable {
            Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                if (t.showLabel(channel)) {
                    LightText(grid.channelLabel(channel), color = t.labelColor, variant = LightTextVariant.Fine)
                }
            }
        }
        val tick = @Composable {
            Box(Modifier.width(TickThickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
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

@Composable
private fun ParkedHorizontalScale(
    aboveRail: Boolean,
    boxMaxWidth: Dp,
    gap: Dp,
    grid: DialGrid,
    itemWidth: Dp,
    labelSlot: Dp,
    parked: Int,
    stations: Map<Int, Station>,
) {
    val visible = (boxMaxWidth / itemWidth).toInt().coerceAtLeast(1)
    val center = visible / 2
    Row(
        Modifier.fillMaxSize(),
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
                    haptic = false,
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

// Vertical: AM labels/ticks left of the rail, FM right. Inactive side is a parked ghost.
@Composable
private fun VerticalBand(
    modifier: Modifier,
    listModifier: Modifier,
    state: HomeUiState,
    listState: LazyListState,
    snap: FlingBehavior,
    channels: List<Int>,
    centered: Int,
    onTap: (Int) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxMaxHeight = maxHeight
        val itemHeight = 2.1f.gridUnitsAsDp()
        val sidePad = ((boxMaxHeight - itemHeight) / 2f).coerceAtLeast(0.dp)
        val labelSlot = 3.8f.gridUnitsAsDp()
        val gap = 0.25f.gridUnitsAsDp()
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                VerticalScale(
                    band = RadioBand.AM,
                    boxMaxHeight = boxMaxHeight,
                    centered = centered,
                    channels = channels,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = true,
                    listModifier = listModifier,
                    listState = listState,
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
                    boxMaxHeight = boxMaxHeight,
                    centered = centered,
                    channels = channels,
                    gap = gap,
                    itemHeight = itemHeight,
                    labelSlot = labelSlot,
                    labelsTowardStart = false,
                    listModifier = listModifier,
                    listState = listState,
                    onTap = onTap,
                    sidePad = sidePad,
                    snap = snap,
                    state = state,
                )
            }
        }
        Box(
            Modifier.align(Alignment.Center)
                .fillMaxWidth()
                .height(NeedleThickness)
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = true, size = 3.5f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

@Composable
private fun VerticalScale(
    band: RadioBand,
    boxMaxHeight: Dp,
    centered: Int,
    channels: List<Int>,
    gap: Dp,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    listModifier: Modifier,
    listState: LazyListState,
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
            boxMaxHeight = boxMaxHeight,
            gap = gap,
            grid = grid,
            itemHeight = itemHeight,
            labelSlot = labelSlot,
            labelsTowardStart = labelsTowardStart,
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
        Box(Modifier.width(t.depth.gridUnitsAsDp()).height(TickThickness).background(t.tickColor))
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

@Composable
private fun ParkedVerticalScale(
    boxMaxHeight: Dp,
    gap: Dp,
    grid: DialGrid,
    itemHeight: Dp,
    labelSlot: Dp,
    labelsTowardStart: Boolean,
    parked: Int,
    stations: Map<Int, Station>,
) {
    val visible = (boxMaxHeight / itemHeight).toInt().coerceAtLeast(1)
    val center = visible / 2
    Column(
        Modifier.fillMaxSize(),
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
                    haptic = false,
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
// the hairline — selected channel brightens the number, never a thicker bar. Parked (dimmed) uses
// the same even ticks at lower alpha. AM left / FM right; thickness is not heavier on the live side.
private data class TickStyle(
    val depth: Float,
    val tickColor: Color,
    val labelColor: Color,
    private val grid: DialGrid,
    private val hasStation: Boolean,
    private val selected: Boolean,
) {
    fun showLabel(channel: Int): Boolean = hasStation || selected || grid.showMajorLabel(channel)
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
    val base = if (selected && !dimmed) LightThemeTokens.colors.content else LightThemeTokens.colors.contentSecondary
    val unstreamable = hasStation && !playable
    val labelColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = if (selected) 0.45f else 0.28f)
        unstreamable -> base.copy(alpha = 0.3f)
        else -> base
    }
    val tickColor = when {
        dimmed -> LightThemeTokens.colors.contentSecondary.copy(alpha = 0.18f)
        unstreamable -> base.copy(alpha = 0.15f)
        else -> base.copy(alpha = 0.4f)
    }
    return TickStyle(depth, tickColor, labelColor, grid, hasStation, selected)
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
