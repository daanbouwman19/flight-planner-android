package com.github.daanbouwman.flightplanner.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.daanbouwman.flightplanner.R
import com.github.daanbouwman.flightplanner.feature.globe.ui.GlobeImagery
import com.github.daanbouwman.flightplanner.feature.globe.GlobeStatus
import com.github.daanbouwman.flightplanner.feature.globe.ui.rememberGlobeStatus
import com.github.daanbouwman.flightplanner.core.designsystem.theme.FlightPlannerTheme
import com.github.daanbouwman.flightplanner.core.designsystem.theme.ThemeChoice
import com.github.daanbouwman.flightplanner.core.designsystem.components.DevicePreviews
import com.github.daanbouwman.flightplanner.core.designsystem.components.LightDarkPreview
import com.github.daanbouwman.flightplanner.core.designsystem.components.ModeOption
import com.github.daanbouwman.flightplanner.core.designsystem.components.ModeSelector
import com.github.daanbouwman.flightplanner.feature.globe.GlobeBackend
import com.github.daanbouwman.flightplanner.settings.AppSettings
import com.github.daanbouwman.flightplanner.settings.UnitSystem
import com.github.daanbouwman.flightplanner.settings.WeatherProvider
import com.github.daanbouwman.flightplanner.ui.asFigure
import com.github.daanbouwman.flightplanner.ui.distanceText
import com.github.daanbouwman.flightplanner.ui.detail.rememberRouteActionLauncher

/**
 * Appearance settings, and the on-device self-check.
 *
 * Two things here are not decoration.
 *
 * **It has a back arrow.** Settings is reached from an icon in every section's
 * app bar and keeps the navigation bar visible with nothing selected — which was
 * meant to stop the screen becoming a dead end and achieved the opposite: no
 * selected destination, no back affordance, and a bar in a state Material has no
 * meaning for. The arrow is the way out, exactly as on the route detail screen.
 *
 * **The theme choice is the whole point.** The app ships a hand-built palette —
 * avgas blue, runway-marking amber — and a Cockpit theme meant for flying at
 * night, and until this screen existed neither could be selected: the app always
 * asked for the defaults, so dynamic colour won on every device and the brand
 * work was invisible.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenSelfCheck: () -> Unit,
    onOpenLicences: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val datasetInfo by viewModel.datasetInfo.collectAsStateWithLifecycle()

    SettingsContent(
        settings = settings,
        datasetInfo = datasetInfo,
        onBack = onBack,
        onOpenSelfCheck = onOpenSelfCheck,
        onOpenLicences = onOpenLicences,
        onThemeChoice = viewModel::setThemeChoice,
        onDynamicColour = viewModel::setDynamicColour,
        onUnitSystem = viewModel::setUnitSystem,
        onIcaoOnly = viewModel::setIcaoOnly,
        onRequireHardSurface = viewModel::setRequireHardSurface,
        onScheduledServiceOnly = viewModel::setScheduledServiceOnly,
        onMinDistanceNm = viewModel::setMinDistanceNm,
        onWeatherProvider = viewModel::setWeatherProvider,
        onAvwxApiKey = viewModel::setAvwxApiKey,
        onGlobeBackend = viewModel::setGlobeBackend,
        modifier = modifier,
    )
}

/**
 * The screen minus its ViewModel: every row against [settings] and [datasetInfo],
 * every change reported through a lambda. [SettingsScreen] binds it to
 * [SettingsViewModel]; the preview and the screenshot goldens hand it fixed state.
 *
 * One thing in here still reads the device rather than a parameter:
 * [GlobeInfoBlock] asks `rememberGlobeStatus()`, which under Robolectric resolves
 * to *no renderer* (`reqGlEsVersion` is 0 there), so a golden of this screen shows
 * that line. That is the same implicit seam the goldens rely on for every
 * `GlobeSurface`; see UI-PLAN §10 H5.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    settings: AppSettings,
    datasetInfo: DatasetInfo?,
    onBack: () -> Unit,
    onOpenSelfCheck: () -> Unit,
    onOpenLicences: () -> Unit,
    onThemeChoice: (ThemeChoice) -> Unit,
    onDynamicColour: (Boolean) -> Unit,
    onUnitSystem: (UnitSystem) -> Unit,
    onIcaoOnly: (Boolean) -> Unit,
    onRequireHardSurface: (Boolean) -> Unit = {},
    onScheduledServiceOnly: (Boolean) -> Unit = {},
    onMinDistanceNm: (Int) -> Unit = {},
    onWeatherProvider: (WeatherProvider) -> Unit,
    onAvwxApiKey: (String?) -> Unit,
    onGlobeBackend: (GlobeBackend) -> Unit = {},
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.destination_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
        // The navigation suite still owns the bottom edge here, so this scaffold
        // takes only the sides.
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_appearance),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            Column(modifier = Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { choice ->
                    ThemeRow(
                        choice = choice,
                        selected = settings.themeChoice == choice,
                        onSelect = { onThemeChoice(choice) },
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SwitchRow(
                title = stringResource(R.string.settings_dynamic_colour),
                // Cockpit and Chart each resolve their own scheme, so the toggle
                // would do nothing while either is selected. Disabled and explained
                // rather than hidden: a control that vanishes is a control the user
                // goes looking for.
                detail = when (settings.themeChoice) {
                    ThemeChoice.COCKPIT -> stringResource(R.string.settings_dynamic_colour_cockpit)
                    ThemeChoice.CHART -> stringResource(R.string.settings_dynamic_colour_chart)
                    else -> stringResource(R.string.settings_dynamic_colour_detail)
                },
                checked = settings.dynamicColour,
                enabled = !settings.themeChoice.ignoresDynamicColour,
                onCheckedChange = onDynamicColour,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.settings_units),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            Column(modifier = Modifier.selectableGroup()) {
                UnitSystem.entries.forEach { system ->
                    UnitRow(
                        system = system,
                        selected = settings.unitSystem == system,
                        onSelect = { onUnitSystem(system) },
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.settings_airports),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            SwitchRow(
                title = stringResource(R.string.settings_icao_only),
                detail = stringResource(R.string.settings_icao_only_detail),
                checked = settings.icaoOnly,
                enabled = true,
                onCheckedChange = onIcaoOnly,
            )

            SwitchRow(
                title = stringResource(R.string.settings_hard_surface_only),
                detail = stringResource(R.string.settings_hard_surface_only_detail),
                checked = settings.requireHardSurface,
                enabled = true,
                onCheckedChange = onRequireHardSurface,
            )

            SwitchRow(
                title = stringResource(R.string.settings_scheduled_service_only),
                detail = stringResource(R.string.settings_scheduled_service_only_detail),
                checked = settings.scheduledServiceOnly,
                enabled = true,
                onCheckedChange = onScheduledServiceOnly,
            )

            MinDistanceRow(
                selectedNm = settings.minDistanceNm,
                onSelect = onMinDistanceNm,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.settings_weather),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            Column(modifier = Modifier.selectableGroup()) {
                WeatherProviderRow(
                    label = stringResource(R.string.settings_weather_provider_noaa),
                    detail = stringResource(R.string.settings_weather_provider_noaa_detail),
                    selected = settings.weatherProvider == WeatherProvider.NOAA,
                    onSelect = { onWeatherProvider(WeatherProvider.NOAA) },
                )
                WeatherProviderRow(
                    label = stringResource(R.string.settings_weather_provider_avwx),
                    detail = stringResource(R.string.settings_weather_provider_avwx_detail),
                    selected = settings.weatherProvider == WeatherProvider.AVWX,
                    onSelect = { onWeatherProvider(WeatherProvider.AVWX) },
                )
            }

            AnimatedVisibility(visible = settings.weatherProvider == WeatherProvider.AVWX) {
                AvwxApiKeyField(
                    stored = settings.avwxApiKey.orEmpty(),
                    onCommit = onAvwxApiKey,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.settings_globe),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )

            Column(modifier = Modifier.selectableGroup()) {
                GlobeBackend.entries.forEach { backend ->
                    val (titleRes, detailRes) = when (backend) {
                        GlobeBackend.AUTO -> R.string.settings_globe_backend_auto to R.string.settings_globe_backend_auto_detail
                        GlobeBackend.VULKAN -> R.string.settings_globe_backend_vulkan to R.string.settings_globe_backend_vulkan_detail
                        GlobeBackend.OPENGL -> R.string.settings_globe_backend_opengl to R.string.settings_globe_backend_opengl_detail
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = settings.globeBackend == backend,
                                onClick = { onGlobeBackend(backend) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = settings.globeBackend == backend,
                            onClick = null,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(detailRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.settings_about),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            datasetInfo?.let { info ->
                DatasetInfoBlock(info)
            }

            GlobeInfoBlock()

            OutlinedButton(
                onClick = onOpenLicences,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(stringResource(R.string.settings_licences_action))
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            OutlinedButton(
                onClick = onOpenSelfCheck,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(stringResource(R.string.settings_self_check_action))
            }

        }
    }
}

@Composable
private fun UnitRow(system: UnitSystem, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(system.labelRes), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(system.detailRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WeatherProviderRow(label: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(text = detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The masked AVWX key field, matching the desktop reference's own affordances
 * (`settings_popup.rs`): a show/hide toggle, a clear action once there is
 * something to clear, and a link to get a key. The desktop's copy-with-
 * "Copied!"-feedback button is deliberately not ported — Android already
 * toasts on every clipboard write, the same reason the route-plan copy
 * action carries no in-app confirmation of its own (see `RouteActions.kt`).
 */
@Composable
private fun AvwxApiKeyField(stored: String, onCommit: (String) -> Unit, modifier: Modifier = Modifier) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val launcher = rememberRouteActionLauncher(scope = scope, onNoHandler = {})

    // **The field owns its text; the store is written on the way out.**
    //
    // It used to be fully controlled off `settings`, which is a `StateFlow` fed by
    // DataStore — so every keystroke went out to disk and the field then redrew
    // from whatever emission had come back. It is the only high-frequency writer in
    // a screen of one-shot toggles, and typing a 40-character key at speed into a
    // control that redraws from an asynchronous round trip drops characters and
    // jumps the cursor. The remedy is not a faster write, it is not writing on a
    // keystroke at all: a key is entered once and read by nothing until a request
    // is made.
    //
    // Keyed on [stored], so a change from *outside* this field — another process
    // editing the store, or the clear button — reseats the draft. Typing does not
    // change `stored`, so it never clobbers an edit in progress.
    val textState = rememberTextFieldState(initialText = stored)
    var appliedStored by rememberSaveable { mutableStateOf(stored) }
    LaunchedEffect(stored) {
        if (stored != appliedStored) {
            appliedStored = stored
            if (textState.text.toString() != stored) {
                textState.setTextAndPlaceCursorAtEnd(stored)
            }
        }
    }
    val draft = textState.text.toString()
    val latestDraft by rememberUpdatedState(draft)
    val latestStored by rememberUpdatedState(stored)
    val latestCommit by rememberUpdatedState(onCommit)

    // Focus loss is the ordinary path and covers tapping away or dismissing the
    // keyboard. It does *not* cover leaving the screen, where the field is disposed
    // with the focus never changing — and losing a pasted key because the user hit
    // back is the same defect wearing a different hat.
    DisposableEffect(Unit) {
        onDispose { if (latestDraft != latestStored) latestCommit(latestDraft) }
    }

    Column(
        modifier = modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedSecureTextField(
            state = textState,
            label = { Text(stringResource(R.string.settings_avwx_api_key_label)) },
            placeholder = { Text(stringResource(R.string.settings_avwx_api_key_placeholder)) },
            textObfuscationMode = if (visible) {
                TextObfuscationMode.Visible
            } else {
                TextObfuscationMode.Hidden
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = {
                val current = textState.text.toString()
                if (current != latestStored) latestCommit(current)
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { if (!it.isFocused && latestDraft != latestStored) latestCommit(latestDraft) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { visible = !visible }) {
                Text(
                    stringResource(
                        if (visible) R.string.settings_avwx_api_key_hide else R.string.settings_avwx_api_key_show,
                    ),
                )
            }
            if (draft.isNotBlank()) {
                // Clears both, and immediately: this is an explicit action rather
                // than an edit in progress, so there is nothing to defer.
                TextButton(
                    onClick = {
                        textState.clearText()
                        onCommit("")
                    },
                ) {
                    Text(stringResource(R.string.settings_avwx_api_key_clear))
                }
            }
        }
        TextButton(onClick = { launcher.open(AvwxSignupUrl) }) {
            Text(stringResource(R.string.settings_avwx_get_key_action))
        }
    }
}

private const val AvwxSignupUrl = "https://account.avwx.rest/"

/**
 * The globe, in two lines: which renderer it came up on, and whose imagery it
 * draws.
 *
 * **This is the only place in the app that mentions a device without a
 * renderer.** The route detail draws the still map and says nothing, which is
 * the correct behaviour there: the app is working, and an error state over a
 * map that is doing its job would be a lie about the severity. But somebody who
 * notices the fullscreen control is missing and goes looking deserves an
 * answer, and About is where they will look.
 *
 * The attribution is here as well as on the globe itself. On the globe it is a
 * licence condition met in the smallest type that can meet it; here it is in
 * reading order, next to every other credit this app owes.
 */
@Composable
private fun GlobeInfoBlock() {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Text(
            text = stringResource(
                when (rememberGlobeStatus()) {
                    GlobeStatus.Available -> R.string.settings_globe_available
                    GlobeStatus.NoRenderer -> R.string.settings_globe_no_renderer
                    GlobeStatus.LowMemory -> R.string.settings_globe_low_memory
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        // The full notice, not the plate's abbreviation: this is the reading-order
        // copy of a credit the glass can only hint at.
        Text(
            text = GlobeImagery.attribution.notice,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DatasetInfoBlock(info: DatasetInfo) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.settings_dataset_snapshot, info.upstreamModified),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = stringResource(
                R.string.settings_dataset_counts,
                info.airportCount.asFigure(),
                info.runwayCount.asFigure(),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.settings_dataset_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val UnitSystem.labelRes: Int
    get() = when (this) {
        UnitSystem.AVIATION -> R.string.settings_unit_aviation
        UnitSystem.METRIC -> R.string.settings_unit_metric
    }

private val UnitSystem.detailRes: Int
    get() = when (this) {
        UnitSystem.AVIATION -> R.string.settings_unit_aviation_detail
        UnitSystem.METRIC -> R.string.settings_unit_metric_detail
    }

@Composable
private fun ThemeRow(choice: ThemeChoice, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // The whole row is the target, and it carries the role — so TalkBack
            // announces one radio button per theme rather than a button beside an
            // unrelated pair of labels.
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(choice.labelRes), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(choice.detailRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun MinDistanceRow(
    selectedNm: Int,
    onSelect: (Int) -> Unit,
) {
    val anyLabel = stringResource(R.string.settings_min_distance_any)
    val options = AppSettings.MIN_DISTANCE_PRESETS.map { presetNm ->
        ModeOption(
            label = if (presetNm == 0) anyLabel else distanceText(presetNm),
            useChartFigures = presetNm != 0,
        )
    }
    val selectedIndex = AppSettings.MIN_DISTANCE_PRESETS.indexOf(selectedNm).coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column {
            Text(text = stringResource(R.string.settings_min_distance), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(R.string.settings_min_distance_detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ModeSelector(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = { index -> onSelect(AppSettings.MIN_DISTANCE_PRESETS[index]) },
        )
    }
}

/** The label and the one-line explanation each theme choice carries. */
private val ThemeChoice.labelRes: Int
    get() = when (this) {
        ThemeChoice.SYSTEM -> R.string.settings_theme_system
        ThemeChoice.LIGHT -> R.string.settings_theme_light
        ThemeChoice.DARK -> R.string.settings_theme_dark
        ThemeChoice.COCKPIT -> R.string.settings_theme_cockpit
        ThemeChoice.CHART -> R.string.settings_theme_chart
    }

private val ThemeChoice.detailRes: Int
    get() = when (this) {
        ThemeChoice.SYSTEM -> R.string.settings_theme_system_detail
        ThemeChoice.LIGHT -> R.string.settings_theme_light_detail
        ThemeChoice.DARK -> R.string.settings_theme_dark_detail
        ThemeChoice.COCKPIT -> R.string.settings_theme_cockpit_detail
        ThemeChoice.CHART -> R.string.settings_theme_chart_detail
    }

/** Cockpit and Chart each resolve their own scheme; see [FlightPlannerTheme]. */
private val ThemeChoice.ignoresDynamicColour: Boolean
    get() = this == ThemeChoice.COCKPIT || this == ThemeChoice.CHART

@LightDarkPreview
@DevicePreviews
@Composable
private fun SettingsPreview() {
    FlightPlannerTheme(dynamicColor = false) {
        SettingsContent(
            settings = AppSettings(themeChoice = ThemeChoice.COCKPIT),
            datasetInfo = previewDatasetInfo,
            onBack = {},
            onOpenSelfCheck = {},
            onOpenLicences = {},
            onThemeChoice = {},
            onDynamicColour = {},
            onUnitSystem = {},
            onIcaoOnly = {},
            onRequireHardSurface = {},
            onScheduledServiceOnly = {},
            onMinDistanceNm = {},
            onWeatherProvider = {},
            onAvwxApiKey = {},
            onGlobeBackend = {},
        )
    }
}

/** Fixed dataset row for the preview and the goldens; the counts are deliberately not today's. */
internal val previewDatasetInfo = DatasetInfo(
    source = "https://ourairports.com",
    upstreamModified = "2026-06-01",
    airportCount = 24_073,
    runwayCount = 41_812,
)
