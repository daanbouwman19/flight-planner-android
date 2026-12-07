package com.github.daanbouwman.flightplanner.wear.tile

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.PrimaryLayoutMargins
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.github.daanbouwman.flightplanner.handoff.WatchThemeChoice
import com.github.daanbouwman.flightplanner.handoff.WatchThemeState
import com.github.daanbouwman.flightplanner.wear.MainActivity
import com.github.daanbouwman.flightplanner.wear.R
import com.github.daanbouwman.flightplanner.wear.theme.WatchThemeSource
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Provides the Today's Challenge Wear OS tile built with ProtoLayout Material 3.
 */
@AndroidEntryPoint
class ChallengeTileService : TileService() {

    @Inject
    lateinit var challengeSource: DailyChallengeTileSource

    @Inject
    lateinit var themeSource: WatchThemeSource

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        futureOnScope(serviceScope) {
            val state = challengeSource.load()
            val theme = themeSource.current()
            buildChallengeTile(
                context = this@ChallengeTileService,
                state = state,
                themeState = theme,
                deviceConfiguration = requestParams.deviceConfiguration,
                freshnessIntervalMillis = (state as? DailyChallengeTileState.Ready)?.freshnessIntervalMillis
                    ?: challengeSource.freshnessIntervalMillis(),
            )
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        futureOnScope(serviceScope) {
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .build()
        }

    private companion object {
        const val RESOURCES_VERSION = "1"
    }
}

private fun <T> futureOnScope(
    scope: CoroutineScope,
    block: suspend () -> T,
): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { completer ->
    val job = scope.launch {
        try {
            completer.set(block())
        } catch (t: Throwable) {
            completer.setException(t)
        }
    }
    completer.addCancellationListener({ job.cancel() }, Runnable::run)
    "ChallengeTileFuture"
}

internal fun buildChallengeTile(
    context: Context,
    state: DailyChallengeTileState,
    themeState: WatchThemeState,
    deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
    freshnessIntervalMillis: Long = 3_600_000L,
): TileBuilders.Tile {
    val openChallengeAction = ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(context.packageName)
                .setClassName(MainActivity::class.java.name)
                .addKeyToExtraMapping(
                    MainActivity.EXTRA_FOCUS_CHALLENGE,
                    ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build(),
                )
                .build(),
        )
        .build()

    val openClickable = ModifiersBuilders.Clickable.Builder()
        .setId(ACTION_ID_OPEN_CHALLENGE)
        .setOnClick(openChallengeAction)
        .build()

    val layoutElement = materialScope(
        context = context,
        deviceConfiguration = deviceConfiguration,
        allowDynamicTheme = false,
        defaultColorScheme = tileColorSchemeFor(themeState),
    ) {
        when (state) {
            is DailyChallengeTileState.Ready -> primaryLayout(
                titleSlot = {
                    text(
                        context.getString(R.string.tile_challenge_eyebrow).layoutString,
                        typography = Typography.LABEL_SMALL,
                        color = colorScheme.primary,
                    )
                },
                mainSlot = {
                    LayoutElementBuilders.Column.Builder()
                        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                        .addContent(
                            text(
                                "${state.card.departureIcao} → ${state.card.destinationIcao}".layoutString,
                                typography = Typography.TITLE_LARGE,
                                color = colorScheme.onSurface,
                                maxLines = 1,
                            ),
                        )
                        .addContent(
                            text(
                                "${state.card.distanceText} · ${state.card.eteText}".layoutString,
                                typography = Typography.BODY_MEDIUM,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            ),
                        )
                        .addContent(
                            text(
                                state.card.aircraftName.layoutString,
                                typography = Typography.BODY_SMALL,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            ),
                        )
                        .build()
                },
                bottomSlot = {
                    textEdgeButton(
                        onClick = openClickable,
                        labelContent = {
                            text(context.getString(R.string.tile_challenge_open).layoutString)
                        },
                    )
                },
                margins = PrimaryLayoutMargins.DEFAULT_PRIMARY_LAYOUT_MARGIN,
            )

            DailyChallengeTileState.Unavailable -> primaryLayout(
                titleSlot = {
                    text(
                        context.getString(R.string.tile_challenge_eyebrow).layoutString,
                        typography = Typography.LABEL_SMALL,
                        color = colorScheme.primary,
                    )
                },
                mainSlot = {
                    text(
                        context.getString(R.string.tile_challenge_unavailable).layoutString,
                        typography = Typography.BODY_MEDIUM,
                        color = colorScheme.onSurfaceVariant,
                    )
                },
                bottomSlot = {
                    textEdgeButton(
                        onClick = openClickable,
                        labelContent = {
                            text(context.getString(R.string.tile_challenge_open).layoutString)
                        },
                    )
                },
                margins = PrimaryLayoutMargins.DEFAULT_PRIMARY_LAYOUT_MARGIN,
            )
        }
    }

    val timeline = TimelineBuilders.Timeline.Builder()
        .addTimelineEntry(
            TimelineBuilders.TimelineEntry.Builder()
                .setLayout(
                    LayoutElementBuilders.Layout.Builder()
                        .setRoot(layoutElement)
                        .build(),
                )
                .build(),
        )
        .build()

    return TileBuilders.Tile.Builder()
        .setResourcesVersion("1")
        .setFreshnessIntervalMillis(freshnessIntervalMillis)
        .setTileTimeline(timeline)
        .build()
}

private fun tileColorSchemeFor(state: WatchThemeState): ColorScheme = when (state.choice) {
    WatchThemeChoice.COCKPIT -> ColorScheme(
        primary = LayoutColor(0xFFFCBA5B.toInt()),
        primaryContainer = LayoutColor(0xFF352200.toInt()),
        onPrimary = LayoutColor(0xFF352200.toInt()),
        onPrimaryContainer = LayoutColor(0xFFFCBA5B.toInt()),
        surfaceContainer = LayoutColor(0xFF1B1712.toInt()),
        onSurface = LayoutColor(0xFFE8E1DB.toInt()),
        onSurfaceVariant = LayoutColor(0xFFCABFB4.toInt()),
        outline = LayoutColor(0xFF847B71.toInt()),
        background = LayoutColor(0xFF000000.toInt()),
        onBackground = LayoutColor(0xFFE8E1DB.toInt()),
    )

    WatchThemeChoice.CHART -> ColorScheme(
        primary = LayoutColor(0xFF123A5E.toInt()),
        primaryContainer = LayoutColor(0xFFE9E2D3.toInt()),
        onPrimary = LayoutColor(0xFFF4EFE4.toInt()),
        onPrimaryContainer = LayoutColor(0xFF123A5E.toInt()),
        surfaceContainer = LayoutColor(0xFFE9E2D3.toInt()),
        onSurface = LayoutColor(0xFF1E1B12.toInt()),
        onSurfaceVariant = LayoutColor(0xFF4B4438.toInt()),
        outline = LayoutColor(0xFF7C7566.toInt()),
        background = LayoutColor(0xFFF4EFE4.toInt()),
        onBackground = LayoutColor(0xFF1E1B12.toInt()),
    )

    WatchThemeChoice.SYSTEM,
    WatchThemeChoice.LIGHT,
    WatchThemeChoice.DARK,
    -> if (state.isDark) {
        ColorScheme(
            primary = LayoutColor(0xFFADC6FF.toInt()),
            primaryContainer = LayoutColor(0xFF00315D.toInt()),
            onPrimary = LayoutColor(0xFF00315D.toInt()),
            onPrimaryContainer = LayoutColor(0xFFADC6FF.toInt()),
            surfaceContainer = LayoutColor(0xFF1D1F25.toInt()),
            onSurface = LayoutColor(0xFFE0E2EA.toInt()),
            onSurfaceVariant = LayoutColor(0xFFC0C6D9.toInt()),
            outline = LayoutColor(0xFF8A91A2.toInt()),
            background = LayoutColor(0xFF000000.toInt()),
            onBackground = LayoutColor(0xFFE0E2EA.toInt()),
        )
    } else {
        ColorScheme(
            primary = LayoutColor(0xFF1F5FA6.toInt()),
            primaryContainer = LayoutColor(0xFFEBEEF5.toInt()),
            onPrimary = LayoutColor(0xFFFFFFFF.toInt()),
            onPrimaryContainer = LayoutColor(0xFF1F5FA6.toInt()),
            surfaceContainer = LayoutColor(0xFFEBEEF5.toInt()),
            onSurface = LayoutColor(0xFF191B21.toInt()),
            onSurfaceVariant = LayoutColor(0xFF414756.toInt()),
            outline = LayoutColor(0xFF717788.toInt()),
            background = LayoutColor(0xFFF7F9FF.toInt()),
            onBackground = LayoutColor(0xFF191B21.toInt()),
        )
    }
}

private const val ACTION_ID_OPEN_CHALLENGE = "open_daily_challenge"
