package com.github.daanbouwman.flightplanner.ui.plan

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.daanbouwman.flightplanner.ui.chrome.SharedRouteKeys
import com.github.daanbouwman.flightplanner.ui.chrome.isCompactHeight
import com.github.daanbouwman.flightplanner.ui.chrome.sharedRouteElement
import com.github.daanbouwman.flightplanner.ui.distanceText
import com.github.daanbouwman.flightplanner.ui.lengthText
import com.github.daanbouwman.flightplanner.R
import com.github.daanbouwman.flightplanner.core.designsystem.components.CompactWidthPreview
import com.github.daanbouwman.flightplanner.core.designsystem.components.FlightRulesBadge
import com.github.daanbouwman.flightplanner.core.designsystem.components.LightDarkPreview
import com.github.daanbouwman.flightplanner.core.designsystem.components.RouteMap
import com.github.daanbouwman.flightplanner.core.designsystem.components.RouteMapCache
import com.github.daanbouwman.flightplanner.core.designsystem.components.ValueChip
import com.github.daanbouwman.flightplanner.core.designsystem.motion.FlightMotion
import com.github.daanbouwman.flightplanner.core.designsystem.theme.FlightPlannerTheme
import com.github.daanbouwman.flightplanner.core.designsystem.theme.asChartFigure
import com.github.daanbouwman.flightplanner.core.designsystem.theme.withTabularFigures
import com.github.daanbouwman.flightplanner.model.FlightRules
import com.github.daanbouwman.flightplanner.model.Metar
import com.github.daanbouwman.flightplanner.routing.WorldOutline

/**
 * One generated route, drawn on the piece of the world it crosses.
 *
 * The card used to be three stacked rows with a 120 dp sparkline between the two
 * codes. The sparkline proved a route had a *shape*; it could not say where that
 * shape was, so an arc over the Pacific and one over the Atlantic drew
 * identically. Now the map is the card's background, full bleed, and everything
 * the card says is drawn over it — which is the difference between a curve and a
 * place, and most of what a route card is for.
 *
 * ### The map is a background, so the content has to stay foreground
 *
 * Land is 8 % of `onSurface` and its coast 16 %, which is faint enough that text
 * over it keeps essentially its full contrast — that is what makes a scrim
 * unnecessary, and a design that needs no scrim is simpler than one hiding behind
 * a gradient. The chips are the one translucent thing on the card, at 70 %, so
 * the coastline passes faintly behind their figures and the content reads as a
 * layer over the map rather than a panel bolted to it. Text itself is never
 * translucent: a figure at 70 % is just a figure that is harder to read.
 *
 * ### Content is bottom-weighted
 *
 * The airframe is an eyebrow at the top, the codes and their runways sit on the
 * card's lower third, and the figures close it. That leaves the upper half of the
 * card to the map, which is where a route's shape and the coast around it are
 * legible; packing the content into a vertical centre band would have left the
 * map showing only at the edges, where it says nothing.
 *
 * ### The height is a minimum, not a fixed size
 *
 * 180 dp is what makes about two cards fill a 360 × 780 dp phone: at 150 dp a
 * long route shows a band of ocean and little else, and at 220 dp the list drops
 * to a card and a half per screen, which is slow to scan. It is a floor rather
 * than a height because at font scale 2.0 the content is taller than that, and a
 * card that clips its own runway figures to protect a map is the wrong way round.
 *
 * ### The card's face travels as one thing, background and figures together
 *
 * **A shared element is drawn in an overlay above both screens.** That is what
 * lets it leave the lazy list and cross the window — and it also means the
 * element is drawn above *everything*, including the rest of the card it came
 * from. So sharing only the map, which is what this did, inverted the card's own
 * stacking for the length of every transition: the background was lifted over
 * the figures printed on it. The chips are the one translucent thing here, so
 * they showed it first — at rest 30 % of the map reaches through a chip, and in
 * the overlay 100 % of it lands on top, which is a visibly darker chip with the
 * route arc drawn across it. It held right up to the last frame, where the map
 * has already arrived at the card's bounds and is still on top, and then snapped
 * as the overlay was torn down. That snap is why it read as a fault rather than
 * as motion.
 *
 * The element is therefore the card's whole face: the map, and the figures over
 * it, in the order they are in at rest. In the overlay it draws the same pixels
 * the card draws, so the final frame of the transition and the first frame after
 * it are identical and there is nothing left to snap.
 *
 * The airframe and the two codes stay shared *individually* inside it. Nesting a
 * shared element inside another is supported and is what keeps them travelling
 * to the detail screen's spine rather than merely riding the card down — they
 * are drawn by their own overlay layers, at their own bounds, so the face's
 * scale never reaches them. They do inherit one thing worth knowing about: see
 * `sharedRouteElement`'s note on why the enclosing clip has to be opted out of.
 *
 * ### The card takes its two reports, not the map they came from
 *
 * It used to take `weatherByStation` whole and look its two ends up inside.
 * That map is one `StateFlow` value for the entire list and changes every time
 * any station anywhere resolves, so every visible card's parameters changed
 * with it and every card recomposed for a report about somebody else's
 * airport. Looked up at the call site, a card whose two ends did not change
 * receives the same two values and is skipped. The lookup is a hash read; the
 * saving is fifty cards' worth of composition per resolved screenful.
 */
@Composable
fun RouteCard(
    row: RouteRow,
    outline: WorldOutline,
    onClick: () -> Unit,
    onMarkFlown: () -> Unit,
    onReplace: () -> Unit,
    modifier: Modifier = Modifier,
    departureMetar: Metar? = null,
    destinationMetar: Metar? = null,
    sceneCache: RouteMapCache? = null,
) {
    val departureRunwayText = lengthText(row.departureRunwayFt)
    val destinationRunwayText = lengthText(row.destinationRunwayFt)

    // One description for the whole card. Left to itself the card announces
    // eleven separate nodes — two codes, two names, two "N/A" chips and three
    // labelled figures — which is technically complete and unusable. One
    // sentence is the difference between a list a screen-reader user can skim
    // and one they have to decode. The children's semantics are *cleared* below
    // rather than merged, so this sentence is all a reader gets, and it must
    // therefore say everything the children print: the airframe's category,
    // the longest runway at each end (and the shortfall when the airframe
    // cannot use it) and the flight category once weather has resolved.
    val description = routeCardDescription(
        row = row,
        departureRunwayText = departureRunwayText,
        destinationRunwayText = destinationRunwayText,
        departureMetar = departureMetar,
        destinationMetar = destinationMetar,
    )

    // The two actions exist as swipes, and a swipe is not an action a screen
    // reader can perform. Declared here they become entries in TalkBack's actions
    // menu, on the node that already carries the row's description — so the
    // gesture stays exactly as it is and the same two actions become reachable
    // without it.
    val markFlownLabel = stringResource(R.string.plan_swipe_mark_flown)
    val replaceLabel = stringResource(R.string.plan_swipe_replace)

    // Read once and used twice: the `Card` clips its content to it, and the shared
    // element re-states it for the overlay, where the `Card`'s clip cannot reach.
    // Two literals would drift, and the frame where they disagreed would be
    // exactly the frame the transition is looked at in.
    val cardShape = MaterialTheme.shapes.largeIncreased

    // `clearAndSetSemantics`, not `semantics(mergeDescendants = true)`, with the
    // click restated inside it. A merging node that has a description of its
    // own *and* children is exported to accessibility services as two nodes:
    // Compose moves the description onto a synthetic first child so a screen
    // reader speaks it before the children's text, and the click stays on the
    // parent. A `uiautomator dump` therefore showed this card's sentence on a
    // node that was not clickable, and `By.clickable(true).desc(…)` matched
    // nothing — which is what an accessibility service sees. Clearing the
    // children leaves one node carrying the sentence, the click and both swipe
    // actions. Clearing also drops the `Card`'s own click semantics, hence the
    // `onClick` here; the tap itself is pointer input and is unaffected.
    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = description
                onClick { onClick(); true }
                customActions = listOf(
                    CustomAccessibilityAction(markFlownLabel) { onMarkFlown(); true },
                    CustomAccessibilityAction(replaceLabel) { onReplace(); true },
                )
            },
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        // Shorter when the window is: 180 dp of card in a 360 dp-tall landscape
        // window is half the screen for one row, and the map is the part that can
        // afford to lose height — it stays a recognisable place at 132 dp, where
        // the figures below it would not survive being squeezed at all.
        val cardHeight = if (isCompactHeight()) CompactCardHeight else CardHeight
        // `propagateMinConstraints`, without which the floor below is unreachable and
        // the weighted spacer is dead code. A `Box` relaxes its children's minimum
        // constraints by default, and a lazy list gives its items an unbounded
        // maximum height — so the content Column measured against `0..Infinity`,
        // where `fillMaxSize` does nothing and a weight resolves to zero space.
        // The card looked right anyway, because its content is 197 dp and the floor
        // is 180: there was never any slack to distribute. Measured with
        // `uiautomator dump` — raising the floor to 320 dp moved nothing until this
        // flag was set, and then put the whole 123 dp where the KDoc says it goes.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = cardHeight)
                // The card's face travels to the detail screen's hero: one element
                // holding the map *and* the figures printed over it. See the class
                // KDoc — a shared element is drawn in an overlay above both
                // screens, so anything left behind ends up underneath a background
                // that is normally behind it.
                //
                // The shape is the card's own, because in that overlay the `Card`'s
                // clip does not reach the element and its corners would otherwise
                // be square until the transition ended.
                .sharedRouteElement(
                    SharedRouteKeys.face(row.departure.icao, row.destination.icao, row.aircraft.id),
                    remeasure = false,
                    clipShape = cardShape,
                ),
            propagateMinConstraints = true,
        ) {
            // `matchParentSize`, not `fillMaxSize`. The map has no content of its
            // own, so a fill modifier measures it against the constraints it is
            // given — which in a lazy list are unbounded vertically — and it
            // resolves to nothing at all. `matchParentSize` takes no part in
            // sizing the card and adopts whatever height the content settled on,
            // which is what a background is.
            //
            // The overspill this used to paint mid-flight was `RouteMap`'s, not
            // this modifier's: the component drew past its own bounds and let the
            // `Card` crop it, and a shared element is rendered in an overlay where
            // no ancestor clip applies. It crops itself now.
            RouteMap(
                arc = row.arc,
                outline = outline,
                modifier = Modifier.matchParentSize(),
                // The band the airframe line is printed across: the card's
                // padding plus the line itself. The route is framed below it, so
                // a north–south leg no longer parks its departure on the title's
                // baseline; the land still runs through it. The bottom edge is
                // not reserved the same way — the codes sit at the card's edges
                // and the chips are translucent, so a marker can pass behind
                // them and still read, where a marker under a word cannot.
                topInset = CardPadding + with(LocalDensity.current) {
                    MaterialTheme.typography.titleSmall.lineHeight.toDp()
                },
                // The airframe flies the leg in place of the arrowhead, where the
                // leg is long enough to carry it; see RouteMap.
                aircraft = row.shape,
                sceneCache = sceneCache,
                sceneKey = row.id,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(CardPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AircraftLine(row)
                // The gap between the eyebrow and the codes is the map's, and it
                // takes whatever height the card has left over.
                Box(modifier = Modifier.weight(1f))
                AirportLine(
                    row = row,
                    departureRunwayText = departureRunwayText,
                    destinationRunwayText = destinationRunwayText,
                    departureRules = departureMetar?.flightRules ?: FlightRules.UNKNOWN,
                    destinationRules = destinationMetar?.flightRules ?: FlightRules.UNKNOWN,
                )
                FactLine(row)
            }
        }
    }
}

/**
 * The one sentence a screen reader gets for a route card.
 *
 * The base sentence — airframe, the two ends by code and name, distance, time
 * — is followed by the figures the card prints that it does not already say:
 * the airframe's category, each end's longest runway with the shortfall
 * warning when the airframe cannot use it, and each end's flight category
 * once its report has resolved. Nothing is said for a category still unknown,
 * for the same reason the chip's slot is empty until then.
 *
 * `:macrobenchmark` finds a card by the "nautical miles" of the base sentence;
 * the additions go after it and leave that phrase alone.
 */
@Composable
private fun routeCardDescription(
    row: RouteRow,
    departureRunwayText: String,
    destinationRunwayText: String,
    departureMetar: Metar?,
    destinationMetar: Metar?,
): String {
    val base = stringResource(
        R.string.plan_route_content_description,
        row.aircraft.displayName,
        row.departure.icao,
        row.departure.name,
        row.destination.icao,
        row.destination.name,
        row.distanceNm,
        row.flightTime.hours,
        row.flightTime.minutes,
    )
    val tooShort = stringResource(R.string.plan_runway_short)
    val parts = buildList {
        add(base)
        add(row.aircraft.category)
        add(stringResource(R.string.plan_route_runway_spoken, row.departure.icao, departureRunwayText))
        if (row.departureRunwayTooShort) add(tooShort)
        add(stringResource(R.string.plan_route_runway_spoken, row.destination.icao, destinationRunwayText))
        if (row.destinationRunwayTooShort) add(tooShort)
        spokenRules(row.departure.icao, departureMetar)?.let(::add)
        spokenRules(row.destination.icao, destinationMetar)?.let(::add)
    }
    return parts.joinToString(", ")
}

/** "EHAM Visual Flight Rules", or null while the category is unknown. */
@Composable
private fun spokenRules(icao: String, metar: Metar?): String? {
    val rules = metar?.flightRules ?: return null
    if (rules == FlightRules.UNKNOWN) return null
    // The first line of the description is the category's name; the rest are
    // the ceiling and visibility thresholds, which FlightRulesBadge also drops.
    return stringResource(R.string.plan_route_weather_spoken, icao, rules.description.substringBefore('\n'))
}

@Composable
private fun AircraftLine(row: RouteRow) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = row.aircraft.displayName,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .sharedRouteElement(
                    SharedRouteKeys.aircraft(row.departure.icao, row.destination.icao, row.aircraft.id),
                ),
        )
        Text(
            text = row.aircraft.category,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The two ends, at the two edges.
 *
 * Anchoring the codes to their endpoints on the map was considered and rejected:
 * it looks right in a single mockup and collides unpredictably in a list, because
 * the endpoints land somewhere different on every card. At the edges they are in
 * the same two places on every row, which is what makes a column of cards
 * scannable — and the map already says which end is which, with a hollow ring for
 * the departure and a filled dot for the destination.
 *
 * The airport *names* are deliberately absent. They were here, and on a 360 dp
 * window — which is what a 1080 × 2340 phone at 480 dpi actually is — every one of
 * them truncated to "Stangland A...", which is worse than absent. The name
 * belongs to the detail screen, where there is room to read it.
 *
 * **Forced LTR.** The map beneath is geographic and never mirrors, so the
 * departure marker is always the one nearer this row's start. Under RTL a
 * mirroring `Row` would swap the codes to the far side from their own markers
 * — the destination's code sitting over the departure's end of the arc. See
 * *What Phase H found*, item 1 in `docs/UI-PLAN.md`.
 */
@Composable
private fun AirportLine(
    row: RouteRow,
    departureRunwayText: String,
    destinationRunwayText: String,
    departureRules: FlightRules,
    destinationRules: FlightRules,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            AirportEnd(
                icao = row.departure.icao,
                rules = departureRules,
                runwayText = departureRunwayText,
                runwayTooShort = row.departureRunwayTooShort,
                alignment = Alignment.Start,
                textAlign = TextAlign.Start,
                sharedKey = SharedRouteKeys.departure(
                    row.departure.icao,
                    row.destination.icao,
                    row.aircraft.id,
                ),
                modifier = Modifier.weight(1f),
            )
            AirportEnd(
                icao = row.destination.icao,
                rules = destinationRules,
                runwayText = destinationRunwayText,
                runwayTooShort = row.destinationRunwayTooShort,
                alignment = Alignment.End,
                textAlign = TextAlign.End,
                sharedKey = SharedRouteKeys.destination(
                    row.departure.icao,
                    row.destination.icao,
                    row.aircraft.id,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AirportEnd(
    icao: String,
    rules: FlightRules,
    runwayText: String,
    runwayTooShort: Boolean,
    alignment: Alignment.Horizontal,
    textAlign: TextAlign,
    sharedKey: String,
    modifier: Modifier = Modifier,
) {
    val tooShortLabel = stringResource(R.string.plan_runway_short)
    // Join the number and its unit with a non-breaking space so a narrow column
    // at font scale 2.0 wraps after "RWY" instead of clipping "ft" off the end.
    val formattedLength = runwayText.replace(' ', '\u00A0')
    Column(
        modifier = modifier,
        horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FlightRulesSlot(rules = rules, alignment = alignment)
        Text(
            text = icao,
            style = MaterialTheme.typography.headlineSmall.withTabularFigures(),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            textAlign = textAlign,
            modifier = Modifier.sharedRouteElement(sharedKey),
        )
        Text(
            text = stringResource(R.string.plan_runway_value, formattedLength),
            style = MaterialTheme.typography.labelSmall.asChartFigure(),
            // Colour carries the warning rather than a separate icon, so the
            // figure and the judgement of it are the same glyphs. The
            // description says it in words for anyone the colour does not reach.
            color = if (runwayTooShort) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 2,
            textAlign = textAlign,
            modifier = Modifier.semantics {
                if (runwayTooShort) contentDescription = tooShortLabel
            },
        )
    }
}

/**
 * Holds the flight category's space whether or not there is one to show.
 *
 * Above the code rather than below the runway figure, which is where it used to
 * sit. Weather is a property of the *airport*, so it belongs with the code, and
 * putting it above means the two things that grow later — a badge here and a
 * METAR line in the detail view — grow away from the figures rather than pushing
 * them into the chips.
 *
 * The height is reserved unconditionally, so the badge can fade in without
 * shifting anything: "never a layout jump" is only free if the space was
 * there from the start. The fade itself is [FlightMotion.effectsSlow] — the
 * token documented for exactly this, "a chip resolving from unknown" — and
 * has no exit: [rules] only ever moves from [FlightRules.UNKNOWN] to a real
 * category within one card's lifetime (`PlanViewModel`'s weather map is
 * additive, never cleared), so a chip that has resolved never needs to
 * revert.
 */
@Composable
private fun FlightRulesSlot(rules: FlightRules, alignment: Alignment.Horizontal) {
    Box(
        modifier = Modifier.defaultMinSize(minHeight = FlightRulesSlotHeight),
        contentAlignment = if (alignment == Alignment.Start) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        AnimatedVisibility(
            visible = rules != FlightRules.UNKNOWN,
            enter = fadeIn(animationSpec = FlightMotion.effectsSlow()),
            exit = ExitTransition.None,
        ) {
            FlightRulesBadge(rules = rules)
        }
    }
}

/**
 * Distance and time, in two equal columns.
 *
 * Equal columns rather than content-sized chips: content-sized ones give every
 * card a different ragged edge, so scrolling a list of them is a column of shapes
 * that never line up. Fixing the columns means DIST always starts where DIST
 * started on the row above, and the eye can run down one figure without
 * re-finding it — the same reason the numerals are tabular.
 *
 * They stop at two thirds of the card rather than filling it. A pair of chips
 * spanning the full width would wall the map off along a straight horizontal
 * line, and the coast has to be able to run past them for the card to read as one
 * surface with a map on it rather than as a map with a panel over it.
 *
 * **Forced LTR**, for the same reason as [AirportLine]: these figures describe
 * the same fixed, non-mirroring map, so DIST stays under the departure side of
 * the arc rather than swapping under RTL.
 */
@Composable
private fun FactLine(row: RouteRow) {
    val distance = stringResource(R.string.plan_chip_distance) to distanceText(row.distanceNm)
    val time = stringResource(R.string.plan_chip_time) to row.flightTime.format()

    // Past a certain size two chips cannot share a phone's width at all: at scale
    // 2.0 "DIST 5,111 NM" becomes a ribbon of fragments, and the figure the card
    // exists to state is the one thing that must stay one line. Stacked, each chip
    // has the whole width and reads normally. The threshold is where the wrap
    // starts on the narrowest window the app supports, not a round number.
    val stacked = LocalDensity.current.fontScale >= StackChipsAtFontScale
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        if (stacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ValueChip(distance.first, distance.second, Modifier.fillMaxWidth(), ChipContainerAlpha)
                ValueChip(time.first, time.second, Modifier.fillMaxWidth(), ChipContainerAlpha)
            }
            return@CompositionLocalProvider
        }

        // Two equal columns across the full width. An earlier version left a third
        // of the row empty so the map ran out from under the chips rather than
        // ending on a straight edge; on a 360 dp phone at the *default* font scale
        // that left 122 dp a chip, and "DIST 2,847 NM" wrapped to two lines inside
        // it. The chips are translucent, so the coast passes behind them anyway —
        // the gap was buying an effect the alpha already provides, and paying for
        // it in the one thing on the card that must not wrap.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ValueChip(distance.first, distance.second, Modifier.weight(1f), ChipContainerAlpha)
            ValueChip(time.first, time.second, Modifier.weight(1f), ChipContainerAlpha)
        }
    }
}

/**
 * Tall enough for a flight-rules chip, so reserving it costs no later reflow.
 */
private val FlightRulesSlotHeight = 24.dp

/** See the class KDoc: a floor, not a fixed height. */
private val CardHeight = 180.dp

/** The content's inset from the card's edge, on all four sides. */
private val CardPadding = 16.dp

/** The floor in a short window — a phone in landscape, or a split-screen half. */
private val CompactCardHeight = 132.dp

/** Enough container to hold a figure, little enough to let a coastline through. */
private const val ChipContainerAlpha = 0.7f

/**
 * Font scale at which the two figure chips stop sharing a line.
 *
 * Measured rather than chosen: with the chips across the full width of a 360 dp
 * window, the longest figure the app produces — "DIST 5,111 NM" — fits up to 1.2
 * and wraps at 1.3.
 */
private const val StackChipsAtFontScale = 1.3f

@LightDarkPreview
@CompactWidthPreview
@Composable
private fun RouteCardPreview() {
    FlightPlannerTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            val outline = rememberPreviewWorldOutline()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Two places side by side: a long haul over Siberia and a
                // transatlantic leg. If the projection ever stops following its
                // input, these two stop differing and the preview says so.
                RouteCard(PlanPreviewData.longHaul, outline, onClick = {}, onMarkFlown = {}, onReplace = {})
                RouteCard(PlanPreviewData.transatlantic, outline, onClick = {}, onMarkFlown = {}, onReplace = {})
            }
        }
    }
}

/**
 * The two shapes the map has to handle specially: a hop too short for two
 * markers, drawn as one ring, and a north–south leg whose northern end would
 * otherwise sit under the airframe title.
 */
@LightDarkPreview
@Composable
private fun RouteCardShortAndTallPreview() {
    FlightPlannerTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            val outline = rememberPreviewWorldOutline()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RouteCard(PlanPreviewData.shortHop, outline, onClick = {}, onMarkFlown = {}, onReplace = {})
                RouteCard(PlanPreviewData.northSouth, outline, onClick = {}, onMarkFlown = {}, onReplace = {})
            }
        }
    }
}

/** The one state that never appears while clicking around: a runway too short for the airframe. */
@LightDarkPreview
@Composable
private fun RouteCardRunwayTooShortPreview() {
    FlightPlannerTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            RouteCard(
                row = PlanPreviewData.runwayTooShort,
                outline = rememberPreviewWorldOutline(),
                onClick = {},
                onMarkFlown = {},
                onReplace = {},
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
