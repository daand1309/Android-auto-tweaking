# Bijrijder — foundations plan

> Its "no Rust" was replaced by the owner on 22 Dec 2026: see `RUST_REWORK_PROMPT.md`.

*Written 8 Dec 2026, at version 1.415 (about 29,000 lines of Kotlin and 101 test files).*

## The idea in one paragraph

The app works and is well tested where it counts. But each feature has been built on top of the last, mostly in a
few very big files, with hand-made threads. Rewriting it in another language wouldn't make it faster: the car, the
adapter and Android's own services set the pace (see the Rust answer). Instead this plan **rebuilds the foundation
in place**. It goes step by step, one version at a time, and changes nothing you see unless a step says so. The
goals: the app should stay smooth and reliable as it grows, every new feature should be cheaper and safer to add,
and it should use less battery in the car.

## What it looks like today (measured)

| Where | Size | Why it matters |
|---|---|---|
| `MainActivity.kt` | 3,679 lines, 169 functions, 16 pages in one class | Every settings change risks the rest; slow to work in |
| `DriveMonitorService.kt` | 1,929 lines | The "brain" (drive detection → greeting → music → alerts) is tangled with Android plumbing, so its decisions are hard to test |
| `DriveModeActivity.kt` | 1,537 lines, 4 tabs in one class | Same problem as the main screen |
| `Greeting.kt` | 1,434 lines | The pure text and the audio playback live together |
| `ObdManager.kt` | 1,195 lines | The connect loop, polling lanes, logging, trip and fuel logic all in one place |
| `DriveCar3DView.kt` | 1,173 lines | Road, buildings, lamps, chips, doors and easter eggs all in one `onDraw` |
| Threads | 33 `Thread(`, 19 `Handler(`, 128 `@Volatile`, no coroutines | Most past bugs were in this area (socket leak on stall, late worker posts after stop, audio-focus leak) |
| Settings | `Prefs.kt` 771 lines, built in 103 places | No grouping, easy to read the wrong key or to read it too often |
| Errors | 171 `runCatching` | Most swallow the failure silently: when something breaks, the log doesn't say so |
| Singletons | 98 `object`s | Fine for pure maths; risky for shared live state |

**Already good, and kept as it is:**
- **Clear packages** for the car data, road map, traffic and the Android Auto side (`obd/`, `roads/`, `traffic/`, `car/`).
- **Pure, unit-tested logic:** the driving score, gear advice, road events, route memory and map glide.
- **The design kit:** `Ui`, `Style`, `Motion`, `LineIcon`.
- **The read-only gate** (`ObdLink.ReadOnly`) and its tests.

## Ground rules for the whole plan

- **Nothing about the car changes.** The read-only gate stays the single door to the car and its tests stay. No new
  OBD services, no service 27, no sessions. The privacy rules are unchanged.
- **Your settings and data survive every step.** The settings-file id `drive-music`, the stored keys, the trip and
  route-memory files and the package name all stay. A settings migration gets a test before it ships.
- **One phase = one or a few versions, each green on CI** (build, unit tests, emulator tour, release) before the next
  starts. The emulator screenshot tour is compared before and after: a pure refactor must give the same screens.
- **Behaviour first, then moving code.** Before a big file is split, its important behaviour gets pinned by tests,
  so the split can't silently change it.
- **A test drive after the risky phases** (2 and 3), with a drive log, before going on.

---

## Phase 0 — Safety net and a baseline (small, invisible)

1. **A performance baseline on CI.** A Drive Mode trace on the emulator (frame times on the Car tab, parked and with
   a simulated drive), redraws per second when nothing changes, memory of the 3D car's frame cache (36 frames ×
   ~0.7 MB ≈ 25 MB) and wake-ups per minute. It's stored as a CI artifact, so every later phase can show "before →
   after".
2. **Drive replay tests.** A test feeds a recorded drive (OBD readings, Bluetooth and media events, *no positions or
   personal data*) through the brain and checks what it decides: greeting started, music started, alerts. This pins
   the behaviour of `DriveMonitorService` and `ObdManager` before they're touched. It's built from the shape of your
   real drive logs, with the values made up.
3. **A rule for errors:** replace the silent `runCatching { }` with a small helper (`quietly("what")`) that logs a
   failure to the drive log once, then carries on. Nothing gets more fragile, and the next "it didn't work" comes
   with a reason in the log, as the map's `MAP: off - …` lines did.

## Phase 1 — Split the screens (invisible)

1. **Main screen: one file per page.** `MainActivity` becomes a thin host (navigation, back, the 5-second refresh) and
   each `Page` becomes its own class in `ui/pages/` (`HomePage`, `ObdPage`, `DriveModePage`, `VoicePage`, …). They
   share a small `PageContext` (settings, the `Ui` kit, "go to page", "refresh").
2. **Drive Mode: one class per tab.** `CarTab`, `MusicTab`, `GoTab` and `RadioTab` move into `drive/tabs/`; the activity
   keeps the pager, the opening animation and the tick. The coach row becomes its own small view (`CoachRow`).
3. **The 3D scene in layers.** `DriveCar3DView` hands drawing to small layer classes (`RoadLayer`,
   `BuildingsLayer`, `SignalsLayer`, `LampsLayer`, `ChipsLayer`, `DoorsLayer`, `EggsLayer`), each owning its paints
   and eases. A layer that has nothing to show is skipped, and each can say whether it needs another frame. That's the
   key to Phase 5's battery win.

After this phase no file should be over about 800 lines, and adding a settings page or a scene effect touches one file.

## Phase 2 — The brain as a state machine (invisible; test drive after)

`DriveMonitorService` decides a lot with flags spread over 1,900 lines (car connected, greeting done, music started,
paused by us, grace periods). This phase pulls that logic out into a pure **`DriveBrain`**:

- **States:** idle → car seen → greeting → music starting → playing ⇄ paused → drive ending → idle.
- **Events in:** Bluetooth or Android Auto connected or disconnected, media state changed, speech done, OBD alert,
  timers.
- **Commands out:** speak, start music, resume, show alert, log.

The service becomes the adapter: it turns Android callbacks into events and commands into real calls. The brain is
then tested completely by the Phase 0 replay tests, including the awkward cases (YouTube Music pausing itself after
the greeting, a call mid-greeting, Bluetooth flapping at a red light).

`Greeting.kt` splits the same way: `GreetingText` (pure, already partly there) and `Greeter` (audio, focus, premium
voice → phone voice fallback).

## Phase 3 — One way to do work in the background (invisible; test drive after)

Replace the hand-made threads, handlers and volatile flags with **Kotlin coroutines** and **flows**:

- **One scope per job** (OBD connection, map feed, traffic feed, updater). Stopping a scope cancels everything inside
  it, which removes the whole class of "a late worker posted after stop" and "socket left open on stall" bugs.
- **Live car data as a `StateFlow`.** `ObdManager` publishes snapshots (`live`, `body`, `trip`). Drive Mode, the home
  screen, Android Auto and the gear advice collect what they need. This replaces the `onLiveChanged` /
  `onBodyChanged` callbacks and most of the `@Volatile` fields.
- `ObdManager` is split along the way into `ObdConnection` (connect, reconnect, back-off), `ObdPoller` (rounds, quick
  lane, body bursts, the `nap`/`wake` logic) and `CarState` (what was read, the trip, fuel per mode), keeping
  `ObdSession` and the read-only gate as they are.

The timing that was tuned on your drives stays exactly the same: the quick lane at ≥150 ms, body reads every 3 s
while moving, retry after 3 s, once a minute after that. The replay tests and a drive log check it.

## Phase 4 — Settings and data (invisible)

- **`Prefs` grouped by subject:** `DriveModeSettings`, `VoiceSettings`, `MusicSettings`, `MapSettings`, `ObdSettings`,
  with the same keys underneath. A settings change is published as a flow, so screens update themselves instead of
  re-reading on every tick.
- **One owner per stored file** (trips, route memory, mode fuel, catalyst log, radio list). Each is written atomically
  (write to a temporary file, then rename), so a crash or a flat battery can never leave half a file.
- **A backup and restore test** that round-trips every restorable setting, so a new setting can't be forgotten in
  backups.

## Phase 5 — Performance and battery, by measurement

Using the Phase 0 baseline:

- **Draw only when something changes.** Parked with nothing moving, Drive Mode should draw at 0 fps (today the
  easter-egg snow and some eases keep it busy). While driving, the 3D scene runs at the display rate, and the numbers
  update when a reading arrives.
- **Smaller 3D frame memory:** decode frames at the size actually shown (often less than 600 px wide in portrait),
  and cache fewer frames when parked.
- **Map and buildings:** time spent per frame in matching and `Buildings3D.Mesh`, from the trace. Only what the trace
  shows is worth doing.
- **Wake-ups:** GPS only while Drive Mode shows the road; feeds stop when the screen is off.

Each change ships with its before and after numbers in the commit.

## Phase 6 — Build hygiene (invisible)

- **A `:core` module** for everything pure: OBD decoding, the score, gear advice, roads, traffic, route memory, the
  drive brain. Its tests run as plain JVM tests without Robolectric, much faster, and the module *can't* use Android
  by accident, which keeps the logic honest.
- **Lint with a baseline** and a few static checks (unused code, long functions) on CI, so the files stay small.
- **Removing what's dead:** `Prefs.showSplash` and other settings kept only for old settings files get a documented
  "read once, then ignore" path. Unused strings and old assets go.

---

## Order, size and what you'd notice

| Phase | Risk | Size | You'd notice |
|---|---|---|---|
| 0 Safety net | low | small | nothing (better logs when something fails) |
| 1 Split screens | low | medium | nothing |
| 2 Drive brain | **medium** | medium | nothing, if all goes well; **test drive** |
| 3 Coroutines + flows | **medium** | large | snappier reconnects; **test drive** |
| 4 Settings and data | low | small | nothing |
| 5 Performance | low | medium | less battery and heat in the car, smoother parked |
| 6 Build hygiene | low | small | nothing |

New features can carry on between phases, ideally in the newly split files, so the old big ones don't grow again.

## What this plan deliberately does *not* do

- **No language change** (Rust, Flutter, …) and **no Jetpack Compose rewrite** of the UI. The look comes from the code-built
  design kit and it's what you like; Compose would mean redoing every screen for no visible gain.
- **No new permissions and no new data leaving the phone.**
- **No change to the car rules.**

## Decisions for the owner

1. **Go ahead with Phase 0 + 1 now?** Low risk, nothing visible.
2. **Phases 2 and 3 each need one ordinary drive with a drive log afterwards.** OK to schedule them around your
   drives?
3. **Snow in Drive Mode keeps the screen drawing while parked in December.** Keep it as it is until Phase 5's
   "draw only when needed" lands, or limit it now to the first minute after parking?

---

# Runbook — how each phase is done

*Status: **All phases (1-6) released, 4-6 in 1.505** (15 Dec 2026). **Phases 1-3 released in 1.495** (15 Dec 2026; phase 2 = `brain/DriveBrain`, phase 3 = coroutines + `CarState` flows,
`ObdConnection`/`ObdPoller`/`TeachSession`; each Haiku-reviewed, fixes in). Waiting for a real drive log on 1.495 before phase 4.
**Phase 1 built** (15 Dec 2026, owner "go phase 1"; then "make phase 2 and 3 as well"): MainActivity 3757 -> 484,
DriveModeActivity 1684 -> 638, DriveCar3DView 1939 -> 399 lines (`ui/pages/`, `drive/tabs/`, `drive/scene/`); still over 800:
DriveMonitorService (phase 2), ObdManager (phase 3), Greeting (phase 2), RoadAhead and Prefs (pure data / logic, left as they are).
**Phase 0 built** (owner, 8 Dec 2026: "if you can build phase 0 and it doesn't affect the current app I
will allow it"): 0.1 `quietly` in the core spots (only adds a `QUIET:` log line when something fails), 0.2 `PerfBaseline`
(androidTest, never fails, writes `perf.txt` into the screenshots artifact), 0.3 `DriveFlowTest.aWholeDriveReplaysInOrder`.
Phases 1-6: **waiting for the owner's "go".** Owner, 8 Dec 2026: "not yet, just document
everything so when I say go phase 1 you are ready". Start a phase only on the owner's explicit "go phase N".
Phase 0 is the safety net for Phase 1: on "go phase 1", do the small Phase 0 items 0.1–0.3 first, in the same
version (or ask the owner if they want them separately).*

## Before every phase (checklist)

1. `git pull` on `claude/android-auto-driving-music-0woij0`; the last CI run green; note its run number (= "before").
2. Download that run's `screenshots` artifact into the scratchpad (`gh api .../actions/artifacts/<id>/zip`): the
   **before** set of the ScreenshotTour (~75 PNGs, 320 px). After the phase, compare with a pixel diff
   (`PIL.ImageChops.difference`, ignore the clock/time text area). For a refactor phase only expected differences are
   allowed: none, or animation timing.
3. Run the full local check:
   `./gradlew -q --offline -Dorg.gradle.jvmargs=-Xmx2g compileDebugKotlin compileDebugAndroidTestKotlin testDebugUnitTest lintDebug`
4. **Things the emulator tests reach into — keep their names and behaviour.** Grep before moving anything:
   `grep -rn "ForTest\|TAB_\|contentDescription" app/src/androidTest`. Today they use:
   `MainActivity.openPageForTest / pageNamesForTest / scrollForTest / cutOffTextsForTest / smallTargetsForTest`,
   `DriveModeActivity.TAB_CAR/MUSIC/GO/RADIO`, `pagerForTest`, `closeSheetForTest`, `showMoreForTest`,
   `DriveMonitorService.simulateCarStateForTest` (21 uses) / `simulateIgnitionOffForTest` /
   `simulateMonitorRestartForTest` / `pretendPlayingForTest`, `ObdManager.setLiveForTest` — plus exact log strings
   and visible texts (tests: `DriveFlowTest`, `LargeTextTest`, `NewUserJourney`, `RadioPlaybackTest`, `ScreenshotTour`).
   These hooks stay on the class the test calls (delegating inward if the code moved).
5. Commit in small steps (one page / one tab / one layer per commit), each compiling and passing the unit tests, so a
   problem bisects to one move. Push at the end of a working session at the latest (stop hook).
6. After CI is green: PushNotification "Bijrijder 1.<run> is out", as usual. Update this file's status line and
   CLAUDE.md ("Foundations: phase N done in 1.<run>").

## Phase 0 — safety net (the items Phase 1 relies on)

- **0.1 `quietly`**: `Quietly.kt` — `inline fun <T> quietly(what: String, block: () -> T): T?` = runCatching that logs
  `DriveLog.log("QUIET: $what failed - ${e.javaClass.simpleName}")` **once per `what` per process** (a `HashSet`), no
  stack traces, no values (privacy: an exception message can hold a path or a name - log the class name only).
  Replace the 171 `runCatching` gradually: in Phase 0 only in `DriveMonitorService`, `ObdManager`, `MapRoad`
  (the places where "it silently didn't work" hurt); leave pure parsers' `runCatching { }.getOrNull()` alone (a bad
  input there is normal, not a failure). Test: `QuietlyTest` (logs once, returns null, rethrows nothing).
- **0.2 Performance baseline**: a `PerfTrace` instrumented test (new, in `androidTest`) that opens Drive Mode on the
  Car tab with `setLiveForTest` (parked 20 s, then a fake drive 20 s, 60 km/h, rpm 2000), and records with
  `FrameMetricsAggregator`/`Window.addOnFrameMetricsAvailableListener`: frames drawn, janky frames (>16.6 ms), p50/p95
  draw time; `Debug.getNativeHeapAllocatedSize` + Java heap before/after. Writes `perf.txt` into the screenshots
  artifact folder. Emulator animations are off - so the test switches `Motion.enabled` on for its own run and
  `ValueAnimator` duration scale can't be changed: note it in the file; numbers are for comparison between runs, not
  absolute.
- **0.3 Drive replay test** (unit, Robolectric not needed once Phase 2 lands; until then pins the visible outcomes
  through `simulateCarStateForTest` in a new androidTest `DriveReplayTest`): a made-up drive script (car Bluetooth
  on → greeting → music → YouTube Music pauses by itself → resumes → OBD alert → car off) and the expected
  `DriveLog` lines in order. Values made up; **no positions, names, VIN, plate, addresses**.

## Phase 1 — split the screens (in detail)

### 1A. MainActivity (3,679 lines → host ≤ ~600 + `ui/pages/`)

New package `com.daand.drivemusic.ui.pages`. One shared context object instead of 34 activity fields being reached
from everywhere:

```kotlin
/** What every settings page may use; implemented by MainActivity. */
interface PageHost {
    val activity: Activity
    val prefs: Prefs
    fun go(page: Page)                     // navigate (moves the Page enum out of MainActivity, same names/titles)
    fun refresh()                          // render() again
    fun toast(text: String)
    fun pickDocument(req: Int, mime: String) // the activity-result plumbing stays in the activity
    fun askText(...); fun askNumber(...)   // dialogs
}
abstract class SettingsPage(val host: PageHost) {
    abstract fun render(root: LinearLayout)
    open fun onResult(req: Int, data: Intent?) = false
    open fun onPermission(req: Int, granted: Boolean) = false
    open fun onPause() {}
    open fun onDestroy() {}
}
```

The building helpers used by every page (`title`, `header`, `openGroup`, `addRow`, `addCard`, `text`, `button`,
`row`, `stepper`, `check`, `switch`, `pageHeader`, `navRow`, `quickBtn`, `stepperLike`, `warnCard`, `stepRow`,
`statRow`, `dp`, lines ~2534–2745 and ~3448–3678) move into **`ui/pages/PageKit.kt`** (a class holding the current
`group`, taking the `PageHost`). Move it first: every page needs it.

Where each part goes (functions as of 1.418, line numbers approximate):

| New file | Takes from MainActivity |
|---|---|
| `HomePage.kt` | `renderHome`, `carScreen`, `faultBox`, `needsState`, `needsCard`, `searchBox`, `showSearch`, `featureGrid`, `addFeatureRow`, `openFeature`, `featureState`, `serviceStateText`, `carOffLine`, `adapterPromptCard`, `carCard` (2146–2408, the big one), `homeCar`, `updateHomeCar`, `openMusicApp`, `lastDriveDetails`, `whereIsMyCar`, `enableParking`, `homeSignature`; fields `homeQuery`, `searchField`, `searchToTop`, `homeStage` |
| `SetupPage.kt` | `renderSetup`, `setupItems`, `microG` (+ its 2 fields), `fullScreenAllowed`/`Missing`/`openFullScreenSetting`, `hasNotificationAccess`, `openAppSettings` |
| `MusicPage.kt` | `renderMusic`, `pickMusicApp`, `openEqualizer` |
| `GreetingPage.kt` | `renderGreeting`, `askFollowTopic`, `tryUpdateQuestion`, `testDriveUpdate`, `askName`, `askBirthday`, `askCity`, `saveWeatherLocation`, `useMyLocation`, `askPronunciation`; field `newsCheckRunning` |
| `VoicePage.kt` | `renderVoice`, `openTtsSettings`, `ensureVoiceEngine`, `releaseVoiceEngine`, `stopVoiceSample`, `playSample`, `sampleSoon`, `shortSample`, `setStyle`, `styleCard`, `accentChips`, `voiceRow`, `premiumVoiceSection`, `sampleButlerLine`, `previewVoice`, `refreshIfOn`, `pickEngine`; fields `voiceTts*`, `voiceList`, `voiceEngines`, `accentFilter`, `samplePlaying`, `sampleRunnable` (released in `onPause`/`onDestroy` as now) |
| `DriveModePage.kt` | `renderDriveMode`, `driveModesBlock`, `roadGpsAllowed`, `askRoadGps`, `roadMapBlock`, `mapPackRows`, `roadMapSummary` (REQ_ROAD_GPS result) |
| `ObdPage.kt` | `renderObd`, `requestBtForObd`, `chooseObdDevice`, `testObd`, `batterySection`; field `obdTestRunning` |
| `StatsPage.kt` | `renderStats`, `tripStatsHeader`, `statRow` (if not in PageKit) |
| `TripsPage.kt` | `renderTrips`, `liveReport`, `fuelPriceSection`, `ageText`, `refreshFuelPrice`; field `fuelPriceFetching` |
| `CarPage.kt` | `renderCar`, `addRadioStation`, `addCheckedStation`, `findFmFrequency`, `linkCompanion`, `askPlace`, `openAndroidAutoSettings`, `pickCarPhoto`, `saveImageInBackground`, `readNBytesCompat` |
| `ServicePage.kt` | `renderService`, `rdwSection`, `serviceSection`, `syncServiceWithCar`, `pickServiceDate` |
| `IssuesPage.kt` | `renderIssues`, `watchIssues`, `latestCatalyst` |
| `UpdatesPage.kt` | `renderUpdates`, `checkForUpdate`, `installUpdate`; fields `availableUpdate`, `updateBusy`, `updateMessage` (the home screen's update card reads them through a small `UpdateState` object) |
| `HelpPage.kt`, `BackupPage.kt`, `ThemesPage.kt` | `renderHelp`; `renderBackup`; `renderThemes`, `pickTheme`, `themeSwatch` |

MainActivity keeps: `onCreate/onResume/onPause/onDestroy`, `go`, `handleBack`, `onBackPressed`, `render` (now a
`when` that creates/keeps the page object), the 5 s `homeTick` + `touching`/`scrolledAt`/signatures (they gate the
whole screen), `dispatchTouchEvent`, `onActivityResult`/`onRequestPermissionsResult` (forward to the current page),
the launch animation (`holdForLaunchAnimation`, `playLaunchIntro`), `openDriveMode` + its 2 flags, and the
`*ForTest` hooks (unchanged signatures; `openPageForTest` takes the same names).

Order of work: PageKit → the small pages (Help, Themes, Backup, Issues, Service, Updates, Stats) → Music, Setup,
DriveMode, Obd, Trips, Car, Greeting → Voice (has the TTS lifecycle) → Home last (most state, the live tick).
Check after each: unit tests + the page in the ScreenshotTour diff.

### 1B. DriveModeActivity (1,537 lines → host ≤ ~600 + `drive/tabs/`)

| New file | Takes |
|---|---|
| `drive/tabs/CarTab.kt` | `buildCarPage`, `speedHero`, `quietTile`, `carTile`, `updateCarPage`, `buildStrip`, `updateStrip`, `fitText`, the `car3d`/tile fields, `roadNow` + `mapRoad` start/stop |
| `drive/tabs/CoachRow.kt` (a View) | `coachRow`, `showMode`, `updateCoach`, `logAdvice`, `turbo`, `eggTaps`, `turboUntil`, the advisor + advice fields (log line format `GEAR: ...` unchanged) |
| `drive/tabs/GoTab.kt` | `buildGoPage`, `goRow`, `refreshGo`, `tile`, `showSheet`, `closeSheet`, `lookForFuel`, `currentPosition`, both `navigate`, `call` |
| `drive/tabs/RadioTab.kt` | `buildRadioPage`, `refreshRadio` |
| Music tab | stays in the host for now if small, else `MusicTab.kt` (`updateDynamic`'s song part, `showMore`) |

Host keeps: lifecycle, `buildUi`, `buildTabs`/`highlightTab`, pager, `TAB_*` consts, `arrive`/`flyHome`/`fadeIn`/
`finish`, immersive (`goImmersive`, `watchBars`), `closeIfLeftCar`, `buildPrompt`/`answerButton`, `bigButton`/
`smallButton`/`vLp`/`hLp`/`dp` (or a small `DriveKit`), the `*ForTest` hooks and the static `open` reference.
Each tab: `build(): View`, `tick()`, `onResume()`, `onPause()`, `onDestroy()`.

### 1C. DriveCar3DView (1,173 lines → view ≤ ~450 + `drive/scene/`)

```kotlin
abstract class SceneLayer(val view: DriveCar3DView) {
    /** Draw; return true if it needs another frame soon (animating). */
    abstract fun draw(c: Canvas, dst: RectF, frame: Int, now: Long): Boolean
}
```

| Layer | Takes |
|---|---|
| `RoadLayer` | `roadGeometry`, `strokeGround`, `drawRoad`, `groundPath`, road paints, `RoadGeo` class, `maskPaint` (shared → `SceneKit`) |
| `SignalsLayer` | `signalMoved`, `signalFade`, `project3`, `drawSignals`, stop-line part of `drawRoad` |
| `BuildingsLayer` | `drawBuildings`, `buildingMesh`, `buildingVerts/Lines`, `lastBuildings`, `lastPose` |
| `BayLayer` | `drawBay`, bay paints |
| `GroundFxLayer` | `sceneShader`, `fillGround`, `cone`, `drawScene`, `streak`, `drawGuides`, `drawHint` |
| `DoorsLayer` | `updateDoors`, `sprite`, `drawOnCar` body, door state |
| `ChipsLayer` | `drawSpeedLimit`, `drawSignalChip`, `drawJamChip` |
| `LampsLayer` | lamp part of `drawOver`, `lamp`, `lampShaders`, `drawGlow` |
| `EggsLayer` | `standing`, `rainbow`, `warp`, `rainbowNow`, `drawEggsBehind`, `drawSnow` |

The view keeps the state every layer reads (speed, rpm, powered, body, zoom, `frameK`/`fk`, travelled, chase) as
`internal` fields, `update()`, `onMeasure`, `drawUnder/drawOnCar/drawOver` calling layers in today's order,
`handoffState/takeOver`, labels. **Draw order must stay exactly as now**; invalidation = `if (anyLayerBusy)
postInvalidateOnAnimation()` (this is also the hook Phase 5 needs). Allocation rule stays: no per-frame allocation.

### 1D. Done when

- No file in the app over ~800 lines (exceptions listed here with a reason).
- ScreenshotTour diff: no unexpected change. All CI jobs green. Version out, watch pinged.
- CLAUDE.md "Layout" section updated (new packages, where pages/tabs/layers live).

## Phase 2 — the drive brain (outline, detail when started)

- Read `DriveMonitorService` fully first; list every flag/timer (`carConnected`, `firstStartAt`, `suppressPauseUntil`,
  `playingBeforeOwnSpeech`, pending pause/resume runnables, held drive, ignition-off…) into a state table in this file.
- `brain/DriveBrain.kt` (pure): `sealed class Event` (CarState, IgnitionOff, MediaChanged, SpeechDone, Alert,
  Timer(id), UserPlay/Pause…), `sealed class Command` (Speak, StartMusic, SendPlay, Resume, ShowDriveMode, Log,
  StartTimer(id, ms), CancelTimer…), `fun on(event, now): List<Command>`; time passed in, never read.
- Service = adapter: Android callbacks → events; commands → the existing functions (`startMusic`, `safeSpeak`, …).
- Port in slices (drive start → music watch/resume → own speech → alerts → end) with the replay test green after each.
- `simulate*ForTest` keep working (they feed events). Log lines unchanged (tests and the owner's log reading).
- Test drive + drive log before Phase 3.

### Phase 2 status (15 Dec 2026): done, test drive pending

`brain/DriveBrain.kt` (pure; `Event` in, `Command` out, `on(event, now)`, `World` interface for every question about
the phone) now owns every row marked "brain" below. `DriveMonitorService` (1,942 -> ~1,200 lines) is the adapter:
Android callbacks -> `dispatch(Event)`, commands run in order by `execute`, timers are `Command.After/Cancel` keyed by
`DriveBrain.Tm`. What stayed in the service on purpose: the start loop (ticks, wake, PLAY key, launch), controller
attach/detach, audio / network / Bluetooth callbacks and `diagnose()`, notifications, the Drive Mode activity start,
`WrapUp` (RDW, parking, data, OBD stop), the speakers (`safeSpeak`, Briefing, UpdatePrompt, SongAnnouncer). Tests:
`app/src/test/.../brain/` (plain JUnit on a virtual clock, `BrainHarness`). `Greeting.kt` was not split (see
`.superpowers/sdd/phase2-report.md`).

### Phase 2 state table (`DriveMonitorService`, read 15 Dec 2026, 1,942 lines, before the move)

"set" / "read" name the functions in the old service. **Brain** = moves into `brain/DriveBrain.kt`;
**executor** = stays in the service because it is Android (controller, audio, notifications) or a pure log input.

| State | Meaning | Set by | Read by | Goes to |
|---|---|---|---|---|
| `carConnected` | in the car (Android Auto up) | `onCarState`, `ignitionOff` | nearly everything | brain |
| `connectGen` | bumped per connect / disconnect / ignition-off; delayed work from an older connection is dropped | `onCarState`, `ignitionOff` | greeting, start, alerts, updates, own-speech check, bounce replay, hold-music | brain |
| `firstCarEvent`, `simulatedRestart` | first car event of this monitor = a rebind mid-drive, not a new drive | `onCarState`, test hooks | `onCarState` | brain (hook sets it) |
| `carConnectedAt` | drive length for the end line | connect | `endDrive` | brain |
| `holdingSince` / `inDrive` | Android Auto gone, drive held (stall + restart) | drop, `resumeHeldDrive`, `endDrive` | `holdCheck`, alerts, musicFacts, `cleanup`, `inDrive` (UI) | brain |
| `driveEnded` | drive wrapped up (no 2nd wrap-up, no late music start) | connect, `endDrive` | start action, ignition/watch timers, drop | brain |
| `reconnectedAt` | Android Auto came back (settling stop) | `resumeHeldDrive`, `endDrive`, confirmed pause | confirmed pause | brain |
| `pausedAtDrop` | we paused when it dropped | drop, `resumeHeldDrive`, `endDrive` | `resumeHeldDrive` | brain |
| `musicStartedThisDrive` | music has played this drive | connect, ytm PLAYING, mid-drive update | held drive, own-speech check, watchdog | brain |
| `carOffLogged` + `ignitionCheck` timer (15 s) | car's computer quiet | connect, check | check | brain |
| `holdCheck` timer (3 s) | decides hold vs end | drop, check | check | brain (`DriveHold` stays) |
| `carCheckSince` + `carCheck` timer (20 s) | asks Android Auto directly after a drop | drop, connect | check | brain; the content query is executor |
| `driveModeOffered/OfferedAt/Shown/Retries`, `lastDriveModePostAt` | Drive Mode pops up once per drive | connect, `offerDriveMode`, screen-off, `endDrive`, `noteDriveModeOnScreen` | same | brain; starting the activity / notification is executor |
| `announceSongAfterStart` | say "Now playing" after the start | greeting, connect, drop, ignition-off | `onMusicStarted` | brain |
| `lastStartedAt`, `firstStartAt`, `quickRestarts`, `bounceRetried`, `bounceRetryPending` | start-bounce bookkeeping (StartRules) | ytm PLAYING while starting, confirmed pause, connect | confirmed pause, say-over-music | brain |
| `startRunnable` | the start loop (15 x 1.5 s) is running | `startMusic`, loop end, `cancelStart` | resume/own-speech/musicFacts, ytm PLAYING | brain flag; the loop (ticks, wake, keys) is executor |
| `pendingPauseRunnable` | a stop waits out its 3 s / 12 s grace | `schedulePendingPause`, `cancelPendingPause` | ytm callback, own-speech check, musicFacts | brain (timer) |
| `resumeRunnable` (+ `waits`) | auto-resume waiting | `scheduleResume`, `cancelResume`, itself | ytm callback, own-speech check, musicFacts | brain (timer) |
| `bounceReplayPending` | 1.5 s replay after a bounce | `replayAfterBounce` | musicFacts | brain (timer) |
| `userPausedViaUi` | you paused from a car screen | pause/play/skip buttons, ytm PLAYING, confirmed pause, connect | ytm callback, resume, own-speech, held drive | brain |
| `resumeThisDrive` / `resumeOffThisDrive` | this drive's auto-resume choice | buttons (UI), deliberate pause, connect, `endDrive` | `autoResumeNow`, musicFacts | brain (UI reads/writes through the service) |
| `resumeTimes`, `lastAutoResumeAt`, `resumesThisDrive` | auto-resume budget, 4 per 10 min | resume timer, connect | resume timer, deliberate check, end line | brain |
| `pausesThisDrive`, `briefInterruptions`, `lastPauseClue`, `unexplainedPauseAt`, `selfRecoveredAt` | pause counting and the clues | confirmed pause, ytm PLAYING, connect | end line, `Prefs.lastDrive`, bounce rules | brain |
| `lastPlayingAt`, `lastStopAt`, `bounceTimes` | YouTube Music's ~1 s undo of a play | ytm callback, confirmed pause, connect | `isBounce` | brain |
| `premiumHintGiven`, `premiumResetTried` | once per drive | ytm ERROR / start loop, connect | same | brain (the loop reads `premiumResetTried` from it) |
| `suppressPauseUntil` | stops until this time are our own speech | greeting, alerts, updates, say-over-music, song announce, drop | ytm callback, own-speech check, watchdog, `diagnose` | brain |
| `playingBeforeOwnSpeech`, `ownSpeechEndedAt`, `ownSpeechWhat/Gen` + `ownSpeechCheck` timer | put the music back after we spoke | `ownSpeechStarts/Done`, song announce | own-speech check, confirmed pause | brain |
| `watchSilentLooks`, `watchPlays`, `watchGaveUpTold` + `musicWatch` timer (10 s), `musicMinute` timer (60 s) | watchdog + minute line | connect, timers | timers | brain |
| `driveUpdate` timer, `updateCheck` timer (3 h) | drive updates / daily check | connect, drop, held drive | themselves | brain (driveUpdate); updateCheck stays (not a drive decision) |
| `ytm`, `lastYtmState`, `musicBrowser`, `cachedMusicPkg`, `coverCache` | controller handle and caches | session callbacks | everywhere | executor |
| `stopVoice(At)`, `lastNotableAudio`, `lastInterruption(At)`, `lastNetworkLostAt`, `lastBtDisconnectAt` | inputs to `diagnose()` and log lines | audio / network / Bluetooth callbacks | `diagnose` | executor (reset by a command on connect) |
| `driveDataStart` | data counter | connect, `endDrive` | `endDrive` | executor |

Slice order: (1) drive start + held drive + ignition + Android Auto dropped (connection), (2) music watch / resume
(ytm callback, pending pause, bounce rules, resume timer, watchdog, minute line, buttons), (3) own speech,
(4) alerts + update delivery. `Greeting.kt` is **not** split here (see the Phase 2 report).

## Phase 3 — coroutines and flows (outline)

- Add `org.jetbrains.kotlinx:kotlinx-coroutines-android` (and `-test` for unit tests). Check the version works with
  the Kotlin plugin in `build.gradle.kts`, offline cache first (`--offline` builds need it cached: CI fetches).
- `ObdConnection` / `ObdPoller` / `CarState` from `ObdManager` (map: `start/stop/loop/alive/nap/wake/sleep` →
  Connection+Poller; `poll`, `quickLane`, `gotBody`, `gotSteering`, `gotCluster`, `record`, `trackFuel`, `saveTrip`,
  `checkTrends` → Poller/CarState; `teach*`, `explore` stay as one `TeachSession` using the same gate).
  **`ObdSession` and `ObdLink.ReadOnly` untouched.**
- `CarState.live: StateFlow<CarSnapshot?>`, `body: StateFlow<Body?>`; old `live()`/`body()` getters stay as
  `.value` for callers not yet moved; `onLiveChanged`/`onBodyChanged` removed last.
- Timings pinned by a unit test with a virtual clock (`runTest`): quick lane ≥150 ms, body 3 s moving, retry 3 s,
  then once a minute.
- `MapRoadFeed`, `TrafficFeed`, `Updater`, news/weather fetches → scopes; stop = cancel.
- Test drive + drive log.

## Phases 4–6 (outline)

- **4**: settings grouped (`settings/` package; keys identical; `Prefs` stays as a facade until all callers moved);
  `AtomicFile` for trips / route memory / mode fuel / catalyst log / radio list; `BackupRoundTripTest` over every
  restorable key.
- **5**: from the Phase 0 numbers; first target: 0 fps parked with nothing changing (layers report busy; snow limited
  to the first minute after parking unless the owner says otherwise); decode frames at shown size
  (`inSampleSize`/`inTargetDensity`); fewer cached frames parked. Before/after numbers in each commit.
- **6**: `:core` Gradle module (pure Kotlin JVM) for obd decoding, score, gear advice, roads, traffic, route memory,
  brain; move their tests to plain JUnit; lint baseline; dead settings documented as read-once.

## Owner decisions on record

- 8 Dec 2026: no Rust / no language or UI-framework rewrite; foundations rebuilt in place, phase by phase.
- 8 Dec 2026: **wait** - start only on "go phase N".
- Open: test drives after phases 2 and 3 OK? December snow - keep drawing while parked, or first minute only?
