package com.lightfm.radio

import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.rememberHapticsEnabled
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

@InitialScreen
class HomeScreen(private val sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeViewModel> get() = HomeViewModel::class.java

    override fun createViewModel(): HomeViewModel =
        HomeViewModel(
            lightContext.dataStore,
            audioFactory = { DefaultLightAudio(sealedActivity) },
            sealedActivity.vibrator,
            // Assets are read on Dispatchers.IO inside bootstrap — keep this off the main thread
            // so LightOS can leave its Loading splash before catalogs/OkHttp/ExoPlayer run.
            readAsset = { name -> runCatching { lightContext.readAsset(name) }.getOrNull() },
        )

    private fun openLocationSearch() =
        navigateTo({ LocationSearchScreen(it) }) { q: StationQuery? -> q?.let(viewModel::applyLocation) }

    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val state by viewModel.ui.collectAsState()
        val hapticsEnabled by rememberHapticsEnabled().collectAsState()
        LaunchedEffect(hapticsEnabled) { viewModel.setSystemHapticsEnabled(hapticsEnabled) }

        LightTheme(colors = colors) {
            Box(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                Column(Modifier.fillMaxSize()) {
                    when (state.mode) {
                        // Frequency + station name. Title tap opens location search.
                        is HomeMode.Tuned -> RadioHeader(
                            line1 = tunedFrequencyLabel(
                                state.activeGrid,
                                state.displayChannel,
                                state.heardStation,
                            ),
                            line2 = headerLine2(state),
                            onTitle = { openLocationSearch() },
                            onOverflow = { viewModel.openSheet() },
                        )
                        is HomeMode.Empty -> RadioHeader("Set location", null, onTitle = { openLocationSearch() }, onOverflow = null)
                        else -> RadioHeader("LightFM", null, onTitle = null, onOverflow = null)
                    }
                    when (val mode = state.mode) {
                        is HomeMode.Loading -> CenterMessage("Tuning in…", Modifier.weight(1f).fillMaxWidth())
                        is HomeMode.Empty -> CenterMessage(mode.message, Modifier.weight(1f).fillMaxWidth())
                        is HomeMode.Tuned -> {
                            TunerDial(
                                state = state,
                                commands = viewModel.dialCommands,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                onDialTouchScrollStarted = viewModel::onDialTouchScrollStarted,
                                onSettled = viewModel::onSettled,
                                onTapChannel = viewModel::tuneAndPlay,
                                onCenter = viewModel::onCenterChanged,
                            )
                            PresetRow(
                                state = state,
                                modifier = Modifier.fillMaxWidth(),
                                onPlay = viewModel::playPreset,
                                onSave = viewModel::savePreset,
                                onAdd = viewModel::addPreset,
                                onRemove = viewModel::removePreset,
                            )
                            BottomBar(state = state, onPlayStop = viewModel::togglePlayStop)
                        }
                    }
                }

                if (state.sheetOpen) {
                    OptionsSheet(
                        amOn = state.activeBand == RadioBand.AM,
                        hapticsOn = state.hapticFeedback,
                        location = state.label,
                        onDismiss = viewModel::closeSheet,
                        onSetLocation = { viewModel.closeSheet(); openLocationSearch() },
                        onToggleAm = {
                            viewModel.activateBand(
                                if (state.activeBand == RadioBand.AM) RadioBand.FM else RadioBand.AM,
                            )
                        },
                        onToggleHaptics = viewModel::toggleHapticFeedback,
                        onToggleSnap = viewModel::toggleSnap,
                        onToggleVertical = viewModel::toggleVerticalDial,
                        onToggleWheel = viewModel::toggleWheelTunes,
                        snapOn = state.snapToStations,
                        verticalOn = state.verticalDial,
                        wheelTunes = state.wheelTunes,
                    )
                }
            }
        }
    }
}

// Top header, L-Message style: big first line (Copy) + dim subheading (Detail), overflow on the right.
@Composable
private fun RadioHeader(
    line1: String,
    line2: String?,
    onTitle: (() -> Unit)?,
    onOverflow: (() -> Unit)?,
) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.6f.gridUnitsAsDp())) {
        Column(
            Modifier.align(Alignment.Center)
                .widthIn(max = 20f.gridUnitsAsDp())
                .let { if (onTitle != null) it.lightClickable { onTitle() } else it },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LightText(line1, variant = LightTextVariant.Copy, align = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line2 != null) {
                LightText(
                    line2,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    align = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onOverflow != null) {
            LightIcon(
                icon = LightIcons.ELLIPSES,
                size = 2f,
                modifier = Modifier.align(Alignment.CenterEnd).lightClickable { onOverflow() },
                contentDescription = "Options",
            )
        }
    }
}

// Header subheading: station name only. City lives in the options sheet; ICY title is the bottom bar.
private fun headerLine2(state: HomeUiState): String =
    state.heardStation?.name?.takeIf { it.isNotBlank() } ?: "—"

@Composable
private fun CenterMessage(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        LightText(
            text = text,
            variant = LightTextVariant.Copy,
            align = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 2f.gridUnitsAsDp()),
        )
    }
}

// L-Message-style scrim half-sheet docked at the top.
// Permanent bottom bar: LIVE (or other status) fixed on the left, play/stop fixed on the
// right, ICY title marquees in the leftover gap so it cannot shove either control.
@Composable
private fun BottomBar(state: HomeUiState, onPlayStop: () -> Unit) {
    val live = isLive(state)
    val title = state.streamTitle.takeIf { live }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.5f.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (live) {
            Box(Modifier.size(0.5f.gridUnitsAsDp()).background(LightThemeTokens.colors.contentSecondary, CircleShape))
            Spacer(Modifier.width(0.4f.gridUnitsAsDp()))
        }
        LightText(
            statusText(state),
            variant = LightTextVariant.Detail,
            lighten = true,
            maxLines = 1,
        )
        if (title != null) {
            val marqueeGapPx = with(LocalDensity.current) { 1f.gridUnitsAsDp().roundToPx() }
            LightText(
                title,
                variant = LightTextVariant.Detail,
                lighten = true,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 0.5f.gridUnitsAsDp())
                    .clipToBounds()
                    .basicMarquee(spacing = MarqueeSpacing { _, _ -> marqueeGapPx }),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        LightIcon(
            icon = if (state.isPlaying || state.tuning) LightIcons.STOP else LightIcons.PLAY,
            size = 1.5f,
            modifier = Modifier.lightClickable { onPlayStop() },
        )
    }
}

// A live stream shows a circle dot (rendered in BottomBar) + LIVE; ICY title is separate.
private fun isLive(state: HomeUiState): Boolean =
    state.error == null && !state.tuning && state.isPlaying && state.playbackStation?.hasStream == true

private fun statusText(state: HomeUiState): String = when {
    state.error != null -> state.error
    state.tuning -> "Tuning…"
    state.isPlaying && state.playbackStation?.hasStream == true -> "LIVE"
    state.isPlaying && state.playbackStation != null -> "No stream"
    state.isPlaying -> "Static"
    else -> "" // stopped: the play button already conveys it
}

@Composable
private fun OptionsSheet(
    amOn: Boolean,
    hapticsOn: Boolean,
    location: String,
    onDismiss: () -> Unit,
    onSetLocation: () -> Unit,
    onToggleAm: () -> Unit,
    onToggleHaptics: () -> Unit,
    onToggleSnap: () -> Unit,
    onToggleVertical: () -> Unit,
    onToggleWheel: () -> Unit,
    snapOn: Boolean,
    verticalOn: Boolean,
    wheelTunes: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(LightThemeTokens.colors.background.copy(alpha = 0.7f))
                .lightClickable { onDismiss() },
        )
        Column(
            Modifier.align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(LightThemeTokens.colors.background)
                .padding(vertical = 0.8f.gridUnitsAsDp()),
        ) {
            SheetRow(label = "AM band", onClick = onToggleAm, toggle = amOn)
            SheetRow(label = "Haptic feedback", onClick = onToggleHaptics, toggle = hapticsOn)
            SheetRow(label = "Snap to stations", onClick = onToggleSnap, toggle = snapOn)
            SheetRow(label = "Wheel tunes the dial", onClick = onToggleWheel, toggle = wheelTunes)
            SheetRow(label = "Vertical dial", onClick = onToggleVertical, toggle = verticalOn)
            SheetRow(
                label = "Set location",
                onClick = onSetLocation,
                value = "›",
                subtitle = location.substringBefore(",").trim().takeIf { it.isNotBlank() },
            )
        }
    }
}

@Composable
private fun SheetRow(
    label: String,
    onClick: () -> Unit,
    value: String? = null,
    subtitle: String? = null,
    toggle: Boolean? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.7f.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            LightText(label, variant = LightTextVariant.Copy)
            if (subtitle != null) LightText(subtitle, variant = LightTextVariant.Detail, lighten = true)
        }
        when {
            toggle != null -> LightIcon(
                icon = if (toggle) LightIcons.TOGGLE_STATE_ON else LightIcons.TOGGLE_STATE_OFF,
                width = 3f,
                height = 1.8f,
            )
            value != null -> LightText(value, variant = LightTextVariant.Copy, lighten = true)
        }
    }
}
