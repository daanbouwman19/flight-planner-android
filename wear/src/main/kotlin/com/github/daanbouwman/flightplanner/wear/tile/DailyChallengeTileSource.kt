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
    /**
     * [freshnessIntervalMillis] is the time from the instant that decided [date]
     * to the next local midnight, so the tile expires exactly when its date does.
     */
    data class Ready(
        val card: WatchRouteCard,
        val date: LocalDate,
        val freshnessIntervalMillis: Long = DEFAULT_FRESHNESS_MS,
    ) : DailyChallengeTileState
    data object Unavailable : DailyChallengeTileState

    companion object {
        /** A day: the fallback for a [Ready] built without a clock, as tests do. */
        const val DEFAULT_FRESHNESS_MS: Long = 24L * 60L * 60L * 1_000L
    }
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

    /**
     * Loading the index and generating can take long enough to cross local
     * midnight. The date is re-checked after the work, and if it moved the leg
     * is regenerated once for the new date, so a tile is never published with
     * yesterday's challenge and a freshness interval that runs to tomorrow's
     * midnight. A second rollover inside one load is not possible in practice.
     */
    suspend fun load(): DailyChallengeTileState {
        return try {
            val index = loadIndex()
            val fleet = loadFleet()
            if (fleet.isEmpty()) return DailyChallengeTileState.Unavailable
            var publishedAt = nowProvider()
            var state = generate(index, fleet, publishedAt)
            val after = nowProvider()
            if (after.toLocalDate() != publishedAt.toLocalDate()) {
                publishedAt = after
                state = generate(index, fleet, publishedAt)
            }
            state
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.w(TAG, "Failed to compute daily challenge", failure)
            DailyChallengeTileState.Unavailable
        }
    }

    private suspend fun generate(
        index: AirportIndex,
        fleet: List<AircraftSpec>,
        at: ZonedDateTime,
    ): DailyChallengeTileState = withContext(generatorDispatcher) {
        val date = at.toLocalDate()
        val route = RouteGenerator(index, dispatcher = generatorDispatcher)
            .dailyChallenge(fleet = fleet, date = date)
            ?: return@withContext DailyChallengeTileState.Unavailable
        DailyChallengeTileState.Ready(
            card = route.toCard(index),
            date = date,
            freshnessIntervalMillis = freshnessIntervalMillis(at),
        )
    }

    /** Milliseconds from now until next local midnight, clamped to at least one minute. */
    fun freshnessIntervalMillis(): Long = freshnessIntervalMillis(nowProvider())

    private fun freshnessIntervalMillis(now: ZonedDateTime): Long {
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        return Duration.between(now, nextMidnight).toMillis().coerceAtLeast(MIN_FRESHNESS_MS)
    }

    private companion object {
        const val TAG = "DailyChallengeTile"
        const val MIN_FRESHNESS_MS = 60_000L
    }
}
