@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.github.daanbouwman.flightplanner.wear.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.MaterialTheme
import com.github.daanbouwman.flightplanner.aircraftart.AircraftArt
import com.github.daanbouwman.flightplanner.handoff.WatchThemeChoice
import com.github.daanbouwman.flightplanner.handoff.WatchThemeState
import com.github.daanbouwman.flightplanner.model.FlightRules
import com.github.daanbouwman.flightplanner.routing.RouteArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.routing.WorldOutlineCodec
import com.github.daanbouwman.flightplanner.wear.handoff.HandoffResult
import com.github.daanbouwman.flightplanner.wear.route.WatchRouteCard
import com.github.daanbouwman.flightplanner.wear.route.WatchRouteFeedState
import com.github.daanbouwman.flightplanner.wear.route.testAircraft
import com.github.daanbouwman.flightplanner.wear.ui.theme.WearFlightPlannerTheme
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyCompareOutputDirectory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = WATCH_QUALIFIERS)
class WatchGoldens {

    @get:Rule
    val compose = createComposeRule()

    private val sampleOutline: WorldOutline by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        runCatching {
            context.assets.open("maps/land.outline").use { WorldOutlineCodec.decode(it.readBytes()) }
        }.getOrElse { WorldOutline.Empty }
    }

    private val sampleRoute = WatchRouteCard(
        departureIcao = "EHAM",
        destinationIcao = "EGLL",
        distanceNm = 200,
        distanceText = "200 NM",
        eteText = "1:49",
        aircraftName = "Cessna 172S Skyhawk",
        aircraftTypeCode = "C172",
        arc = RouteArc.sampleGeographic(52.31, 4.76, 51.47, -0.45, samples = RouteArc.CARD_SAMPLES),
        shape = AircraftArt.shapeFor(testAircraft()),
    )

    @Test
    fun loading() = captureWearGolden(
        name = "loading",
        theme = WatchThemeState(WatchThemeChoice.DARK, systemDark = true),
    ) {
        RouteFeedScreen(
            state = WatchRouteFeedState.Loading,
            handoffs = emptyFlow(),
            onPageSettled = {},
            onOpenOnPhone = {},
        )
    }

    @Test
    fun unavailable() = captureWearGolden(
        name = "unavailable",
        theme = WatchThemeState(WatchThemeChoice.DARK, systemDark = true),
    ) {
        RouteFeedScreen(
            state = WatchRouteFeedState.Unavailable,
            handoffs = emptyFlow(),
            onPageSettled = {},
            onOpenOnPhone = {},
        )
    }

    @Test
    fun readyDark() = captureWearGolden(
        name = "ready-dark",
        theme = WatchThemeState(WatchThemeChoice.DARK, systemDark = true),
    ) {
        ReadyRoute(metarRules = emptyMap())
    }

    @Test
    fun readyCockpit() = captureWearGolden(
        name = "ready-cockpit",
        theme = WatchThemeState(WatchThemeChoice.COCKPIT, systemDark = true),
    ) {
        ReadyRoute(metarRules = emptyMap())
    }

    @Test
    fun readyChart() = captureWearGolden(
        name = "ready-chart",
        theme = WatchThemeState(WatchThemeChoice.CHART, systemDark = false),
    ) {
        ReadyRoute(metarRules = emptyMap())
    }

    @Test
    fun readyMetarBadges() = captureWearGolden(
        name = "ready-metar-badges",
        theme = WatchThemeState(WatchThemeChoice.DARK, systemDark = true),
    ) {
        ReadyRoute(
            metarRules = mapOf(
                "EHAM" to FlightRules.VFR,
                "EGLL" to FlightRules.IFR,
            ),
        )
    }

    @Test
    fun readyHandoffSent() {
        val handoffs: Flow<HandoffResult> = MutableSharedFlow<HandoffResult>(replay = 1).apply {
            tryEmit(HandoffResult.Sent)
        }
        captureWearGolden(
            name = "ready-handoff-sent",
            theme = WatchThemeState(WatchThemeChoice.DARK, systemDark = true),
            settleMillis = 150L,
        ) {
            RouteFeedScreen(
                state = WatchRouteFeedState.Ready(
                    routes = listOf(sampleRoute),
                    outline = sampleOutline,
                ),
                handoffs = handoffs,
                onPageSettled = {},
                onOpenOnPhone = {},
            )
        }
    }

    @Composable
    private fun ReadyRoute(metarRules: Map<String, FlightRules>) {
        RouteFeedScreen(
            state = WatchRouteFeedState.Ready(
                routes = listOf(sampleRoute),
                outline = sampleOutline,
                metarRules = metarRules,
            ),
            handoffs = emptyFlow(),
            onPageSettled = {},
            onOpenOnPhone = {},
        )
    }

    private fun captureWearGolden(
        name: String,
        theme: WatchThemeState,
        settleMillis: Long = 1_000L,
        content: @Composable () -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        compose.mainClock.autoAdvance = false
        compose.setContent {
            WearFlightPlannerTheme(state = theme) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    content()
                }
            }
        }
        compose.mainClock.advanceTimeBy(settleMillis)

        val relativePath = "$name.png"
        val compareDir = File(roborazziSystemPropertyCompareOutputDirectory(), relativePath).parentFile?.path.orEmpty()
        compose.onRoot().captureRoboImage(
            filePath = relativePath,
            roborazziOptions = RoborazziOptions(
                compareOptions = RoborazziOptions.CompareOptions(outputDirectoryPath = compareDir),
            ),
        )
    }
}

private const val WATCH_QUALIFIERS = "w226dp-h226dp-small-notlong-round-watch-340dpi-keyshidden-nonav"
