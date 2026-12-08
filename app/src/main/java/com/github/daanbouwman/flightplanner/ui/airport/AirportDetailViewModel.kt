package com.github.daanbouwman.flightplanner.ui.airport

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.github.daanbouwman.flightplanner.core.database.repository.AirportRepository
import com.github.daanbouwman.flightplanner.core.database.repository.LogbookRepository
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.model.Metar
import com.github.daanbouwman.flightplanner.model.Runway
import com.github.daanbouwman.flightplanner.navigation.Destination
import com.github.daanbouwman.flightplanner.ui.runCatchingCancellable
import com.github.daanbouwman.flightplanner.weather.WeatherRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One airport's worth of the full-screen detail: itself, its runways, visit count, and weather. */
data class AirportDetailUiState(
    val airport: Airport? = null,
    val runways: List<Runway> = emptyList(),
    /** Null means not yet resolved — not necessarily unavailable. */
    val metar: Metar? = null,
    val visitCount: Int = 0,
    val loading: Boolean = true,
)

/**
 * Holds the state of the Airport detail screen (E2).
 *
 * Reads the id from the navigation arguments, like
 * [com.github.daanbouwman.flightplanner.ui.fleet.FleetDetailViewModel]. Reads the
 * static airport/runway dataset once in [init], observes the user's visit count from
 * [LogbookRepository] concurrently, and finishes with the network-bound weather read.
 */
@HiltViewModel
class AirportDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val airportRepository: AirportRepository,
    private val logbookRepository: LogbookRepository,
    private val weatherRepository: WeatherRepository,
) : ViewModel() {

    private val route: Destination.AirportDetail = savedStateHandle.toRoute()

    private val _state = MutableStateFlow(AirportDetailUiState())
    val state: StateFlow<AirportDetailUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val airport = airportRepository.findById(route.airportId)
            val runways = airport?.let { airportRepository.runwaysFor(it.id) }.orEmpty()
            _state.value = AirportDetailUiState(airport = airport, runways = runways, loading = false)

            // Weather last, as on the route detail screen: the network-bound
            // step is published after the on-device queries, behind the
            // weather block's own reserved height.
            //
            // Guarded, like `PlanViewModel`'s batch fetch and `RouteDetailLoader`'s.
            // This is a bare `launch`, so anything `fetch` throws takes the process
            // down — and it is not only network: it reaches Room, and it builds a
            // URL, which throws `IllegalArgumentException` rather than `IOException`
            // on a malformed one. An airport with no weather is a legible screen.
            if (airport != null) {
                launch {
                    logbookRepository.observeVisitCount(airport.icao)
                        .catch { failure ->
                            Log.w(TAG, "Observing visit count for ${airport.icao} failed", failure)
                        }
                        .collect { visits -> _state.update { it.copy(visitCount = visits) } }
                }
                val metar = runCatchingCancellable { weatherRepository.fetch(listOf(airport.icao)) }
                    .onFailure { Log.w(TAG, "Fetching weather for ${airport.icao} failed", it) }
                    .getOrNull()
                    ?.get(airport.icao)
                _state.update { it.copy(metar = metar) }
            }
        }
    }
}

private const val TAG = "AirportDetailViewModel"
