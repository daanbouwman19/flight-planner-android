package com.github.daanbouwman.flightplanner.ui.detail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.FileProvider
import com.github.daanbouwman.flightplanner.aircraftart.AircraftArt
import com.github.daanbouwman.flightplanner.aircraftart.AircraftShape
import com.github.daanbouwman.flightplanner.core.designsystem.components.drawOffscreenRouteMap
import com.github.daanbouwman.flightplanner.model.AircraftSpec
import com.github.daanbouwman.flightplanner.model.Airport
import com.github.daanbouwman.flightplanner.routing.FlightTime
import com.github.daanbouwman.flightplanner.routing.GeoArc
import com.github.daanbouwman.flightplanner.routing.WorldOutline
import com.github.daanbouwman.flightplanner.settings.UnitSystem
import com.github.daanbouwman.flightplanner.ui.asBearing
import com.github.daanbouwman.flightplanner.ui.asFigure
import com.github.daanbouwman.flightplanner.ui.distanceUnitSuffix
import com.github.daanbouwman.flightplanner.ui.nmToDisplayDistance
import java.io.File
import java.io.FileOutputStream

/**
 * Colours sampled from the active Material theme so the shared route-card PNG
 * matches the user's selected look (Light, Dark, Cockpit, or Chart).
 */
data class RouteCardPalette(
    val background: Color,
    val surfaceContainer: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val outlineVariant: Color,
) {
    companion object {
        fun fromColorScheme(colorScheme: ColorScheme): RouteCardPalette = RouteCardPalette(
            background = colorScheme.background,
            surfaceContainer = colorScheme.surfaceContainer,
            onSurface = colorScheme.onSurface,
            onSurfaceVariant = colorScheme.onSurfaceVariant,
            primary = colorScheme.primary,
            outlineVariant = colorScheme.outlineVariant,
        )
    }
}

/** Everything drawn onto a shared 1080×600 route-card PNG. */
data class RouteCardImageSpec(
    val departureIcao: String,
    val departureName: String,
    val destinationIcao: String,
    val destinationName: String,
    val aircraftLabel: String,
    val distanceText: String,
    val eteText: String,
    val headingText: String,
    val arc: GeoArc,
    val outline: WorldOutline,
    val aircraftShape: AircraftShape?,
) {
    companion object {
        fun fromRoute(
            departure: Airport,
            destination: Airport,
            aircraft: AircraftSpec?,
            distanceNm: Int,
            flightTime: FlightTime?,
            initialBearingDeg: Int?,
            finalBearingDeg: Int?,
            arc: GeoArc,
            outline: WorldOutline,
            unitSystem: UnitSystem,
        ): RouteCardImageSpec {
            val distance = "${nmToDisplayDistance(distanceNm, unitSystem).asFigure()} ${distanceUnitSuffix(unitSystem)}"
            val heading = when {
                initialBearingDeg != null && finalBearingDeg != null && initialBearingDeg != finalBearingDeg ->
                    "${initialBearingDeg.asBearing()} → ${finalBearingDeg.asBearing()}"
                initialBearingDeg != null -> initialBearingDeg.asBearing()
                else -> "—"
            }
            return RouteCardImageSpec(
                departureIcao = departure.icao,
                departureName = departure.name,
                destinationIcao = destination.icao,
                destinationName = destination.name,
                aircraftLabel = aircraft?.displayName.orEmpty(),
                distanceText = distance,
                eteText = flightTime?.format() ?: "—",
                headingText = heading,
                arc = arc,
                outline = outline,
                aircraftShape = aircraft?.let(AircraftArt::shapeFor),
            )
        }
    }
}

/** Renders and caches a crisp 1080×600 PNG card for system sharing. */
object RouteCardImageRenderer {
    const val WIDTH_PX: Int = 1080
    const val HEIGHT_PX: Int = 600
    private const val MAP_HEIGHT_PX: Float = 418f
    private const val RENDER_DENSITY: Float = 2f
    private const val SHARED_DIR: String = "shared_routes"
    private const val MAX_CACHED_FILES: Int = 8

    fun renderBitmap(
        spec: RouteCardImageSpec,
        palette: RouteCardPalette,
    ): Bitmap {
        val imageBitmap = ImageBitmap(width = WIDTH_PX, height = HEIGHT_PX)
        val composeCanvas = Canvas(imageBitmap)
        val drawScope = CanvasDrawScope()
        val renderDensity = Density(RENDER_DENSITY)

        drawScope.draw(
            density = renderDensity,
            layoutDirection = LayoutDirection.Ltr,
            canvas = composeCanvas,
            size = Size(WIDTH_PX.toFloat(), HEIGHT_PX.toFloat()),
        ) {
            drawRect(
                color = palette.surfaceContainer,
                size = size,
            )

            drawOffscreenRouteMap(
                arc = spec.arc,
                outline = spec.outline,
                widthPx = WIDTH_PX.toFloat(),
                heightPx = MAP_HEIGHT_PX,
                density = renderDensity,
                onSurface = palette.onSurface,
                primary = palette.primary,
                casingColor = palette.surfaceContainer,
                topInsetPx = 28f,
                aircraft = spec.aircraftShape,
            )

            // Footer panel
            drawRect(
                color = palette.background,
                topLeft = Offset(0f, MAP_HEIGHT_PX),
                size = Size(WIDTH_PX.toFloat(), HEIGHT_PX - MAP_HEIGHT_PX),
            )
            drawLine(
                color = palette.outlineVariant,
                start = Offset(0f, MAP_HEIGHT_PX),
                end = Offset(WIDTH_PX.toFloat(), MAP_HEIGHT_PX),
                strokeWidth = 2f,
            )

            drawFooterTypography(
                canvas = drawContext.canvas.nativeCanvas,
                spec = spec,
                palette = palette,
            )
        }

        return imageBitmap.asAndroidBitmap()
    }

    fun writeSharedPng(
        context: Context,
        bitmap: Bitmap,
        departureIcao: String,
        destinationIcao: String,
    ): Uri {
        val dir = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
        pruneOldFiles(dir)
        val dep = sanitizeCode(departureIcao)
        val dest = sanitizeCode(destinationIcao)
        val file = File(dir, "route-${dep}-${dest}-${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                "Failed to compress route card PNG"
            }
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun drawFooterTypography(
        canvas: android.graphics.Canvas,
        spec: RouteCardImageSpec,
        palette: RouteCardPalette,
    ) {
        val padX = 44f
        val footerTop = MAP_HEIGHT_PX

        val rightEdge = WIDTH_PX - padX
        val col3X = rightEdge
        val col2X = rightEdge - 195f
        val col1X = rightEdge - 310f
        val leftMaxWidth = (col1X - 160f - padX).toInt()

        val routePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = 40f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceVariant.toArgb()
            textSize = 21f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val aircraftPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primary.toArgb()
            textSize = 22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val routeLine = "${spec.departureIcao} → ${spec.destinationIcao}"
        val namesLine = "${spec.departureName} · ${spec.destinationName}"

        drawSingleLineLayout(
            canvas = canvas,
            text = routeLine,
            paint = routePaint,
            maxWidth = leftMaxWidth,
            x = padX,
            y = footerTop + 26f,
        )
        drawSingleLineLayout(
            canvas = canvas,
            text = namesLine,
            paint = subtitlePaint,
            maxWidth = leftMaxWidth,
            x = padX,
            y = footerTop + 86f,
        )
        if (spec.aircraftLabel.isNotBlank()) {
            drawSingleLineLayout(
                canvas = canvas,
                text = spec.aircraftLabel,
                paint = aircraftPaint,
                maxWidth = leftMaxWidth,
                x = padX,
                y = footerTop + 124f,
            )
        }

        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceVariant.toArgb()
            textSize = 15f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            textAlign = Paint.Align.RIGHT
        }

        val metricLabelY = footerTop + 62f
        val metricValueY = footerTop + 102f

        canvas.drawText("DIST", col1X, metricLabelY, labelPaint)
        canvas.drawText(spec.distanceText, col1X, metricValueY, valuePaint)

        canvas.drawText("ETE", col2X, metricLabelY, labelPaint)
        canvas.drawText(spec.eteText, col2X, metricValueY, valuePaint)

        canvas.drawText("HDG", col3X, metricLabelY, labelPaint)
        canvas.drawText(spec.headingText, col3X, metricValueY, valuePaint)
    }

    private fun drawSingleLineLayout(
        canvas: android.graphics.Canvas,
        text: String,
        paint: TextPaint,
        maxWidth: Int,
        x: Float,
        y: Float,
    ) {
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, maxWidth.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(1)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun pruneOldFiles(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_CACHED_FILES - 1).forEach { it.delete() }
    }

    private fun sanitizeCode(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_-]"), "").ifEmpty { "APT" }
}
