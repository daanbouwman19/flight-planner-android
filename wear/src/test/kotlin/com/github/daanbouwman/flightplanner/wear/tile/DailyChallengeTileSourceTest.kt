@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.github.daanbouwman.flightplanner.wear.tile

import com.github.daanbouwman.flightplanner.wear.route.testAircraft
import com.github.daanbouwman.flightplanner.wear.route.testIndex
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test

class DailyChallengeTileSourceTest {

    private val dispatcher = StandardTestDispatcher()

    private fun source(
        now: ZonedDateTime = ZonedDateTime.of(2026, 12, 7, 10, 0, 0, 0, ZoneId.of("UTC")),
        fleetEmpty: Boolean = false,
        indexError: Boolean = false,
    ) = DailyChallengeTileSource(
        loadIndex = {
            if (indexError) error("corrupt index")
            testIndex
        },
        loadFleet = {
            if (fleetEmpty) emptyList() else listOf(testAircraft(id = 1), testAircraft(id = 2, typeCode = "B738"))
        },
        nowProvider = { now },
        generatorDispatcher = dispatcher,
    )

    @Test
    fun `same local date yields deterministic challenge card`() = runTest(dispatcher) {
        val date = ZonedDateTime.of(2026, 12, 7, 10, 0, 0, 0, ZoneId.of("UTC"))
        val first = source(now = date).load().shouldBeInstanceOf<DailyChallengeTileState.Ready>()
        val second = source(now = date.plusHours(6)).load().shouldBeInstanceOf<DailyChallengeTileState.Ready>()

        first.date shouldBe date.toLocalDate()
        first.card.departureIcao shouldBe second.card.departureIcao
        first.card.destinationIcao shouldBe second.card.destinationIcao
        first.card.aircraftTypeCode shouldBe second.card.aircraftTypeCode
        first.card.distanceNm shouldBe second.card.distanceNm
    }

    @Test
    fun `empty fleet or load error yields Unavailable`() = runTest(dispatcher) {
        source(fleetEmpty = true).load() shouldBe DailyChallengeTileState.Unavailable
        source(indexError = true).load() shouldBe DailyChallengeTileState.Unavailable
    }

    @Test
    fun `freshnessIntervalMillis returns duration until local midnight with 1 minute floor`() {
        val atTenPm = ZonedDateTime.of(2026, 12, 7, 22, 0, 0, 0, ZoneId.of("UTC"))
        source(now = atTenPm).freshnessIntervalMillis() shouldBe 2L * 3_600_000L

        val fiveSecondsToMidnight = ZonedDateTime.of(2026, 12, 7, 23, 59, 55, 0, ZoneId.of("UTC"))
        source(now = fiveSecondsToMidnight).freshnessIntervalMillis() shouldBe 60_000L
    }
}
