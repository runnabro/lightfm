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
import androidx.compose.foundation.layout.offset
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
 * scroll); below is a free-scrolling, center-snapping band with AM/FM labeled on the scale (not a
 * header chip); status + play sit under it. Stations with a stream play (▶ LIVE), known stations
 * with none show static ("no stream"), empties are static.
 * The band renders horizontally (car-radio faceplate) or vertically (hi-fi scale) per state.verticalDial.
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
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val grid = state.dialGrid
    var scrollFromCommand by remember { mutableStateOf(false) }
    var awaitUserSettle by remember { mutableStateOf(false) }
    // Step through every channel index when center jumps (fast fling / wheel animation).
    var stepCenterChannels by remember { mutableStateOf(false) }
    var fingerOnBand by remember { mutableStateOf(false) }
    val fingerOnBandLatest by rememberUpdatedState(fingerOnBand)
    val channels = remember(grid) { (0..grid.lastChannel).toList() }
    val snap = rememberSnapFlingBehavior(remember(listState) { SnapLayoutInfoProvider(listState, SnapPosition.Center) })
    val stepChannels by rememberUpdatedState(stepCenterChannels)
    val scrollFromCommandLatest by rememberUpdatedState(scrollFromCommand)
    val armTouchDialScroll = {
        awaitUserSettle = true
        stepCenterChannels = true
        onDialTouchScrollStarted()
    }
    val armTouchDialScrollLatest by rememberUpdatedState(armTouchDialScroll)

    val centered by remember { derivedStateOf { listState.centeredIndex() } }

    LaunchedEffect(state.stationByChannel, grid) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        listState.scrollToItem(state.currentChannel.coerceIn(0, grid.lastChannel))
    }
    // Re-center when the dial flips orientation (the LazyRow ↔ LazyColumn swap shares this listState):
    // jump the new list to the channel that was showing so the tuned frequency stays under the needle.
    LaunchedEffect(state.verticalDial) { listState.scrollToItem(state.displayChannel) }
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
            }.coerceIn(0, grid.lastChannel)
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
    val listPointerModifier = Modifier.pointerInput(Unit) {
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
    // Captions sit on this wrapper so dual-scale work can keep them without touching tick layout.
    Box(bandModifier.fillMaxSize()) {
        if (state.verticalDial) {
            VerticalBand(Modifier.fillMaxSize(), listModifier, state, grid, listState, snap, channels, centered, onTap)
        } else {
            HorizontalBand(Modifier.fillMaxSize(), listModifier, state, grid, listState, snap, channels, centered, onTap)
        }
        ScaleBandCaptions(vertical = state.verticalDial)
    }
}

// Horizontal band: ticks stand up from a bottom rail, frequency labels hang below it, center needle
// marks the tuned channel. Free-scrolls left/right, snaps the selected channel under the needle.
@Composable
private fun HorizontalBand(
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
        val railThickness = 1.5.dp // ticks/needle sit on the rail's edge so their alphas don't double up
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
                val t = tickStyle(grid, stations[channel], channel == centered)
                // Bottom-aligned: ticks stand on a common baseline, all frequency labels align.
                Column(
                    modifier = Modifier
                        .width(itemWidth)
                        .fillMaxHeight()
                        .lightClickable(hapticsEnabled = state.hapticFeedback) { onTap(channel) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Box(Modifier.width(t.thickness).height(t.depth.gridUnitsAsDp()).background(t.tickColor))
                    Spacer(Modifier.height(gap + railThickness))
                    Box(Modifier.height(labelSlot), contentAlignment = Alignment.Center) {
                        if (t.showLabel(channel)) {
                            LightText(grid.channelLabel(channel), variant = LightTextVariant.Fine, color = t.labelColor)
                        }
                    }
                }
            }
        }
        // Dial scale line: a fixed horizontal rail the ticks stand on (connects every tick).
        Box(
            Modifier.align(Alignment.BottomCenter)
                .offset(y = -(labelSlot + gap))
                .fillMaxWidth()
                .height(railThickness)
                .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
        )
        // Center needle, standing on the rail's top edge (like the ticks — no alpha overlap).
        Box(
            Modifier.align(Alignment.BottomCenter)
                .offset(y = -(labelSlot + gap + railThickness))
                .width(4.dp)
                .height(2.8f.gridUnitsAsDp())
                .background(LightThemeTokens.colors.content),
        )
        // Wider than the vertical fade: horizontal channels are ~3.5gu apart (vs 1.7gu tall), so it
        // takes more width to fade the same number of channels into the edge.
        EdgeFades(vertical = false, size = 6f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
    }
}

// Vertical band: the horizontal one rotated 90° — ticks extend right from a vertical rail, labels sit
// to the left, a horizontal center needle marks the tuned channel. The whole scale is centered.
@Composable
private fun VerticalBand(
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
        val labelSlot = 3.8f.gridUnitsAsDp() // wide enough for "107.9" on one line, right-aligned to the rail
        val railThickness = 1.5.dp
        val gap = 0.25f.gridUnitsAsDp()
        // Center the whole scale horizontally (label + rail + longest tick) rather than hugging the edge.
        val groupWidth = labelSlot + gap + railThickness + 1.8f.gridUnitsAsDp()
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
                val t = tickStyle(grid, stations[channel], channel == centered)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .lightClickable(hapticsEnabled = state.hapticFeedback) { onTap(channel) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Box(Modifier.width(labelSlot), contentAlignment = Alignment.CenterEnd) {
                        if (t.showLabel(channel)) {
                            LightText(grid.channelLabel(channel), variant = LightTextVariant.Fine, color = t.labelColor, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.width(gap + railThickness))
                    Box(Modifier.width(t.depth.gridUnitsAsDp()).height(t.thickness).background(t.tickColor))
                }
            }
        }
        // Vertical rail the ticks stand on (their left edge meets its right edge — no alpha overlap).
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = leftInset + labelSlot + gap)
                .fillMaxHeight()
                .width(railThickness)
                .background(LightThemeTokens.colors.contentSecondary.copy(alpha = 0.5f)),
        )
        // Center needle, on the rail's right edge (like the ticks), marking the tuned channel.
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = leftInset + labelSlot + gap + railThickness)
                .height(4.dp)
                .width(2.8f.gridUnitsAsDp())
                .background(LightThemeTokens.colors.content),
        )
        EdgeFades(vertical = true, size = 3.5f.gridUnitsAsDp(), color = LightThemeTokens.colors.background)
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

/**
 * Sony-style AM/FM names at the foot of each scale — not a header chip.
 * Vertical: AM left / FM right, captions at the column feet.
 * Horizontal: AM above / FM below, captions at the left of each side.
 * Dual-scale UI should pass [amActive]/[fmActive] from the selected band and leave the header
 * as frequency + station name.
 */
@Composable
internal fun BoxScope.ScaleBandCaptions(
    amActive: Boolean = false,
    fmActive: Boolean = true,
    vertical: Boolean,
) {
    val pad = 0.6f.gridUnitsAsDp()
    val amColor = scaleCaptionColor(amActive)
    val fmColor = scaleCaptionColor(fmActive)
    if (vertical) {
        LightText("AM", color = amColor, modifier = Modifier.align(Alignment.BottomStart).padding(pad), variant = LightTextVariant.Fine)
        LightText("FM", color = fmColor, modifier = Modifier.align(Alignment.BottomEnd).padding(pad), variant = LightTextVariant.Fine)
    } else {
        LightText("AM", color = amColor, modifier = Modifier.align(Alignment.TopStart).padding(pad), variant = LightTextVariant.Fine)
        LightText("FM", color = fmColor, modifier = Modifier.align(Alignment.BottomStart).padding(pad), variant = LightTextVariant.Fine)
    }
}

@Composable
private fun scaleCaptionColor(active: Boolean): Color {
    val base = LightThemeTokens.colors.contentSecondary
    return if (active) base else base.copy(alpha = 0.35f)
}

// Shared per-channel styling. depth = tick's long axis (grid units), thickness = its short axis; the
// selected channel's label brightens to full content, ticks stay faint (number + needle carry the dial),
// and a known station we can't stream dims so streamable ones pop.
private class TickStyle(
    val depth: Float,
    val thickness: Dp,
    val tickColor: Color,
    val labelColor: Color,
    private val grid: DialGrid,
    private val hasStation: Boolean,
    private val selected: Boolean,
) {
    // Sparse labels, dense ticks: show a number only for stations, the selected channel, or every 2 MHz.
    fun showLabel(channel: Int): Boolean = hasStation || selected || grid.showMajorLabel(channel)
}

@Composable
private fun tickStyle(grid: DialGrid, entry: Station?, selected: Boolean): TickStyle {
    val hasStation = entry != null
    val playable = entry?.hasStream == true
    val depth = when {
        playable -> 1.8f
        hasStation -> 1.3f
        else -> 0.8f
    }
    val base = if (selected) LightThemeTokens.colors.content else LightThemeTokens.colors.contentSecondary
    // A known station we can't stream (call sign only → static) reads clearly dimmer so streamable
    // ones pop; the selected channel still lifts a bit (via base) so the tuned frequency stays legible.
    val labelColor = if (hasStation && !playable) base.copy(alpha = 0.3f) else base
    val tickColor = base.copy(alpha = if (hasStation && !playable) 0.15f else 0.45f)
    return TickStyle(depth, if (hasStation) 2.dp else 1.dp, tickColor, labelColor, grid, hasStation, selected)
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
