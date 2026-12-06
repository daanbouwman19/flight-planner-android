# Working on flight-planner-android

A native Android flight planner: generates flyable routes between real airports
constrained by aircraft range and runway length, logs flights, shows statistics,
and draws the route on a 3D globe. 100% Kotlin, fully offline, no server.

It is a ground-up fork of a Rust desktop app that lives at
`J:\projects\flight-planner`. **That repo is the behavioural reference.** When
porting anything — scoring, statistics, route generation — read the Rust original
first and port it field-for-field rather than reinventing it. Where the port
deliberately diverges, say so in a KDoc.

## Workspace Skills

The project provides specialized skills in `.agents/skills/`:
- **`compose-expert`** (`.agents/skills/compose-expert/SKILL.md`): Advanced Jetpack Compose UI patterns, state hoisting, recomposition optimization, and shared composable structure.
- **`kotlin-specialist`** (`.agents/skills/kotlin-specialist/SKILL.md`): Idiomatic Kotlin, coroutine concurrency, Flow streams, sealed class hierarchies, and type-safe DSLs.
- **`material-3`** (`.agents/skills/material-3/SKILL.md`): Material Design 3 tokens, component specs, and adaptive layout guidance.

## Read these first

| Document | What it settles |
| --- | --- |
| [docs/PLAN.md](docs/PLAN.md) | Architecture, module layout, the data pipeline, the parity matrix |
| [docs/UI-PLAN.md](docs/UI-PLAN.md) | The task breakdown (stable IDs — "do B4"), design and motion direction, phase status |
| [docs/WEATHER-PLAN.md](docs/WEATHER-PLAN.md) | Phase F′ (weather / Sky Profile): what shipped, the known defects, and what is left. **Resumable — read its Known defects first** |
| [docs/WEAR-PLAN.md](docs/WEAR-PLAN.md) | The watch app: what shipped, the defaults picked for the open design questions, and what is deliberately not there yet |
| [docs/DESIGN-SYSTEM.md](docs/DESIGN-SYSTEM.md) | The `:core:designsystem` API every screen builds on |
| [docs/API-GROUND-TRUTH.md](docs/API-GROUND-TRUTH.md) | What actually compiles in the pinned dependency versions |

## Invariants

These are not preferences. Breaking one is a defect even when it compiles.

### Material 3 Expressive is reached only through `:core:designsystem`

`material3` is now on **`1.5.0`** (matching Compose BOM `2026.12.00`), after
spending early development pinned to `1.5.0-alpha26` above the BOM. The
Expressive surface still carries `@ExperimentalMaterial3ExpressiveApi`, so
screens never import an Expressive symbol directly.

So in `:app` and any `:feature:*` module, do not import `MaterialShapes`,
`MotionScheme`, `LoadingIndicator`, `ButtonGroup`, `FloatingToolbar`,
`SplitButtonLayout`, `FloatingActionButtonMenu` or the wavy progress indicators.
If you need one, surface it from `:core:designsystem` first. Any future
Expressive API change stays a one-module change.

### Never call `spring()` or `tween()` outside `:core:designsystem`

Name a motion token — `FlightMotion.spatial()`, `.effects()`, and so on. A screen
knows it is moving a card; it does not know it wants `dampingRatio = 0.8f`. This
is what keeps motion coherent and retunable in one place.

### No `Build.VERSION.SDK_INT` guards

`minSdk` is **35** (Android 15). Dynamic colour (31), predictive back and per-app
language (33), edge-to-edge enforcement (which follows `targetSdk` 35+) and all of
`java.time` (26) are unconditionally present. A guard for an API level below
`minSdk` is a branch no supported device can take, so it cannot be tested and rots
silently. Lint does **not** reliably flag these — `ObsoleteSdkInt` missed one — so
`checkInvariants` does it instead. See [Verifying a change](#verifying-a-change).

**It was 36, and the floor moved down rather than the rule loosening.** Nothing the
app is built on needed 36, so the higher floor was spending install base on a
simplicity it was not buying. If a future API genuinely needs a newer platform,
raise this floor rather than branch beneath it.

### Cold start stays under 500 ms

**Measure it with `:macrobenchmark`, not by hand.**

```bash
./gradlew :macrobenchmark:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.github.daanbouwman.flightplanner.macrobenchmark.StartupBenchmark
```

Twelve cold launches, ~35 seconds, on the `benchmarkRelease` variant. Latest figure:
**152 ms median `timeToInitialDisplayMs`** on the SM-S942B (2026-11-02, Android 17 /
SDK 37, `startupBaselineProfile`, with the profile regenerated after the route map
moved into `:core:mapscene`). Before it: 166 ms on 2026-09-16 after Phase H added the
widget and its WorkManager dependency, 169 ms before that — on an older OS, so not a
like-for-like comparison. The older ~370 ms came off an emulator and is different
hardware, not a regression that was fixed.

On Android 17 a run can fail before it measures anything with `Package … must not be
running prior to cold start!`: about 70 ms after the benchmark force-stops the app,
the system starts it again to deliver `BOOT_COMPLETED` to WorkManager's
`RescheduleReceiver`, which races the benchmark's own check. It is intermittent —
the next run passed — so re-run before suspecting the app.

Anything added to `Application.onCreate`, a Hilt `@Singleton` constructor, or an
`androidx.startup` Initializer runs before first frame and spends that budget. In
particular:

- The airport index loads from a **prebuilt binary asset** via `AirportIndexLoader`.
  Rebuilding it from SQLite rows was measured at 646 ms and was deleted. It must
  not come back.
- `timeToInitialDisplay` stops at the first frame, and this app holds a splash
  screen *after* that until the index and the stored theme settle. A regression in
  the index load therefore shows up as a longer splash a user can see and **not**
  in this number. Covering it would need `reportFullyDrawn`, which the app does
  not call.
- **A debug APK is `debuggable` and runs largely interpreted, so timings taken
  from it are meaningless** — 872 ms debug versus 157 ms non-debuggable for
  identical code. `:macrobenchmark` has no debug variant for this reason, and
  `androidx.benchmark.suppressErrors` must stay unset so the library keeps
  refusing a debuggable target.
- **`app/src/main/generated/baselineProfiles/` is generated and committed. Never
  hand-edit it.** It is worth 25 ms of cold start. Regenerate with
  `./gradlew :app:generateBaselineProfile`, which drives the app on a physical
  device and rewrites both files; commit the result. It does not run as part of an
  ordinary build, by design. It runs every test class in `:macrobenchmark`, not
  just the generator — about 9 minutes — and on every connected device
  (`useConnectedDevices = true`). `:wear` shares the application id, so with the
  watch attached, set `ANDROID_SERIAL` to the phone first, for this and for the
  benchmarks.
- **A baseline profile is invisible to `CompilationMode.None` and to
  `CompilationMode.Partial()`.** The first resets the installed profile away, the
  second warms the JIT three times before measuring. Read the
  `...BaselineProfile` benchmarks instead — `Partial(Require, warmupIterations =
  0)` — which are the only ones in a state a shipped app is ever in.

Every caveat below applies to hand-measurement, which is now the fallback rather
than the method:

- Measure a median of ~12 launches and discard scheduler outliers. Do not measure
  immediately after install: the first runs include dex verification and JIT
  warm-up and read ~130 ms high.
- **An emulator number is only comparable to another taken minutes earlier on the
  same idle host.** Measured here: one unchanged APK gave a 424 ms median and then
  ~712 ms later in the same session, after a series of Gradle builds had loaded the
  host — a drift far larger than most regressions worth hunting. A before/after
  comparison spanning a work session therefore proves nothing.
- Order matters even inside one `:macrobenchmark` run: the startup benchmark that
  ran last, after five minutes of flinging, reported a 30 ms higher median than
  the one that ran first on the same code. Re-run the one you care about on its
  own rather than reading a suite in sequence.

### The system bars stay empty

The window is edge to edge and the status and navigation bars are **transparent —
nothing is painted behind them**. Content scrolls up under the clock and down under
the gesture handle. A scrim, however subtle, reads on a device as an opaque bar the
moment a card is behind it; so does an inset padding left on a container that
outlives its children, because its background then paints a bar-height strip. Both
were built and removed in Phase B+. Legibility where the app's glyphs meet the
system's is handled by `FlightPlannerTheme` setting `isAppearanceLightStatusBars`
and `isAppearanceLightNavigationBars` from the scheme it resolved — never from the
system night setting, which is a different question once Cockpit exists.

### Flight-rules colours are semantic and never dynamic

VFR green, MVFR blue, IFR red, LIFR magenta are standard aviation chart colours; a
pilot reads the colour before the letters. They live outside the Material scheme
in `LocalFlightRulesColors` and are never derived from wallpaper. `FlightRulesContrastTest`
enforces both legibility (4.5:1) and mutual distinguishability — the latter caught
IFR and LIFR sitting 0.05 apart in normalised RGB. If you retune a colour, that
test decides whether you may.

### Do not suppress warnings

No `@Suppress` and no `let _ = x` equivalents; fix the root cause. `@OptIn` for a
genuinely experimental API is not suppression and is expected throughout — the
Expressive surface requires `ExperimentalMaterial3ExpressiveApi`.

Do not delete, `@Ignore`, or weaken a test to make a build pass. If a test encodes
a wrong expectation, say so explicitly rather than quietly changing it.

## Verifying a change

```bash
./gradlew build                      # compiles everything, runs all tests + lint
./gradlew :core:routing:test         # fast: the pure-JVM algorithms
./gradlew :core:designsystem:testDebugUnitTest
./gradlew checkInvariants            # the three invariants below that a compiler cannot see
```

Three of the invariants above are enforced by `checkInvariants`, registered on every
module by the convention plugins and wired into `check`, so `./gradlew build` runs it:
Expressive imports outside `:core:designsystem`, `spring()`/`tween()` imported outside
it, and `Build.VERSION.SDK_INT` anywhere. It is a line regex over `src/**/*.kt`, in
[`build-logic/src/main/kotlin/InvariantChecks.kt`](build-logic/src/main/kotlin/InvariantChecks.kt)
— blunt, but all three of these compile cleanly and one already slipped past Lint.
Comment lines are skipped, so prose may name `SDK_INT`. Adding a rule means adding an
entry to `INVARIANTS`; **verify a new one by planting a violation and watching it fail**,
because a rule that matches nothing passes silently and looks identical to a clean tree.
The remaining invariants — the empty system bars, cold start, the flight-rules colours —
are not expressible this way and are still enforced by tests, `:macrobenchmark`, and you.

**Screenshot goldens are part of `check`.** `:app:verifyRoborazziDebug` compares 161
PNGs under `app/src/test/goldens/` pixel for pixel, so a visual change — intended or
not — fails `build` and CI until the goldens are re-recorded:

```bash
./gradlew :app:recordRoborazziDebug            # rewrites every golden
./gradlew :app:recordRoborazziDebug --tests '*PlanGoldens*'   # one subject
git diff --stat -- app/src/test/goldens         # then LOOK at what changed
```

A failed verify writes reference / diff / new triptychs under
`app/build/outputs/roborazzi/<subject>/<state>/` (CI uploads them). Look at the diff
before re-recording: a golden that changed for a reason you did not intend is the
test doing its job. Each screen sits under eight variants — light, dark, Cockpit,
Chart, RTL, font 2.0, 700 dp, 1280 × 800 — one axis at a time; the harness and
what it holds still are documented on `GoldenSuite` in
`app/src/test/java/.../ui/goldens/Goldens.kt`. The globe is not goldened: under
Robolectric it takes the app's own no-renderer fallback.

`adb` is not on `PATH`:
`C:\Users\daanb\AppData\Local\Android\Sdk\platform-tools\adb.exe`

**A UI change is not verified until a screenshot of it has been looked at.** A green
build, a passing test and a correct preview together said nothing about the Phase B+
Plan screen shipping a solid bar across the status bar: a preview cannot show window
insets, chrome that retracts, or anything else driven by scrolling. Install it and
look — at rest *and* in the state the change is actually about.

```bash
./gradlew :app:installDebug
adb shell am force-stop com.github.daanbouwman.flightplanner
adb shell am start -n com.github.daanbouwman.flightplanner/.MainActivity
adb exec-out screencap -p > shot.png
# `input swipe` is often read as a tap and opens a card. Drive a scroll explicitly:
adb shell "input motionevent DOWN 540 1800; input motionevent MOVE 540 1300; \
           input motionevent MOVE 540 800; input motionevent UP 540 800"
```

Determining whether an API exists in the pinned versions is done by **compiling a
throwaway probe**, never by reading documentation — the docs describe several
release trains at once. Write a file referencing the symbols, run
`./gradlew :app:compileDebugKotlin`, read the errors, delete it. "Unresolved
reference" means absent; "cannot access … it is internal" means present but
unusable. Both are compile errors and only the message distinguishes them.

## Module boundaries

| Module | Rule |
| --- | --- |
| `:core:model` | Pure JVM. No Android imports, ever |
| `:core:routing` | Pure JVM. No Android, no Compose. The algorithms live here so they stay unit-testable in milliseconds |
| `:core:database` | Room + repositories. Knows nothing about UI |
| `:core:handoff` | Pure JVM. What the two apps agree on: the URI grammar the watch writes and the phone reads, and the theme the phone publishes and the watch follows. Depends on nothing, so both APKs can |
| `:core:aircraftart` | Pure JVM. The aircraft outlines — `AircraftShapes.kt`, **generated by `:tools:aircraftart`, never hand-edited** — and `AircraftArt`, the rule that picks one for an airframe. Both apps draw from it. Regenerating needs the simulator on `H:\flightsim`; see `tools/aircraftart/data/shapes.ini` |
| `:core:mapscene` | Compose **graphics** only — never Material of any kind, never the Compose compiler, never the database or the network. The route map as geometry and draw calls: `routeMapScene`, `drawRouteMap`, `RouteMapStyle`, the ink constants and the shared aircraft-outline cache. Both apps draw through it — `:app` via `:core:designsystem`'s `RouteMap`, `NetworkMap` and widget masks, `:wear` directly — so a width or a rule is retuned once |
| `:core:designsystem` | Knows `:core:model` (for `FlightRules`), `:core:routing` (for the geometry `RouteMap` projects), `:core:aircraftart` (the outlines `AircraftSilhouette` and the route map's plane draw) and `:core:mapscene` (the scene `RouteMap` binds to the theme). Must never know the database or the network |
| `:app` | Phone screens. Reaches Expressive and motion only through `:core:designsystem` |
| `:wear` | Watch screens. See below — it may not touch `:core:designsystem` at all |

### The watch never imports the phone's Material

`:wear` is a second application module for Wear OS. Its Material surface is
`androidx.wear.compose:compose-material3`, which is a **different library** from
the `androidx.compose.material3` the rest of the app is built on, not a subset of
it — so none of `:core:designsystem` comes across, and `:wear` does not depend on
it. That is also why `:wear` does not apply the `flightplanner.android.compose`
convention plugin: that plugin adds the phone's `material3`, pinned to an alpha
for the Expressive surface, to whatever module applies it, and a watch APK has no
business carrying it. `:wear` enables Compose itself and names the Wear artifacts.

What it shares instead is everything below the Material line: `:core:model`,
`:core:routing`, `:core:handoff` and `:core:aircraftart`, all pure JVM, and
`:core:mapscene`, which is Compose graphics with no Material in it. Route
generation, the great-circle maths, the map projection *and the drawing of the
map* are the same code on both devices; the watch passes its own
`RouteMapStyle` and its own inks, which is documented on `WatchRouteMap`. Keep
`:core:mapscene` free of Material — the moment it takes any, the watch loses its
only way to share the phone's drawing.

`checkInvariants` does not yet enforce this — its rules are written against
`androidx.compose.material3` imports, which is the right test for `:app` and the
wrong one for a module that must import *none* of it. Adding that rule needs a
planted violation to verify against, per [Verifying a change](#verifying-a-change),
so for now it is the module's build file and this paragraph.
