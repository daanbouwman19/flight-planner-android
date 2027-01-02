package com.github.daanbouwman.flightplanner.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.Density
import com.github.daanbouwman.flightplanner.aircraftart.AircraftShape
import com.github.daanbouwman.flightplanner.mapscene.RouteMapScene
import com.github.daanbouwman.flightplanner.mapscene.routeMapScene
import com.github.daanbouwman.flightplanner.routing.GeoArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline

/**
 * The measured canvas geometry a [RouteMap] draws into.
 *
 * Immutable value key: every standard route card in a vertical list has the
 * same width, height, density and top inset, so once the first card draws,
 * [RouteMapCache.prefetch] can project and build upcoming cards' scenes on a
 * background dispatcher ahead of a fast fling.
 */
@Immutable
data class RouteMapCanvas(
    val width: Float,
    val height: Float,
    val density: Float,
    val topInsetPx: Float,
) {
    /** True when the dimensions and density can produce a non-empty scene. */
    val isValid: Boolean
        get() = width.isFinite() && height.isFinite() && density.isFinite() && topInsetPx.isFinite() &&
            width > 0f && height > 0f && density > 0f && topInsetPx >= 0f
}

/**
 * LRU cache of prebuilt route-map scenes so a scrolling list of [RouteMap]s
 * does not project the 1:50m world outline and build tens of thousands of path
 * vertices on the UI thread as cards enter the viewport.
 *
 * Follows the same concurrency contract as the watch's `WatchSceneCache`:
 *
 * - **Lookups and stores take a short lock; building never does.** A background
 *   prefetch never blocks the UI thread looking up another card.
 * - **A key is prefetched at most once at a time.** Overlapping prefetch jobs
 *   skip any card already cached or currently being built.
 * - **A miss on the UI thread builds immediately rather than waiting** on an
 *   in-flight background build, so a card never flashes blank or pops in late.
 * - **`clear` advances an epoch** so a background build left over from a
 *   replaced list is discarded rather than stored into the fresh cache.
 *
 * `RouteMapScene` stays internal to `:core:designsystem` and `:core:mapscene`;
 * callers in `:app` only pass routing/aircraft values and [RouteMapCanvas].
 */
@Stable
class RouteMapCache(
    capacity: Int = DEFAULT_CAPACITY,
) {
    private val cache = SceneLruCache<RouteMapScene>(capacity = capacity) { arc, outline, aircraft, canvas ->
        routeMapScene(
            arc = arc,
            outline = outline,
            width = canvas.width,
            height = canvas.height,
            density = Density(canvas.density),
            topInsetPx = canvas.topInsetPx,
            aircraft = aircraft,
        )
    }

    /** The most recent valid canvas geometry observed by a [RouteMap] drawing through this cache. */
    @Volatile
    var lastCanvas: RouteMapCanvas? = null
        private set

    /**
     * Optional observer called whenever a [RouteMap] draws at a canvas geometry
     * different from [lastCanvas]. Invoked from the draw cache phase, so the
     * listener must be non-blocking (for example, launching a background prefetch).
     */
    @Volatile
    var onCanvasChanged: ((RouteMapCanvas) -> Unit)? = null

    /**
     * Builds and stores the scene for [key] on the calling thread (intended for a
     * background dispatcher) unless it is already cached or currently being built.
     *
     * [key] must uniquely identify the `(arc, aircraft)` pair for the lifetime of
     * the current cache contents (for example, `RouteRow.id`).
     */
    fun prefetch(
        key: Long,
        arc: GeoArc,
        outline: WorldOutline,
        aircraft: AircraftShape?,
        canvas: RouteMapCanvas,
    ) {
        if (!canvas.isValid) return
        cache.prefetch(key, arc, outline, aircraft, canvas)
    }

    /** Drops all cached scenes; call when the backing list is replaced. */
    fun clear() {
        cache.clear()
    }

    /**
     * Returns the cached scene for [key] at [canvas], building it synchronously
     * on a miss. Also reports [canvas] to [onCanvasChanged] when it changes.
     */
    internal fun getOrBuild(
        key: Long,
        arc: GeoArc,
        outline: WorldOutline,
        aircraft: AircraftShape?,
        canvas: RouteMapCanvas,
    ): RouteMapScene? {
        if (!canvas.isValid) return null
        if (lastCanvas != canvas) {
            lastCanvas = canvas
            onCanvasChanged?.invoke(canvas)
        }
        return cache.get(key, arc, outline, aircraft, canvas)
    }

    companion object {
        /**
         * Holds the visible screenful, a generous downward-fling lookahead
         * window, and recently passed cards for upward flicks (~3 MB native
         * path memory at average route complexity).
         */
        const val DEFAULT_CAPACITY: Int = 40
    }
}

/**
 * Generic backing LRU cache, split out so unit tests in `:core:designsystem` can
 * verify hit/miss, concurrent deduplication, eviction and epoch invalidation on
 * the JVM without constructing Skia `Path`s.
 */
internal class SceneLruCache<S : Any>(
    private val capacity: Int,
    private val build: (GeoArc, WorldOutline, AircraftShape?, RouteMapCanvas) -> S?,
) {
    init {
        require(capacity > 0) { "A scene cache needs room for at least one scene, was $capacity" }
    }

    private data class CacheKey(
        val key: Long,
        val outline: WorldOutline,
        val canvas: RouteMapCanvas,
    )

    /** Wraps the built result so a legitimate `null` ("nothing to draw") is cached too. */
    private class Built<S : Any>(val scene: S?)

    /** Access-ordered LRU table. Guarded by itself. */
    private val entries = object : LinkedHashMap<CacheKey, Built<S>>(capacity + 1, 1f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Built<S>>?): Boolean =
            size > capacity
    }

    /** Keys currently being built on some thread. Guarded by [entries]. */
    private val building = HashSet<CacheKey>()

    /** Bumped by [clear] so in-flight builds from a discarded list are not stored. Guarded by [entries]. */
    private var epoch: Long = 0L

    fun get(
        key: Long,
        arc: GeoArc,
        outline: WorldOutline,
        aircraft: AircraftShape?,
        canvas: RouteMapCanvas,
    ): S? {
        val cacheKey = CacheKey(key, outline, canvas)
        val claimed: Boolean
        val buildEpoch: Long
        synchronized(entries) {
            entries[cacheKey]?.let { return it.scene }
            claimed = building.add(cacheKey)
            buildEpoch = epoch
        }
        return buildAndStore(cacheKey, claimed, buildEpoch, arc, outline, aircraft, canvas).scene
    }

    fun prefetch(
        key: Long,
        arc: GeoArc,
        outline: WorldOutline,
        aircraft: AircraftShape?,
        canvas: RouteMapCanvas,
    ) {
        val cacheKey = CacheKey(key, outline, canvas)
        val buildEpoch: Long
        synchronized(entries) {
            if (entries[cacheKey] != null || !building.add(cacheKey)) return
            buildEpoch = epoch
        }
        buildAndStore(cacheKey, claimed = true, buildEpoch, arc, outline, aircraft, canvas)
    }

    fun clear() {
        synchronized(entries) {
            epoch++
            entries.clear()
            building.clear()
        }
    }

    private fun buildAndStore(
        cacheKey: CacheKey,
        claimed: Boolean,
        buildEpoch: Long,
        arc: GeoArc,
        outline: WorldOutline,
        aircraft: AircraftShape?,
        canvas: RouteMapCanvas,
    ): Built<S> {
        var stillClaimed = claimed
        return try {
            val built = Built(build(arc, outline, aircraft, canvas))
            synchronized(entries) {
                if (epoch != buildEpoch) {
                    stillClaimed = false
                    return built
                }
                if (stillClaimed) {
                    building.remove(cacheKey)
                    stillClaimed = false
                }
                entries.getOrPut(cacheKey) { built }
            }
        } finally {
            if (stillClaimed) {
                synchronized(entries) {
                    if (epoch == buildEpoch) building.remove(cacheKey)
                }
            }
        }
    }
}
