package com.github.daanbouwman.flightplanner.wear.ui.theme

import androidx.compose.ui.graphics.Color
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Mirrors `:core:designsystem`'s `FlightRulesContrastTest` so Wear's semantic
 * flight-rules badges maintain WCAG AA legibility and mutual distinguishability.
 */
class WatchFlightRulesContrastTest {

    @Test
    fun `light and chart mapping clears AA for every category`() {
        assertAllPairsClearAa(WatchLightFlightRulesColors, "light")
    }

    @Test
    fun `dark and cockpit mapping clears AA for every category`() {
        assertAllPairsClearAa(WatchDarkFlightRulesColors, "dark")
    }

    @Test
    fun `categories are distinguishable from one another`() {
        for (colors in listOf(WatchLightFlightRulesColors, WatchDarkFlightRulesColors)) {
            val containers = colors.all.map { (rules, pair) -> rules to pair.container }
            for (i in containers.indices) {
                for (j in i + 1 until containers.size) {
                    val (aRules, aColor) = containers[i]
                    val (bRules, bColor) = containers[j]
                    val distance = perceptualDistance(aColor, bColor)
                    check(distance >= MIN_CATEGORY_DISTANCE) {
                        "$aRules and $bRules containers are too similar " +
                            "(distance $distance < $MIN_CATEGORY_DISTANCE)"
                    }
                }
            }
        }
    }

    private fun assertAllPairsClearAa(colors: WatchFlightRulesColors, label: String) {
        for ((rules, pair) in colors.all) {
            val ratio = contrastRatio(pair.container, pair.onContainer)
            check(ratio >= AA_NORMAL_TEXT) {
                "$label $rules contrast ratio ${"%.2f".format(ratio)}:1 < $AA_NORMAL_TEXT"
            }
            ratio shouldBeGreaterThanOrEqual AA_NORMAL_TEXT
        }
    }

    private companion object {
        const val AA_NORMAL_TEXT = 4.5
        const val MIN_CATEGORY_DISTANCE = 0.10
    }
}

private fun contrastRatio(a: Color, b: Color): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    val lighter = maxOf(la, lb)
    val darker = minOf(la, lb)
    return (lighter + 0.05) / (darker + 0.05)
}

private fun relativeLuminance(color: Color): Double =
    0.2126 * linearise(color.red) + 0.7152 * linearise(color.green) + 0.0722 * linearise(color.blue)

private fun linearise(channel: Float): Double {
    val c = channel.toDouble()
    return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

private fun perceptualDistance(a: Color, b: Color): Double {
    val dr = (a.red - b.red).toDouble()
    val dg = (a.green - b.green).toDouble()
    val db = (a.blue - b.blue).toDouble()
    return sqrt((dr * dr + dg * dg + db * db) / 3.0)
}
