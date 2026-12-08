package com.github.daanbouwman.flightplanner.wear.ui.theme

import androidx.compose.ui.graphics.Color
import com.github.daanbouwman.flightplanner.handoff.WatchThemeState
import com.github.daanbouwman.flightplanner.model.FlightRules

/** A semantic pair for one aviation flight-rules category on Wear. */
internal data class WatchFlightRulesPair(
    val container: Color,
    val onContainer: Color,
)

/**
 * Semantic flight-rules colours mirrored from `:core:designsystem`'s
 * `FlightRulesColors` so `:wear` stays independent of phone Material 3 while
 * preserving standard aviation chart colours across light/Chart and dark/Cockpit.
 */
internal data class WatchFlightRulesColors(
    val vfr: WatchFlightRulesPair,
    val mvfr: WatchFlightRulesPair,
    val ifr: WatchFlightRulesPair,
    val lifr: WatchFlightRulesPair,
    val unknown: WatchFlightRulesPair,
) {
    fun pairFor(rules: FlightRules): WatchFlightRulesPair = when (rules) {
        FlightRules.VFR -> vfr
        FlightRules.MVFR -> mvfr
        FlightRules.IFR -> ifr
        FlightRules.LIFR -> lifr
        FlightRules.UNKNOWN -> unknown
    }

    val all: List<Pair<FlightRules, WatchFlightRulesPair>>
        get() = listOf(
            FlightRules.VFR to vfr,
            FlightRules.MVFR to mvfr,
            FlightRules.IFR to ifr,
            FlightRules.LIFR to lifr,
            FlightRules.UNKNOWN to unknown,
        )
}

internal val WatchLightFlightRulesColors: WatchFlightRulesColors = WatchFlightRulesColors(
    vfr = WatchFlightRulesPair(container = Color(0xFF9CE8B0), onContainer = Color(0xFF005227)),
    mvfr = WatchFlightRulesPair(container = Color(0xFFBBD9FF), onContainer = Color(0xFF004A75)),
    ifr = WatchFlightRulesPair(container = Color(0xFFFFC5C0), onContainer = Color(0xFF8E1121)),
    lifr = WatchFlightRulesPair(container = Color(0xFFE9B8F5), onContainer = Color(0xFF7F1D60)),
    unknown = WatchFlightRulesPair(container = Color(0xFFC9CCD1), onContainer = Color(0xFF44474E)),
)

internal val WatchDarkFlightRulesColors: WatchFlightRulesColors = WatchFlightRulesColors(
    vfr = WatchFlightRulesPair(container = Color(0xFF004D24), onContainer = Color(0xFF9CE8B0)),
    mvfr = WatchFlightRulesPair(container = Color(0xFF00466E), onContainer = Color(0xFFBBD9FF)),
    ifr = WatchFlightRulesPair(container = Color(0xFF88081D), onContainer = Color(0xFFFFC5C0)),
    lifr = WatchFlightRulesPair(container = Color(0xFF7A175B), onContainer = Color(0xFFE9B8F5)),
    unknown = WatchFlightRulesPair(container = Color(0xFF3F424A), onContainer = Color(0xFFC9CCD1)),
)

internal fun flightRulesColorsFor(state: WatchThemeState): WatchFlightRulesColors =
    if (state.isDark) WatchDarkFlightRulesColors else WatchLightFlightRulesColors
