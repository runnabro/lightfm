package com.lightfm.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnQwertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.TextFieldKeyboardCallback
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.keyboard.LightEmbeddedLp3Keyboard
import com.thelightphone.sdk.ui.lightClickable
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Embedded LP3 keyboard + live geocode (same layout as pre-editText). SEARCH picks first match.
class LocationSearchScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<StationQuery?>(sealedActivity) {

    @Composable
    override fun Content() {
        val state = rememberTextFieldState()
        val keyboardOptions = rememberKeyboardOptions()
        val themeColors by LightThemeController.colors.collectAsState()
        val scope = rememberCoroutineScope()
        val http = remember { HttpClient(OkHttp) { install(ContentNegotiation) { json(LightFmJson) } } }
        val geocoder = remember { Geocoder(http) }
        DisposableEffect(Unit) { onDispose { http.close() } }

        var results by remember { mutableStateOf<List<GeoChoice>>(emptyList()) }
        var resultsForQuery by remember { mutableStateOf<String?>(null) }
        var searching by remember { mutableStateOf(false) }
        val picked = remember { object { var done = false } }
        var submitJob by remember { mutableStateOf<Job?>(null) }

        val q = state.text.toString().trim()
        val visibleResults = if (resultsForQuery == q) results else emptyList()

        suspend fun lookup(query: String): List<GeoChoice> = withContext(Dispatchers.IO) {
            runCatching { geocoder.search(query) }.getOrDefault(emptyList())
        }

        LaunchedEffect(state) {
            snapshotFlow { state.text.toString().trim() }
                .distinctUntilChanged()
                .onEach { typed ->
                    if (typed.length < 2) {
                        results = emptyList()
                        resultsForQuery = null
                        searching = false
                    } else {
                        searching = true
                    }
                }
                .debounce(300)
                .mapLatest { typed ->
                    if (typed.length < 2) return@mapLatest null
                    typed to lookup(typed)
                }
                .collect { payload ->
                    if (payload == null) {
                        if (state.text.toString().trim().length < 2) searching = false
                        return@collect
                    }
                    val (typed, found) = payload
                    if (state.text.toString().trim() != typed) return@collect
                    resultsForQuery = typed
                    results = found
                    searching = false
                }
        }

        fun pickOnce(choice: GeoChoice) {
            if (picked.done) return
            picked.done = true
            goBack(choice.toQuery())
        }

        val onSearchAction: () -> Unit = searchAction@{
            if (submitJob?.isActive == true) return@searchAction
            submitJob = scope.launch {
                val typed = state.text.toString().trim()
                if (typed.length < 2) return@launch
                val matches = when {
                    resultsForQuery == typed && visibleResults.isNotEmpty() -> visibleResults
                    else -> {
                        searching = true
                        val found = lookup(typed)
                        if (state.text.toString().trim() != typed) return@launch
                        resultsForQuery = typed
                        results = found
                        searching = false
                        found
                    }
                }
                if (state.text.toString().trim() != typed) return@launch
                matches.firstOrNull()?.let(::pickOnce)
            }
        }
        val currentOnSearch by rememberUpdatedState(onSearchAction)

        val keyboardCallback = remember(state) {
            TextFieldKeyboardCallback(
                state = state,
                singleLine = true,
                onReturn = { currentOnSearch() },
                onHaptic = {},
                onCapsModeChange = null,
            )
        }
        val keyboardVm = remember(keyboardCallback, keyboardOptions) {
            EnQwertyLp3KeyboardViewModel<Unit>(
                keyboardCallback,
                keyboardOptionsFlow = keyboardOptions,
                optionsForLayout = { LayoutOptions(!it.isRootLayout) },
            )
        }

        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack(null) }),
                    center = LightTopBarCenter.Text("Set location"),
                )
                LightText(
                    text = q.ifEmpty { "City or ZIP" },
                    variant = LightTextVariant.Copy,
                    lighten = q.isEmpty(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.4f.gridUnitsAsDp()),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    when {
                        q.length >= 2 && searching -> LightText(
                            "Searching…",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                            modifier = Modifier.padding(vertical = 0.5f.gridUnitsAsDp()),
                        )
                        q.length >= 2 && visibleResults.isEmpty() -> LightText(
                            "No matches.",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                            modifier = Modifier.padding(vertical = 0.5f.gridUnitsAsDp()),
                        )
                        else -> for (r in visibleResults) {
                            LightText(
                                text = r.label,
                                variant = LightTextVariant.Copy,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .lightClickable { pickOnce(r) }
                                    .padding(vertical = 0.5f.gridUnitsAsDp()),
                            )
                        }
                    }
                }
                LightEmbeddedLp3Keyboard(
                    viewModel = keyboardVm,
                    additionalBottomHeight = 5f.gridUnitsAsDp(),
                    bottomBar = {
                        LightBottomBar(
                            items = listOf(
                                LightBarButton.LightIcon(
                                    icon = LightIcons.SEARCH,
                                    onClick = { currentOnSearch() },
                                    contentDescription = "Search",
                                ),
                            ),
                        )
                    },
                )
            }
        }
    }
}