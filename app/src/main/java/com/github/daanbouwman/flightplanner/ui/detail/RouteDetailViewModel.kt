package com.github.daanbouwman.flightplanner.ui.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.github.daanbouwman.flightplanner.launch.LastRouteStore
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.model.Metar
import com.github.daanbouwman.flightplanner.model.Runway
import com.github.daanbouwman.flightplanner.navigation.Destination
import com.github.daanbouwman.flightplanner.routing.FlightTime
import com.github.daanbouwman.flightplanner.routing.GeoArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the detail screen draws once its two airports have been read. */
data class RouteDetailUiState(
    val departure: Airport? = null,
    val destination: Airport? = null,
    val aircraft: AircraftSpec? = null,
    val distanceNm: Int = 0,
    val flightTime: FlightTime? = null,
    val arc: GeoArc? = null,
    val outline: WorldOutline = WorldOutline.Empty,
    /**
     * The heading the leg leaves on and the one it arrives on, in degrees true.
     *
     * Two figures rather than one because on any leg that is not a meridian or
     * the equator they differ — by 62° on EHAM–KJFK — and a pilot reading a
     * single "bearing" would have the wrong one for half the flight.
     */
    val initialBearingDeg: Int? = null,
    val finalBearingDeg: Int? = null,
    /**
     * Every runway end at each field, longest first.
     *
     * Empty means *not read yet* rather than *none*: the ETL admits no airport
     * without at least one open runway of known length, so a field with no rows
     * cannot reach this screen. The blocks fall back to the denormalised longest
     * figure until these land, which is why the read does not gate the first
     * emission.
     */
    val departureRunways: List<Runway> = emptyList(),
    val destinationRunways: List<Runway> = emptyList(),
    /** Weather for each end, once fetched. Null means not yet resolved — not necessarily unavailable. */
    val departureMetar: Metar? = null,
    val destinationMetar: Metar? = null,
    val departureVisits: Int = 0,
    val destinationVisits: Int = 0,
    /**
     * The shortest runway this airframe can leave from, in feet. An end below it
     * is marked, exactly as the Plan card marks one.
     */
    val requiredRunwayFt: Int = 0,
    /**
     * True until both airports have been read, so the screen can show a skeleton
     * instead of a half-populated card. It is not a *failure* state: the codes
     * came through the navigation arguments, so the header is drawable from the
     * first frame either way.
     */
    val loading: Boolean = true,
)

/**
 * Holds the state of one route detail screen.
 *
 * The reading itself belongs to [RouteDetailLoader], which is what lets the same
 * load serve a detail *pane* — selected in a list beside it, with no
 * `SavedStateHandle` of navigation arguments to read. What is left here is the
 * part that is genuinely about being a ViewModel: a scope to load in, and a
 * `StateFlow` to publish into.
 *
 * It publishes three times, deliberately; see [RouteDetailLoader] for why.
 *
 * The primary constructor takes the route itself and is `internal` so a test can
 * construct the ViewModel with a fake loader and no `SavedStateHandle`; the
 * `@Inject` secondary is the one Hilt uses and only reads the route out of the
 * navigation arguments.
 */
@HiltViewModel
class RouteDetailViewModel internal constructor(
    private val route: Destination.RouteDetail,
    private val loader: RouteDetailLoader,
    /**
     * Records the route as the one most recently opened, for the "Last route"
     * shortcut. A seam, defaulting to nothing, so tests need no store.
     */
    private val rememberLastRoute: (Destination.RouteDetail) -> Unit = {},
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        loader: RouteDetailLoader,
        lastRouteStore: LastRouteStore,
    ) : this(
        route = savedStateHandle.toRoute<Destination.RouteDetail>(),
        loader = loader,
        rememberLastRoute = lastRouteStore::remember,
    )

    private val _state = MutableStateFlow(RouteDetailUiState(distanceNm = route.distanceNm))
    val state: StateFlow<RouteDetailUiState> = _state.asStateFlow()

    init {
        // Here, at the one point a route is actually shown, rather than in the
        // loader (a read with a side effect) or in the navigation code (which
        // would miss a card tap): whatever screen this ViewModel serves, the
        // user is looking at this route now.
        rememberLastRoute(route)
        viewModelScope.launch {
            val loaded = loader.load(route)
            _state.value = loaded
            launch {
                loader.observeVisitCounts(loaded.departure?.icao, loaded.destination?.icao)
                    .collect { (depVisits, destVisits) ->
                        _state.update { current ->
                            current.copy(departureVisits = depVisits, destinationVisits = destVisits)
                        }
                    }
            }
            val withRunways = loader.withRunways(loaded)
            _state.update { current ->
                withRunways.copy(
                    departureVisits = current.departureVisits,
                    destinationVisits = current.destinationVisits,
                )
            }
            val withWeather = loader.withWeather(withRunways)
            _state.update { current ->
                withWeather.copy(
                    departureVisits = current.departureVisits,
                    destinationVisits = current.destinationVisits,
                )
            }
        }
    }
}
