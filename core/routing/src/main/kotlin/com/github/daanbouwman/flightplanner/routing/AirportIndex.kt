package com.github.daanbouwman.flightplanner.routing

import com.github.daanbouwman.flightplanner.model.AirportSizeClass
import kotlin.math.cos
import kotlin.math.sin

/**
 * Every planning-usable airport, held in memory as a struct of arrays.
 *
 * This holds only what route generation needs, and every field is a primitive.
 * Names, municipalities, countries, elevations and runway counts are *not* here:
 * they are display data, they are never read in the sampling loop, and fetching
 * them at startup dominated the load. Reading a column out of SQLite costs about
 * 11 ms per 24,000 rows for a number and about 30 ms for text, so the difference
 * between "what the generator needs" and "everything about an airport" is the
 * difference between a fast start and a visible stall. Display fields are loaded
 * on demand for the handful of airports actually shown.
 *
 * **Rows are sorted ascending by [longestRunwayFt], and that ordering is
 * load-bearing** — [firstSlotWithRunway] binary-searches it, which turns
 * "airports this aircraft can use" into an O(log n) slice rather than a scan.
 *
 * **The arrays are `internal`; other modules read through the per-slot
 * accessors.** A primitive array is mutable and a public one is a hole in every
 * invariant above: one `index.longestRunwayFt[slot] = 0` from a screen would
 * silently break the binary search for the rest of the process, and the compiler
 * cannot see it. The accessors cost nothing after inlining and are the whole
 * API a consumer outside this module needs — the sampling loop, which does want
 * the arrays, lives here.
 */
class AirportIndex internal constructor(
    val size: Int,
    /** Upstream airport id, for joining to display data. */
    internal val ids: IntArray,
    /** Four-character codes packed via [IcaoCode]. */
    internal val codes: IntArray,
    internal val latDeg: DoubleArray,
    internal val lonDeg: DoubleArray,
    internal val latRad: FloatArray,
    internal val sinLat: FloatArray,
    internal val cosLat: FloatArray,
    internal val sinLon: FloatArray,
    internal val cosLon: FloatArray,
    internal val longestRunwayFt: IntArray,
    internal val flags: IntArray,
    internal val bands: LatBandIndex,
) {

    /** Upstream airport id at a slot, for joining to display data. */
    fun idOf(slot: Int): Int = ids[slot]

    /** The packed [IcaoCode] at a slot; see [icaoOf] for the text. */
    fun codeOf(slot: Int): Int = codes[slot]

    fun latDegOf(slot: Int): Double = latDeg[slot]

    fun lonDegOf(slot: Int): Double = lonDeg[slot]

    /** The longest runway at a slot, in feet. Ascending in slot order. */
    fun longestRunwayFt(slot: Int): Int = longestRunwayFt[slot]

    /** The packed flag word at a slot; see [packFlags] and the `has…` accessors. */
    fun flagsOf(slot: Int): Int = flags[slot]

    /**
     * Code-to-slot lookup, built on first use.
     *
     * Deliberately lazy: nothing in route generation looks an airport up by
     * code — only a locked departure and the detail screens do — so building it
     * eagerly would put work on the startup path that most launches never need.
     *
     * Each entry packs the code into the high 32 bits and the slot into the low
     * 32, so sorting a `LongArray` orders by code with no boxing and no
     * comparator, and a binary search on the high half recovers the slot.
     */
    private val codeLookup: LongArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        LongArray(size) { slot -> (codes[slot].toLong() shl 32) or slot.toLong() }
            .also { it.sort() }
    }

    /**
     * Slot for a packed code, or -1.
     *
     * **Codes are unique per index, and that is guaranteed upstream rather than
     * here.** The ETL in `:tools:airportdb` collapses airports that share a code
     * before writing the database (`deduplicateByCode`, keeping the larger
     * airport and then the longer runway), and its verifier fails the build if
     * any code appears twice in the shipped file. So the binary search below has
     * exactly one match to find and no tie to break. Were duplicates ever fed in
     * through [AirportIndexBuilder] directly, whichever the search landed on would
     * win — there is no keep-first rule, because there is no case that needs one.
     */
    fun slotOfCode(packedCode: Int): Int {
        if (packedCode < 0) return -1
        val table = codeLookup
        var low = 0
        var high = table.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val code = (table[mid] ushr 32).toInt()
            when {
                code < packedCode -> low = mid + 1
                code > packedCode -> high = mid - 1
                else -> return (table[mid] and 0xFFFFFFFFL).toInt()
            }
        }
        return -1
    }

    /** Slot for an ICAO code, or -1. Case-insensitive. */
    fun slotOf(icao: String): Int = slotOfCode(IcaoCode.encode(icao.trim()))

    /** The code at a slot, as text. Allocates; for display only. */
    fun icaoOf(slot: Int): String = IcaoCode.decode(codes[slot])

    /**
     * Index of the first slot whose longest runway is at least [requiredFt].
     * Every slot from here to [size] is usable; returns [size] when none is.
     */
    fun firstSlotWithRunway(requiredFt: Int): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (longestRunwayFt[mid] < requiredFt) low = mid + 1 else high = mid
        }
        return low
    }

    fun hasIcaoCode(slot: Int): Boolean = flags[slot] and FLAG_HAS_ICAO != 0

    fun hasHardSurface(slot: Int): Boolean = flags[slot] and FLAG_HARD_SURFACE != 0

    fun hasLighting(slot: Int): Boolean = flags[slot] and FLAG_LIGHTING != 0

    fun hasScheduledService(slot: Int): Boolean = flags[slot] and FLAG_SCHEDULED_SERVICE != 0

    fun sizeClass(slot: Int): AirportSizeClass = SIZE_CLASSES[(flags[slot] ushr SIZE_SHIFT) and 0b11]

    companion object {
        const val FLAG_HAS_ICAO = 1 shl 0
        const val FLAG_HARD_SURFACE = 1 shl 1
        const val FLAG_LIGHTING = 1 shl 2
        const val SIZE_SHIFT = 3
        const val FLAG_SCHEDULED_SERVICE = 1 shl 5

        private val SIZE_CLASSES = AirportSizeClass.entries.toTypedArray()

        fun packFlags(
            hasIcao: Boolean,
            hardSurface: Boolean,
            lighting: Boolean,
            sizeClass: AirportSizeClass,
            scheduledService: Boolean = false,
        ): Int {
            var f = 0
            if (hasIcao) f = f or FLAG_HAS_ICAO
            if (hardSurface) f = f or FLAG_HARD_SURFACE
            if (lighting) f = f or FLAG_LIGHTING
            if (scheduledService) f = f or FLAG_SCHEDULED_SERVICE
            return f or (sizeClass.ordinal shl SIZE_SHIFT)
        }
    }
}

/**
 * Accumulates airports and produces a sorted [AirportIndex].
 *
 * Rows are pushed straight from a database cursor, so building the index never
 * materialises a list of entity objects.
 */
class AirportIndexBuilder(expectedSize: Int) {

    private val ids = IntArray(expectedSize)
    private val codes = IntArray(expectedSize)
    private val latDeg = DoubleArray(expectedSize)
    private val lonDeg = DoubleArray(expectedSize)
    private val longestRunwayFt = IntArray(expectedSize)
    private val flags = IntArray(expectedSize)

    private var count = 0

    /** Number of rows rejected because their code could not be packed. */
    var rejectedCodes = 0
        private set

    fun add(id: Int, packedCode: Int, latitude: Double, longitude: Double, longestRunway: Int, packedFlags: Int) {
        if (packedCode < 0) {
            rejectedCodes++
            return
        }
        val i = count
        check(i < ids.size) { "AirportIndexBuilder overflow: expected at most ${ids.size} airports" }
        ids[i] = id
        codes[i] = packedCode
        latDeg[i] = latitude
        lonDeg[i] = longitude
        longestRunwayFt[i] = longestRunway
        flags[i] = packedFlags
        count++
    }

    /** Convenience for tests and tools that hold codes as text. */
    fun add(id: Int, icao: String, latitude: Double, longitude: Double, longestRunway: Int, packedFlags: Int) =
        add(id, IcaoCode.encode(icao), latitude, longitude, longestRunway, packedFlags)

    fun build(): AirportIndex {
        val n = count
        val order = sortPermutationByRunwayLength(n)

        val sortedIds = IntArray(n)
        val sortedCodesBySlot = IntArray(n)
        val sortedLat = DoubleArray(n)
        val sortedLon = DoubleArray(n)
        val sortedRunway = IntArray(n)
        val sortedFlags = IntArray(n)

        val latRad = FloatArray(n)
        val sinLat = FloatArray(n)
        val cosLat = FloatArray(n)
        val sinLon = FloatArray(n)
        val cosLon = FloatArray(n)

        for (slot in 0 until n) {
            val src = order[slot]
            sortedIds[slot] = ids[src]
            sortedCodesBySlot[slot] = codes[src]
            sortedLat[slot] = latDeg[src]
            sortedLon[slot] = lonDeg[src]
            sortedRunway[slot] = longestRunwayFt[src]
            sortedFlags[slot] = flags[src]

            val rLat = Math.toRadians(latDeg[src]).toFloat()
            val rLon = Math.toRadians(lonDeg[src]).toFloat()
            latRad[slot] = rLat
            sinLat[slot] = sin(rLat)
            cosLat[slot] = cos(rLat)
            sinLon[slot] = sin(rLon)
            cosLon[slot] = cos(rLon)
        }

        return AirportIndex(
            size = n,
            ids = sortedIds,
            codes = sortedCodesBySlot,
            latDeg = sortedLat,
            lonDeg = sortedLon,
            latRad = latRad,
            sinLat = sinLat,
            cosLat = cosLat,
            sinLon = sinLon,
            cosLon = cosLon,
            longestRunwayFt = sortedRunway,
            flags = sortedFlags,
            bands = LatBandIndex.build(sortedLat, sortedLon, n),
        )
    }

    /**
     * Slot order sorted ascending by runway length, ties by input order.
     *
     * A counting sort rather than a comparator: runway lengths are small
     * non-negative integers, so this is O(n) with no boxing and no comparator
     * calls, where `sortedWith(compareBy { ... })` would allocate 24,000 boxed
     * Integers. Callers feed rows in primary-key order and counting sort is
     * stable, so ties come out ordered by id for free.
     */
    private fun sortPermutationByRunwayLength(n: Int): IntArray {
        if (n == 0) return IntArray(0)

        var maxLength = 0
        for (i in 0 until n) {
            if (longestRunwayFt[i] > maxLength) maxLength = longestRunwayFt[i]
        }

        val counts = IntArray(maxLength + 2)
        for (i in 0 until n) counts[longestRunwayFt[i] + 1]++
        for (value in 1 until counts.size) counts[value] += counts[value - 1]

        val order = IntArray(n)
        for (i in 0 until n) order[counts[longestRunwayFt[i]]++] = i
        return order
    }
}
