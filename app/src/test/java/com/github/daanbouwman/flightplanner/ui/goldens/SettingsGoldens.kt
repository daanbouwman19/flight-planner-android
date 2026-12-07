package com.github.daanbouwman.flightplanner.ui.goldens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import com.github.daanbouwman.flightplanner.core.designsystem.theme.ThemeChoice
import com.github.daanbouwman.flightplanner.settings.AppSettings
import com.github.daanbouwman.flightplanner.settings.WeatherProvider
import com.github.daanbouwman.flightplanner.ui.settings.SettingsContent
import com.github.daanbouwman.flightplanner.ui.settings.previewDatasetInfo
import org.junit.Test
import org.robolectric.annotation.Config

/**
 * Settings at its defaults, with Cockpit chosen (the dynamic-colour switch goes
 * inert and says why), with AVWX chosen (the key field appears), and scrolled to
 * the route-filter section. The globe line reads "no renderer" under Robolectric;
 * see [GoldenSuite].
 */
class SettingsGoldens : GoldenSuite(subject = "settings", primaryState = "defaults") {

    @Composable
    override fun Primary() = Settings(AppSettings())

    @Test
    @Config(qualifiers = GoldenQualifiers.COMPACT)
    fun cockpitSelected() = captureState("cockpit-selected") {
        Settings(AppSettings(themeChoice = ThemeChoice.COCKPIT))
    }

    @Test
    @Config(qualifiers = GoldenQualifiers.COMPACT)
    fun avwx() = captureState("avwx") {
        Settings(AppSettings(weatherProvider = WeatherProvider.AVWX, avwxApiKey = "0123456789abcdef"))
    }

    @Test
    @Config(qualifiers = GoldenQualifiers.COMPACT)
    fun routeFilters() = captureState("route-filters") {
        Settings(
            settings = AppSettings(
                requireHardSurface = true,
                scheduledServiceOnly = true,
                minDistanceNm = 250,
            ),
            scrollState = rememberScrollState(initial = 1_500),
        )
    }

    @Test
    @Config(qualifiers = GoldenQualifiers.COMPACT)
    fun globeBackend() = captureState("globe-backend") {
        Settings(
            settings = AppSettings(
                globeBackend = com.github.daanbouwman.flightplanner.feature.globe.GlobeBackend.VULKAN,
            ),
            scrollState = rememberScrollState(initial = 3_000),
        )
    }

    @Composable
    private fun Settings(
        settings: AppSettings,
        scrollState: ScrollState = rememberScrollState(),
    ) = SettingsContent(
        settings = settings,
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
        scrollState = scrollState,
    )
}
