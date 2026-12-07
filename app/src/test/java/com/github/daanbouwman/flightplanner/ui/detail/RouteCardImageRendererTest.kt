package com.github.daanbouwman.flightplanner.ui.detail

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.model.AirportSizeClass
import com.github.daanbouwman.flightplanner.routing.FlightTime
import com.github.daanbouwman.flightplanner.routing.RouteArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.settings.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteCardImageRendererTest {

    @Test
    fun renderBitmapHasExpectedDimensionsAndDrawsRouteCard() {
        val spec = sampleSpec()
        val bitmap = RouteCardImageRenderer.renderBitmap(spec, samplePalette())

        assertEquals(1080, bitmap.width)
        assertEquals(600, bitmap.height)

        // Confirm footer divider and background differ from map area.
        val palette = samplePalette()
        val mapBg = bitmap.getPixel(10, 10)
        val footerBg = bitmap.getPixel(10, 580)
        assertTrue(mapBg != 0)
        assertTrue(footerBg != 0)
        assertTrue(mapBg != footerBg)

        // Confirm the route layer itself drew non-background route-colored pixels in the map band.
        val primaryArgb = palette.primary.toArgb()
        var routePixels = 0
        for (y in 0 until 418) {
            for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == primaryArgb) {
                    routePixels++
                }
            }
        }
        assertTrue("Expected rendered route pixels in map region, found $routePixels", routePixels > 50)
    }

    @Test
    fun writeSharedPngWritesValidPngHeaderUnderCacheDir() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val bitmap = RouteCardImageRenderer.renderBitmap(sampleSpec(), samplePalette())

        val uri = RouteCardImageRenderer.writeSharedPng(
            context = context,
            bitmap = bitmap,
            departureIcao = "EHAM",
            destinationIcao = "KJFK",
        )

        assertTrue(uri.toString().contains("shared_routes"))
        val dir = File(context.cacheDir, "shared_routes")
        val png = dir.listFiles()?.single() ?: error("Expected cached PNG in $dir")
        val header = png.inputStream().use { stream ->
            ByteArray(8).also { bytes ->
                assertEquals(8, stream.read(bytes))
            }
        }
        assertEquals(
            listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).map { it.toByte() },
            header.toList(),
        )
    }

    private fun samplePalette() = RouteCardPalette(
        background = Color(0xFFFDFCFF),
        surfaceContainer = Color(0xFFEEEDF4),
        onSurface = Color(0xFF1A1B20),
        onSurfaceVariant = Color(0xFF45464F),
        primary = Color(0xFF1A56A0),
        outlineVariant = Color(0xFFC6C6D0),
    )

    private fun sampleSpec(): RouteCardImageSpec {
        val dep = Airport(
            id = 1,
            icao = "EHAM",
            name = "Amsterdam Airport Schiphol",
            latitude = 52.31,
            longitude = 4.76,
            elevationFt = -11,
            country = "NL",
            municipality = "Amsterdam",
            sizeClass = AirportSizeClass.LARGE,
            longestRunwayFt = 12467,
            runwayCount = 6,
            hasHardSurface = true,
            hasIcaoCode = true,
        )
        val dest = Airport(
            id = 2,
            icao = "KJFK",
            name = "John F. Kennedy International Airport",
            latitude = 40.64,
            longitude = -73.78,
            elevationFt = 13,
            country = "US",
            municipality = "New York",
            sizeClass = AirportSizeClass.LARGE,
            longestRunwayFt = 14511,
            runwayCount = 4,
            hasHardSurface = true,
            hasIcaoCode = true,
        )
        val aircraft = AircraftSpec(
            id = 1,
            manufacturer = "Boeing",
            variant = "777-300ER",
            icaoCode = "B77W",
            flown = true,
            rangeNm = 7370,
            category = "Wide-body",
            cruiseSpeedKt = 490,
            dateFlown = null,
            takeoffDistanceMeters = 3050,
        )
        val arc = RouteArc.sampleGeographic(
            depLat = dep.latitude,
            depLon = dep.longitude,
            destLat = dest.latitude,
            destLon = dest.longitude,
            samples = RouteArc.CARD_SAMPLES,
        )
        val outline = WorldOutline(
            lon = floatArrayOf(-80f, 10f, 15f, -75f, -80f),
            lat = floatArrayOf(35f, 40f, 60f, 55f, 35f),
            ringStart = intArrayOf(0, 5),
        )
        return RouteCardImageSpec.fromRoute(
            departure = dep,
            destination = dest,
            aircraft = aircraft,
            distanceNm = 3157,
            flightTime = FlightTime(hours = 6, minutes = 45, effectiveSpeedKt = 490.0),
            initialBearingDeg = 291,
            finalBearingDeg = 229,
            arc = arc,
            outline = outline,
            unitSystem = UnitSystem.AVIATION,
        )
    }
}
