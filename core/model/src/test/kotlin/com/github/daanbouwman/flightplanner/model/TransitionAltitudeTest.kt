package com.github.daanbouwman.flightplanner.model

import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class TransitionAltitudeTest {

    @Test
    fun `returns documented national transition altitudes for major countries`() {
        TransitionAltitudes.forCountry("US") shouldBe 18_000
        TransitionAltitudes.forCountry("CA") shouldBe 18_000
        TransitionAltitudes.forCountry("MX") shouldBe 18_000
        TransitionAltitudes.forCountry("JP") shouldBe 14_000
        TransitionAltitudes.forCountry("KR") shouldBe 14_000
        TransitionAltitudes.forCountry("AE") shouldBe 13_000
        TransitionAltitudes.forCountry("NZ") shouldBe 13_000
        TransitionAltitudes.forCountry("SG") shouldBe 11_000
        TransitionAltitudes.forCountry("AU") shouldBe 10_000
        TransitionAltitudes.forCountry("AT") shouldBe 10_000
        TransitionAltitudes.forCountry("CN") shouldBe 9_800
        TransitionAltitudes.forCountry("ZA") shouldBe 7_500
        TransitionAltitudes.forCountry("NO") shouldBe 7_000
        TransitionAltitudes.forCountry("CH") shouldBe 7_000
        TransitionAltitudes.forCountry("GB") shouldBe 6_000
        TransitionAltitudes.forCountry("IT") shouldBe 6_000
        TransitionAltitudes.forCountry("ES") shouldBe 6_000
        TransitionAltitudes.forCountry("BR") shouldBe 6_000
        TransitionAltitudes.forCountry("DE") shouldBe 5_000
        TransitionAltitudes.forCountry("FR") shouldBe 5_000
        TransitionAltitudes.forCountry("BE") shouldBe 4_500
        TransitionAltitudes.forCountry("LU") shouldBe 5_000
        TransitionAltitudes.forCountry("NL") shouldBe 3_000
        TransitionAltitudes.forCountry("IN") shouldBe 4_000
    }

    @Test
    fun `normalises whitespace and case before lookup`() {
        TransitionAltitudes.forCountry("nl") shouldBe 3_000
        TransitionAltitudes.forCountry(" us ") shouldBe 18_000
        TransitionAltitudes.forCountry("Jp") shouldBe 14_000
    }

    @Test
    fun `returns null for null blank or unmapped codes`() {
        TransitionAltitudes.forCountry(null) shouldBe null
        TransitionAltitudes.forCountry("") shouldBe null
        TransitionAltitudes.forCountry("   ") shouldBe null
        TransitionAltitudes.forCountry("ZZ") shouldBe null
        TransitionAltitudes.forCountry("INVALID") shouldBe null
    }

    @Test
    fun `every mapped transition altitude stays in a realistic range and is a 100 ft multiple`() {
        (TransitionAltitudes.entries.size >= 120) shouldBe true
        TransitionAltitudes.entries.forEach { (code, altitudeFt) ->
            code.length shouldBe 2
            altitudeFt shouldBeInRange 2_000..20_000
            (altitudeFt % 100) shouldBe 0
        }
    }
}
