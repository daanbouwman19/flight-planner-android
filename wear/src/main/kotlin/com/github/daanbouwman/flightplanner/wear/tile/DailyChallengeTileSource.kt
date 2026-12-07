package com.github.daanbouwman.flightplanner.wear.tile

import android.util.Log
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.routing.AirportIndex
import com.github.daanbouwman.flightplanner.routing.RouteGenerator
import com.github.daanbouwman.flightplanner.routing.dailyChallenge
import com.github.daanbouwman.flightplanner.wear.data.WearAirportData
import com.github.daanbouwman.flightplanner.wear.route.WatchRouteCard
import com.github.daanbouwman.flightplanner.wear.route.toCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/** Resolved state for Today's Challenge on Wear. */
sealed interface DailyChallengeTileState {
    data class Ready(val card: WatchRouteCard, val date: LocalDate) : DailyChallengeTileState
    data object Unavailable : DailyChallengeTileState
}

/**
 * Resolves Today's Challenge using the shared deterministic seed from `:core:routing`.
 *
 * Uses [RouteGenerator.dailyChallenge] with its default `icaoOnly = false` filter so the
 * watch tile and phone home-screen widget produce the same leg for the same local date.
 */
@Singleton
class DailyChallengeTileSource internal constructor(
    private val loadIndex: suspend () -> AirportIndex,
    private val loadFleet: suspend () -> List<AircraftSpec>,
    private val nowProvider: () -> ZonedDateTime,
    private val generatorDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(data: WearAirportData) : this(
        loadIndex = data::index,
        loadFleet = data::fleet,
        nowProvider = { ZonedDateTime.now(ZoneId.systemDefault()) },
        generatorDispatcher = Dispatchers.Default,
    )

    suspend fun load(): DailyChallengeTileState {
        return try {
            val today = nowProvider().toLocalDate()
            val index = loadIndex()
            val fleet = loadFleet()
            if (fleet.isEmpty()) return DailyChallengeTileState.Unavailable
            withContext(generatorDispatcher) {
                val route = RouteGenerator(index, dispatcher = generatorDispatcher)
                    .dailyChallenge(fleet = fleet, date = today)
                    ?: return@withContext DailyChallengeTileState.Unavailable
                DailyChallengeTileState.Ready(card = route.toCard(index), date = today)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.w(TAG, "Failed to compute daily challenge", failure)
            DailyChallengeTileState.Unavailable
        }
    }

    /** Milliseconds from now until next local midnight, clamped to at least one minute. */
    fun freshnessIntervalMillis(): Long {
        val now = nowProvider()
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        return Duration.between(now, nextMidnight).toMillis().coerceAtLeast(MIN_FRESHNESS_MS)
    }

    private companion object {
        const val TAG = "DailyChallengeTile"
        const val MIN_FRESHNESS_MS = 60_000L
    }
}
