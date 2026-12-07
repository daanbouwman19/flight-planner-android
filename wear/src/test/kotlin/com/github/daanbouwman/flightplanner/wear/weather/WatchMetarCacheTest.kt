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

        cache.flightRulesFor(listOf("eham", "egll")).rules shouldBe mapOf(
            "EHAM" to FlightRules.VFR,
            "EGLL" to FlightRules.VFR,
        )
        calls shouldHaveSize 1

        now += 10L * 60_000L
        nextRule = FlightRules.IFR
        cache.flightRulesFor(listOf("EHAM", "EGLL")).rules shouldBe mapOf(
            "EHAM" to FlightRules.VFR,
            "EGLL" to FlightRules.VFR,
        )
        calls shouldHaveSize 1

        now += 6L * 60_000L
        cache.flightRulesFor(listOf("EHAM")).rules shouldBe mapOf("EHAM" to FlightRules.IFR)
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

        cache.flightRulesFor(listOf("EHAM")) shouldBe WatchMetarLookup(emptySet(), emptyMap())

        fail = false
        cache.flightRulesFor(listOf("EHAM")) shouldBe
            WatchMetarLookup(setOf("EHAM"), mapOf("EHAM" to FlightRules.MVFR))
    }

    @Test
    fun `a failed request reported as null is not cached and is retried`() = runTest {
        var fail = true
        var calls = 0
        val cache = WatchMetarCache(
            fetchMetars = { icaos ->
                calls++
                if (fail) {
                    null
                } else {
                    icaos.map { Metar(station = it, raw = "$it METAR", flightRules = FlightRules.IFR) }
                }
            },
            nowMillis = { 10_000L },
        )

        cache.flightRulesFor(listOf("EHAM")).resolvedStations shouldBe emptySet()

        fail = false
        cache.flightRulesFor(listOf("EHAM")).rules shouldBe mapOf("EHAM" to FlightRules.IFR)
        calls shouldBe 2
    }

    @Test
    fun `a successful lookup with no observation resolves the station without a rule`() = runTest {
        val cache = WatchMetarCache(
            fetchMetars = { emptyList() },
            nowMillis = { 10_000L },
        )

        cache.flightRulesFor(listOf("EHAM")) shouldBe WatchMetarLookup(setOf("EHAM"), emptyMap())
        // Cached as resolved-with-no-rule: still resolved on the next lookup.
        cache.flightRulesFor(listOf("EHAM")) shouldBe WatchMetarLookup(setOf("EHAM"), emptyMap())
    }
}
