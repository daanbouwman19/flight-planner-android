package com.github.daanbouwman.flightplanner.core.database.repository

import com.github.daanbouwman.flightplanner.core.database.user.AirportVisitCount
import com.github.daanbouwman.flightplanner.core.database.user.FlightLogDao
import com.github.daanbouwman.flightplanner.core.database.user.FlightLogEntity
import com.github.daanbouwman.flightplanner.model.FlightRecord
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

/** In-memory [FlightLogDao] mirroring Room's SQL visit-count aggregations without SQLite setup. */
private class FakeFlightLogDao : FlightLogDao {
    private val rows = MutableStateFlow<List<FlightLogEntity>>(emptyList())
    private var nextId = 1L

    override fun observeAll(): Flow<List<FlightLogEntity>> = rows
    override suspend fun all(): List<FlightLogEntity> = rows.value
    override suspend fun page(limit: Int, offset: Int): List<FlightLogEntity> =
        rows.value.drop(offset).take(limit)

    override fun observeCount(): Flow<Int> = rows.map { it.size }

    override fun observeVisitedAirportCounts(): Flow<List<AirportVisitCount>> = rows.map { entries ->
        buildMap {
            for (row in entries) {
                put(row.departureIcao, (get(row.departureIcao) ?: 0) + 1)
                put(row.arrivalIcao, (get(row.arrivalIcao) ?: 0) + 1)
            }
        }.map { (icao, count) -> AirportVisitCount(icao = icao, visits = count) }
    }

    override fun observeVisitCount(icao: String): Flow<Int> = rows.map { entries ->
        entries.count { it.departureIcao == icao } + entries.count { it.arrivalIcao == icao }
    }

    override suspend fun arrivalsForAircraft(aircraftId: Int): List<String> =
        rows.value.filter { it.aircraftId == aircraftId }.map { it.arrivalIcao }.distinct()

    override suspend fun insert(row: FlightLogEntity): Long {
        val assigned = if (row.id == 0L) nextId++ else row.id
        rows.value = listOf(row.copy(id = assigned)) + rows.value
        return assigned
    }

    override suspend fun delete(row: FlightLogEntity) {
        rows.value = rows.value.filterNot { it.id == row.id }
    }

    override suspend fun deleteAll() {
        rows.value = emptyList()
    }
}

class LogbookRepositoryTest {

    @Test
    fun `empty logbook emits empty visited map and zero per-airport count`() = runTest {
        val repository = DefaultLogbookRepository(FakeFlightLogDao())

        repository.observeVisitedAirportCounts().first().shouldBeEmpty()
        repository.observeVisitCount("EHAM").first() shouldBe 0
    }

    @Test
    fun `counts both departure and arrival roles including round trips`() = runTest {
        val repository = DefaultLogbookRepository(FakeFlightLogDao())

        val id1 = repository.add(FlightRecord(0, "EHAM", "EGLL", aircraftId = 1, date = "2026-08-01", distanceNm = 200))
        repository.add(FlightRecord(0, "EGLL", "KJFK", aircraftId = 1, date = "2026-08-02", distanceNm = 3000))
        repository.add(FlightRecord(0, "KJFK", "EHAM", aircraftId = 2, date = "2026-08-03", distanceNm = 3163))
        repository.add(FlightRecord(0, "EHRD", "EHRD", aircraftId = 3, date = "2026-08-04", distanceNm = 15))

        repository.observeVisitedAirportCounts().first() shouldBe mapOf(
            "EHAM" to 2,
            "EGLL" to 2,
            "KJFK" to 2,
            "EHRD" to 2,
        )
        repository.observeVisitCount("EHAM").first() shouldBe 2
        repository.observeVisitCount("LOWI").first() shouldBe 0

        repository.delete(FlightRecord(id1, "EHAM", "EGLL", aircraftId = 1, date = "2026-08-01", distanceNm = 200))
        repository.observeVisitedAirportCounts().first() shouldBe mapOf(
            "EHAM" to 1,
            "EGLL" to 1,
            "KJFK" to 2,
            "EHRD" to 2,
        )
        repository.observeVisitCount("EHAM").first() shouldBe 1

        repository.clear()
        repository.observeVisitedAirportCounts().first().shouldBeEmpty()
    }
}
