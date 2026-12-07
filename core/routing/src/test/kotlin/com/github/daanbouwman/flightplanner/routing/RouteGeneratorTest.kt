package com.github.daanbouwman.flightplanner.routing

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test

/**
 * The invariants a generated route must satisfy.
 *
 * These are the actual product promise — "every route is flyable by the chosen
 * aircraft" — expressed as assertions, so a refactor of the sampling strategy
 * cannot quietly start emitting routes that are out of range or land on a
 * runway that is too short.
 */
class RouteGeneratorInvariantTest {

    private val world = randomWorld(5_000, seed = 2026)
    private val generator = RouteGenerator(world)

    private fun assertFlyable(routes: List<GeneratedRoute>) {
        for (route in routes) {
            val required = route.aircraft.requiredRunwayFt

            withClue(route) {
                route.departureRunwayFt shouldBeGreaterThanOrEqual required
                route.destinationRunwayFt shouldBeGreaterThanOrEqual required
                route.distanceNm shouldBeLessThanOrEqual route.aircraft.rangeNm
                (route.departureSlot != route.destinationSlot) shouldBe true
            }
        }
    }

    @Test
    fun `every route is within range and lands on a long enough runway`() = runTest {
        val fleet = listOf(
            aircraft(id = 1, rangeNm = 87, takeoffMeters = 200),
            aircraft(id = 2, rangeNm = 703, takeoffMeters = 1_107),
            aircraft(id = 3, rangeNm = 2_935, takeoffMeters = 2_300),
            aircraft(id = 4, rangeNm = 8_900, takeoffMeters = 3_300),
        )
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 500),
            Random(1),
        )
        routes.size shouldBeGreaterThan 0
        assertFlyable(routes)
    }

    @Test
    fun `short range aircraft still get routes`() = runTest {
        // 87 NM is the shortest range in the shipped fleet. It exercises the
        // band-scan path rather than rejection sampling.
        val fleet = listOf(aircraft(id = 1, rangeNm = 87, takeoffMeters = 200))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 200),
            Random(2),
        )
        routes.size shouldBeGreaterThan 0
        assertFlyable(routes)
        routes.forEach { it.distanceNm shouldBeLessThanOrEqual 87 }
    }

    @Test
    fun `long range aircraft still get routes`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 8_900, takeoffMeters = 3_300))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 200),
            Random(3),
        )
        routes.size shouldBeGreaterThan 0
        assertFlyable(routes)
    }

    @Test
    fun `a locked departure is honoured for every route`() = runTest {
        val icao = world.icaoOf(world.size / 2)
        val fleet = listOf(aircraft(id = 1, rangeNm = 3_000, takeoffMeters = 1_000))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 100, lockedDepartureIcao = icao),
            Random(4),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach { world.icaoOf(it.departureSlot) shouldBe icao }
    }

    @Test
    fun `an unknown locked departure yields nothing rather than ignoring the request`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 3_000))
        generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, lockedDepartureIcao = "ZZZZ"),
            Random(5),
        ).shouldBeEmpty()
    }

    @Test
    fun `not-flown mode only draws from airframes that have not been flown`() = runTest {
        val fleet = listOf(
            aircraft(id = 1, rangeNm = 3_000, flown = true),
            aircraft(id = 2, rangeNm = 3_000, flown = false),
            aircraft(id = 3, rangeNm = 3_000, flown = true),
        )
        val routes = generator.generate(
            RouteRequest(RouteMode.NotFlownOnly, fleet, amount = 50),
            Random(6),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach { it.aircraft.id shouldBe 2 }
    }

    @Test
    fun `specific mode uses only the chosen airframe`() = runTest {
        val fleet = (1..5).map { aircraft(id = it, rangeNm = 3_000) }
        val routes = generator.generate(
            RouteRequest(RouteMode.Specific(aircraftId = 3), fleet, amount = 50),
            Random(7),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach { it.aircraft.id shouldBe 3 }
    }

    @Test
    fun `an empty fleet produces nothing instead of throwing`() = runTest {
        generator.generate(RouteRequest(RouteMode.AllAircraft, emptyList()), Random(8)).shouldBeEmpty()
        generator.generate(
            RouteRequest(RouteMode.NotFlownOnly, listOf(aircraft(rangeNm = 500, flown = true))),
            Random(9),
        ).shouldBeEmpty()
    }

    @Test
    fun `an impossible runway requirement produces nothing`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 5_000, takeoffMeters = 100_000))
        generator.generate(RouteRequest(RouteMode.AllAircraft, fleet), Random(10)).shouldBeEmpty()
    }

    @Test
    fun `a minimum distance suppresses trivial hops`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 3_000, takeoffMeters = 1_000))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 300, minDistanceNm = 400),
            Random(11),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach { it.distanceNm shouldBeGreaterThanOrEqual 400 }
    }

    @Test
    fun `icao-only mode never routes through a local-code airport`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 4_000, takeoffMeters = 1_000))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 200, icaoOnly = true),
            Random(12),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach {
            world.hasIcaoCode(it.departureSlot) shouldBe true
            world.hasIcaoCode(it.destinationSlot) shouldBe true
        }
    }

    @Test
    fun `hard surface mode never routes through a grass strip`() = runTest {
        val fleet = listOf(aircraft(id = 1, rangeNm = 4_000, takeoffMeters = 1_000))
        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 200, requireHardSurface = true),
            Random(13),
        )
        routes.size shouldBeGreaterThan 0
        routes.forEach {
            world.hasHardSurface(it.departureSlot) shouldBe true
            world.hasHardSurface(it.destinationSlot) shouldBe true
        }
    }
}

class RouteGeneratorDeterminismTest {

    @Test
    fun `the same seed produces byte-identical routes`() = runTest {
        // Determinism is what makes the daily-challenge widget possible and what
        // makes every other test in this file reproducible.
        val world = randomWorld(2_000, seed = 77)
        val generator = RouteGenerator(world)
        val fleet = (1..6).map { aircraft(id = it, rangeNm = 500 * it, takeoffMeters = 500 * it) }
        val request = RouteRequest(RouteMode.AllAircraft, fleet, amount = 50)

        val first = generator.generate(request, Random(12345))
        val second = generator.generate(request, Random(12345))
        first shouldBe second
    }

    @Test
    fun `different seeds produce different routes`() = runTest {
        val world = randomWorld(2_000, seed = 78)
        val generator = RouteGenerator(world)
        val fleet = listOf(aircraft(id = 1, rangeNm = 3_000, takeoffMeters = 1_000))
        val request = RouteRequest(RouteMode.AllAircraft, fleet, amount = 50)

        val a = generator.generate(request, Random(1))
        val b = generator.generate(request, Random(2))
        (a == b) shouldBe false
    }

    @Test
    fun `a full batch is produced when the world is dense enough`() = runTest {
        val world = randomWorld(5_000, seed = 79)
        val generator = RouteGenerator(world)
        val fleet = listOf(aircraft(id = 1, rangeNm = 5_000, takeoffMeters = 1_000))
        generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = DEFAULT_ROUTE_BATCH),
            Random(80),
        ) shouldHaveSize DEFAULT_ROUTE_BATCH
    }
}

/**
 * Regression tests for the two defects in the desktop implementation that this
 * port fixes. Both concern places where the longitude window arithmetic breaks
 * down, and both silently bias results rather than failing.
 */
class RouteGeneratorGeographyTest {

    @Test
    fun `destinations are found across the antimeridian`() = runTest {
        // A departure just west of the date line with its only neighbours just
        // east of it. The desktop version builds a raw [lon-r, lon+r] window,
        // which excludes them entirely.
        val index = buildIndex(
            listOf(
                TestAirport("DEPA", 0.0, 179.5, 10_000),
                TestAirport("EAST", 0.0, -179.5, 10_000),
                TestAirport("EAS2", 0.5, -179.0, 10_000),
            ),
        )
        val generator = RouteGenerator(index)
        // Range 200 NM keeps this on the band-scan path.
        val fleet = listOf(aircraft(id = 1, rangeNm = 200, takeoffMeters = 1_000))

        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 60, lockedDepartureIcao = "DEPA"),
            Random(1),
        )

        routes.size shouldBeGreaterThan 0
        routes.forEach {
            (index.icaoOf(it.destinationSlot) in setOf("EAST", "EAS2")) shouldBe true
        }
    }

    @Test
    fun `destinations are found near the pole`() = runTest {
        // Near the pole, one degree of longitude is a few hundred metres, so the
        // half-width the desktop version computes explodes. These three airports
        // are all within a short hop of one another despite 120 degrees of
        // longitude between them.
        val index = buildIndex(
            listOf(
                TestAirport("POLA", 89.5, 0.0, 10_000),
                TestAirport("POLB", 89.6, 120.0, 10_000),
                TestAirport("POLC", 89.4, -120.0, 10_000),
            ),
        )
        val generator = RouteGenerator(index)
        val fleet = listOf(aircraft(id = 1, rangeNm = 100, takeoffMeters = 1_000))

        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 60, lockedDepartureIcao = "POLA"),
            Random(2),
        )

        routes.size shouldBeGreaterThan 0
        routes.forEach { it.distanceNm shouldBeLessThanOrEqual 100 }
    }

    @Test
    fun `an isolated airport yields no route rather than an out-of-range one`() = runTest {
        val index = buildIndex(
            listOf(
                TestAirport("LONE", 0.0, 0.0, 10_000),
                TestAirport("FARA", 0.0, 90.0, 10_000),
            ),
        )
        val generator = RouteGenerator(index)
        val fleet = listOf(aircraft(id = 1, rangeNm = 100, takeoffMeters = 1_000))

        generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 20, lockedDepartureIcao = "LONE"),
            Random(3),
        ).shouldBeEmpty()
    }

    @Test
    fun `scheduledServiceOnly excludes unscheduled fields on both ends`() = runTest {
        val index = buildIndex(
            listOf(
                TestAirport("SCDA", 52.0, 4.0, 10_000, scheduledService = true),
                TestAirport("SCDB", 53.0, 5.0, 10_000, scheduledService = true),
                TestAirport("UNSC", 52.5, 4.5, 10_000, scheduledService = false),
            ),
        )
        val generator = RouteGenerator(index)
        val fleet = listOf(aircraft(id = 1, rangeNm = 600, takeoffMeters = 1_000))

        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 40, scheduledServiceOnly = true),
            Random(9),
        )

        routes shouldHaveSize 40
        routes.forEach { route ->
            index.hasScheduledService(route.departureSlot) shouldBe true
            index.hasScheduledService(route.destinationSlot) shouldBe true
        }
    }

    @Test
    fun `scheduledServiceOnly still honours explicit locked unscheduled departure while filtering destinations`() = runTest {
        val index = buildIndex(
            listOf(
                TestAirport("UNSC", 52.0, 4.0, 10_000, scheduledService = false),
                TestAirport("SCDA", 52.5, 4.5, 10_000, scheduledService = true),
                TestAirport("UNSB", 52.3, 4.3, 10_000, scheduledService = false),
            ),
        )
        val generator = RouteGenerator(index)
        val fleet = listOf(aircraft(id = 1, rangeNm = 600, takeoffMeters = 1_000))

        val routes = generator.generate(
            RouteRequest(
                RouteMode.AllAircraft,
                fleet,
                amount = 20,
                lockedDepartureIcao = "UNSC",
                scheduledServiceOnly = true,
            ),
            Random(91),
        )

        routes shouldHaveSize 20
        routes.forEach { route ->
            index.icaoOf(route.departureSlot) shouldBe "UNSC"
            index.icaoOf(route.destinationSlot) shouldBe "SCDA"
        }
    }

    @Test
    fun `requireHardSurface excludes soft-surface fields on both ends`() = runTest {
        val index = buildIndex(
            listOf(
                TestAirport("HRDA", 52.0, 4.0, 10_000, hardSurface = true),
                TestAirport("HRDB", 53.0, 5.0, 10_000, hardSurface = true),
                TestAirport("GRAS", 52.5, 4.5, 10_000, hardSurface = false),
            ),
        )
        val generator = RouteGenerator(index)
        val fleet = listOf(aircraft(id = 1, rangeNm = 600, takeoffMeters = 1_000))

        val routes = generator.generate(
            RouteRequest(RouteMode.AllAircraft, fleet, amount = 40, requireHardSurface = true),
            Random(10),
        )

        routes shouldHaveSize 40
        routes.forEach { route ->
            index.hasHardSurface(route.departureSlot) shouldBe true
            index.hasHardSurface(route.destinationSlot) shouldBe true
        }
    }

    @Test
    fun `minDistanceNm excludes too-close neighbours during search without shrinking batches`() = runTest {
        // FAR1..FAR2 sit ~300 NM from DEP1 while NEAR sits 30 NM away. Filtering
        // minDistanceNm during search guarantees full batch size instead of dropping
        // every time NEAR happens to be drawn.
        val index = buildIndex(
            listOf(
                TestAirport("DEP1", 50.0, 0.0, 10_000),
                TestAirport("NEAR", 50.5, 0.0, 10_000),
                TestAirport("FAR1", 55.0, 0.0, 10_000),
                TestAirport("FAR2", 45.0, 0.0, 10_000),
            ),
        )
        val generator = RouteGenerator(index)
        val shortFleet = listOf(aircraft(id = 1, rangeNm = 400, takeoffMeters = 1_000))
        val longFleet = listOf(aircraft(id = 2, rangeNm = 2_000, takeoffMeters = 1_000))

        val shortScan = generator.generate(
            RouteRequest(RouteMode.AllAircraft, shortFleet, amount = 50, lockedDepartureIcao = "DEP1", minDistanceNm = 100),
            Random(11),
        )
        shortScan shouldHaveSize 50
        shortScan.forEach { it.distanceNm shouldBeGreaterThanOrEqual 100 }

        val longRejection = generator.generate(
            RouteRequest(RouteMode.AllAircraft, longFleet, amount = 50, lockedDepartureIcao = "DEP1", minDistanceNm = 100),
            Random(12),
        )
        longRejection shouldHaveSize 50
        longRejection.forEach { it.distanceNm shouldBeGreaterThanOrEqual 100 }
    }
}

// --- small assertion helpers, kept local to avoid pulling in a matcher DSL ---

private infix fun Int.shouldBeGreaterThanOrEqual(other: Int) {
    if (this < other) throw AssertionError("expected $this >= $other")
}

private infix fun Int.shouldBeLessThanOrEqual(other: Int) {
    if (this > other) throw AssertionError("expected $this <= $other")
}

private fun <T> withClue(clue: Any?, block: () -> T): T =
    try {
        block()
    } catch (e: AssertionError) {
        throw AssertionError("${e.message}\n  context: $clue", e)
    }
