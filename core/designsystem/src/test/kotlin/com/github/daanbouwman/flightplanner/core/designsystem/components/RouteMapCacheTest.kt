package com.github.daanbouwman.flightplanner.core.designsystem.components

import com.github.daanbouwman.flightplanner.routing.RouteArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import io.kotest.matchers.shouldBe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test

class RouteMapCacheTest {

    private val arc = RouteArc.sampleGeographic(52.31, 4.76, 40.64, -73.78, samples = 8)
    private val outlineA = WorldOutline(
        lon = floatArrayOf(0f, 10f, 10f, 0f, 0f),
        lat = floatArrayOf(0f, 0f, 10f, 10f, 0f),
        ringStart = intArrayOf(0, 5),
    )
    private val outlineB = WorldOutline(
        lon = floatArrayOf(20f, 30f, 30f, 20f, 20f),
        lat = floatArrayOf(0f, 0f, 10f, 10f, 0f),
        ringStart = intArrayOf(0, 5),
    )
    private val canvas = RouteMapCanvas(width = 1000f, height = 540f, density = 3f, topInsetPx = 64f)

    @Test
    fun `prefetch populates the cache so a subsequent get does not rebuild`() {
        val builds = AtomicInteger(0)
        val cache = SceneLruCache(capacity = 4) { _, _, _, c ->
            "scene-${builds.incrementAndGet()}-${c.width.toInt()}"
        }

        cache.prefetch(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        val first = cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        val second = cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)

        builds.get() shouldBe 1
        first shouldBe "scene-1-1000"
        second shouldBe first
    }

    @Test
    fun `a different outline or canvas size misses cleanly`() {
        val builds = AtomicInteger(0)
        val cache = SceneLruCache(capacity = 4) { _, _, _, _ -> "scene-${builds.incrementAndGet()}" }

        val a = cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        val b = cache.get(key = 1L, arc = arc, outline = outlineB, aircraft = null, canvas = canvas)
        val taller = cache.get(
            key = 1L,
            arc = arc,
            outline = outlineA,
            aircraft = null,
            canvas = canvas.copy(height = 600f),
        )

        builds.get() shouldBe 3
        a shouldBe "scene-1"
        b shouldBe "scene-2"
        taller shouldBe "scene-3"
    }

    @Test
    fun `null results are remembered instead of rebuilt on every draw`() {
        val builds = AtomicInteger(0)
        val cache = SceneLruCache<String>(capacity = 4) { _, _, _, _ ->
            builds.incrementAndGet()
            null
        }

        cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas) shouldBe null
        cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas) shouldBe null

        builds.get() shouldBe 1
    }

    @Test
    fun `least recently used entry is evicted when capacity is exceeded`() {
        val builds = AtomicInteger(0)
        val cache = SceneLruCache(capacity = 2) { _, _, _, _ -> "scene-${builds.incrementAndGet()}" }

        cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        cache.get(key = 2L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        // Touch key 1 so key 2 becomes least recently used.
        cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        cache.get(key = 3L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)

        builds.get() shouldBe 3
        // Key 1 is still cached; key 2 was evicted and must rebuild.
        cache.get(key = 1L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        builds.get() shouldBe 3
        cache.get(key = 2L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        builds.get() shouldBe 4
    }

    @Test
    fun `overlapping prefetch skips a key already being built`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val builds = AtomicInteger(0)
        val cache = SceneLruCache(capacity = 4) { _, _, _, _ ->
            builds.incrementAndGet()
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            "scene"
        }

        val worker = thread {
            cache.prefetch(key = 7L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        }
        entered.await(5, TimeUnit.SECONDS) shouldBe true

        // Second prefetch for the same key returns immediately without building.
        cache.prefetch(key = 7L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        builds.get() shouldBe 1

        release.countDown()
        worker.join(5_000)
        builds.get() shouldBe 1
    }

    @Test
    fun `clear discards an in-flight build from the replaced list`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val builds = AtomicInteger(0)
        val cache = SceneLruCache(capacity = 4) { _, _, _, _ ->
            val id = builds.incrementAndGet()
            if (id == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            "scene-$id"
        }

        val worker = thread {
            cache.prefetch(key = 9L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas)
        }
        entered.await(5, TimeUnit.SECONDS) shouldBe true

        cache.clear()
        release.countDown()
        worker.join(5_000)

        // The stale build from before `clear()` must not have been stored.
        cache.get(key = 9L, arc = arc, outline = outlineA, aircraft = null, canvas = canvas) shouldBe "scene-2"
        builds.get() shouldBe 2
    }

    @Test
    fun `RouteMapCanvas validates finite positive dimensions`() {
        canvas.isValid shouldBe true
        canvas.copy(width = 0f).isValid shouldBe false
        canvas.copy(height = -1f).isValid shouldBe false
        canvas.copy(density = Float.NaN).isValid shouldBe false
        canvas.copy(topInsetPx = -1f).isValid shouldBe false
        canvas.copy(topInsetPx = 0f).isValid shouldBe true
    }
}
