package com.github.daanbouwman.flightplanner.core.database.user

import android.app.Application
import androidx.room.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Executes the real Room SQL in [FlightLogDao] and [RoomUserTransactionRunner]
 * against an in-memory [UserDatabase] — proving the `UNION ALL` visit-count
 * queries and transaction rollback directly, rather than through a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlightLogDaoTest {

    private lateinit var db: UserDatabase
    private lateinit var flightLogDao: FlightLogDao
    private lateinit var aircraftDao: AircraftDao
    private lateinit var transactions: RoomUserTransactionRunner

    @Before
    fun setUp() {
        val context: Application = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, UserDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .build()
        flightLogDao = db.flightLogDao()
        aircraftDao = db.aircraftDao()
        transactions = RoomUserTransactionRunner(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun emptyLogbookProducesNoVisitedAirportsAndZeroCount() = runTest {
        flightLogDao.observeVisitedAirportCounts().first().shouldBe(emptyList())
        flightLogDao.observeVisitCount("EHAM").first() shouldBe 0
    }

    @Test
    fun repeatedEndpointsAndSameAirportFlightPreserveUnionAllCounts() = runTest {
        val id1 = flightLogDao.insert(leg(departure = "EHAM", arrival = "EGLL"))
        flightLogDao.insert(leg(departure = "EGLL", arrival = "EHAM"))
        // Local training flight departing and arriving at the same field counts both ends.
        flightLogDao.insert(leg(departure = "EHAM", arrival = "EHAM"))

        val counts = flightLogDao.observeVisitedAirportCounts().first()
            .associate { it.icao to it.visits }
        counts shouldBe mapOf("EHAM" to 4, "EGLL" to 2)
        flightLogDao.observeVisitCount("EHAM").first() shouldBe 4
        flightLogDao.observeVisitCount("EGLL").first() shouldBe 2
        flightLogDao.observeVisitCount("LFPG").first() shouldBe 0

        // Deleting one leg decrements both endpoints and keeps the remaining tallies intact.
        flightLogDao.delete(leg(id = id1, departure = "EHAM", arrival = "EGLL"))
        val afterDelete = flightLogDao.observeVisitedAirportCounts().first()
            .associate { it.icao to it.visits }
        afterDelete shouldBe mapOf("EHAM" to 3, "EGLL" to 1)
        flightLogDao.observeVisitCount("EHAM").first() shouldBe 3
        flightLogDao.observeVisitCount("EGLL").first() shouldBe 1
    }

    @Test
    fun deletingLastFlightLeavesEmptyVisitMap() = runTest {
        val id = flightLogDao.insert(leg(departure = "KJFK", arrival = "KLAX"))
        flightLogDao.delete(leg(id = id, departure = "KJFK", arrival = "KLAX"))

        flightLogDao.observeVisitedAirportCounts().first()
            .associate { it.icao to it.visits }
            .shouldBeEmpty()
        flightLogDao.observeVisitCount("KJFK").first() shouldBe 0
    }

    @Test
    fun transactionRunnerRollsBackLogbookInsertWhenSecondWriteFails() = runTest {
        val aircraftId = aircraftDao.upsert(
            AircraftEntity(
                manufacturer = "Boeing",
                variant = "737-800",
                icaoCode = "B738",
                flown = false,
                rangeNm = 2_935,
                category = "Airliner",
                cruiseSpeedKt = 450,
                dateFlown = null,
                takeoffDistanceM = 2_000,
            ),
        ).toInt()

        shouldThrow<IllegalStateException> {
            transactions.inTransaction {
                flightLogDao.insert(leg(departure = "EHAM", arrival = "EGLL", aircraftId = aircraftId))
                aircraftDao.setFlown(aircraftId, flown = true, dateFlown = "2026-12-07")
                error("simulated failure after both writes")
            }
        }

        flightLogDao.all() shouldBe emptyList()
        aircraftDao.byId(aircraftId)!!.flown shouldBe false
    }

    private fun leg(
        id: Long = 0,
        departure: String,
        arrival: String,
        aircraftId: Int = 1,
    ) = FlightLogEntity(
        id = id,
        departureIcao = departure,
        arrivalIcao = arrival,
        aircraftId = aircraftId,
        date = "2026-12-07",
        distanceNm = 200,
    )
}
