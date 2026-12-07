package com.github.daanbouwman.flightplanner.wear.tile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import com.github.daanbouwman.flightplanner.handoff.WatchThemeChoice
import com.github.daanbouwman.flightplanner.handoff.WatchThemeState
import com.github.daanbouwman.flightplanner.routing.RouteArc
import com.github.daanbouwman.flightplanner.wear.MainActivity
import com.github.daanbouwman.flightplanner.wear.route.WatchRouteCard
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChallengeTileLayoutTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val deviceParams = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(226)
        .setScreenHeightDp(226)
        .setScreenDensity(2.125f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .build()

    @Test
    fun `ready challenge tile renders route leg, freshness, and MainActivity challenge action`() {
        val card = WatchRouteCard(
            departureIcao = "EHAM",
            destinationIcao = "EGLL",
            distanceNm = 200,
            distanceText = "200 NM",
            eteText = "1:49",
            aircraftName = "Cessna 172S Skyhawk",
            aircraftTypeCode = "C172",
            arc = RouteArc.sampleGeographic(52.31, 4.76, 51.47, -0.45),
        )

        val tile = buildChallengeTile(
            context = context,
            state = DailyChallengeTileState.Ready(card, LocalDate.of(2026, 12, 7)),
            themeState = WatchThemeState(WatchThemeChoice.COCKPIT, systemDark = true),
            deviceConfiguration = deviceParams,
            freshnessIntervalMillis = 123_456L,
        )

        tile.freshnessIntervalMillis shouldBe 123_456L
        val entries = tile.tileTimeline.shouldNotBeNull().timelineEntries
        entries.shouldNotBeEmpty()
        val root = entries.first().layout.shouldNotBeNull().root.shouldNotBeNull()

        val texts = mutableListOf<String>()
        val actions = mutableListOf<ActionBuilders.LaunchAction>()
        collectProtoElements(root, texts, actions)

        texts shouldContain "EHAM → EGLL"
        texts shouldContain "200 NM · 1:49"
        texts shouldContain "Cessna 172S Skyhawk"
        val launch = actions.firstOrNull().shouldNotBeNull()
        val activity = launch.androidActivity.shouldNotBeNull()
        activity.className shouldBe MainActivity::class.java.name
        val extra = activity.keyToExtraMapping[MainActivity.EXTRA_FOCUS_CHALLENGE]
            as? ActionBuilders.AndroidBooleanExtra
        extra?.value shouldBe true
    }

    @Test
    fun `unavailable challenge tile renders fallback text and launch action`() {
        val tile = buildChallengeTile(
            context = context,
            state = DailyChallengeTileState.Unavailable,
            themeState = WatchThemeState(WatchThemeChoice.CHART, systemDark = false),
            deviceConfiguration = deviceParams,
        )

        val root = tile.tileTimeline.shouldNotBeNull().timelineEntries.first().layout.shouldNotBeNull().root.shouldNotBeNull()
        val texts = mutableListOf<String>()
        val actions = mutableListOf<ActionBuilders.LaunchAction>()
        collectProtoElements(root, texts, actions)

        texts shouldContain "No daily leg available"
        actions.shouldNotBeEmpty()
    }
}

private fun collectProtoElements(
    element: LayoutElementBuilders.LayoutElement,
    texts: MutableList<String>,
    actions: MutableList<ActionBuilders.LaunchAction>,
) {
    when (element) {
        is LayoutElementBuilders.Text -> element.text?.value?.let { texts += it }
        is LayoutElementBuilders.Box -> {
            (element.modifiers?.clickable?.onClick as? ActionBuilders.LaunchAction)?.let { actions += it }
            element.contents.forEach { collectProtoElements(it, texts, actions) }
        }
        is LayoutElementBuilders.Column -> {
            (element.modifiers?.clickable?.onClick as? ActionBuilders.LaunchAction)?.let { actions += it }
            element.contents.forEach { collectProtoElements(it, texts, actions) }
        }
        is LayoutElementBuilders.Row -> {
            (element.modifiers?.clickable?.onClick as? ActionBuilders.LaunchAction)?.let { actions += it }
            element.contents.forEach { collectProtoElements(it, texts, actions) }
        }
        is LayoutElementBuilders.Spannable -> Unit
        is LayoutElementBuilders.Spacer -> Unit
        is LayoutElementBuilders.Image -> Unit
        is LayoutElementBuilders.Arc -> Unit
    }
}
