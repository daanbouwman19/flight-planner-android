package com.github.daanbouwman.flightplanner.wear.weather

import android.util.Log
import com.github.daanbouwman.flightplanner.core.network.noaa.NoaaMetarClient
import com.github.daanbouwman.flightplanner.model.FlightRules
import com.github.daanbouwman.flightplanner.model.Metar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The outcome of one [WatchMetarCache.flightRulesFor] call.
 *
 * [resolvedStations] are the stations whose current state is known — a fresh
 * cache hit or a lookup NOAA answered — whether or not they reported a rule.
 * A station absent from it failed to resolve, so whatever the caller last
 * showed for it is still the best it has. [rules] holds only the known,
 * non-`UNKNOWN` rules, and its keys are always a subset of [resolvedStations].
 */
data class WatchMetarLookup(
    val resolvedStations: Set<String>,
    val rules: Map<String, FlightRules>,
) {
    companion object {
        val Empty = WatchMetarLookup(emptySet(), emptyMap())
    }
}

/**
 * Short-lived in-memory cache over [NoaaMetarClient] for settled watch cards.
 *
 * Avoids re-fetching METAR observations as the wearer flicks back and forth between
 * recently viewed routes within [TTL_MILLIS], while failing silently when offline.
 * A failed request is never cached: the next lookup for those stations retries.
 */
@Singleton
class WatchMetarCache internal constructor(
    private val fetchMetars: suspend (List<String>) -> List<Metar>?,
    private val nowMillis: () -> Long,
) {
    @Inject
    constructor(client: NoaaMetarClient) : this(
        fetchMetars = client::fetchMetarsOrNull,
        nowMillis = System::currentTimeMillis,
    )

    private data class CachedEntry(
        val rules: FlightRules,
        val fetchedAtMillis: Long,
    )

    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, CachedEntry>()

    suspend fun flightRulesFor(icaos: List<String>): WatchMetarLookup {
        val normalised = icaos.map { it.uppercase().trim() }.filter { it.isNotEmpty() }.distinct()
        if (normalised.isEmpty()) return WatchMetarLookup.Empty

        val now = nowMillis()
        val cached = mutableMapOf<String, FlightRules>()
        val resolved = mutableSetOf<String>()
        val missing = mutableListOf<String>()

        mutex.withLock {
            for (icao in normalised) {
                val entry = entries[icao]
                if (entry != null && now - entry.fetchedAtMillis < TTL_MILLIS) {
                    resolved += icao
                    if (entry.rules != FlightRules.UNKNOWN) {
                        cached[icao] = entry.rules
                    }
                } else {
                    missing += icao
                }
            }
        }

        if (missing.isEmpty()) return WatchMetarLookup(resolved, cached)

        val fetched = try {
            fetchMetars(missing)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.d(TAG, "Watch METAR lookup failed for $missing", failure)
            null
        }
        if (fetched == null) {
            Log.d(TAG, "Watch METAR lookup failed for $missing; not cached, will retry")
            return WatchMetarLookup(resolved, cached)
        }

        val completedAt = nowMillis()
        val byStation = fetched.associateBy { it.station.uppercase().trim() }
        mutex.withLock {
            for (icao in missing) {
                val rules = byStation[icao]?.flightRules ?: FlightRules.UNKNOWN
                entries[icao] = CachedEntry(rules = rules, fetchedAtMillis = completedAt)
                resolved += icao
                if (rules != FlightRules.UNKNOWN) {
                    cached[icao] = rules
                }
            }
        }
        return WatchMetarLookup(resolved, cached)
    }

    private companion object {
        const val TAG = "WatchMetarCache"
        const val TTL_MILLIS = 15L * 60_000L
    }
}
