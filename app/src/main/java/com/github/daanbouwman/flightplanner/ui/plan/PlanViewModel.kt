package com.github.daanbouwman.flightplanner.ui.plan

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.daanbouwman.flightplanner.core.designsystem.components.RouteMapCache
import com.github.daanbouwman.flightplanner.core.designsystem.components.RouteMapCanvas
import com.github.daanbouwman.flightplanner.core.database.repository.AirportRepository
import com.github.daanbouwman.flightplanner.core.database.repository.FleetRepository
import com.github.daanbouwman.flightplanner.core.database.repository.LogbookRepository
import com.github.daanbouwman.flightplanner.core.database.user.UserTransactionRunner
import com.github.daanbouwman.flightplanner.di.DefaultDispatcher
import com.github.daanbouwman.flightplanner.index.AirportIndexProvider
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.model.FlightRecord
import com.github.daanbouwman.flightplanner.model.Metar
import com.github.daanbouwman.flightplanner.weather.WeatherRepository
import com.github.daanbouwman.flightplanner.routing.AirportIndex
import com.github.daanbouwman.flightplanner.routing.DEFAULT_ROUTE_BATCH
import com.github.daanbouwman.flightplanner.routing.GeneratedRoute
import com.github.daanbouwman.flightplanner.routing.GreatCircle
import com.github.daanbouwman.flightplanner.routing.RouteArc
import com.github.daanbouwman.flightplanner.routing.RouteGenerator
import com.github.daanbouwman.flightplanner.routing.RouteMode
import com.github.daanbouwman.flightplanner.routing.RouteRequest
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.search.airportSearchScope
import com.github.daanbouwman.flightplanner.search.rankedAircraftResults
import com.github.daanbouwman.flightplanner.search.rankedAirportResults
import com.github.daanbouwman.flightplanner.settings.SettingsRepository
import com.github.daanbouwman.flightplanner.ui.runCatchingCancellable
import com.github.daanbouwman.flightplanner.world.WorldOutlineLoader
import com.github.daanbouwman.flightplanner.ui.STOP_TIMEOUT_MILLIS
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

private const val TAG = "PlanViewModel"

/**
 * Drives the Plan screen: what to generate, what was generated, and what
 * happens when a route is swiped away.
 *
 * ### The generation loop
 *
 * Every input that changes *what should be on screen* — the mode, the locked
 * departure, the chosen airframe, and an explicit generate — is folded into one
 * [Selection] value. A single collector runs [collectLatest] over it, which is
 * the cancellation primitive the whole design rests on: changing the selection
 * cancels the batch already in flight before starting the next one. The desktop
 * application solves the same problem with an `AtomicU64` generation counter
 * compared after the fact; structured concurrency does it by construction, and
 * cannot leak a stale batch into a fresh list because the coroutine that would
 * have delivered it no longer exists.
 *
 * Appending is *inside* that collector rather than beside it. A "load more" must
 * extend the current batch, never replace it, and it must die with the selection
 * that produced it — collecting [appendRequests] within the same coroutine gives
 * both for free, and means a stale append cannot arrive after a mode change and
 * silently mix airframes into a filtered list.
 *
 * ### What is not on the startup path
 *
 * Nothing here runs until the Plan screen composes. The first batch is then
 * generated immediately — see the note in `init` — but every part of it is off
 * the main thread and gated on the airport index, so it lands after the first
 * frame rather than in front of it.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class PlanViewModel @Inject constructor(
    private val indexProvider: AirportIndexProvider,
    private val fleetRepository: FleetRepository,
    private val logbookRepository: LogbookRepository,
    private val airportRepository: AirportRepository,
    private val worldOutlineLoader: WorldOutlineLoader,
    private val settingsRepository: SettingsRepository,
    private val weatherRepository: WeatherRepository,
    private val userTransactionRunner: UserTransactionRunner,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    /**
     * The inputs a batch is a function of.
     *
     * [generation] is what makes "generate again with the same settings" a
     * change: without it, tapping the FAB twice would emit an equal value and a
     * `StateFlow` would conflate it away. It starts at zero, which is the
     * encoding of "the user has not asked for anything yet".
     */
    private data class Selection(
        val mode: PlanMode = PlanMode.Any,
        val lockedDeparture: Airport? = null,
        val selectedAircraft: AircraftSpec? = null,
        val generation: Long = 0,
    )

    /** The prepared inputs for one selection, hoisted so appends and replacements reuse them. */
    private class Batch(
        val index: AirportIndex,
        val generator: RouteGenerator,
        val request: RouteRequest,
    )

    /** What an undo has to put back. */
    private class UndoLog(
        val row: RouteRow?,
        val departureIcao: String,
        val arrivalIcao: String,
        val aircraftId: Int,
        val distanceNm: Int,
        val position: Int,
        val recordId: Long,
        val aircraftWasFlown: Boolean,
        val aircraftDateFlown: String?,
        /**
         * Which batch the row belonged to.
         *
         * The undo window is ten seconds, which is long enough to change the mode
         * in — and a row logged under "Any" must not be spliced into a batch
         * generated for "Not flown". Reversing the *database* is always right;
         * putting the row back is only right if it is still the same list.
         */
        val generation: Long,
    )

    private data class RouteFilters(
        val icaoOnly: Boolean = false,
        val requireHardSurface: Boolean = false,
        val scheduledServiceOnly: Boolean = false,
        val minDistanceNm: Int = 0,
    )

    private data class RouteListState(
        val routes: List<RouteRow> = emptyList(),
        val status: PlanStatus = PlanStatus.Idle,
        val listGeneration: Long = 0L,
    )

    private data class VisibleRouteRange(
        val generation: Long = 0L,
        val range: IntRange = IntRange.EMPTY,
    )

    private val selection = MutableStateFlow(Selection())

    /**
     * Extra-batch requests.
     *
     * A [MutableSharedFlow] with no replay, deliberately: a request made against
     * a selection that has since changed must evaporate rather than be delivered
     * to the new one. `DROP_OLDEST` over a single slot collapses the burst a fast
     * scroll produces into one append instead of queueing five.
     */
    private val appendRequests = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The route list, its lifecycle status, and its generation counter held as
     * one value so updates that move two of them at once — delivering the first
     * batch, delivering an appended batch, or replacing the list — emit a single
     * [PlanUiState] instead of recomposing the screen twice back-to-back.
     */
    private val listState = MutableStateFlow(RouteListState())

    /** ICAOs currently on screen, kept for direct callers and tests. See [setVisibleIcaos]. */
    private val visibleIcaos = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Route index window currently on screen, fed by [PlanScreen]'s `LazyListState`.
     *
     * Reporting two integers instead of building a `Set<String>` on every scroll
     * frame avoids per-frame allocations during a fast fling; ICAOs are resolved
     * once the scroll settles past [VISIBLE_ICAO_DEBOUNCE_MILLIS].
     */
    private val visibleRange = MutableStateFlow(VisibleRouteRange())

    /**
     * Resolved weather, additive across the session.
     *
     * Never replaced wholesale: a station that scrolls off screen keeps its
     * chip resolved rather than reverting to unknown, and the 15-minute
     * cache TTL — not client-side eviction — is what makes a station
     * scrolling back into view get a fresh report once its old one is stale.
     */
    private val weatherByStation = MutableStateFlow<Map<String, Metar>>(emptyMap())

    /**
     * When each station was last **asked** about, which is not the same as when one
     * last answered.
     *
     * A plain `MutableMap` rather than a state holder: nothing observes it, and it
     * is touched from exactly one coroutine — the visible-stations collector below,
     * which runs on `viewModelScope`'s main dispatcher. `collectLatest` cancels and
     * restarts that collector but never runs two of it at once.
     *
     * It is unbounded in principle and bounded in practice by how many airports a
     * session scrolls past, at a few tens of bytes each. Clearing it on a timer
     * would only re-open the hole it exists to close.
     */
    private val weatherAskedAt = mutableMapOf<String, Long>()

    /**
     * Fires once, [WEATHER_RETRY_DELAY_MILLIS] after a failed chunk, and re-asks for
     * whatever is on screen *then*.
     *
     * A failed fetch unmarks its stations so they are not silenced for the cache's
     * fifteen minutes — but nothing re-asked. The collector below only runs when
     * the visible set *changes*, so a dropped connection on a list the user was
     * reading left every chip on screen unresolved until they scrolled. Merged
     * into the same collector as a second trigger, so a retry is subject to the
     * same cancellation and the same asked-lately filter as a scroll.
     *
     * Same shape as [appendRequests]: no replay, one slot, drop the oldest.
     */
    private val weatherRetries = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** The one pending retry. A screenful of failed chunks schedules one, not one each. */
    private var weatherRetry: Job? = null

    /**
     * Prebuilt route-map scenes for the current list, owned here so cached maps
     * survive navigating to RouteDetail and back — the same lifetime [enteredRows]
     * has. Cleared when the list is replaced and when the ViewModel is cleared.
     */
    val sceneCache: RouteMapCache = RouteMapCache()

    /**
     * Bounded parallelism for background map-scene prefetching so rapid flings
     * build upcoming 1:50m outlines off the UI thread without saturating every
     * core against RenderThread.
     */
    private val prefetchDispatcher = defaultDispatcher.limitedParallelism(SCENE_PREFETCH_CONCURRENCY)

    @Volatile
    private var cardCanvas: RouteMapCanvas? = null

    private var visibleFirstRouteIndex: Int = 0
    private var visibleLastRouteIndex: Int = 0
    private var scrollingUp: Boolean = false
    private var prefetchJob: Job? = null

    /**
     * Tracks whether an append is currently running, independent of the visible
     * [PlanStatus.Appending] indicator which is delayed by [APPEND_INDICATOR_DELAY_MILLIS]
     * so fast appends never toggle a footer nobody can see.
     */
    @Volatile
    private var appendInFlight: Boolean = false

    /**
     * Which rows have already played their entrance, by id.
     *
     * Held here rather than in the screen because the screen does not live as
     * long as the list does. On a phone, opening a route takes Plan out of
     * composition and returning rebuilds it, and a `remember`ed set rebuilt
     * empty meant every row on screen rose into place a second time — an
     * arrival animation for a list that had never left. The ViewModel outlives
     * that trip, so the set does too.
     *
     * A plain `HashSet`, not state, for the reason [weatherAskedAt] is: nothing
     * observes it. It is read during composition through [hasEntered] and
     * written from an effect through [markEntered], both on the main thread,
     * and an observable set would recompose the list every time a row arrived.
     * Cleared with the list in [runSelection]: ids are minted once and never
     * reused, so an id from a discarded list can never be asked about again.
     */
    private val enteredRows = HashSet<Long>()

    /**
     * When the current list's first row entered, on [System.nanoTime]'s clock,
     * or `null` until one has.
     *
     * The list's clock, which [listAgeMillis] reads and which a row measures its
     * entrance slot against. Started by [markEntered], not by [runSelection]
     * publishing the rows: the gap between the two is the composition of the
     * first screenful of cards, and on a cold debug build that alone can outlast
     * the whole cascade the age is measured against. Cleared with [enteredRows],
     * so a new list starts a new clock.
     */
    private var listShownAtNanos: Long? = null

    /**
     * One-shot events, as a channel rather than as state.
     *
     * A snackbar is not a property of the screen — replaying "flight logged" on
     * every configuration change would show it again each time the device is
     * rotated, and there is no correct moment to clear a state flag from the UI.
     */
    private val _events = Channel<PlanEvent>(Channel.BUFFERED)
    val events: Flow<PlanEvent> = _events.receiveAsFlow()

    private val rowIds = AtomicLong()

    /** Set while a selection is live, so a single-route replacement can reuse it. */
    @Volatile
    private var batch: Batch? = null

    @Volatile
    private var undoLog: UndoLog? = null
    private var undoInFlight: Boolean = false
    private val flightLogMutex = Mutex()

    /**
     * The fleet, observed rather than fetched, so that marking an airframe flown
     * repaints the not-flown count and the picker without anyone re-querying.
     */
    private val fleet: StateFlow<List<AircraftSpec>> = fleetRepository.observeFleet()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    private val notFlownCount: StateFlow<Int> = fleetRepository.observeNotFlownCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), 0)

    /**
     * The coastline every card draws on.
     *
     * Kept out of [PlanUiState] on purpose. It is the same outline for the
     * whole session and it changes exactly once — from empty to loaded — so
     * folding it into the state would make every route batch, every status change
     * and every mode flip carry a copy of it. Collected separately, the screen
     * reads it once and hands the same instance to every row.
     *
     * `WhileSubscribed` means the read starts when the Plan screen composes, not
     * when the ViewModel is built, which keeps it off the startup path.
     */
    val worldOutline: StateFlow<WorldOutline> = flow { emit(worldOutlineLoader.load()) }
        .onEach { outline -> if (outline.ringCount > 0) prefetchAroundVisible(outline) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), WorldOutline.Empty)

    val uiState: StateFlow<PlanUiState> =
        combine(
            selection,
            listState,
            notFlownCount,
            weatherByStation,
        ) { selected, list, notFlown, weather ->
            PlanUiState(
                mode = selected.mode,
                lockedDeparture = selected.lockedDeparture,
                selectedAircraft = selected.selectedAircraft,
                notFlownCount = notFlown,
                routes = list.routes,
                status = list.status,
                weatherByStation = weather,
                listGeneration = list.listGeneration,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PlanUiState())

    init {
        sceneCache.onCanvasChanged = ::onCardCanvasObserved
        viewModelScope.launch {
            // Combined with the selection, rather than read at the point of
            // generation, so toggling any routing filter while Plan is open
            // regenerates the list immediately — the same reactivity a mode
            // change already gets from being folded into `selection` itself.
            //
            // `filterNotNull` rather than defaulting the unloaded state to
            // defaults: the repository's `settings` is `null` until the first
            // DataStore read completes, and the Plan screen can compose before
            // that read finishes. Defaulting through defaults would let `combine`
            // fire once with the wrong values and then immediately again with the
            // real ones — a visible run-then-restart on cold start whenever a
            // persisted filter is enabled. Waiting for the real value costs
            // nothing perceptible: it loads in parallel with the airport index,
            // both well inside the splash's hold window.
            val routeFilters = settingsRepository.settings
                .filterNotNull()
                .map {
                    RouteFilters(
                        icaoOnly = it.icaoOnly,
                        requireHardSurface = it.requireHardSurface,
                        scheduledServiceOnly = it.scheduledServiceOnly,
                        minDistanceNm = it.minDistanceNm,
                    )
                }
                .distinctUntilChanged()
            combine(selection, routeFilters) { sel, filters -> sel to filters }
                .collectLatest { (sel, filters) -> runSelection(sel, filters) }
        }
        viewModelScope.launch {
            // Ranked search needs the name index, and building it is a full-table
            // text read. Starting it here rather than on the first keystroke means
            // the picker is usually ready before it is opened; starting it from a
            // ViewModel rather than from Application.onCreate keeps it off the
            // cold-start path. The repository makes the call idempotent.
            runCatchingCancellable { airportRepository.prepareNameIndex(indexProvider.get()) }
        }
        viewModelScope.launch {
            // Debounced and `collectLatest`, the same cancellation shape B1
            // gives route generation: a fast scroll producing a new visible
            // set cancels whatever fetch was in flight for the previous one,
            // rather than letting a stale batch's request race the current
            // screenful's.
            merge(
                visibleIcaos.debounce(VISIBLE_ICAO_DEBOUNCE_MILLIS).distinctUntilChanged(),
                combine(
                    visibleRange,
                    listState.map { it.listGeneration to it.routes }.distinctUntilChanged(),
                ) { visible, (generation, routes) ->
                    Triple(visible, generation, routes)
                }
                    .debounce(VISIBLE_ICAO_DEBOUNCE_MILLIS)
                    .map { (visible, generation, routes) -> icaosForRange(visible, generation, routes) }
                    .distinctUntilChanged(),
                // Whatever is visible *now*, not what was visible when the chunk
                // failed: the user may have scrolled on, and the stations they
                // left behind will be asked about again if they come back.
                weatherRetries.map { currentVisibleIcaos() },
            ).collectLatest { icaos ->
                    if (icaos.isEmpty()) return@collectLatest
                    // Only what has not been asked about lately.
                    //
                    // `PlanScreen`'s `VisibleWeatherStations` KDoc has always
                    // claimed this happened here; it did not. Filtering on the
                    // *resolved* map alone would not have been enough either, and
                    // that is the interesting half: `WeatherRepository` caches hits
                    // and never misses, so a station with no report is absent from
                    // the result, absent from the cache, and asked again on the next
                    // settle — forever. A list of small GA fields therefore issued a
                    // full network request every 300 ms of scrolling, and on AVWX
                    // one concurrent request *per airport*.
                    //
                    // So the memory is of what was **asked**, not of what came back,
                    // which covers both cases with one mechanism and expires on the
                    // cache's own clock rather than never.
                    val now = System.currentTimeMillis()
                    val unasked = icaos.filter {
                        now - (weatherAskedAt[it] ?: 0L) >= WeatherRepository.TTL_MILLIS
                    }
                    if (unasked.isEmpty()) return@collectLatest
                    unasked.chunked(WEATHER_BATCH_SIZE).forEach { chunk ->
                        // Marked before the call, so a station that legitimately has
                        // no report backs off. Unmarked again if the call *failed*,
                        // because a dropped connection is not an answer and must not
                        // buy fifteen minutes of silence — and asked again once,
                        // later, through [weatherRetries], because unmarking alone
                        // only helps a station that scrolls back into view.
                        chunk.forEach { weatherAskedAt[it] = now }
                        val fetched = runCatchingCancellable { weatherRepository.fetch(chunk) }
                            .onFailure {
                                Log.w(TAG, "Fetching weather for $chunk failed", it)
                                chunk.forEach { station -> weatherAskedAt.remove(station) }
                                scheduleWeatherRetry()
                            }
                            .getOrNull()
                            .orEmpty()
                        if (fetched.isNotEmpty()) weatherByStation.update { it + fetched }
                    }
                }
        }

        // Open with routes already on screen.
        //
        // This screen used to start empty and wait to be asked, on the reasoning
        // that generating unprompted spends the startup budget on work nobody
        // requested. In use that reasoning is wrong: the Plan screen is the
        // launch destination and its entire purpose is a list of routes, so an
        // empty one asks the user to press a button to get the thing they opened
        // the app for. The cost is bounded — the batch waits on the airport index
        // either way, and every part of it runs off the main thread — so it lands
        // shortly after the first frame rather than competing with it.
        //
        // The empty state is still reachable, and still says something true: it
        // now means a batch ran and the filters excluded everything.
        generate()
    }

    override fun onCleared() {
        sceneCache.onCanvasChanged = null
        sceneCache.clear()
        super.onCleared()
    }

    // ---------------------------------------------------------------- intents

    fun setMode(mode: PlanMode) {
        selection.update { current ->
            // Leaving "this aircraft" does not forget the choice: coming back to
            // the tab and finding the airframe still selected is what a user
            // expects, and re-picking it from 116 rows is not free.
            current.copy(mode = mode)
        }
    }

    fun setDeparture(airport: Airport?) {
        selection.update { it.copy(lockedDeparture = airport) }
    }

    fun setAircraft(aircraft: AircraftSpec?) {
        selection.update {
            it.copy(
                selectedAircraft = aircraft,
                // Choosing an airframe from the picker is an unambiguous request
                // to plan for it, so it also switches the mode. Clearing the
                // choice cannot leave the mode pointing at nothing.
                mode = if (aircraft != null) PlanMode.SelectedAircraft else PlanMode.Any,
            )
        }
    }

    /**
     * Atomically locks [departure] and, if non-null, selects [aircraft] in [PlanMode.SelectedAircraft]
     * for continuing onto a follow-on leg without triggering two separate batch generations.
     */
    fun planNextLeg(departure: Airport, aircraft: AircraftSpec?) {
        selection.update { current ->
            if (aircraft != null) {
                current.copy(
                    lockedDeparture = departure,
                    selectedAircraft = aircraft,
                    mode = PlanMode.SelectedAircraft,
                )
            } else {
                current.copy(lockedDeparture = departure)
            }
        }
    }

    /** The ICAOs currently visible in the list, kept for direct callers and tests. */
    fun setVisibleIcaos(icaos: Set<String>) {
        visibleIcaos.value = icaos
    }

    /**
     * Reports the inclusive route-index window currently on screen, from
     * [PlanScreen]'s `LazyListState`.
     *
     * Drives two things without per-pixel allocations:
     * 1. Background prefetching of upcoming 1:50m [RouteMapScene]s in
     *    [sceneCache] along the direction of travel.
     * 2. Debounced METAR lookups once scrolling settles past
     *    [VISIBLE_ICAO_DEBOUNCE_MILLIS].
     */
    fun onVisibleRangeChanged(firstRouteIndex: Int, lastRouteIndex: Int) {
        val current = listState.value
        if (firstRouteIndex < 0 || lastRouteIndex < firstRouteIndex || current.routes.isEmpty()) {
            visibleRange.value = VisibleRouteRange(current.listGeneration, IntRange.EMPTY)
            return
        }
        scrollingUp = firstRouteIndex < visibleFirstRouteIndex
        visibleFirstRouteIndex = firstRouteIndex
        visibleLastRouteIndex = lastRouteIndex
        visibleRange.value = VisibleRouteRange(current.listGeneration, firstRouteIndex..lastRouteIndex)
        prefetchAroundVisible()
    }

    private fun onCardCanvasObserved(canvas: RouteMapCanvas) {
        if (!canvas.isValid) return
        val current = cardCanvas
        // Keep the canonical card height for a given (width, density, topInset)
        // so an isolated taller card (for example a wrapped runway line at font
        // scale 2.0) does not churn the prefetch geometry for every neighbour.
        if (current != null &&
            current.width == canvas.width &&
            current.density == canvas.density &&
            current.topInsetPx == canvas.topInsetPx &&
            canvas.height >= current.height
        ) {
            return
        }
        cardCanvas = canvas
        prefetchAroundVisible()
    }

    private fun prefetchAroundVisible(outline: WorldOutline = worldOutline.value) {
        val canvas = cardCanvas ?: return
        if (outline.ringCount == 0) return
        val snapshot = listState.value.routes
        if (snapshot.isEmpty()) return

        val first = visibleFirstRouteIndex.coerceIn(0, snapshot.lastIndex)
        val last = visibleLastRouteIndex.coerceIn(first, snapshot.lastIndex)
        val aheadEnd = (last + SCENE_PREFETCH_AHEAD).coerceAtMost(snapshot.lastIndex)
        val behindStart = (first - SCENE_PREFETCH_BEHIND).coerceAtLeast(0)

        val targets = ArrayList<RouteRow>((aheadEnd - behindStart + 1).coerceAtLeast(0))
        if (scrollingUp) {
            for (i in (first - 1) downTo behindStart) targets += snapshot[i]
            for (i in first..last) targets += snapshot[i]
            for (i in (last + 1)..aheadEnd) targets += snapshot[i]
        } else {
            for (i in (last + 1)..aheadEnd) targets += snapshot[i]
            for (i in first..last) targets += snapshot[i]
            for (i in (first - 1) downTo behindStart) targets += snapshot[i]
        }

        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(prefetchDispatcher) {
            for (row in targets) {
                ensureActive()
                sceneCache.prefetch(
                    key = row.id,
                    arc = row.arc,
                    outline = outline,
                    aircraft = row.shape,
                    canvas = canvas,
                )
            }
        }
    }

    private fun icaosForRange(
        visible: VisibleRouteRange,
        generation: Long,
        routes: List<RouteRow>,
    ): Set<String> {
        val range = visible.range
        if (range.isEmpty() || generation != visible.generation || routes.isEmpty()) return emptySet()
        val start = range.first.coerceAtLeast(0)
        val end = range.last.coerceAtMost(routes.lastIndex)
        if (end < start) return emptySet()
        val result = LinkedHashSet<String>((end - start + 1) * 2)
        for (i in start..end) {
            val row = routes[i]
            result += row.departure.icao
            result += row.destination.icao
        }
        return result
    }

    private fun currentVisibleIcaos(): Set<String> {
        val snapshot = listState.value
        val fromRange = icaosForRange(visibleRange.value, snapshot.listGeneration, snapshot.routes)
        return fromRange.ifEmpty { visibleIcaos.value }
    }

    /** Whether the row with this id has already played its entrance. See [enteredRows]. */
    fun hasEntered(rowId: Long): Boolean = rowId in enteredRows

    /**
     * Records that the row with this id has been shown, so it never animates in again.
     *
     * The first row to enter also starts the list's clock — see [listShownAtNanos].
     * [nowNanos] is a parameter so a test can hand the clock in, as `now` is on
     * `splashShouldHold`; the screen leaves it at its default.
     */
    fun markEntered(rowId: Long, nowNanos: Long = System.nanoTime()) {
        if (listShownAtNanos == null) listShownAtNanos = nowNanos
        enteredRows += rowId
    }

    /**
     * Milliseconds since the current list's first row entered; zero until one has.
     *
     * What a row asks on its first composition to find out whether it is arriving
     * *with* the list or being scrolled to long after it — see `rowEntrance` in
     * `PlanScreen`. Held here for the reason [enteredRows] is: a clock the screen
     * kept for itself would restart every time the screen was rebuilt, and rows
     * that had never been composed would then arrive as if the list had.
     */
    fun listAgeMillis(nowNanos: Long = System.nanoTime()): Long =
        listShownAtNanos?.let { (nowNanos - it) / NANOS_PER_MILLI } ?: 0L

    /**
     * Arms the one retry, if none is pending.
     *
     * Launched on [viewModelScope] rather than inside the collector that failed,
     * because `collectLatest` cancels that collector on the next visible-set
     * change and a delay inside it would go with it — a user who scrolled after
     * a failure would never get the retry. Bounded to a single pending job: a
     * fifty-row screenful failing in one chunk of fifty is one failure, and a
     * retry per chunk on a flaky connection would be a slow denial of service
     * against a quota'd key.
     */
    private fun scheduleWeatherRetry() {
        if (weatherRetry?.isActive == true) return
        weatherRetry = viewModelScope.launch {
            delay(WEATHER_RETRY_DELAY_MILLIS)
            weatherRetries.tryEmit(Unit)
        }
    }

    /** Generates a fresh batch, replacing whatever is on screen. */
    fun generate() {
        // A failed index has to be discarded before retrying, or the retry cannot
        // work. `DefaultAirportIndexProvider` caches its build in a `Deferred`,
        // and a `Deferred` caches its *failure* permanently — so every later
        // `get()` rethrows the same exception and the error screen returns
        // instantly, for the life of the process. `retry()` swaps in a fresh
        // build; it is a no-op unless the current state is `Failed`, which is why
        // it is safe to call from the ordinary generate path as well.
        if ((listState.value.status as? PlanStatus.Failed)?.reason == PlanFailure.IndexUnavailable) {
            indexProvider.retry()
        }
        selection.update { it.copy(generation = it.generation + 1) }
    }

    /**
     * Appends another batch beneath the current one.
     *
     * Ignored while one is already in flight or before the first batch is ready.
     */
    fun loadMore() {
        if (appendInFlight || listState.value.status != PlanStatus.Ready) return
        appendInFlight = true
        if (!appendRequests.tryEmit(Unit)) {
            appendInFlight = false
        }
    }

    // ----------------------------------------------------------- swipe actions

    /**
     * Logs the route as flown and removes it from the list.
     *
     * Both halves of "flown" are written: a row in the logbook, which is what
     * the Logbook and Stats screens read, and the airframe's own flag and date,
     * which is what the not-flown filter reads. The desktop application updates
     * both from its equivalent action, and updating only one produces a fleet
     * that disagrees with its own history.
     */
    fun markFlown(row: RouteRow) {
        viewModelScope.launch { markFlownRow(row) }
    }

    private suspend fun markFlownRow(row: RouteRow): Boolean {
        val current = listState.value
        val position = current.routes.indexOf(row)
        if (position < 0) return false
        val generation = current.listGeneration

        // Removed first, so the card leaves under the finger rather than after
        // a database round trip.
        listState.update { state -> state.copy(routes = state.routes - row) }

        return persistFlown(
            row = row,
            departureIcao = row.departure.icao,
            destinationIcao = row.destination.icao,
            aircraftId = row.aircraft.id,
            distanceNm = row.distanceNm,
            position = position,
            generation = generation,
        )
    }

    /**
     * Marks the route with these codes flown, for a caller holding the codes but
     * not the row, and returns whether the paired database write succeeded.
     *
     * Returns false when no such row is in the current batch, which is what
     * "after process death" and "after the list was regenerated" both look like
     * from here.
     */
    suspend fun markFlown(departureIcao: String, destinationIcao: String, aircraftId: Int): Boolean =
        viewModelScope.async {
            val row = listState.value.routes.firstOrNull {
                it.departure.icao == departureIcao &&
                    it.destination.icao == destinationIcao &&
                    it.aircraft.id == aircraftId
            } ?: return@async false
            markFlownRow(row)
        }.await()

    /**
     * Logs a leg even if it is not present in the current Plan batch (e.g. a chained
     * return leg, a Logbook entry, or a watch/deep-link handoff), validating both
     * airports and the aircraft from trusted app data and recomputing distance at
     * the write boundary.
     *
     * Runs inside [viewModelScope] so cancelling the caller's UI coroutine (e.g.
     * pane disposal or back navigation while the write is in flight) never aborts
     * an accepted write or skips its failure-recovery path.
     */
    suspend fun markFlownRoute(
        departureIcao: String,
        destinationIcao: String,
        aircraftId: Int,
    ): Boolean = viewModelScope.async {
        val current = listState.value
        val matchingRow = current.routes.firstOrNull {
            it.departure.icao == departureIcao &&
                it.destination.icao == destinationIcao &&
                it.aircraft.id == aircraftId
        }
        if (matchingRow != null) {
            return@async markFlownRow(matchingRow)
        }

        val departure = runCatchingCancellable { airportRepository.findByIcao(departureIcao) }.getOrNull()
        val destination = runCatchingCancellable { airportRepository.findByIcao(destinationIcao) }.getOrNull()
        val aircraft = runCatchingCancellable { fleetRepository.byId(aircraftId) }.getOrNull()
        if (departure == null || destination == null || aircraft == null || departure.icao == destination.icao) {
            Log.w(
                TAG,
                "Refusing to log invalid route $departureIcao -> $destinationIcao with aircraft $aircraftId",
            )
            _events.trySend(PlanEvent.FlightLogFailed)
            return@async false
        }

        val trustedDistanceNm = GreatCircle.distanceNm(
            departure.latitude,
            departure.longitude,
            destination.latitude,
            destination.longitude,
        )

        persistFlown(
            row = null,
            departureIcao = departure.icao,
            destinationIcao = destination.icao,
            aircraftId = aircraft.id,
            distanceNm = trustedDistanceNm,
            position = -1,
            generation = listState.value.listGeneration,
        )
    }.await()

    /**
     * Writes both halves of "flown" (logbook row + aircraft flown flag) inside one
     * database transaction serialized by [flightLogMutex] so a failure after the
     * logbook insert cannot leave a stray record and a concurrent undo cannot
     * reverse an earlier entry while this write is committing.
     */
    private suspend fun persistFlown(
        row: RouteRow?,
        departureIcao: String,
        destinationIcao: String,
        aircraftId: Int,
        distanceNm: Int,
        position: Int,
        generation: Long,
    ): Boolean = flightLogMutex.withLock {
        val today = LocalDate.now().toString()
        val logged = runCatchingCancellable {
            userTransactionRunner.inTransaction {
                val previous = fleetRepository.byId(aircraftId)
                    ?: error("Aircraft $aircraftId not found")
                val record = FlightRecord(
                    id = 0,
                    departureIcao = departureIcao,
                    arrivalIcao = destinationIcao,
                    aircraftId = aircraftId,
                    date = today,
                    distanceNm = distanceNm,
                )
                val recordId = logbookRepository.add(record)
                try {
                    fleetRepository.setFlown(aircraftId, flown = true)
                } catch (failure: Throwable) {
                    // Under Room this rolls back via the transaction; deleting here
                    // also keeps non-transactional test fakes consistent.
                    runCatchingCancellable {
                        logbookRepository.delete(record.copy(id = recordId))
                    }
                    throw failure
                }
                UndoLog(
                    row = row,
                    departureIcao = departureIcao,
                    arrivalIcao = destinationIcao,
                    aircraftId = aircraftId,
                    distanceNm = distanceNm,
                    position = position,
                    recordId = recordId,
                    aircraftWasFlown = previous.flown,
                    aircraftDateFlown = previous.dateFlown,
                    generation = generation,
                )
            }
        }.getOrElse { failure ->
            Log.e(TAG, "Marking $departureIcao to $destinationIcao flown failed", failure)
            row?.let { restore(it, position, generation) }
            _events.trySend(PlanEvent.FlightLogFailed)
            return@withLock false
        }

        undoLog = logged
        _events.trySend(PlanEvent.FlightLogged(departureIcao, destinationIcao, logged.recordId))
        true
    }

    /**
     * Puts a row back where it was, but only if it still belongs there.
     *
     * Compares [RouteListState.listGeneration] rather than [Selection.generation]
     * so replacing the batch via a routing filter (such as minimum distance) also
     * invalidates old row ownership and never splices an ineligible route into
     * the new list.
     */
    private fun restore(row: RouteRow, position: Int, generation: Long) {
        listState.update { current ->
            if (current.listGeneration != generation || row in current.routes) {
                current
            } else {
                current.copy(
                    routes = current.routes.toMutableList().apply {
                        add(position.coerceIn(0, size), row)
                    },
                )
            }
        }
    }

    /**
     * Reverses the last [markFlown] or [markFlownRoute].
     *
     * Serialized with [persistFlown] via [flightLogMutex] so an undo never reverses
     * an earlier entry while a newer mark is still committing. When [recordId] is
     * supplied (from [PlanEvent.FlightLogged]), the undo is skipped if a newer
     * flight has already replaced [undoLog] while waiting for the lock. Both the
     * undo slot clearing and the card restoration happen only after the paired
     * database reversal commits, so a failed undo cannot re-expose the card for
     * duplicate logging while keeping the undo retryable.
     */
    fun undoMarkFlown(recordId: Long? = null) {
        if (undoInFlight) return
        undoInFlight = true

        viewModelScope.launch {
            try {
                flightLogMutex.withLock {
                    val log = undoLog ?: return@withLock
                    if (recordId != null && log.recordId != recordId) return@withLock
                    runCatchingCancellable {
                        userTransactionRunner.inTransaction {
                            logbookRepository.delete(
                                FlightRecord(
                                    id = log.recordId,
                                    departureIcao = log.departureIcao,
                                    arrivalIcao = log.arrivalIcao,
                                    aircraftId = log.aircraftId,
                                    date = LocalDate.now().toString(),
                                    distanceNm = log.distanceNm,
                                ),
                            )
                            if (log.aircraftWasFlown) {
                                val on = runCatching { LocalDate.parse(log.aircraftDateFlown) }.getOrNull()
                                if (on != null) {
                                    fleetRepository.setFlown(log.aircraftId, flown = true, on = on)
                                } else {
                                    fleetRepository.setFlown(log.aircraftId, flown = true)
                                }
                            } else {
                                fleetRepository.setFlown(log.aircraftId, flown = false)
                            }
                        }
                    }.onSuccess {
                        if (undoLog === log) {
                            undoLog = null
                        }
                        log.row?.let { restore(it, log.position, log.generation) }
                    }.onFailure {
                        Log.e(TAG, "Undoing the log entry for ${log.departureIcao} failed", it)
                    }
                }
            } finally {
                undoInFlight = false
            }
        }
    }

    /**
     * Discards one route and generates a new destination for the same flight.
     *
     * Replace is not "give me another route" — pull-to-refresh does that, for
     * the whole list. It is the answer to *"this leg, but somewhere else"*: the
     * airframe and the field it is standing at are the parts the user did not
     * ask to change, so they stay and only the far end moves. Re-rolling the
     * batch's own request instead would change all three, and swiping away a
     * 737 out of Schiphol could hand back a Cessna out of Anchorage.
     *
     * So the request is narrowed to this row — [RouteMode.Specific] for its
     * airframe, its departure locked — while everything else comes from the
     * prepared batch, which keeps the replacement generated under the same
     * filters as the neighbours it lands between.
     *
     * A handful of candidates are generated rather than one, because a locked
     * departure with little in range readily returns the destination just
     * discarded, and a replace that hands back the same card reads as a broken
     * swipe. The first candidate that is somewhere else wins; if they are all
     * the same place then that is the only answer there is, and showing it
     * beats leaving a hole. If generation produces nothing at all — an airframe
     * that can reach nowhere from where it stands — the row is simply gone.
     *
     * ### The row is swapped, not removed and re-added
     *
     * The old row stays in the list until the new one exists, and then both
     * happen in a single update. It is tempting to drop it first so the card
     * leaves "under the finger", but the card has already left: the swipe
     * carried it off screen, and what removing the row actually does is close
     * the *slot*. Closing it and reopening it a few milliseconds later drags
     * every card below up and back down for no reason anybody can see, and on a
     * locked departure with little in range those milliseconds are not few.
     * Held open, the gap is simply where the replacement appears.
     *
     * The position is therefore also resolved inside the update rather than
     * before the generation, so a batch that arrived meanwhile cannot be spliced
     * at a stale index.
     */
    fun replace(row: RouteRow) {
        viewModelScope.launch {
            if (row !in listState.value.routes) return@launch

            val current = batch
            val candidates = if (current == null) {
                emptyList()
            } else {
                runCatchingCancellable {
                    buildRows(
                        current,
                        current.request.copy(
                            mode = RouteMode.Specific(row.aircraft.id),
                            lockedDepartureIcao = row.departure.icao,
                            amount = REPLACEMENT_CANDIDATES,
                        ),
                        arrivedAsReplacement = true,
                    )
                }.getOrNull().orEmpty()
            }

            val replacement = candidates.firstOrNull { it.destination.id != row.destination.id }
                ?: candidates.firstOrNull()

            // Prebuild the replacement card's map scene off the main thread before
            // swapping it in so its slide-in starts on a ready path cache.
            val canvas = cardCanvas
            val outline = worldOutline.value
            if (replacement != null && canvas != null && outline.ringCount > 0) {
                withContext(prefetchDispatcher) {
                    sceneCache.prefetch(
                        key = replacement.id,
                        arc = replacement.arc,
                        outline = outline,
                        aircraft = replacement.shape,
                        canvas = canvas,
                    )
                }
            }

            listState.update { state ->
                val position = state.routes.indexOf(row)
                if (position < 0) {
                    state
                } else {
                    state.copy(
                        routes = state.routes.toMutableList().apply {
                            if (replacement == null) removeAt(position) else set(position, replacement)
                        },
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------- generation

    private suspend fun runSelection(selected: Selection, filters: RouteFilters) {
        batch = null
        appendInFlight = false
        prefetchJob?.cancel()
        prefetchJob = null
        sceneCache.clear()
        visibleFirstRouteIndex = 0
        visibleLastRouteIndex = 0
        scrollingUp = false
        enteredRows.clear()
        listShownAtNanos = null

        val nextGeneration = listState.value.listGeneration + 1
        visibleRange.value = VisibleRouteRange(nextGeneration, IntRange.EMPTY)

        if (selected.generation == 0L ||
            (selected.mode == PlanMode.SelectedAircraft && selected.selectedAircraft == null)
        ) {
            listState.value = RouteListState(
                routes = emptyList(),
                status = PlanStatus.Idle,
                listGeneration = nextGeneration,
            )
            return
        }

        // Every path above or here empties the list atomically with the
        // generation tick so the screen receives one state instead of three.
        listState.value = RouteListState(
            routes = emptyList(),
            status = PlanStatus.Generating,
            listGeneration = nextGeneration,
        )

        val prepared = prepare(selected, filters)
        if (prepared == null) return
        batch = prepared

        val first = runCatchingCancellable { buildRows(prepared, prepared.request) }
            .onFailure { fail(it, PlanFailure.Unknown) }
            .getOrNull() ?: return

        listState.update { current ->
            current.copy(routes = first, status = PlanStatus.Ready)
        }
        prefetchAroundVisible()

        appendRequests.collect {
            // Only flip to `Appending` if the append outlasts a few frames.
            // A normal append completes in milliseconds while the user is still
            // twenty rows above the end, so adding and immediately removing the
            // footer spinner mid-fling only causes two extra LazyColumn relayouts.
            try {
                coroutineScope {
                    val indicatorJob = launch {
                        delay(APPEND_INDICATOR_DELAY_MILLIS)
                        listState.update { current ->
                            if (current.status == PlanStatus.Ready) {
                                current.copy(status = PlanStatus.Appending)
                            } else {
                                current
                            }
                        }
                    }
                    try {
                        val request = if (selected.mode == PlanMode.NotFlown) {
                            val freshFleet = withContext(defaultDispatcher) {
                                runCatchingCancellable { fleetRepository.fleet() }
                            }.onFailure { Log.w(TAG, "Refreshing fleet for Not Flown append failed", it) }
                                .getOrNull()
                            if (freshFleet != null) prepared.request.copy(fleet = freshFleet) else prepared.request
                        } else {
                            prepared.request
                        }
                        val more = runCatchingCancellable { buildRows(prepared, request) }
                            .onFailure { Log.w(TAG, "Appending a batch failed; keeping what is shown", it) }
                            .getOrNull()
                            .orEmpty()
                        indicatorJob.cancel()
                        if (more.isNotEmpty()) {
                            listState.update { current ->
                                current.copy(
                                    routes = current.routes + more,
                                    status = PlanStatus.Ready,
                                )
                            }
                            prefetchAroundVisible()
                        } else if (listState.value.status == PlanStatus.Appending) {
                            listState.update { it.copy(status = PlanStatus.Ready) }
                        }
                    } finally {
                        indicatorJob.cancel()
                    }
                }
            } finally {
                appendInFlight = false
            }
        }
    }

    private suspend fun prepare(selected: Selection, filters: RouteFilters): Batch? {
        val index = runCatchingCancellable { indexProvider.get() }
            .onFailure { fail(it, PlanFailure.IndexUnavailable) }
            .getOrNull() ?: return null

        // Guarded like every other repository call here, and for a sharper reason
        // than tidiness: this runs inside the *single* collector that drives all
        // generation, so an exception escaping it kills that coroutine — no later
        // mode change, filter change or refresh would ever produce a batch again —
        // and with no handler on `viewModelScope` it takes the process with it.
        val existing = runCatchingCancellable { fleetRepository.fleet() }
            .onFailure { fail(it, PlanFailure.Unknown) }
            .getOrNull() ?: return null

        // **Seed here, on first run.** `seedIfEmpty` is documented as "seeds the
        // starter fleet on first run" and was wired to nothing that runs on a
        // first run: the only caller was the on-device self-check, which lives
        // behind Settings. So a genuinely fresh install opened on the Plan screen,
        // found no airframes and showed "your fleet is empty" — an error about a
        // state the app is supposed to set up for itself, reachable only by
        // visiting a diagnostic screen the user has no reason to know about.
        //
        // This is the right place rather than `Application.onCreate` or a startup
        // Initializer, both of which spend the cold-start budget on every launch
        // to fix the first one. Generation already waits on the airport index and
        // already runs off the main thread, so the seed rides along on a path that
        // is behind the first frame by construction — and `seedIfEmpty` is a
        // no-op the moment any airframe exists, which is every launch after this.
        val airframes = if (existing.isEmpty()) {
            runCatchingCancellable {
                fleetRepository.seedIfEmpty()
                fleetRepository.fleet()
            }.onFailure { fail(it, PlanFailure.Unknown) }.getOrNull() ?: return null
        } else {
            existing
        }

        // Still empty after seeding is a real failure — the seed asset is missing
        // or unreadable — and it keeps its own message rather than being retried.
        if (airframes.isEmpty()) {
            listState.update { it.copy(status = PlanStatus.Failed(PlanFailure.FleetEmpty)) }
            return null
        }

        val mode = when (selected.mode) {
            PlanMode.Any -> RouteMode.AllAircraft
            PlanMode.NotFlown -> RouteMode.NotFlownOnly
            // Unreachable with a null airframe: runSelection returns early above.
            PlanMode.SelectedAircraft -> RouteMode.Specific(selected.selectedAircraft!!.id)
        }

        return Batch(
            index = index,
            generator = RouteGenerator(index, dispatcher = defaultDispatcher),
            request = RouteRequest(
                mode = mode,
                fleet = airframes,
                amount = DEFAULT_ROUTE_BATCH,
                lockedDepartureIcao = selected.lockedDeparture?.icao,
                minDistanceNm = filters.minDistanceNm.takeIf { it > 0 },
                requireHardSurface = filters.requireHardSurface,
                icaoOnly = filters.icaoOnly,
                scheduledServiceOnly = filters.scheduledServiceOnly,
            ),
        )
    }

    /**
     * Turns generated routes into rows the card can draw without further work.
     *
     * The entire pipeline runs on [defaultDispatcher] so slot deduplication,
     * airport row mapping, and arc sampling never hop back onto the main thread
     * mid-fling. The airport text is fetched by **id, in one query for the whole
     * batch** — the in-memory index carries no names, and asking per route would
     * be a hundred round trips for one screen.
     */
    private suspend fun buildRows(
        current: Batch,
        request: RouteRequest,
        arrivedAsReplacement: Boolean = false,
    ): List<RouteRow> = withContext(defaultDispatcher) {
        val generated = current.generator.generate(request)
        if (generated.isEmpty()) return@withContext emptyList()

        val slots = LinkedHashSet<Int>(generated.size * 2)
        for (route in generated) {
            slots += route.departureSlot
            slots += route.destinationSlot
        }
        val slotList = slots.toIntArray()
        val ids = slotList.map { current.index.idOf(it) }
        val airportsById = airportRepository.airportsByIdMap(ids)

        val bySlot = HashMap<Int, Airport>(slotList.size)
        slotList.forEachIndexed { position, slot ->
            airportsById[ids[position]]?.let { bySlot[slot] = it }
        }

        generated.mapNotNull { route -> toRow(route, bySlot, arrivedAsReplacement) }
    }

    private fun toRow(
        route: GeneratedRoute,
        bySlot: Map<Int, Airport>,
        arrivedAsReplacement: Boolean,
    ): RouteRow? {
        // A missing display row means the index and the database disagree, which
        // is a dataset defect rather than a user-facing one. Dropping the route
        // is better than showing a card with a blank airport on it.
        val departure = bySlot[route.departureSlot] ?: return null
        val destination = bySlot[route.destinationSlot] ?: return null
        return RouteRow(
            id = rowIds.incrementAndGet(),
            aircraft = route.aircraft,
            departure = departure,
            destination = destination,
            distanceNm = route.distanceNm,
            flightTime = GreatCircle.flightTime(
                distanceNm = route.distanceNm.toDouble(),
                cruiseSpeedKt = route.aircraft.cruiseSpeedKt,
            ),
            departureRunwayFt = route.departureRunwayFt,
            destinationRunwayFt = route.destinationRunwayFt,
            arc = RouteArc.sampleGeographic(
                depLat = departure.latitude,
                depLon = departure.longitude,
                destLat = destination.latitude,
                destLon = destination.longitude,
                samples = RouteArc.CARD_SAMPLES,
            ),
            arrivedAsReplacement = arrivedAsReplacement,
        )
    }

    private fun fail(cause: Throwable, reason: PlanFailure) {
        Log.e(TAG, "Route generation failed ($reason)", cause)
        listState.update { it.copy(status = PlanStatus.Failed(reason)) }
    }

    // ------------------------------------------------------------------ search

    private val airportQuery = MutableStateFlow("")
    private val aircraftQuery = MutableStateFlow("")

    /**
     * Ranked airports for the departure picker.
     *
     * The ranking, debouncing and re-rank-on-index-ready logic lives in
     * [com.github.daanbouwman.flightplanner.search.rankedAirportResults] — moved
     * there once [com.github.daanbouwman.flightplanner.ui.logbook.LogbookViewModel]
     * needed the same thing twice over for its own add-flight sheet.
     */
    val airportResults: StateFlow<List<Airport>> =
        rankedAirportResults(
            viewModelScope,
            airportQuery,
            indexProvider,
            airportRepository,
            defaultDispatcher,
            stopTimeoutMillis = STOP_TIMEOUT_MILLIS,
        )

    val aircraftResults: StateFlow<List<AircraftSpec>> =
        rankedAircraftResults(viewModelScope, aircraftQuery, fleet, defaultDispatcher, stopTimeoutMillis = STOP_TIMEOUT_MILLIS)

    /**
     * Whether the departure picker can rank by name, and if not, why.
     *
     * Exposed beside [airportResults] rather than folded into [uiState] for the
     * same reason [worldOutline] is: it changes a handful of times early in the
     * process's life and only the picker reads it, so putting it in the state a
     * fifty-row list recomposes from would spend every batch on it.
     */
    val searchScope: StateFlow<SearchScope> =
        airportSearchScope(viewModelScope, airportRepository, stopTimeoutMillis = STOP_TIMEOUT_MILLIS)

    fun setAirportQuery(query: String) {
        airportQuery.value = query
    }

    fun setAircraftQuery(query: String) {
        aircraftQuery.value = query
    }

    /**
     * Rebuilds the airport name index after a failed build.
     *
     * The repository treats `Failed` as a legitimate starting point and makes the
     * call idempotent, so this is safe to hammer: a build already in flight, or
     * one that has already succeeded, ignores it. That is what lets the picker
     * offer a plain Retry without tracking whether one is already running.
     *
     * That reasoning covers the repository and not the line above it: if the
     * *airport* index is what failed to load, `prepareNameIndex` is never
     * reached, the state stays `Failed`, and the button changes nothing on
     * screen however often it is pressed. Nothing here can fix that — but a
     * silent failure and a dead button look identical in a bug report, so say
     * which one it was.
     */
    fun retryNameSearch() {
        viewModelScope.launch {
            runCatchingCancellable { airportRepository.prepareNameIndex(indexProvider.get()) }
                .onFailure { Log.w(TAG, "Retrying the airport name index failed", it) }
        }
    }

    internal companion object {
        /**
         * How many destinations [replace] generates to choose one from. Small,
         * because the only thing the spares buy is a way past the destination
         * just discarded, and a route is a binary search plus a bounded scan —
         * eight of them do not cost a frame.
         */
        private const val REPLACEMENT_CANDIDATES = 8

        /** Matches Plan B+'s other scroll-driven signals — long enough to skip a fling, short enough to feel live. */
        private const val VISIBLE_ICAO_DEBOUNCE_MILLIS = 300L

        /**
         * Matches `SkeletonDelayMillis`: an append that finishes faster than this
         * never toggles the bottom spinner in and out of the list mid-fling.
         */
        const val APPEND_INDICATOR_DELAY_MILLIS = 150L

        /** NOAA's documented ceiling per request; also what docs/PLAN.md's "chunk by 50" specifies. */
        private const val WEATHER_BATCH_SIZE = 50

        /**
         * How long after a failed chunk the visible stations are asked about again.
         * Long enough for a dropped connection to come back and to not hammer a
         * provider that is refusing; short enough that a list the user is still
         * reading resolves while they are reading it.
         */
        private const val WEATHER_RETRY_DELAY_MILLIS = 30_000L

        /** Upcoming cards prefetched ahead of the viewport during a downward fling. */
        private const val SCENE_PREFETCH_AHEAD = 20

        /** Recently passed cards kept warm for an upward flick. */
        private const val SCENE_PREFETCH_BEHIND = 6

        /** Parallel scene builders on `defaultDispatcher` — fast enough to beat a 120 Hz fling without starving RenderThread. */
        private const val SCENE_PREFETCH_CONCURRENCY = 2

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
