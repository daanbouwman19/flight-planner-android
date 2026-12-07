package com.github.daanbouwman.flightplanner.wear.weather

import com.github.daanbouwman.flightplanner.model.FlightRules
import com.github.daanbouwman.flightplanner.model.Metar
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test

class WatchMetarCacheTest {

    @Test
    fun `caches fetched flight rules for 15 minutes before refetching`() = runTest {
        var now = 1_000_000L
        val calls = mutableListOf<List<String>>()
        var nextRule = FlightRules.VFR
        val cache = WatchMetarCache(
            fetchMetars = { icaos ->
                calls += icaos
                icaos.map { Metar(station = it, raw = "$it METAR", flightRules = nextRule) }
            },
            nowMillis = { now },
        )

        cache.flightRulesFor(listOf("eham", "egll")) shouldBe mapOf(
            "EHAM" to FlightRules.VFR,
            "EGLL" to FlightRules.VFR,
        )
        calls shouldHaveSize 1

        now += 10L * 60_000L
        nextRule = FlightRules.IFR
        cache.flightRulesFor(listOf("EHAM", "EGLL")) shouldBe mapOf(
            "EHAM" to FlightRules.VFR,
            "EGLL" to FlightRules.VFR,
        )
        calls shouldHaveSize 1

        now += 6L * 60_000L
        cache.flightRulesFor(listOf("EHAM")) shouldBe mapOf("EHAM" to FlightRules.IFR)
        calls shouldHaveSize 2
        calls.last() shouldBe listOf("EHAM")
    }

    @Test
    fun `network failure returns fresh entries without caching error`() = runTest {
        var fail = true
        val cache = WatchMetarCache(
            fetchMetars = { icaos ->
                if (fail) throw IOException("offline")
                icaos.map { Metar(station = it, raw = "$it METAR", flightRules = FlightRules.MVFR) }
            },
            nowMillis = { 10_000L },
        )

        cache.flightRulesFor(listOf("EHAM")) shouldBe emptyMap()

        fail = false
        cache.flightRulesFor(listOf("EHAM")) shouldBe mapOf("EHAM" to FlightRules.MVFR)
    }
}
