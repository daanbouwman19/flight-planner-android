@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.github.daanbouwman.flightplanner.ui.plan

import com.github.daanbouwman.flightplanner.core.database.airport.AirportNameIndex
import com.github.daanbouwman.flightplanner.core.database.airport.NameIndexState
import com.github.daanbouwman.flightplanner.core.database.airport.IndexLoadTiming
import com.github.daanbouwman.flightplanner.core.database.repository.AirportRepository
import com.github.daanbouwman.flightplanner.core.database.repository.FleetRepository
import com.github.daanbouwman.flightplanner.core.database.repository.LogbookRepository
import com.github.daanbouwman.flightplanner.core.database.user.UserTransactionRunner
import com.github.daanbouwman.flightplanner.core.designsystem.theme.ThemeChoice
import com.github.daanbouwman.flightplanner.index.AirportIndexProvider
import com.github.daanbouwman.flightplanner.index.IndexState
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.model.AirportSizeClass
import com.github.daanbouwman.flightplanner.model.FlightRecord
import com.github.daanbouwman.flightplanner.model.FlightRules
import com.github.daanbouwman.flightplanner.model.Metar
import com.github.daanbouwman.flightplanner.model.Runway
import com.github.daanbouwman.flightplanner.routing.AirportIndex
import com.github.daanbouwman.flightplanner.routing.AirportIndexBuilder
import com.github.daanbouwman.flightplanner.routing.GreatCircle
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.settings.AppSettings
import com.github.daanbouwman.flightplanner.settings.SettingsRepository
import com.github.daanbouwman.flightplanner.settings.UnitSystem
import com.github.daanbouwman.flightplanner.settings.WeatherProvider
import com.github.daanbouwman.flightplanner.weather.WeatherRepository
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * A small synthetic world, dense enough that the generator always finds routes.
 *
 * Real coordinates rather than invented ones, because the generator's
 * destination search is a genuine distance test and a fixture of airports at
 * (0,0), (0,1), (0,2) exercises none of it.
 */
private data class Fixture(
    val airports: List<Airport>,
    val scheduledIds: Set<Int> = emptySet(),
) {

    val index: AirportIndex = AirportIndexBuilder(airports.size).apply {
        airports.forEach { airport ->
            add(
                id = airport.id,
                icao = airport.icao,
                latitude = airport.latitude,
                longitude = airport.longitude,
                longestRunway = airport.longestRunwayFt,
                packedFlags = AirportIndex.packFlags(
                    hasIcao = airport.hasIcaoCode,
                    hardSurface = airport.hasHardSurface,
                    lighting = true,
                    sizeClass = airport.sizeClass,
                    scheduledService = airport.id in scheduledIds,
                ),
            )
        }
    }.build()
}

private fun airport(
    id: Int,
    icao: String,
    name: String,
    lat: Double,
    lon: Double,
    runway: Int,
    hasIcaoCode: Boolean = true,
    hasHardSurface: Boolean = true,
) = Airport(
    id = id,
    icao = icao,
    name = name,
    latitude = lat,
    longitude = lon,
    elevationFt = 0,
    country = "NL",
    municipality = name,
    sizeClass = AirportSizeClass.LARGE,
    longestRunwayFt = runway,
    runwayCount = 2,
    hasHardSurface = hasHardSurface,
    hasIcaoCode = hasIcaoCode,
)

private val fixture = Fixture(
    listOf(
        airport(1, "EHAM", "Amsterdam", 52.31, 4.76, 12467),
        airport(2, "EGLL", "London", 51.47, -0.45, 12799),
        airport(3, "EDDF", "Frankfurt", 50.03, 8.57, 13123),
        airport(4, "LFPG", "Paris", 49.01, 2.55, 13829),
        airport(5, "EKCH", "Copenhagen", 55.62, 12.66, 11811),
    ),
)

/**
 * As [fixture], plus one local-code airfield with no real ICAO code — kept
 * separate from [fixture] so this doesn't change what any other test in this
 * file generates from.
 */
private val icaoMixedFixture = Fixture(
    fixture.airports + airport(6, "EH99", "Hilversum", 52.18, 5.19, 12000, hasIcaoCode = false),
)

private val surfaceMixedFixture = Fixture(
    fixture.airports + airport(7, "EHST", "Texel", 53.11, 4.83, 12000, hasHardSurface = false),
)

private val scheduledMixedFixture = Fixture(
    airports = fixture.airports + airport(8, "EHLE", "Lelystad", 52.46, 5.53, 12000),
    scheduledIds = setOf(1, 2, 3, 4, 5),
)

private fun spec(id: Int, code: String, range: Int, flown: Boolean = false) = AircraftSpec(
    id = id,
    manufacturer = "Boeing",
    variant = "737-$id",
    icaoCode = code,
    flown = flown,
    rangeNm = range,
    category = "Jet",
    cruiseSpeedKt = 450,
    dateFlown = if (flown) "2024-03-01" else null,
    takeoffDistanceMeters = 2000,
)

/** Hands out a prebuilt index, or fails on demand so the error path can be asserted. */
private class TestIndexProvider(
    private val index: AirportIndex?,
) : AirportIndexProvider {

    override val state: StateFlow<IndexState> = MutableStateFlow(
        index?.let { IndexState.Ready(it, IndexLoadTiming(readMillis = 0, decodeMillis = 0, airports = it.size)) }
            ?: IndexState.Failed(IllegalStateException("no index")),
    )

    override suspend fun get(): AirportIndex = index ?: error("index unavailable")

    override fun warm() = Unit
    override fun retry() = Unit
    override val readyOrNull: AirportIndex? get() = index
    override val isSettled: Boolean get() = true
}

private class FakeFleetRepository(initial: List<AircraftSpec>) : FleetRepository {
    private val state = MutableStateFlow(initial)
    var setFlownFailure: Throwable? = null

    override fun observeFleet(): Flow<List<AircraftSpec>> = state
    override fun observeNotFlownCount(): Flow<Int> = state.map { fleet -> fleet.count { !it.flown } }
    override suspend fun fleet(): List<AircraftSpec> = state.value
    override suspend fun byId(id: Int): AircraftSpec? = state.value.firstOrNull { it.id == id }
    override suspend fun count(): Int = state.value.size

    override suspend fun setFlown(id: Int, flown: Boolean, on: LocalDate) {
        setFlownFailure?.let { throw it }
        state.value = state.value.map {
            if (it.id == id) it.copy(flown = flown, dateFlown = if (flown) on.toString() else null) else it
        }
    }

    override suspend fun markAllNotFlown() {
        state.value = state.value.map { it.copy(flown = false, dateFlown = null) }
    }

    override suspend fun add(spec: AircraftSpec): Int = spec.id
    override suspend fun update(spec: AircraftSpec) = Unit
    override suspend fun delete(spec: AircraftSpec) = Unit
    override suspend fun restoreDefaults(): Int = 0
    override suspend fun seedIfEmpty(): Int = 0
}

private class FakeLogbookRepository : LogbookRepository {
    val records = mutableListOf<FlightRecord>()
    private var nextId = 1L

    override fun observeAll(): Flow<List<FlightRecord>> = MutableStateFlow(records.toList())
    override fun observeCount(): Flow<Int> = MutableStateFlow(records.size)
    override fun observeVisitedAirportCounts(): Flow<Map<String, Int>> = MutableStateFlow(
        buildMap {
            for (row in records) {
                put(row.departureIcao, (get(row.departureIcao) ?: 0) + 1)
                put(row.arrivalIcao, (get(row.arrivalIcao) ?: 0) + 1)
            }
        },
    )
    override fun observeVisitCount(icao: String): Flow<Int> = MutableStateFlow(
        records.count { it.departureIcao == icao } + records.count { it.arrivalIcao == icao },
    )
    override suspend fun all(): List<FlightRecord> = records.toList()
    override suspend fun page(limit: Int, offset: Int): List<FlightRecord> = records.drop(offset).take(limit)

    override suspend fun add(record: FlightRecord): Long {
        val id = nextId++
        records += record.copy(id = id)
        return id
    }

    override suspend fun delete(record: FlightRecord) {
        records.removeAll { it.id == record.id }
    }

    override suspend fun arrivalsForAircraft(aircraftId: Int): Set<String> =
        records.filter { it.aircraftId == aircraftId }.map { it.arrivalIcao }.toSet()

    override suspend fun clear() = records.clear()
}

private class FakeAirportRepository(private val world: Fixture) : AirportRepository {
    var displayQueries = 0
        private set

    /**
     * Backing for [nameIndexState], so a test can decide when — and whether —
     * ranked search becomes available. `Idle` to start with, which is what the
     * real repository reports until something asks it to build.
     */
    private val nameIndex = MutableStateFlow<NameIndexState>(NameIndexState.Idle)

    /** How many times [prepareNameIndex] has been asked for a build. */
    var prepareCalls = 0
        private set

    override val nameIndexState: StateFlow<NameIndexState> = nameIndex

    /** Moves the name index to [state], as a real background build would. */
    fun settleNameIndex(state: NameIndexState) {
        nameIndex.value = state
    }

    override suspend fun findByIcao(icao: String): Airport? = world.airports.firstOrNull { it.icao == icao }
    override suspend fun findById(id: Int): Airport? = world.airports.firstOrNull { it.id == id }

    override suspend fun airportsByIds(ids: List<Int>): List<Airport> {
        val byId = airportsByIdMap(ids)
        return ids.mapNotNull(byId::get)
    }

    var displayQueryDelayMillis: Long = 0L

    override suspend fun airportsByIdMap(ids: List<Int>): Map<Int, Airport> {
        displayQueries++
        if (displayQueryDelayMillis > 0L) kotlinx.coroutines.delay(displayQueryDelayMillis)
        return world.airports.filter { it.id in ids }.associateBy { it.id }
    }

    override suspend fun airportsByIcao(icaos: List<String>): List<Airport> =
        icaos.mapNotNull { code -> world.airports.firstOrNull { it.icao == code } }

    override suspend fun airportsForSlots(index: AirportIndex, slots: IntArray): List<Airport> =
        airportsByIds(slots.map { index.idOf(it) })

    override suspend fun runwaysFor(airportId: Int): List<Runway> = emptyList()
    override fun prepareNameIndex(index: AirportIndex) {
        prepareCalls++
    }
    override fun nameIndexOrNull(): AirportNameIndex? = null
}

/** Backed by a plain [MutableStateFlow] rather than a real DataStore, which needs a `Context`. */
private class FakeSettingsRepository(initial: AppSettings? = AppSettings()) : SettingsRepository {
    private val state = MutableStateFlow(initial)

    override val settings: StateFlow<AppSettings?> = state

    fun update(transform: (AppSettings) -> AppSettings) {
        state.value = transform(state.value ?: AppSettings())
    }

    override fun setThemeChoice(choice: ThemeChoice) = update { it.copy(themeChoice = choice) }
    override fun setDynamicColour(enabled: Boolean) = update { it.copy(dynamicColour = enabled) }
    override fun setUnitSystem(system: UnitSystem) = update { it.copy(unitSystem = system) }
    override fun setIcaoOnly(enabled: Boolean) = update { it.copy(icaoOnly = enabled) }
    override fun setRequireHardSurface(enabled: Boolean) = update { it.copy(requireHardSurface = enabled) }
    override fun setScheduledServiceOnly(enabled: Boolean) = update { it.copy(scheduledServiceOnly = enabled) }
    override fun setMinDistanceNm(distanceNm: Int) = update { it.copy(minDistanceNm = distanceNm.coerceAtLeast(0)) }
    override fun setWeatherProvider(provider: WeatherProvider) = update { it.copy(weatherProvider = provider) }
    override fun setAvwxApiKey(key: String?) = update { it.copy(avwxApiKey = key) }
    override fun setGlobeBackend(backend: com.github.daanbouwman.flightplanner.feature.globe.GlobeBackend) =
        update { it.copy(globeBackend = backend) }
}

/**
 * Resolves every station it is asked about as VFR, after failing the first
 * [failuresBeforeSuccess] calls the way a dropped connection would. Nothing in
 * this file asks about a station unless it is testing the retry, so the default
 * of never failing leaves every other test as it was.
 */
private class FakeWeatherRepository(private val failuresBeforeSuccess: Int = 0) : WeatherRepository {
    val requests = mutableListOf<List<String>>()

    override suspend fun fetch(stations: List<String>): Map<String, Metar> {
        requests += stations
        if (requests.size <= failuresBeforeSuccess) throw IOException("offline")
        return stations.associateWith { Metar(station = it, raw = "$it RAW", flightRules = FlightRules.VFR) }
    }
}

/** PlanViewModel's own debounce and back-off, restated so a test reads as a timeline. */
private const val VISIBLE_DEBOUNCE_MILLIS = 300L
private const val RETRY_DELAY_MILLIS = 30_000L

class PlanViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    /**
     * Runs a test with the exposed flows actually collected.
     *
     * `uiState` and the two search flows are `WhileSubscribed`, so with no
     * collector they never leave their initial value and every assertion against
     * `.value` reads a state the ViewModel is not in — a test harness that lies
     * in the direction of "nothing happened". Collecting from
     * [TestScope.backgroundScope] keeps them hot for the test and cancels them
     * with it, so nothing outlives the scheduler it was dispatched on.
     */
    private fun planTest(
        fleet: List<AircraftSpec> = listOf(spec(1, "B738", 3000), spec(2, "A320", 2800, flown = true)),
        logbook: FakeLogbookRepository = FakeLogbookRepository(),
        airports: FakeAirportRepository = FakeAirportRepository(fixture),
        index: AirportIndex? = fixture.index,
        fleetRepository: FakeFleetRepository = FakeFleetRepository(fleet),
        settingsRepository: FakeSettingsRepository = FakeSettingsRepository(),
        weatherRepository: FakeWeatherRepository = FakeWeatherRepository(),
        body: suspend TestScope.(PlanViewModel) -> Unit,
    ) = runTest(dispatcher) {
        val model = PlanViewModel(
            indexProvider = TestIndexProvider(index),
            fleetRepository = fleetRepository,
            logbookRepository = logbook,
            airportRepository = airports,
            worldOutlineLoader = { WorldOutline.Empty },
            settingsRepository = settingsRepository,
            weatherRepository = weatherRepository,
            userTransactionRunner = UserTransactionRunner.Passthrough,
            defaultDispatcher = dispatcher,
        )
        backgroundScope.launch(dispatcher) { model.uiState.collect {} }
        backgroundScope.launch(dispatcher) { model.airportResults.collect {} }
        backgroundScope.launch(dispatcher) { model.aircraftResults.collect {} }
        backgroundScope.launch(dispatcher) { model.searchScope.collect {} }
        advanceUntilIdle()
        body(model)
    }

    @Test
    fun `generates a first batch on open without being asked`() = planTest { model ->
        // The Plan screen is the launch destination and its purpose is a list of
        // routes; opening to an empty one asks the user to press a button for the
        // thing they opened the app for. planTest already advanced the scheduler.
        val state = model.uiState.value
        state.status shouldBe PlanStatus.Ready
        state.routes.isNotEmpty() shouldBe true
    }

    @Test
    fun `generate replaces the batch on screen`() = planTest { model ->
        val first = model.uiState.value.routes

        model.generate()
        advanceUntilIdle()

        val second = model.uiState.value
        second.status shouldBe PlanStatus.Ready
        second.routes.isNotEmpty() shouldBe true
        // A new batch, not an appended one — generate is replace, load-more appends.
        second.routes.size shouldBe first.size
        (second.routes.first().id != first.first().id) shouldBe true
    }

    @Test
    fun `changing the mode regenerates and honours the filter`() = planTest { model ->
        model.generate()
        advanceUntilIdle()
        val first = model.uiState.value.routes

        model.setMode(PlanMode.NotFlown)
        advanceUntilIdle()

        val second = model.uiState.value
        second.status shouldBe PlanStatus.Ready
        // A fresh batch, not the previous one carried across the mode change.
        (second.routes.first().id != first.first().id) shouldBe true
        // Not-flown may only draw from airframes that have never been flown.
        second.routes.all { !it.aircraft.flown } shouldBe true
    }

    @Test
    fun `enabling ICAO-only in settings regenerates the list live and excludes local-code airports`() {
        val settingsRepository = FakeSettingsRepository()
        planTest(
            index = icaoMixedFixture.index,
            airports = FakeAirportRepository(icaoMixedFixture),
            settingsRepository = settingsRepository,
        ) { model ->
            // Sanity check first: across a few unfiltered batches, the local-code
            // airfield (id 6, EH99, no ICAO code) does turn up — otherwise the
            // exclusion asserted below would pass vacuously, having proven nothing.
            val seenBeforeFilter = buildSet {
                repeat(3) {
                    model.generate()
                    advanceUntilIdle()
                    model.uiState.value.routes.forEach { add(it.departure.id); add(it.destination.id) }
                }
            }
            (6 in seenBeforeFilter) shouldBe true

            val beforeToggle = model.uiState.value.routes

            // No explicit generate()/setMode() call — the point is that toggling
            // the *setting* alone, through the reactive combine(selection, icaoOnly)
            // path in PlanViewModel's init, is enough to regenerate the list.
            settingsRepository.setIcaoOnly(true)
            advanceUntilIdle()

            val afterToggle = model.uiState.value
            afterToggle.status shouldBe PlanStatus.Ready
            (afterToggle.routes.first().id != beforeToggle.first().id) shouldBe true
            afterToggle.routes.none { it.departure.id == 6 || it.destination.id == 6 } shouldBe true
            afterToggle.routes.all { it.departure.hasIcaoCode && it.destination.hasIcaoCode } shouldBe true
        }
    }

    @Test
    fun `enabling hard-surface-only in settings regenerates live and excludes soft-surface strips`() {
        val settingsRepository = FakeSettingsRepository()
        planTest(
            index = surfaceMixedFixture.index,
            airports = FakeAirportRepository(surfaceMixedFixture),
            settingsRepository = settingsRepository,
        ) { model ->
            val seenBefore = buildSet {
                repeat(3) {
                    model.generate()
                    advanceUntilIdle()
                    model.uiState.value.routes.forEach { add(it.departure.id); add(it.destination.id) }
                }
            }
            (7 in seenBefore) shouldBe true

            val beforeToggle = model.uiState.value.routes
            settingsRepository.setRequireHardSurface(true)
            advanceUntilIdle()

            val afterToggle = model.uiState.value
            afterToggle.status shouldBe PlanStatus.Ready
            (afterToggle.routes.first().id != beforeToggle.first().id) shouldBe true
            afterToggle.routes.none { it.departure.id == 7 || it.destination.id == 7 } shouldBe true
            afterToggle.routes.all { it.departure.hasHardSurface && it.destination.hasHardSurface } shouldBe true
        }
    }

    @Test
    fun `enabling scheduled-service-only in settings regenerates live and excludes non-scheduled airports`() {
        val settingsRepository = FakeSettingsRepository()
        planTest(
            index = scheduledMixedFixture.index,
            airports = FakeAirportRepository(scheduledMixedFixture),
            settingsRepository = settingsRepository,
        ) { model ->
            val seenBefore = buildSet {
                repeat(3) {
                    model.generate()
                    advanceUntilIdle()
                    model.uiState.value.routes.forEach { add(it.departure.id); add(it.destination.id) }
                }
            }
            (8 in seenBefore) shouldBe true

            val beforeToggle = model.uiState.value.routes
            settingsRepository.setScheduledServiceOnly(true)
            advanceUntilIdle()

            val afterToggle = model.uiState.value
            afterToggle.status shouldBe PlanStatus.Ready
            (afterToggle.routes.first().id != beforeToggle.first().id) shouldBe true
            afterToggle.routes.none { it.departure.id == 8 || it.destination.id == 8 } shouldBe true
        }
    }

    @Test
    fun `setting a minimum leg distance in settings regenerates live and honours the floor`() {
        val settingsRepository = FakeSettingsRepository()
        planTest(settingsRepository = settingsRepository) { model ->
            val seenShortBefore = model.uiState.value.routes.any { it.distanceNm < 250 }
            seenShortBefore shouldBe true

            val beforeToggle = model.uiState.value.routes
            settingsRepository.setMinDistanceNm(250)
            advanceUntilIdle()

            val afterToggle = model.uiState.value
            afterToggle.status shouldBe PlanStatus.Ready
            (afterToggle.routes.first().id != beforeToggle.first().id) shouldBe true
            afterToggle.routes.isNotEmpty() shouldBe true
            afterToggle.routes.all { it.distanceNm >= 250 } shouldBe true
        }
    }

    @Test
    fun `load more appends beneath the existing rows`() = planTest { model ->
        model.generate()
        advanceUntilIdle()
        val firstBatch = model.uiState.value.routes
        val firstId = firstBatch.first().id

        model.loadMore()
        advanceUntilIdle()

        val grown = model.uiState.value
        grown.status shouldBe PlanStatus.Ready
        (grown.routes.size > firstBatch.size) shouldBe true
        // The original rows stay put. An append that reorders is a list that
        // jumps under a thumb mid-scroll.
        grown.routes.first().id shouldBe firstId
    }

    /**
     * The screen resets its scroll on this and on nothing else, so it has to
     * tick for every way a list is replaced and for no way a list is merely
     * changed — an append must not send the user back to the top of a list
     * they were half way down.
     */
    @Test
    fun `the list generation ticks when the list is replaced and not when it grows`() = planTest { model ->
        val opened = model.uiState.value.listGeneration

        model.loadMore()
        advanceUntilIdle()
        model.uiState.value.listGeneration shouldBe opened

        model.replace(model.uiState.value.routes[1])
        advanceUntilIdle()
        model.uiState.value.listGeneration shouldBe opened

        // A mode change replaces the list without touching the refresh count.
        model.setMode(PlanMode.NotFlown)
        advanceUntilIdle()
        val afterMode = model.uiState.value.listGeneration
        (afterMode > opened) shouldBe true

        model.generate()
        advanceUntilIdle()
        (model.uiState.value.listGeneration > afterMode) shouldBe true
    }

    @Test
    fun `load more is dropped while a batch is already in flight`() = planTest { model ->
        model.generate()
        advanceUntilIdle()
        val before = model.uiState.value.routes.size

        // Three requests without letting the scheduler run in between. Only the
        // first is accepted; without the guard, scrolling near the end grows the
        // list without bound.
        model.loadMore()
        model.loadMore()
        model.loadMore()
        advanceUntilIdle()

        model.uiState.value.routes.size shouldBe before * 2
    }

    /**
     * The entrance memory has to outlive the screen — that is why it is here —
     * and has to forget a list that was thrown away, so a fresh batch arrives
     * as one rather than appearing fully formed because an old id was kept.
     */
    @Test
    fun `an entered row stays entered until the list is replaced`() = planTest { model ->
        val row = model.uiState.value.routes.first()
        model.hasEntered(row.id) shouldBe false

        model.markEntered(row.id)
        model.hasEntered(row.id) shouldBe true

        // An append is the same list: what has entered stays entered.
        model.loadMore()
        advanceUntilIdle()
        model.hasEntered(row.id) shouldBe true

        // A swipe that is undone puts the same id back, and it must not rise
        // into place again — it never left, as far as the user is concerned.
        model.markFlown(row)
        advanceUntilIdle()
        model.undoMarkFlown()
        advanceUntilIdle()
        model.hasEntered(row.id) shouldBe true

        model.generate()
        advanceUntilIdle()
        model.hasEntered(row.id) shouldBe false
    }

    /**
     * The list's clock starts with its first entered row — the screen's first
     * frame of the list, not the batch being published — and restarts with a
     * new list. A row measures its entrance slot against it, which is how a row
     * scrolled to seconds later can tell it did not arrive with the list.
     */
    @Test
    fun `the list's age counts from its first entered row and restarts with a new list`() = planTest { model ->
        val (first, second) = model.uiState.value.routes
        model.listAgeMillis(nowNanos = 5_000_000_000L) shouldBe 0L

        model.markEntered(first.id, nowNanos = 1_000_000_000L)
        model.listAgeMillis(nowNanos = 1_250_000_000L) shouldBe 250L

        // A second row entering joins the same list; it does not restart the clock.
        model.markEntered(second.id, nowNanos = 1_300_000_000L)
        model.listAgeMillis(nowNanos = 1_400_000_000L) shouldBe 400L

        // An append is the same list, on the same clock.
        model.loadMore()
        advanceUntilIdle()
        model.listAgeMillis(nowNanos = 3_000_000_000L) shouldBe 2_000L

        // A new list is a new clock, and it does not start until a row of it enters.
        model.generate()
        advanceUntilIdle()
        model.listAgeMillis(nowNanos = 9_000_000_000L) shouldBe 0L
    }

    @Test
    fun `load more keeps growing past six batches, until a refresh`() = planTest { model ->
        val batch = model.uiState.value.routes.size

        // Well past the old 6-batch / 300-row cap, every append is honoured and
        // the status stays Ready.
        repeat(10) { append ->
            model.loadMore()
            advanceUntilIdle()
            val grown = model.uiState.value
            grown.status shouldBe PlanStatus.Ready
            grown.routes shouldHaveSize batch * (append + 2)
            grown.isEmptyResult shouldBe false
        }

        val allRoutes = model.uiState.value.routes
        allRoutes.map { it.id }.distinct().size shouldBe allRoutes.size

        // A refresh starts a new list from a single batch.
        model.generate()
        advanceUntilIdle()
        model.uiState.value.status shouldBe PlanStatus.Ready
        model.uiState.value.routes shouldHaveSize batch
    }

    @Test
    fun `this-aircraft mode with no airframe waits instead of generating nothing`() = planTest { model ->
        model.generate()
        advanceUntilIdle()

        model.setMode(PlanMode.SelectedAircraft)
        advanceUntilIdle()

        val state = model.uiState.value
        state.awaitingAircraftChoice shouldBe true
        state.routes.shouldHaveSize(0)
        // Idle, not Failed and not an empty Ready: the app has not tried and
        // failed, it is waiting for one more decision.
        state.status shouldBe PlanStatus.Idle
    }

    @Test
    fun `choosing an airframe switches mode and plans only for it`() = planTest { model ->
        model.generate()
        advanceUntilIdle()

        model.setAircraft(spec(1, "B738", 3000))
        advanceUntilIdle()

        val state = model.uiState.value
        state.mode shouldBe PlanMode.SelectedAircraft
        state.status shouldBe PlanStatus.Ready
        state.routes.all { it.aircraft.id == 1 } shouldBe true
    }

    @Test
    fun `marking flown writes to the logbook and to the fleet`() {
        val logbook = FakeLogbookRepository()
        val fleetRepository = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(logbook = logbook, fleetRepository = fleetRepository) { model ->
            model.generate()
            advanceUntilIdle()

            val row = model.uiState.value.routes.first()
            model.markFlown(row)
            advanceUntilIdle()

            // Both halves. Writing only the aircraft flag leaves a fleet that
            // disagrees with its own history.
            logbook.records.shouldHaveSize(1)
            logbook.records.single().departureIcao shouldBe row.departure.icao
            logbook.records.single().arrivalIcao shouldBe row.destination.icao
            logbook.records.single().distanceNm shouldBe row.distanceNm
            fleetRepository.byId(1)!!.flown shouldBe true
            model.uiState.value.routes.contains(row) shouldBe false
        }
    }

    @Test
    fun `undo restores the row, deletes the record and puts the old date back`() {
        val logbook = FakeLogbookRepository()
        // Already flown, on a date that must survive the round trip.
        val fleetRepository = FakeFleetRepository(listOf(spec(1, "B738", 3000, flown = true)))
        planTest(logbook = logbook, fleetRepository = fleetRepository) { model ->
            model.generate()
            advanceUntilIdle()

            val row = model.uiState.value.routes.first()
            val position = model.uiState.value.routes.indexOf(row)
            model.markFlown(row)
            advanceUntilIdle()

            model.undoMarkFlown()
            advanceUntilIdle()

            logbook.records.shouldHaveSize(0)
            val restored = fleetRepository.byId(1)!!
            restored.flown shouldBe true
            // The original date, not today's — an aircraft first flown in 2024
            // must not come back stamped with the date of the undo.
            restored.dateFlown shouldBe "2024-03-01"
            model.uiState.value.routes.indexOf(row) shouldBe position
        }
    }

    @Test
    fun `undo of a never-flown airframe clears the flag again`() {
        val fleetRepository = FakeFleetRepository(listOf(spec(1, "B738", 3000, flown = false)))
        planTest(fleetRepository = fleetRepository) { model ->
            model.generate()
            advanceUntilIdle()

            model.markFlown(model.uiState.value.routes.first())
            advanceUntilIdle()
            model.undoMarkFlown()
            advanceUntilIdle()

            val restored = fleetRepository.byId(1)!!
            restored.flown shouldBe false
            restored.dateFlown shouldBe null
        }
    }

    @Test
    fun `replace swaps one row in place and leaves its neighbours alone`() = planTest { model ->
        model.generate()
        advanceUntilIdle()

        val before = model.uiState.value.routes
        val target = before[2]
        model.replace(target)
        advanceUntilIdle()

        val after = model.uiState.value.routes
        after shouldHaveSize before.size
        after.contains(target) shouldBe false
        // Only the swiped card moves, so only the swiped card animates.
        after[1].id shouldBe before[1].id
        after[3].id shouldBe before[3].id
    }

    @Test
    fun `replace keeps the airframe and the departure and changes only the destination`() = planTest { model ->
        model.generate()
        advanceUntilIdle()

        val before = model.uiState.value.routes
        // Every row, not one: the point is that replace narrows the request to
        // the row it was handed, and a batch generated under "Any" has many
        // departures and many airframes in it, so one sample proves little.
        before.forEachIndexed { position, target ->
            model.replace(target)
            advanceUntilIdle()

            val replacement = model.uiState.value.routes[position]
            replacement.aircraft.id shouldBe target.aircraft.id
            replacement.departure.icao shouldBe target.departure.icao
            replacement.destination.icao shouldNotBe target.destination.icao
        }
    }

    @Test
    fun `an empty fleet is a failure, not an empty list`() {
        planTest(fleet = emptyList(), fleetRepository = FakeFleetRepository(emptyList())) { model ->
            model.generate()
            advanceUntilIdle()

            model.uiState.value.status shouldBe PlanStatus.Failed(PlanFailure.FleetEmpty)
        }
    }

    @Test
    fun `an unavailable index is reported rather than swallowed`() {
        planTest(index = null) { model ->
            model.generate()
            advanceUntilIdle()

            model.uiState.value.status shouldBe PlanStatus.Failed(PlanFailure.IndexUnavailable)
        }
    }

    @Test
    fun `airport display rows are fetched in one query per batch`() {
        val airports = FakeAirportRepository(fixture)
        planTest(airports = airports) { model ->
            // The picker's blank-query suggestions have already run one query by
            // now, so measure the delta rather than the total.
            val before = airports.displayQueries
            model.generate()
            advanceUntilIdle()

            // Fifty routes touch a hundred airport ends. Fetching per row would be
            // a hundred round trips for one screen; the batch is one call.
            (airports.displayQueries - before) shouldBe 1
            model.uiState.value.routes.isNotEmpty() shouldBe true
        }
    }

    @Test
    fun `every row carries a drawable arc and a real flight time`() = planTest { model ->
        model.generate()
        advanceUntilIdle()

        model.uiState.value.routes.forEach { row ->
            (row.arc.size >= 4) shouldBe true
            row.arc.lats.none { it.isNaN() } shouldBe true
            row.arc.lons.none { it.isNaN() } shouldBe true
            // 450 kt cruise over hundreds of miles: never zero for a real leg.
            (row.flightTime.hours > 0 || row.flightTime.minutes > 0) shouldBe true
        }
    }

    @Test
    fun `a failed weather fetch is asked again after the back-off, without the visible set changing`() {
        val weather = FakeWeatherRepository(failuresBeforeSuccess = 1)
        planTest(weatherRepository = weather) { model ->
            model.setVisibleIcaos(setOf("EHAM", "EGLL"))
            advanceTimeBy(VISIBLE_DEBOUNCE_MILLIS + 1)
            runCurrent()

            // The first ask failed. Before the retry existed this was the end of
            // it: the stations were unmarked, and nothing asked again until the
            // user scrolled and the visible set changed.
            weather.requests shouldHaveSize 1
            model.uiState.value.weatherByStation.shouldBeEmpty()

            // Just short of the back-off: nothing yet.
            advanceTimeBy(RETRY_DELAY_MILLIS - 10)
            runCurrent()
            weather.requests shouldHaveSize 1

            advanceTimeBy(20)
            runCurrent()

            weather.requests shouldHaveSize 2
            weather.requests[1].toSet() shouldBe setOf("EHAM", "EGLL")
            model.uiState.value.weatherByStation.keys shouldBe setOf("EHAM", "EGLL")
        }
    }

    @Test
    fun `a retry that fails schedules the next one, and a success ends the chain`() {
        val weather = FakeWeatherRepository(failuresBeforeSuccess = 2)
        planTest(weatherRepository = weather) { model ->
            model.setVisibleIcaos(setOf("EHAM"))
            advanceTimeBy(VISIBLE_DEBOUNCE_MILLIS + 1)
            runCurrent()
            weather.requests shouldHaveSize 1

            advanceTimeBy(RETRY_DELAY_MILLIS + 1)
            runCurrent()
            weather.requests shouldHaveSize 2
            model.uiState.value.weatherByStation.shouldBeEmpty()

            advanceTimeBy(RETRY_DELAY_MILLIS + 1)
            runCurrent()
            weather.requests shouldHaveSize 3
            model.uiState.value.weatherByStation.keys shouldBe setOf("EHAM")

            // Resolved, so nothing is pending: another back-off produces no request.
            advanceTimeBy(RETRY_DELAY_MILLIS + 1)
            runCurrent()
            weather.requests shouldHaveSize 3
        }
    }

    @Test
    fun `aircraft search distinguishes variants that share a type code`() {
        // Two airframes with the same ICAO *type* code. Recovering a ranked result
        // by that code cannot tell them apart, which silently drops one of them.
        val fleet = listOf(
            spec(1, "B738", 3000).copy(variant = "737-800"),
            spec(2, "B738", 3200).copy(variant = "737-800BCF"),
        )
        planTest(fleet = fleet, fleetRepository = FakeFleetRepository(fleet)) { model ->
            model.setAircraftQuery("B738")
            advanceUntilIdle()

            model.aircraftResults.value.map { it.id } shouldBe listOf(1, 2)
        }
    }

    @Test
    fun `the departure picker suggests the largest airports before anything is typed`() = planTest { model ->
        // The index is sorted ascending by runway length, so the useful default is
        // the tail read backwards, not the head.
        model.airportResults.value.first().icao shouldBe "LFPG"
    }

    @Test
    fun `the departure picker matches codes without a name index`() = planTest { model ->
        model.setAirportQuery("EG")
        advanceUntilIdle()
        model.airportResults.value.map { it.icao } shouldBe listOf("EGLL")

        // No name index is built in this fixture, so a name-only query finds
        // nothing rather than falling over.
        model.setAirportQuery("London")
        advanceUntilIdle()
        model.airportResults.value.shouldHaveSize(0)
    }

    @Test
    fun `search scope follows the name index, and retry asks for a rebuild`() {
        val airports = FakeAirportRepository(fixture)
        return planTest(airports = airports) { model ->
            // `init` asks for the build once, off the startup path. Until it
            // lands, a keystroke matches ICAO codes and nothing else.
            airports.prepareCalls shouldBe 1
            model.searchScope.value shouldBe SearchScope.NamesLoading

            airports.settleNameIndex(NameIndexState.Building)
            advanceUntilIdle()
            // Idle and Building are the same thing from the picker's side: names
            // do not rank yet, and something is already fixing that.
            model.searchScope.value shouldBe SearchScope.NamesLoading

            airports.settleNameIndex(NameIndexState.Failed(IllegalStateException("no rows")))
            advanceUntilIdle()
            // Distinct from loading, because it does not resolve on its own —
            // which is the whole reason the picker offers a Retry for this state
            // and not for the one above.
            model.searchScope.value shouldBe SearchScope.NamesUnavailable

            model.retryNameSearch()
            advanceUntilIdle()
            airports.prepareCalls shouldBe 2
        }
    }

    /*
     * `SearchScope.Full` is deliberately not asserted here. Reaching it needs a
     * `NameIndexState.Ready`, which carries an `AirportNameIndex` whose
     * constructor and builder are both `internal` to `:core:database` — as is
     * the repository that builds one — so this module cannot make one, and
     * widening that API for a test would be a worse trade than the gap. The
     * `when` behind the mapping is exhaustive over a sealed interface, so a
     * state cannot be silently dropped from it.
     *
     * The same gap covers the other half of that transition: `airportSearches`
     * re-emits the current query when the index turns Ready, so the list stops
     * being ICAO-only at the same moment the notice above it goes away. That
     * edge is unreachable from here for the reason above, and unobservable even
     * if it were — `FakeAirportRepository.nameIndexOrNull()` returns null, so a
     * re-ranked search would return exactly what the first one did. Covering it
     * needs an instrumented test in `:core:database` against a real Room build.
     */

    @Test
    fun `markFlownRoute logs and undoes a leg not in the current batch using trusted app data`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        val customAirports = FakeAirportRepository(
            Fixture(
                fixture.airports + airport(9, "KJFK", "New York", 40.64, -73.78, 14511),
            ),
        )
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            airports = customAirports,
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            model.generate()
            advanceUntilIdle()
            val batchSizeBefore = model.uiState.value.routes.size

            val events = mutableListOf<PlanEvent>()
            val collector = launch { model.events.collect { events += it } }

            val ok = model.markFlownRoute(
                departureIcao = "KJFK",
                destinationIcao = "EGLL",
                aircraftId = 1,
            )
            advanceUntilIdle()

            val expectedDistanceNm = GreatCircle.distanceNm(40.64, -73.78, 51.47, -0.45)
            ok shouldBe true
            logbook.records shouldHaveSize 1
            logbook.records.single().departureIcao shouldBe "KJFK"
            logbook.records.single().arrivalIcao shouldBe "EGLL"
            logbook.records.single().distanceNm shouldBe expectedDistanceNm
            fleet.byId(1)!!.flown shouldBe true
            val loggedRecordId = logbook.records.single().id
            events.last() shouldBe PlanEvent.FlightLogged("KJFK", "EGLL", loggedRecordId)
            model.uiState.value.routes shouldHaveSize batchSizeBefore

            model.undoMarkFlown(loggedRecordId)
            advanceUntilIdle()

            logbook.records shouldHaveSize 0
            fleet.byId(1)!!.flown shouldBe false
            model.uiState.value.routes shouldHaveSize batchSizeBefore
            collector.cancel()
        }
    }

    @Test
    fun `undoMarkFlown ignores stale recordId after a newer flight has been logged`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            val first = model.uiState.value.routes[0]
            val second = model.uiState.value.routes[1]
            model.markFlown(first)
            advanceUntilIdle()
            val firstRecordId = logbook.records.single().id

            model.markFlown(second)
            advanceUntilIdle()
            logbook.records shouldHaveSize 2

            // Tapping Undo on the first flight's snackbar must not reverse the second flight.
            model.undoMarkFlown(firstRecordId)
            advanceUntilIdle()
            logbook.records shouldHaveSize 2
            fleet.byId(1)!!.flown shouldBe true
            (second in model.uiState.value.routes) shouldBe false
        }
    }

    @Test
    fun `markFlownRoute rejects unknown airports, same-airport legs, or unknown aircraft without writing`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            val okUnknownAirport = model.markFlownRoute("ZZZZ", "EGLL", aircraftId = 1)
            val okSameAirport = model.markFlownRoute("EHAM", "EHAM", aircraftId = 1)
            val okUnknownAircraft = model.markFlownRoute("EHAM", "EGLL", aircraftId = 999)
            advanceUntilIdle()

            okUnknownAirport shouldBe false
            okSameAirport shouldBe false
            okUnknownAircraft shouldBe false
            logbook.records shouldHaveSize 0
            fleet.byId(1)!!.flown shouldBe false
        }
    }

    @Test
    fun `undoMarkFlown does not restore card when the database reversal fails`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            val row = model.uiState.value.routes.first()
            model.markFlown(row)
            advanceUntilIdle()
            (row in model.uiState.value.routes) shouldBe false

            fleet.setFlownFailure = RuntimeException("transient failure")
            model.undoMarkFlown()
            advanceUntilIdle()
            (row in model.uiState.value.routes) shouldBe false

            // Undo slot stayed intact so retry succeeds and restores the card.
            fleet.setFlownFailure = null
            model.undoMarkFlown()
            advanceUntilIdle()
            (row in model.uiState.value.routes) shouldBe true
            logbook.records shouldHaveSize 0
            fleet.byId(1)!!.flown shouldBe false
        }
    }

    @Test
    fun `Not Flown appends exclude an aircraft logged as flown after the batch was prepared`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            model.setMode(PlanMode.NotFlown)
            advanceUntilIdle()
            val row = model.uiState.value.routes.first()
            model.markFlown(row)
            advanceUntilIdle()
            val countAfterMark = model.uiState.value.routes.size

            // The sole aircraft is now flown, so appending in Not Flown mode must not add it again.
            model.loadMore()
            advanceUntilIdle()
            model.uiState.value.routes shouldHaveSize countAfterMark
        }
    }

    @Test
    fun `markFlownRoute rolls back logbook insert when setFlown fails so retry does not duplicate`() {
        val logbook = FakeLogbookRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000))).apply {
            setFlownFailure = RuntimeException("disk full")
        }
        val customAirports = FakeAirportRepository(
            Fixture(
                fixture.airports + airport(9, "KJFK", "New York", 40.64, -73.78, 14511),
            ),
        )
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            airports = customAirports,
            fleetRepository = fleet,
            logbook = logbook,
        ) { model ->
            val firstAttempt = model.markFlownRoute("KJFK", "EGLL", aircraftId = 1)
            advanceUntilIdle()

            firstAttempt shouldBe false
            logbook.records shouldHaveSize 0
            fleet.byId(1)!!.flown shouldBe false

            fleet.setFlownFailure = null
            val retryAttempt = model.markFlownRoute("KJFK", "EGLL", aircraftId = 1)
            advanceUntilIdle()

            retryAttempt shouldBe true
            logbook.records shouldHaveSize 1
            fleet.byId(1)!!.flown shouldBe true
        }
    }

    @Test
    fun `undoMarkFlown reverses DB writes without splicing row back after routing filter replaces batch`() {
        val logbook = FakeLogbookRepository()
        val settings = FakeSettingsRepository()
        val fleet = FakeFleetRepository(listOf(spec(1, "B738", 3000)))
        planTest(
            fleet = listOf(spec(1, "B738", 3000)),
            fleetRepository = fleet,
            logbook = logbook,
            settingsRepository = settings,
        ) { model ->
            val originalRow = model.uiState.value.routes.first()
            model.markFlown(originalRow)
            advanceUntilIdle()
            logbook.records shouldHaveSize 1

            // Change a routing filter so `listGeneration` ticks while `selection.generation` does not.
            settings.setMinDistanceNm(300)
            advanceUntilIdle()
            val filteredRows = model.uiState.value.routes

            model.undoMarkFlown()
            advanceUntilIdle()

            logbook.records shouldHaveSize 0
            fleet.byId(1)!!.flown shouldBe false
            model.uiState.value.routes shouldBe filteredRows
        }
    }

    @Test
    fun `planNextLeg atomically locks departure and switches to selected aircraft`() = planTest { model ->
        val nextDeparture = fixture.airports.first { it.icao == "EGLL" }
        val chosenAircraft = spec(1, "B738", 3000)

        model.planNextLeg(nextDeparture, chosenAircraft)
        advanceUntilIdle()

        val state = model.uiState.value
        state.lockedDeparture shouldBe nextDeparture
        state.selectedAircraft shouldBe chosenAircraft
        state.mode shouldBe PlanMode.SelectedAircraft
        state.routes.isNotEmpty() shouldBe true
        state.routes.all { it.departure.icao == "EGLL" && it.aircraft.id == 1 } shouldBe true
    }

    @Test
    fun `a fast append updates routes atomically without flipping status to Appending`() = planTest { model ->
        val before = model.uiState.value.routes.size
        val observed = mutableListOf<PlanUiState>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            model.uiState.collect { observed += it }
        }
        observed.clear()

        model.loadMore()
        advanceUntilIdle()
        collector.cancel()

        observed shouldHaveSize 1
        observed.single().status shouldBe PlanStatus.Ready
        observed.single().routes shouldHaveSize before * 2
    }

    @Test
    fun `a slow append exposes Appending past the delay and settles to Ready atomically with the new rows`() {
        val airports = FakeAirportRepository(fixture)
        planTest(airports = airports) { model ->
            val before = model.uiState.value.routes.size
            airports.displayQueryDelayMillis = PlanViewModel.APPEND_INDICATOR_DELAY_MILLIS * 2

            val observed = mutableListOf<PlanUiState>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                model.uiState.collect { observed += it }
            }
            observed.clear()

            model.loadMore()
            advanceTimeBy(PlanViewModel.APPEND_INDICATOR_DELAY_MILLIS + 10L)
            runCurrent()

            model.uiState.value.status shouldBe PlanStatus.Appending
            model.uiState.value.routes shouldHaveSize before

            advanceUntilIdle()
            collector.cancel()

            // Exactly two emissions: Appending while waiting, then Ready + grown rows atomically.
            observed shouldHaveSize 2
            observed[0].status shouldBe PlanStatus.Appending
            observed[0].routes shouldHaveSize before
            observed[1].status shouldBe PlanStatus.Ready
            observed[1].routes shouldHaveSize before * 2
        }
    }

    @Test
    fun `onVisibleRangeChanged fetches debounced weather for the visible route window`() {
        val weather = FakeWeatherRepository()
        planTest(weatherRepository = weather) { model ->
            val routes = model.uiState.value.routes
            val expectedIcaos = setOf(
                routes[0].departure.icao,
                routes[0].destination.icao,
                routes[1].departure.icao,
                routes[1].destination.icao,
            )

            model.onVisibleRangeChanged(firstRouteIndex = 0, lastRouteIndex = 1)
            advanceTimeBy(VISIBLE_DEBOUNCE_MILLIS - 1L)
            runCurrent()
            weather.requests shouldHaveSize 0

            advanceTimeBy(2L)
            advanceUntilIdle()

            weather.requests shouldHaveSize 1
            weather.requests.single().toSet() shouldBe expectedIcaos
            expectedIcaos.all { it in model.uiState.value.weatherByStation } shouldBe true
        }
    }

    @Test
    fun `replacing a visible row resolves weather for its new destination without a range change`() {
        val weather = FakeWeatherRepository()
        planTest(weatherRepository = weather) { model ->
            val original = model.uiState.value.routes.first()
            model.onVisibleRangeChanged(firstRouteIndex = 0, lastRouteIndex = 0)
            advanceTimeBy(VISIBLE_DEBOUNCE_MILLIS + 1L)
            advanceUntilIdle()

            weather.requests shouldHaveSize 1

            model.replace(original)
            advanceTimeBy(VISIBLE_DEBOUNCE_MILLIS + 1L)
            advanceUntilIdle()

            val replaced = model.uiState.value.routes.first()
            replaced.destination.icao shouldNotBe original.destination.icao
            (replaced.destination.icao in model.uiState.value.weatherByStation) shouldBe true
        }
    }
}
