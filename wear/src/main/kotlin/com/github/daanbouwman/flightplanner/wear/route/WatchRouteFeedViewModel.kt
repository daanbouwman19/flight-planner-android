package com.github.daanbouwman.flightplanner.wear.route

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.daanbouwman.flightplanner.mapscene.RouteMapScene
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.routing.AirportIndex
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.wear.data.WearAirportData
import com.github.daanbouwman.flightplanner.wear.handoff.HandoffResult
import com.github.daanbouwman.flightplanner.wear.handoff.PhoneHandoff
import com.github.daanbouwman.flightplanner.wear.map.WatchFace
import com.github.daanbouwman.flightplanner.wear.map.WatchSceneCache
import com.github.daanbouwman.flightplanner.wear.map.WatchSceneSource
import com.github.daanbouwman.flightplanner.wear.map.watchRouteScene
import com.github.daanbouwman.flightplanner.wear.tile.DailyChallengeTileSource
import com.github.daanbouwman.flightplanner.wear.tile.DailyChallengeTileState
import com.github.daanbouwman.flightplanner.wear.weather.WatchMetarCache
import com.github.daanbouwman.flightplanner.wear.weather.WatchMetarLookup
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.random.Random

/**
 * The route feed's state, and the two things the wearer can do to it: swipe to
 * the next route, and tap to open one on the phone.
 *
 * It also owns the faces' map scenes ([scenes]), and builds them ahead of the
 * wearer on [generatorDispatcher]: the first page's before the feed is shown,
 * then the settled page, one behind and two ahead, every time the pager comes
 * to rest. See [WatchSceneCache] for why, and for what happens when a flick
 * outruns it.
 *
 * The primary constructor takes its reads as functions and is `internal`, so
 * `WatchRouteFeedViewModelTest` drives it against an in-memory index with no
 * assets and no paired phone; the `@Inject` secondary maps the graph's types
 * onto them. That is the shape `:app`'s `DailyChallengeSource` and
 * `LaunchViewModel` both have. [buildScene] is a seam of the same kind, so the
 * test can count which faces get built without a renderer.
 */
@HiltViewModel
class WatchRouteFeedViewModel internal constructor(
    private val loadIndex: suspend () -> AirportIndex,
    private val loadFleet: suspend () -> List<AircraftSpec>,
    private val loadOutline: suspend () -> WorldOutline,
    private val handoff: suspend (WatchRouteCard) -> HandoffResult,
    private val generatorDispatcher: CoroutineDispatcher,
    buildScene: (WatchRouteCard, WorldOutline, WatchFace) -> RouteMapScene? = ::watchRouteScene,
    private val random: Random = Random.Default,
    private val flightRulesFor: suspend (List<String>) -> WatchMetarLookup = { WatchMetarLookup.Empty },
    private val loadChallenge: suspend () -> DailyChallengeTileState = { DailyChallengeTileState.Unavailable },
) : ViewModel() {

    @Inject
    constructor(
        data: WearAirportData,
        phone: PhoneHandoff,
        metarCache: WatchMetarCache,
        challengeSource: DailyChallengeTileSource,
    ) : this(
        loadIndex = data::index,
        loadFleet = data::fleet,
        loadOutline = data::outline,
        handoff = { card -> phone.open(card.asHandoff()) },
        generatorDispatcher = Dispatchers.Default,
        flightRulesFor = metarCache::flightRulesFor,
        loadChallenge = challengeSource::load,
    )

    private val _state = MutableStateFlow<WatchRouteFeedState>(WatchRouteFeedState.Loading)
    val state: StateFlow<WatchRouteFeedState> = _state.asStateFlow()

    /**
     * What to say about the last tap.
     *
     * A `SharedFlow` and not part of [state], because it is an event rather than
     * a condition: the same message twice in a row is two separate things
     * happening, and a state would collapse them into one. `DROP_OLDEST` on a
     * buffer of one, so a wearer tapping faster than the phone answers sees the
     * newest outcome rather than a queue draining behind them.
     */
    private val _handoffs = MutableSharedFlow<HandoffResult>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val handoffs: Flow<HandoffResult> = _handoffs.asSharedFlow()

    private var feed: WatchRouteFeed? = null

    /** The in-flight top-up, so that two settles in a row do not start two. */
    private var topUp: Job? = null

    private val sceneCache = WatchSceneCache(build = buildScene)

    /**
     * Where each face's map comes from: built here ahead of time, or — on a
     * miss — built by the draw that asked, with the same function.
     */
    internal val scenes: WatchSceneSource = WatchSceneSource(sceneCache::get)

    // The face and the page the wearer last came to rest on. Both are written
    // and read on the main thread only: by the composition's callbacks and by
    // `load`, which resumes on the main thread between its suspensions.
    private var face: WatchFace? = null
    private var settledPage = 0

    /**
     * Serialises background scene prefetches so rapid flicks never fan out
     * concurrent 40k-point `projectOutline` builds across all watch CPU cores.
     */
    private val prefetchDispatcher = generatorDispatcher.limitedParallelism(1)

    /** The in-flight scene prefetch; a newer settle replaces it. */
    private var prefetch: Job? = null

    /** Debounced METAR lookup for the settled page; a newer settle replaces it. */
    private var metarJob: Job? = null

    /** Pending tile focus request arriving before the initial feed finished loading. */
    private var pendingChallengeFocus = false
    private var focusJob: Job? = null

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val index = read { loadIndex() } ?: return fail()
        val fleet = read { loadFleet() } ?: return fail()
        val outline = read { loadOutline() } ?: return fail()
        if (fleet.isEmpty()) return fail()

        val source = WatchRouteFeed(index, fleet, generatorDispatcher, random = random)
        feed = source
        val first = read { source.nextBatch() } ?: return fail()
        if (first.isEmpty()) return fail()

        // The first face's map, before the feed is shown: otherwise the first
        // frame of the feed is also the frame that builds it. The face has
        // normally been measured by now — the loading screen fills it while the
        // assets are read — and if it has not, the first draw builds the map as
        // any miss does. The two pages after it follow, below.
        face?.let { measured ->
            withContext(prefetchDispatcher) { read { sceneCache.prefetch(first.first(), outline, measured) } }
        }
        _state.value = WatchRouteFeedState.Ready(first, outline)
        if (pendingChallengeFocus) {
            applyChallengeFocus()
        } else {
            prefetchAround(settledPage)
            scheduleMetarFetch(settledPage)
        }
    }

    /**
     * Called once the face has been laid out, with its size and density — the
     * two things a map scene is built for besides its route. Until then nothing
     * can be prefetched.
     *
     * The same face reported again — a recreated activity, a re-laid-out root —
     * simply prefetches again, with no guard against it: every page in the
     * window is then a hit or already being built, which the cache skips, so a
     * repeat costs four look-ups and builds nothing.
     */
    internal fun onFaceMeasured(face: WatchFace) {
        if (face.extentPx <= 0 || !face.density.isFinite() || face.density <= 0f) return
        this.face = face
        prefetchAround(settledPage)
    }

    /**
     * Called as the wearer settles on a page, so the feed can stay ahead of them.
     *
     * The pager reports the page it has come to rest on rather than every frame
     * of the swipe: a top-up started mid-flick would be racing the wearer's
     * thumb for no benefit, since a batch is sub-millisecond work and four pages
     * of headroom is a long time at swiping speed. The maps around the page are
     * started on the same signal, for the same reason.
     */
    fun onPageSettled(page: Int) {
        settledPage = page
        prefetchAround(page)
        scheduleMetarFetch(page)

        val ready = _state.value as? WatchRouteFeedState.Ready ?: return
        val source = feed ?: return
        if (page < ready.routes.size - WatchRouteFeed.PREFETCH_MARGIN) return
        if (topUp?.isActive == true) return

        topUp = viewModelScope.launch {
            val more = read { source.nextBatch() } ?: return@launch
            if (more.isEmpty()) return@launch
            // Re-read rather than closing over `ready`: the append has to land on
            // whatever the state is now, and nothing else writes a Ready state
            // that this could be stale against — but reading it here keeps that
            // true if something ever does.
            val current = _state.value as? WatchRouteFeedState.Ready ?: return@launch
            val sizeBefore = current.routes.size
            _state.value = current.copy(routes = current.routes + more)
            // Only restart prefetch when the append actually unlocked pages in the current window.
            if (settledPage + PREFETCH_OFFSETS.max() >= sizeBefore) {
                prefetchAround(settledPage)
            }
        }
    }

    /** Places Today's Challenge at page 0 and signals the pager to scroll there. */
    fun focusChallenge() {
        pendingChallengeFocus = true
        if (_state.value !is WatchRouteFeedState.Ready) return
        focusJob?.cancel()
        focusJob = viewModelScope.launch { applyChallengeFocus() }
    }

    private suspend fun applyChallengeFocus() {
        pendingChallengeFocus = false
        val challenge = (read { loadChallenge() } as? DailyChallengeTileState.Ready)?.card ?: return
        val beforePrefetch = _state.value as? WatchRouteFeedState.Ready ?: return
        face?.let { measured ->
            withContext(prefetchDispatcher) { read { sceneCache.prefetch(challenge, beforePrefetch.outline, measured) } }
        }
        // Re-read after the suspension: a top-up append or a METAR update that
        // landed while the scene was prefetching must survive this write.
        val latest = _state.value as? WatchRouteFeedState.Ready ?: return
        val updatedRoutes = listOf(challenge) + latest.routes.filterNot { it.key() == challenge.key() }
        _state.value = latest.copy(
            routes = updatedRoutes,
            focusRequestVersion = latest.focusRequestVersion + 1,
        )
        settledPage = 0
        prefetchAround(0)
        scheduleMetarFetch(0)
    }

    private fun scheduleMetarFetch(page: Int) {
        metarJob?.cancel()
        val ready = _state.value as? WatchRouteFeedState.Ready ?: return
        val route = ready.routes.getOrNull(page) ?: return
        val codes = listOf(route.departureIcao, route.destinationIcao)
        metarJob = viewModelScope.launch {
            delay(METAR_SETTLE_DELAY_MS)
            val lookup = read { flightRulesFor(codes) } ?: return@launch
            if (lookup.resolvedStations.isEmpty()) return@launch
            val current = _state.value as? WatchRouteFeedState.Ready ?: return@launch
            // Replace, not merge, for every station the lookup resolved: one that
            // now reports no rule must lose the badge it had. A station that failed
            // to resolve keeps its last known rule.
            val updated = (current.metarRules - lookup.resolvedStations) + lookup.rules
            if (updated != current.metarRules) {
                _state.value = current.copy(metarRules = updated)
            }
        }
    }

    /**
     * Builds the maps for [page] and the pages either side of it — the one on
     * screen, the next, the previous, the one after next, in the order a wearer
     * is likely to need them — on [generatorDispatcher].
     *
     * A newer call cancels this one between builds, so a rotary flick through
     * ten pages does not leave a queue of maps for pages already passed. A build
     * already running finishes and is kept; it may be the page swiped back to.
     * The newer call skips that page rather than build it a second time beside
     * it — see [WatchSceneCache.prefetch] — which is what makes relaunching on
     * the same page, as start-up and every top-up do, cost nothing.
     */
    private fun prefetchAround(page: Int) {
        val ready = _state.value as? WatchRouteFeedState.Ready ?: return
        val face = face ?: return
        prefetch?.cancel()
        prefetch = viewModelScope.launch(prefetchDispatcher) {
            for (offset in PREFETCH_OFFSETS) {
                val route = ready.routes.getOrNull(page + offset) ?: continue
                ensureActive()
                read { sceneCache.prefetch(route, ready.outline, face) }
            }
        }
    }

    /**
     * Asks the phone to open [card].
     *
     * Deliberately fire-and-forget from the composable's point of view: the
     * answer arrives on [handoffs] rather than as a returned value, so a tap
     * never blocks the face and a wearer who swipes on before the phone answers
     * still gets told what happened.
     */
    fun openOnPhone(card: WatchRouteCard) {
        viewModelScope.launch {
            _handoffs.emit(read { handoff(card) } ?: HandoffResult.Failed)
        }
    }

    private fun fail() {
        _state.value = WatchRouteFeedState.Unavailable
    }

    /**
     * Runs [block], returning null if it threw.
     *
     * Every read here is guarded for the same reason `:app`'s widget sources
     * are: a watch face that crashes is a watch face the wearer sees the
     * launcher instead of, and the honest answer to an asset that will not read
     * is [WatchRouteFeedState.Unavailable] — which at least says so. Cancellation
     * is rethrown; it means the ViewModel is going away, not that a read failed.
     *
     * Logged as well as swallowed: a failure here empties the whole app, and a
     * silent one leaves nothing in a bug report but "it says there are no
     * routes".
     */
    private inline fun <T> read(block: () -> T): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        Log.w(TAG, "A route-feed read failed", failure)
        null
    }

    private companion object {
        const val TAG = "WatchRouteFeed"
        const val METAR_SETTLE_DELAY_MS = 400L

        /**
         * The pages whose maps are built around a settled one, nearest need
         * first: itself (normally already built, by the draw that showed it),
         * the next — a swipe up is the common gesture — the one before, and the
         * one after next, for a quick double flick. Four, inside the cache's six.
         */
        val PREFETCH_OFFSETS = intArrayOf(0, 1, -1, 2)
    }
}
