# Bijrijder (formerly Drive Music) — working notes for Claude

**Renamed 8 Dec 2026** (owner's choice): the app is called **Bijrijder** (Dutch: co-driver) everywhere it is shown.
Unchanged on purpose: package `com.daand.drivemusic` (a new one would not update the installed app), the APK /
artifact names `DriveMusic.apk` / `DriveMusic-apk`, `Theme.DriveMusic`, the settings-file id `drive-music`, User-Agents.
New icon: the owner's own design (car from the front with driver + co-driver, blue arc over it, road beneath),
redrawn as vectors by `tools/icon/bijrijder_icon.py` (adaptive foreground, monochrome with real cut-outs, near-black
background with a soft glow, animated splash, status-bar icon `ic_stat_note`, and `LogoArt.kt`). Edit the shapes there and re-run.
**Launch animation** (1 s, `TIMELINE` in the script): road rolls in, car comes up the road, driver then co-driver appear,
arc sweeps, headlights flash blue once. `MainActivity.holdForLaunchAnimation` holds the first draw until it has played
(launcher starts only), then the logo fades as home rises in; animations off → `LaunchIntroView` draws the same from
`LogoArt`. **Drive Mode has no intro screen any more** (owner, 8 Dec 2026): it rises in (`DriveModeActivity.fadeIn`);
`Prefs.showSplash` and the intro image/text settings are gone from the UI (pref kept for old settings files).

A personal Android app for one owner, who drives a **2011 Mitsubishi ASX 1.6 MIVEC Intro Edition** (first-gen,
titanium grey, manual, halogen headlights) with a **Vgate iCar Pro 2S** OBD adapter (ELM327; shows in Bluetooth as "Android-Vlink"), a
**Samsung A57 on Android 17**. The owner is Dutch; the app speaks English and Dutch.

The app detects driving (car Bluetooth / Android Auto), starts music, greets with a voice, reads the
car over OBD, and shows a calm full-screen in-car UI plus Android Auto screens.

---

## Hard rules — never break these

These are the owner's decisions. They are not up for re-litigation; honour them even if a task
seems to want otherwise.

- **Read-only toward the car.** Never write, never clear fault codes, never actuate anything.
  `obd/ObdLink.kt` (`ReadOnly`) is the single gate and tests pin it. Allowed: `21 xx`, `22 xxxx`,
  `1A xx`, `09 00/02/04/0A`, and adapter settings (`ATH1`, `ATSH`, `ATCF`, `ATCM`, `ATST`, `ATAR`).
  Refused: `04` clear, `08` control, `10` sessions, `11` reset, `14` clear, `27` security access,
  `2E`/`3B` write, `2F` actuators, `31` routines, `34-37` download, `3E` tester present.
- **No security access (service 27), ever.** The immobiliser/keyless computer (600) returns 17
  blocks behind service 27 — left alone for good. Do not bypass, brute-force, or build toward it.
- **No phone unlocking of the car.** The owner decided against it (insurance / SCM alarm). If they
  ask about phone keyless entry, the route is an aftermarket alarm/telematics module that wires into
  central locking — never an OBD/immobiliser bypass.
- **Diagnostic sessions (`10 92`) are not built.** A session isn't a write but it changes how a
  computer behaves; it's the owner's explicit call, only ever parked, engine off or idling.
- **GPS traces (owner's explicit OK, 19 Dec 2026)**: `drive/TraceRecorder` + `roads/Trace` keep a drive's GPS fixes and
  heading/speed on the phone *only while* the setting "Record my drives (GPS)" is on (default off, not backed up, no
  restore turns it on), in `filesDir/traces` (last 3 drives). Never logged, never sent by the app; shared only by the
  owner's tap on "Share last drive", with the first and last 200 m cut. A shared trace is for replaying the road
  pipeline in a scratch folder - **never commit one** (it is the owner's real route).
- **Privacy.** Never store, log, commit, or send to any service: the VIN, number plate, names,
  Home/Work addresses, or favourites' phone numbers - **except what a feature can't work without** (owner, 23 Dec 2026: "If its
  logs i share with you its fine, if its needed for a feature to work its fine otherwise no"). That is: the plate to the RDW (APK,
  recalls), the name in the text the premium voice speaks (Azure), a typed Home/Work address to Android's geocoder (Google).
  Those are stored on the phone only and sent only while that feature is set up; never in the log, and the plate and addresses
  never in a backup (the name and birthday are: they are greeting settings, in a file only the owner exports). Positions go
  out rounded to what the feature needs. A new feature that sends anything: the least that works, said in the app's Help page.
  Never the owner's own name in the code, tests or docs (the repo is public). No example VINs/plates in docs.
  Logs say "Home"/"Work"/"favourite 2", never the value. The owner's email is for attribution/identity only — never to external services.
- **No horn or lights control** without the owner's explicit decision.

## Git & delivery

- **Branch:** commit and push only to `claude/android-auto-driving-music-0woij0`. Never any other
  branch without explicit permission. **No pull requests** unless asked.
- **Commit trailer:** end every commit message with these two lines (no model identifier anywhere
  else — not in code comments, PR text, or pushed artifacts):
  ```
  Co-Authored-By: Claude <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01EM6NbRUMcADrH8KJv3Gw2q
  ```
  The `Claude-Session` URL is constant across this project. For the `Co-Authored-By` model name,
  use whatever the session's own attribution reminder specifies (it has been "Claude Opus 5.5";
  a later session may be told a different model — follow the reminder, don't hardcode).
- **Stop hook** requires everything committed and pushed before the turn ends. `.claude/` (agent
  worktrees) is excluded via `.git/info/exclude`.
- **GitHub** via `gh api` REST only (no `gh pr`/`gh issue` porcelain, no `mcp__github__*`).
- **APK delivery (owner, 8 Dec 2026):** don't send the APK any more - the owner updates through the app's auto-updater.
  After CI goes green (the release job publishes it), send a short **PushNotification** ("Bijrijder 1.<run> is out -
  open the app to update"); it reaches the owner's watch. Pushes are skipped while they're in the Claude app, so it
  matters most when they've stepped away. Version = `1.<run_number>`. (Only if asked to send the file: download the
  `DriveMusic-apk` artifact, verify signer SHA-256 `a65272c1ae927bf91b21fcdb277121bafac5de9e7ac97874f246a2314351ef87`,
  the version with aapt2 and the sha256 against `DriveMusic.apk.sha256`, then SendUserFile.)

## Build, test, CI

```
cd /home/user/Android-auto-tweaking
./gradlew -q --offline -Dorg.gradle.jvmargs=-Xmx2g compileDebugKotlin compileDebugAndroidTestKotlin testDebugUnitTest lintDebug
```

- CI emulator draws with `-gpu swangle_indirect` (9 Dec 2026): the old `swiftshader_indirect` took ~2 s per frame of the
  3D car scene and froze the whole emulator once Drive Mode had live (demo) data. The job keeps `logcat.txt` in screenshots.
- CI jobs: **build, rust, unit-tests, emulator-tests** (three emulators at once since 23 Dec 2026: `roads` = RoadBench, `screens` = the pictures and
  `perf.txt`, `app` = the rest and every new test class; artifacts `screenshots-<part>`), **release**. Push a change to the workflow only when no build runs.
- Poll a run by head SHA:
  `gh api "repos/daand1309/Android-auto-tweaking/actions/runs?head_sha=$sha" --jq '.workflow_runs[0]|"\(.id) \(.run_number) \(.status) \(.conclusion)"'`
  Then jobs: `.../runs/<id>/jobs`, logs: `.../jobs/<id>/logs`.
- **Robolectric has no native graphics** (nativeruntime excluded) — icons/canvas can't be unit-tested
  by rendering; preview by re-rendering in Python if needed. Don't add a test that needs native draw.
- The emulator tests use `DriveModeActivity.TAB_*` public consts and look for exact log strings and
  contentDescriptions — before changing a visible string or a contentDescription,
  `grep -rn "<text>" app/src/androidTest app/src/test` and keep what a test checks.

---

## Layout

- **`:core` module (phase 6, 15 Dec 2026)**: plain Kotlin JVM, same package names, holds the files with no Android in them (roads packs/matcher/lane tracker/events, GearAdvisor, ModeFuel, Body, Ignition, Pids, Explorer, logs, ...) and their plain-JUnit tests (`:core:test`; shared `TestScene` + the map test packs live in `core/`, the app's tests read them too). Anything touching `org.json` / `android.*` (incl. DriveBrain via CarCheck/DriveUpdates/ResumeToggle, Trip via Health, RoadAhead via RouteMemory) stays in `:app`. Lint has a baseline (`app/lint-baseline.xml`, warnings as errors): new issues fail the build.

Kotlin, **all UI built in code — no XML layouts**. Package `com.daand.drivemusic`.

- `MainActivity.kt` (~480 lines) — the host of the phone app: navigation (`Page` enum in `ui/pages/`), `render()` builds the page again
  and `ui/Morph` moves it from how it was to how it is, `homeTick` refreshes every 5 s (gated by the home page's `signature()` /
  `lastLiveSignature`, skipped while `touching`), activity results / permissions routed by request code to the owning page,
  onPause/onDestroy forwarded to every page made, launch animation, the `*ForTest` hooks.
  Pages: `ui/pages/` — `PageHost` (what a page may use), `SettingsPage` (base, extends `PageKit` = the shared
  row/card/button builders), one file per page (`HomePage`, `VoicePage`, `ObdPage`, `DriveModePage`, ...).
- `ui/` — **the menus' look and movement ("Glass", 23 Dec 2026, rules in `docs/DESIGN.md`)**: `PageStage` (going from page to page), `PageView` (sky, scroll,
  head), `Stack` (a card that folds its rows), `Morph` (rows known by key), `Widgets` (`OnOff`, `Roll`, `Choices`, `Ring`, ...), `Sheet` (every pop-up; no
  AlertDialog). `ui/pages/KitActivity` = the same for Diagnostics and the log. Test: `MenusMoveTest`.
- `DriveModeActivity.kt` (~640) — the full-screen in-car UI host: lifecycle, pager, `TAB_*`, immersive, prompts,
  arrive/fly-home, demo badge, the `*ForTest` hooks, static `open` WeakReference; `mediaChanged()` refreshes the song.
  Tabs **Car(0) / Music(1) / Go(2) / Radio(3)** in `drive/tabs/` (`CarTab` with the 3D view + map feed, `MusicTab`,
  `GoTab`, `RadioTab`, `CoachRow` = gear advice + drive-mode button, `DriveKit` = shared buttons/layout).
- `brain/DriveBrain.kt` — **the drive's decisions, pure** (events in, commands out, time passed in; tests in `app/src/test/.../brain/`).
  Change a rule there, not in the service; the service only turns Android callbacks into events and runs the commands.
- `DriveMonitorService.kt` (~1200) — the adapter around it (NotificationListenerService): detects the
  drive (Android Auto), runs the start loop, speaks, watches YouTube Music, and does what the brain's commands say.
- `Greeting.kt` / `GreetingText.kt` — spoken greeting; `CloudVoice.kt` premium voice (Azure).
- `car/` — Android Auto: `DriveCarAppService.kt` (host allowlist in `res/values/car_hosts.xml`),
  `DriveMediaService.kt`, `CarScreens.kt`, `CarTemplate.kt`.
- `obd/` — car reading: `ObdManager.kt` (connect/poll/reconnect), `ObdSession.kt`, `ObdLink.kt`
  (the read-only gate), `Explorer.kt` (probes ids 400-7F7), `Teach.kt` (bit-mapping), `Body.kt`
  (decoded ETACS doors/lights/pedals), `Trip.kt` (driving score), `TripStats.kt`, `CarHealth.kt`.
- 3D car: `Car3DView.kt` (base turntable, background frame decode), `DriveCar3DView.kt` (Drive Mode
  variant, ~400 lines: the state, `update()`, draw passes calling `drive/scene/` layers in a fixed order - `RoadLayer`,
  `SignalsLayer`, `SignsLayer`, `TreesLayer`, `PlacesLayer`, `BuildingsLayer`, `BayLayer`, `GroundFxLayer`, `LampsLayer`,
  `DoorsLayer`, `ChipsLayer` (+ street name), `LabelsLayer`, `EggsLayer`; shared helpers in `SceneKit`), `Car3D` object (pure maths, tested). 72 webp frames in
  `assets/car3d/`, 5° apart.
- `StatsViews.kt` — Tesla-style stats header (ScoreRingView, WeekDotsView, MonthBarsView).

## Design system — use it, don't invent

Calm dark "car-maker app" look (Tesla-like). The kit already exists:

- `Ui.kt`: `Ui.icon(ctx, LineIcon.Kind.X, sizeDp, color)`, `Ui.main(btn)` (near-white, dark text —
  the one main action), `Ui.secondary(btn)` (dark grey), `Ui.danger(btn)` (soft red text),
  `Ui.link(tv)`, `Ui.title(tv, sp)`, `Ui.MEDIUM`, `Ui.LIGHT`. Menu rows: `PageKit`, never by hand.
- `LineIcon.kt`: enum `Kind` of ~56 thin-line icons. **No emoji as icons** (except inside spoken text,
  greetings, news, logs, test strings, and flag emoji for a voice's country).
- `Style.kt`: `BG`, `SURFACE`, `SURFACE2`, `TEXT`, `TEXT2` (grey), `PRIMARY` (theme colour — only for
  "on"/selected/progress/the score ring), `GREEN`/`AMBER`/`DANGER` (status only), `R_CARD` corners.
- Type is **medium weight** (`Ui.MEDIUM`), never bold. Section headers sentence-case grey, no caps.
- `Motion.kt` — the app's own animation clock (Choreographer, works even with system animations off;
  gated by `Motion.enabled`). `Feel.press(view)` — press-dip + haptic tick for touch targets.
- Touch targets ≥ 56 dp, especially in Drive Mode.

## The driving score

`obd/Trip.kt` — `SCORE_VERSION 3`, deliberately strict (owner didn't want constant 100s). Episodes
graded vs `CALM_ACCEL 1.3` / `CALM_BRAKE 1.5`; `SMOOTH 20 / BRISK 30 / HARD 50`; idle free 90 s × 0.6.
Tested in `DrivingScoreTest.kt` — ordinary town driving should score well but not 100.

---

## What the car scan found (3 Dec 2026) — full detail in `docs/ASX_CAR_RESEARCH.md`

Read `docs/ASX_CAR_RESEARCH.md` before any car-decoding work; `docs/HOW_IT_WORKS.md` explains the app.

The OBD port sits behind the **ETACS body computer (gateway)**, so the app can only *ask* (21/22
reads), not overhear normal CAN traffic. Body data refreshes every few seconds, not instantly.

Computers that answer the app:
- **Engine (7E0→7E8):** standard OBD, 35 live values — already used everywhere.
- **Body/ETACS (620→504):** 53 blocks, no session needed. **Decoded** (via Teach the car, 3 + 4 Dec, in
  `Body.kt`; reads 217E/217A/2173): all 4 doors, tailgate, bonnet, light switch (side lights, low beam),
  high beam, front + rear fog, indicator stalk + lamps/hazards, brake pedal, reverse gear, wipers,
  central locking. Lamps/doors shown on the 3D car. **Handbrake isn't on the body computer** (likely cluster).
- **Cluster (6A0→514):** 23 blocks; 21AD/21BF look like the **odometer in km** — decode next.
- **Climate (688→511):** 18 blocks — outside/cabin temp, A/C, fan likely.
- **Steering sensor (622→484):** 3 blocks — the live steering angle.
- **Unnamed (6B0, 6E0, 758, 784, 794):** answer but not identified; 784 may be ABS, 794 power steering.
- **Immobiliser (600→500; the Intro Edition has no keyless entry):** 10 blocks; 17 refused "security access needed" — **off limits**.

**Decoding outlook** (all read-only): on/off items (handbrake, A/C buttons, dash
lamps) are near-certain via Teach — but Teach currently only reads the body computer; extend it to
other computers. Numbers (odometer, steering angle, temperatures) need "record while it changes, then
compare to a known value". Odometer + steering angle are very likely; temps likely; wheel speeds
(if 784 is ABS) a maybe, via a drive recorder.

---

## Rework in Rust (22 Dec 2026, going on)

`docs/RUST_REWORK_PROMPT.md` = the plan, the rules and the progress table; `docs/INTENDED.md` = what every feature should do.
Owner: all stages are a go, then a full audit; new look to be picked from pictures.
- `rust/`: `engine` (pure logic), `render` (scene: `motion`, `strokes`, `camera` are plain and tested, `lib.rs` is the OpenGL),
  `bridge` (JNI, `libbijrijder.so`, loaded by `RustEngine.kt`; a failure is logged as ENGINE: and Kotlin carries on). Gradle's
  `buildRust` runs `cargo ndk`; the versions are pinned in `rust-toolchain.toml`, `.github/actions/rust`, `app/build.gradle.kts`.
  Check: `cd rust && cargo fmt --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace`.
- See the scene without a phone: `LookPreview` with `-Pmoment` writes `<name>.moment` + `<name>.car.png`, then
  `cargo run --release --example shot -- <moment> <car.png> out.png [surfaces.bin]` draws it with Rust (needs Mesa's EGL:
  `apt-get install libegl1 libgles2 libegl-mesa0`). A name starting with "rain" has the wipers on.
- **The normal scene since 23 Dec 2026** (phone: 60 fps let go, new picture in 4 ms, GPU 6.8 ms): `Prefs.rustScene` (on; `rust_scene_3`) -> `drive/RustSceneView` draws the whole world and the car on its own thread under
  `DriveCar3DView`, which still takes the fingers and draws what belongs to the screen (chips, callouts, ink, bird's-eye, easter eggs).
  Kotlin's side: `ScenePicture` (a map picture as records; `Ink` = the colours in Rust's order), `SceneBoards` (signs, lights, names as
  drawings from `SceneArt`, which both scenes use), `CarMarks` (bay, road without a map, guides, chevrons), `LampsLayer.numbers` (what the
  car does, `lamps.rs` reads it in the same order). Only in Rust: shadows, lit windows, stars, lamplight that colours the road, a wet road
  that mirrors the sky. "DEMO: fps" / "PERF: fps" (a real drive, at its end) then says "on its own thread".
  The old drawing stays as the way back: until Rust's first whole frame, when Rust fails (`CarTab.rustFailed`), at severe heat (checked with the minute's PERF line, which
  also logs the battery's temperature), without OpenGL ES 3 and right after a crash (`rustCan`). It rests while nothing on it changes (`Now.differs`) and behind Go and Radio.
  `RustSceneTest` (emulator) covers those; `RoadBench` drives the old drawing, so the way back stays tested.
- **How roads are drawn (overhauled 23 Dec 2026)**; owner: "the roads to a roundabout were a double road". Two causes: the whole route was painted with the
  lanes of the piece the car is on, and a one-way half round an island got the whole road's width. Now each piece of road has its own `drive/RoadPaint` (core:
  width, edge, lines by class and limit: motorway with hard shoulder, 100 green between two lines, 80 two lines + broken edges, 60 broken edges only, 30 nothing),
  drawn in layers by `ScenePicture.roads`; middle lines stop at junctions. One-way single halves are 4.7 m at most.
  **Real outlines** where `surfaces-nl.bin` is on the phone (BGT, CC-0; `tools/roads/build_surfaces.py`, its own job in `roads.yml`, `SurfacePackStore`, setting "Roads as
  they really are"): Kotlin writes "the real surfaces go here" (`Records.instead`) before the records they replace, and Rust fills them in
  (`rust/engine/src/surface.rs` `Ground`: records, `steer` = the car stands on the road there (OSM's lines lie up to a metre or so beside it: off the real road 0.6-3.8% of three drives instead of 3.8-8.8%), at 1 m/s at most and never while standing, `beside` = poles step off the road).
  Order: all that goes over or under our road, whole (`Ring.level`), then the roads of our own level, lane lines and paint, then its pavements, islands and
  kerbs. First national map 23 Dec 2026: 323 MB, 8.9 million pieces, download from the BGT 3 h 40 + building 38 min; opens in 1 ms, only its index (370 KB) stays in memory. Known: where the two maps lie over 2 m apart the car can stand on an island (Leiden demo, 356 s), and lane lines are OSM's, so they can be half a lane off. Only the Rust scene has them. See them here: give `shot` such a map.
- **Road engine in Rust** (stage 4, 22 Dec 2026): `rust/engine` = the port of `roads/` (`pack`, `matcher`, `net`, `ahead`, `marks`, `lanes`, `memory`,
  `events`, `tracker`; `wire.rs` writes the picture as bytes, `roads/RustRoads.kt` reads them back in the same order). `RoadsCompared` runs both
  on every fix; **Rust's picture is the one drawn since 23 Dec 2026**, Kotlin's is the spare that takes over at the first failure. A change to a rule in `roads/` goes into both until Kotlin's is gone: `RustRoadsTest`
  compares them (Gradle's `buildRustForTests` builds the library for this computer, so unit tests need `cargo`; plain JUnit only, a native library
  loads into one class loader). With the published maps in the scratch folder `maps3` it also drives both demos and round Leiden.
  Ties are settled the same way in both (`nearness`, `ROUNDING`): equally near roads by id, never by the last bit.
- **Car reading in Rust** (stage 7, 22 Dec 2026): `rust/engine/src/car` = the port of `obd/`'s session, decoding, trip, health, alerts and gears. `CarCompared`
  records what the adapter said to Kotlin and plays it back to Rust, which has to ask the same questions; one per drive, its line ("ENGINE: car compared") is logged
  at the drive's end. Kotlin's answers are the ones used, Rust never holds the socket, and `ReadOnly` stays the last gate. A rule changed in `obd/` goes into both:
  `RustCarTest` compares them. The gear advice and the body blocks are compared in the tests only.
- **The brain in Rust** (stage 8, 22 Dec 2026): `rust/engine/src/brain` = the port of `DriveBrain.kt`; `BrainCompared` plays the world's answers back to it after every event and
  starts it each time from Kotlin's state (`STATE`, in the order of `read_state` in `wire.rs`), so a difference is counted once. Kotlin's commands are the ones done.
  A rule goes into both, a new field into `STATE` + `read_state` + `write_state`. Every test through `Harness` compares; `RustBrainTest` adds random drives.
- **Audit, part 1 (22 Dec 2026)**, the parts the rework leaves alone: the demo now ends when its screen is left (`onStop`) or a real drive begins
  (`DriveModeActivity.endDemo`; it could play on into a real drive); a restart during a drive keeps the part driven so far (`App.onCreate`); the log leaves out
  the weather's town (`Prefs.hideInLog`), hardware addresses and local stations' addresses; a cut-off map download is tried again after a day; `roads.yml`
  publishes from the default branch only and never a file under 60% of the published one's size. The plate to the RDW, the name to Azure and a typed
  address to Google's geocoder: settled 23 Dec 2026, they stay (see "Privacy" above).
- **Audit, part 2 (23 Dec 2026)**, every screen and setting against what it promises: the monitor's buttons (`skipNext`, `skipPrevious`, `playPause`: Home, car screen)
  work the radio while it is on; a teach or an exploration ends when the car moves (`ObdSession.drivingOff`, every 10 s) and a recording after 10 minutes; switching the
  adapter off or choosing another works mid-drive; car screen row titles are constant (Android Auto counts a changed title as a new screen, five allowed while driving);
  id 600 is never asked by the explorer; `TraceRecorder` keeps only recordings that went further than twice the cut. Known: the car screen and most of the Music tab stay English.
- **Audit of the Rust half (23 Dec 2026)**: 254,769 mangled maps, 26,754 drives over them and 300,000 random adapter answers, 0 panics. Before Rust's answers are the ones
  used: a fallback for a failure that throws the half-updated Rust object away (roads, car), one that keeps the drive's state (brain), a `Line` over the real `ObdLink` so
  `ReadOnly` stays the gate, and an OpenGL ES 3 check before `RustSceneView` is made.
- **Audit, part 3 (23 Dec 2026)**, whole project, measured first. Changed: `RoadBench`'s cost tables and film are gone, with `benchSkip` / `SKIP_*` / `benchFrontView`
  (they timed the old drawing and took 13 of the emulator's 31 minutes; older notes below still name them; `DemoFilmTest` still plays the whole drive); the release APK holds the
  phone's processor only (arm64); Android hands the monitor no notification at all (`disabled_filter_types` 15; it remembers that, taking the line out does not undo it);
  the doors are only blamed for a silent engine computer on the move (standing still it was the ignition, 21 of 21 times). Measured and left alone: the layer over the Rust scene
  redraws ~25x a second because the revs roll to each reading (parked: December's snow, first minute only), the 72 car pictures are 49 MB, `Ground::new` 0.3 ms and `steer` 0.003 ms.
  Then found by comparing CI's pictures: the layer over the Rust scene only draws when asked, so **whatever changes on it must call `invalidate()`** (`LayerRedrawTest`): the
  Music tab's dark on its side and a new map picture (`sceneStep(picture)`: limit, street, jam) didn't; `SongProgressView` started an extra timer at every redraw (60 a second, now 10).
- **Traffic in Rust** (23 Dec 2026): `rust/engine/src/traffic` = NDW's queues, the jam ahead, a garage's answer and which garage is shown; `RustTraffic.beside` compares
  ("ENGINE: traffic compared, N lists and M looks, 0 differ"). Downloading stays in Kotlin.
- **Faults and predictor overhauled (23 Dec 2026)**: `core/obd/FaultCauses` = causes + first check per code this engine can store (codes: workshop
  manual; causes: partly general workshop knowledge; also `together()` for several at once), `core/obd/Forecast` = weeks to a limit, only for a clear climb (Mann-Kendall), `obd/FaultSearch` =
  Bing's result feed + Stack Exchange on a tap (code first in the query, spaces as %20, results that don't name the code dropped; rare codes have no pages there).
  `CarTrends` compares with the drives before *and* the oldest kept (`normal`; charging and warm-up not: they follow the season), trim warns at 9% (the car's own limit is 12.5). Idle wobble was measured from
  the first moment of a stop to the pull-away, most likely the cause of 18 Dec's ROUGH_IDLE (not proven: the log has no raw idle): now settled idle only, stored as "idle2"
  (older values are ignored, so its history starts again; the limits 35 / 60 are from the old measurement: check them against the next logs).
  `WatchList` GONE = the car counts 0 codes again. `HealthStats` and the reading are in Rust too.
- **Second demo, Leiden** (owner, 22 Dec 2026): `assets/demo/leiden-north.txt` (`plan_route.py ... leiden-north`, 12.3 km, ~17 min: five-lane
  junctions, slip roads, 100 km/h on the A44), its own button and `EXTRA_DEMO_LEIDEN`; `DemoFilmTest.theWorldStaysSteadyThroughLeiden`,
  `RoadBench.leidenDrawnByRust`. The bench's older `androidTest/assets/demo/leiden.txt` (ring + centre) stays.
- **Roundabouts + road pieces (22 Dec 2026, found by filming Leiden)**: `MapMatcher` no longer holds on to a road the car has
  run off the end of (`offEnd`) nor to a ring it has left (margin 0): with a noisy phone the wrong piece of road went from 10% to
  2% of fixes (Leiden 14% to 4%) and the drawn position hangs back 0.2-0.5 m instead of 1.3 m. `planRing(drivenDeg)`: past the exit
  straight on the next one is planned, not a whole lap back to it. Open for stage 4: the match can sit on a parallel road for a
  few seconds with 9-11 m of GPS error (Willem de Zwijgerlaan).
- **Why the scene was 11-13 fps let go, 59 held (found 22 Dec 2026)**: `DriveCar3DView.moving()` is false with the phone's "remove
  animations" on, and the draw-every-frame loop hung on it; a finger on the car made the phone redraw. Three earlier fixes (60 Hz,
  `requestedFrameRate`, a frame on every refresh) could not work. Now `flowing()` (only the app's own switch) drives the road, camera
  and fades, `moving()` only decoration; the camera swing runs on `Motion` (`RoadFlowsTest`). The CI emulator has animations off
  too, so every bench number up to 1.522 has the same fault. "Drive Mode: opened - the phone's animations are off" says so in the log.
- **A pause of your own stays (owner, 22 Dec 2026)**: "if i pause it should stay paused". A stop that says PAUSED, lasts past the grace, has no
  clues and isn't right after a play is the owner's (steering wheel, the music app): `DriveBrain.onConfirmedPause` sets `userPausedViaUi`, cleared
  by the next PLAYING or a new drive. YouTube Music's own stops say STOPPED / ERROR or are back within ~1 s (76 stops, 8-22 Dec) and are still
  undone. In tests a stop "by itself" is STATE_STOPPED. Not told apart: "Hey Google, pause" and a pause while a voice talks. "Looks deliberate" is gone.
- **The look is written down in `docs/DESIGN.md`** (light, words, sizes, layers, Home, Trips): read it before touching a screen. Built 22 Dec 2026:
  `core/drive/Daylight` (sun height -> every colour outside), `drive/Outside` + `SkyDrawable`, `drive/scene/SkyLayer`, font Hanken Grotesk, houses and
  trees in one mesh (`Buildings3D`), Drive Mode's scene behind the pages (`CarTab.stage` / `window` / `strip`), Home on the same scene (`atHome`), Trips
  with the last drive's speed line (`Trip.speeds` -> `TripRecord.speeds`, newest drive only). `LookPreview` draws the real screens on this machine (`-Ppreview`).
  `[no release]` in a commit's body = CI without a release. Editing `.github/workflows` while an older build still runs makes that build's release
  fail with 403 (seen with 1.526): the next one from the tip goes through.
- **Look chosen: 1, "Outside"** (22 Dec 2026): the real sky behind everything, no cards. Rust trial on the phone: 60 fps held and let go; its real cost per frame is measured from the version after 1.525 on (CPU time of its thread, GPU timer).
- Android reported animations off on the owner's phone (20:13, 22 Dec), the owner says they are on: the log now adds the animator scale and power saving.
- After the Assistant's last sound the app waits 10 s before pressing play (`ASSISTANT_QUIET_MS`); a tapped answer cuts the question short.
- **Drive of 22 Dec 2026 (18:15, still on 1.521)**: 34 fps on average (18-46), the "before" number for 1.523's fix. False "Lift off, bend":
  the map draws a wide curve with a point every 40-50 m and each small corner was read as a whole bend (250 m radius = 60-65 km/h);
  `RoadEvents.bends` now spreads a corner's turn along the pieces beside it (`MAP_OFF_M`): a third fewer bends round Leiden, no corner
  of 45+ degrees lost. The first stop right after the start waits 0.5 s instead of 3 (`START_BOUNCE_GRACE_MS`). The log screen reloads each
  time it comes into view (`LogActivity.onStart`); it shows the last 600 lines, Share sends all. The log no longer names
  petrol stations, the weather town or FM transmitter places (it is shared, and they say where the owner is).
- Logic fixes in 1.517: outside temperature = the weather service unless the car's sensor is lower (it read 13-31 °C this
  December, so the icy warning stayed silent); no "ready to start" with revs unknown; the bounce replay waits for voices;
  no lift-off for a bend while accelerating hard.

- **First real drive with the comparisons (23 Dec 2026, 1.540, 7 min, 2.6 km)**: roads 431 fixes, car 2328 questions, brain 109 events, traffic 861 looks: 0 differ;
  stage 9 asks for more such drives (a longer one, with traffic). Fixes used 27 ms after they were measured. The old scene on that drive: up to 45% slow frames, GPU 14 ms. Gear advice: "Down to 2" from 4th at 38 km/h (3rd was
  above the floor but under the +200 it asked for) and "stay in gear" flickering at 1500 rpm - both fixed, in Kotlin and Rust.
- **Two more real drives (23 Dec 2026, 1.547 + 1.553, 11 + 9 min)**: every ENGINE line 0 differ, 60 fps let go all the way, music control fine with the notification filter. Found:
  a stop where the engine only stopped after 9 s was counted twice (`StopGo.count`), and the voltage is only read every 30 s, so "11.57 V (engine running)" was that of the
  restart: `PollPace.fullDue` now reads everything again when the engine starts or stops. Not seen yet: a jam, a lane change, a value for the settled idle (Stop & Go ends most warm stops too soon).
- **The greeting is one line (owner, 23 Dec 2026)**: "Co-driver loaded." / "Je bijrijder is geladen." (`Prefs.greetingOneLine`, on; `GreetingText.oneLine`), then "The oil is ready." after a cold start. That
  one existed (`READY_TO_DRIVE`) but waited behind the 20 s greeting until they had driven off. The weather is still fetched, beside it: the icy road warning and Home need it. A greeting cut off by Android Auto is not repeated.
- **Natural voices (owner, 23 Dec 2026: "George is the best, daan is also good, just make sure there all saying correctly and not rushing")**: `LocalVoice` = George
  (Kokoro `bm_george`, English) and Daan (Pocket TTS, Dutch) on the phone through MediaPipe `tasks-audio`; files from Hugging Face at a pinned revision and SHA-256
  (`GeorgeStore`, `DaanStore`, fetched after the first greeting). `Greeter.speakNaturally` says it sentence by sentence: one is made while the one before plays, kept in
  `cacheDir/spoken`, and the greeting's lines are made ahead (`prepare`). Late (9 s), failed or twice crashed: the phone's own voice says the rest. Daan can't read digits:
  `DutchWords` writes every number out; `SpokenAudio` trims, levels and refuses a sound that can't be right, and slows a rushed line down (same pitch, not made twice: making is the slow part, loading 0.4 s).
  **George's pauses (owner, 23 Dec 2026: "I noticed a lot of pauses")**: making costs the same for every piece, one word or 65 letters (~2 s here, x4 cores), so the next sentence was
  not ready when a short one ended; the library also cuts by itself: after ". " + capital, always after ? and !, and any sentence over ~65 letters (with 0.85 s of nothing). Now `forVoice`
  puts George's short sentences in one piece with a colon between them (a zero-width space also kept them together, but spoilt the word before it: "arrived" -> "Aravid"), `SpokenAudio.ready` cuts every silence to `PAUSE_MS` 0.35 s, and `speakNaturally`
  starts only when `SpokenAudio.lasts` says the rest will be made in time (at most 9 s). "VOICE: fell silent Nx" in the log = it still ran dry.
  **A new or changed spoken line goes into `SpokenLinesTest`** (it lists them all with `-Pspeech=`), and is listened to before it ships.
  MediaPipe reports its use to Google with no switch for it: its Java reporter is left out in Gradle, and `res/xml/network_security.xml` trusts nobody at `play.googleapis.com`,
  for the native one. Keep both when the library goes up (`NaturalVoiceTest.theEngineCannotReportToGoogle`).
- **More to say (owner, 23 Dec 2026: "give it more things to say, this way it's useful"; picked A to H, not the speed limit)**: `drive/Remarks` = when (pure, asked after every reading in
  `ObdPoller.remark`), `Remark` = the words; they go to the brain as an `Event.Alert` beside `CarAlerts.Alert` (own type: `CarAlerts` is compared with Rust). The cheapest fuel is `Alert.more`.
  The ignition off takes the car's sound with it within 7 to 9 s (logs), so arriving and "lights left on" are said by the phone (`DriveMonitorService.goodbye`). "How are we doing?" = `ObdManager.howAreWe`.
- **Being heard on Android 17 (measured 23 Dec 2026)**: it silences an app that makes sound with no screen of its own in view and no foreground service, without an error
  (developer.android.com, "Background audio hardening"). Not ours: notification access keeps the monitor bound, which counts as a foreground service. Tried on an Android 17 image,
  outside the test framework: refused without notification access, given with it (and the battery unrestricted, as on the owner's phone), Drive Mode closed. So no foreground service is needed. "SOUND:" in the log = refused after all.
- **The car was drawn too far on (found 23 Dec 2026, up to 1.539)**: `MapRoad.Glide` lined a new picture up with the old one *as it is now* but took the new one
  as if made this instant, so a fix's age counted twice, and `keepAlong` (since 19 Dec) kept 80% of it at every fix: with fixes used 0.3 s late the drawn car was 11 m
  off (middle; 23 m worst 1%), now 2 m (5 m). `carry(..., newPose)`; `MapGlideTest.aFixThatIsHandledLate...`. Every simulation before had fixes that arrive at once:
  **simulate late ones too**. The MAP line says how late they are, the DEMO line how long the Rust scene needs for a new picture (it turns on with the last turn
  meanwhile: 9 degrees off at 500 ms; if the phone needs over ~150 ms, move the old picture on by `Glide.step`).

## Work after 1.388 (not yet tested in the car)

- **3D buildings** along the real road: `tools/roads/build_buildings.py` → `buildings-nl.bin` (DMRB v1, OSM footprints +
  height, zlib tiles) in the same `roads` prerelease (`roads.yml`); `roads/BuildingPack`, `MapPackStore` (shared
  download code; `RoadPackStore`, `BuildingPackStore`), `RoadAhead.Result.buildings` (car frame), `drive/Buildings3D`
  (ear-clipped roofs, back-face culling via the camera centre, glassy walls fading upwards, one drawVertices), drawn in
  `DriveCar3DView.drawBuildings` with the per-frame camera (`DriveCar.Camera`, anchors.json "camera", `tools/car3d/camera.py`).
  Setting "3D buildings along the road" + its download (Drive Mode page, under the road map). Buildings over the car's
  picture only when behind it; within 7 m of the car never.
- **Tesla-style camera** (owner's wish, 4 Dec): parked = straight front view in the bay (`DriveCar.PARKED_FRAME` 0),
  driving = swings behind (`CHASE_FRAME` 36, 1.8 s) and zooms out (`CHASE_ZOOM`, `Car3DView.zoom`); stays behind at red
  lights while the engine runs, back to the front when the engine is off, the driver's door opens, or after 5 min still (`DriveCar.chase`; was 90 s - owner: long red lights). No
  auto-spin in Drive Mode any more (open proposal 2 settled). Buildings also shown when parked.
- **QoL / accuracy (7 Dec)**: between GPS fixes the map is driven *along the matched lane* (`MapRoad.Pose`: moved
  and turned by the road's own bend), GPS speed when no OBD; map picture turned to the gyro-fused heading
  (`CarMotion.heading`), not the raw GPS bearing; road asked 30x/s (`ROAD_EVERY_MS` 33) with time-based easing;
  every Drive Mode ease scaled by real frame time (`frameK`/`fk`, 120 Hz safe); road speed eased between readings
  (`speedShown`); Drive Mode updates the instant a reading arrives (`ObdManager.onLiveChanged`); no per-frame
  allocation in `Buildings3D.Mesh`.
- **Map-mode polish**: road shape eased between updates (`ROAD_EASE`), indicator hint knows mapped side roads
  (`DriveCar.indicatorHint(..., sideRoadThatWay)`), speed-limit sign top left from the map's maxspeed.
- **Audit + glide (after 1.394)**: a new GPS fix's map picture glides in from where the last one was drawn
  (`MapRoad.carry` / `MapRoad.Glide`, `RoadAhead.Result.originLat/Lon` memory only) — in a scratch simulation with
  2 m GPS noise, buildings jumped ~2.8 m (worst ~8 m) per fix before, ~3 cm after (`MapGlideTest`). Map fix published
  atomically (`MapRoadFeed.Fixed`), late worker posts dropped after stop, lane line/blocks memoised as one pair, fading
  buildings keep their pose, no per-frame allocation in `cameraCentre` / CarPhotoView / FuelBarView / StatsViews.
- **OBD responsiveness + motion (after 1.395)**: Drive Mode's Car tab while driving fills each round's wait with
  quick rpm+speed questions (`ObdSession.readQuick`, `ObdManager.quickLane`, ≥150 ms apart, off when the adapter is
  slowed or misses twice; only `latest` + screen, not trip/alerts; logs ms/question once). Connect does the essentials
  first (`startCore`), fuel type / catalyst / unknown-PID log after the first reading (`startExtras`; `start()` = both).
  A working link that drops retries after 3 s (`QUICK_RETRY_MS`). Numbers roll to new values (`Motion.rollTo`), the
  warning banner slides/fades (`Motion.showIf`), the chosen tab's bar grows out + `Motion.nudge`, `swapText` carries on
  from the current alpha.
- **QoL + audit (after 1.396)**: the OBD poll's wait between rounds can be cut short (`ObdManager.nap`/`wake`):
  Drive Mode's Car tab coming on (`liveView` setter) or the 3D car appearing (`wantBody`) starts the next round at
  once; `startExtras` once per connection (flag, not `n == 0`). Strip numbers roll too. Home / Car stats live redraw
  waits for a fling to come to rest (`scrolledAt`). Song progress line on the Music tab (`SongProgress`,
  `SongProgressView`, `DriveMonitorService.songProgress`; hidden for radio / unknown length).
- **AUTO lights**: Teach steps `lights_auto` / `auto_lamps` (cover the sensor behind the mirror); learned bits read live
  (`ObdManager.withLearned`, extra body ids), `Body.dipped` = low beam or AUTO lamps → 3D headlights.

- **Traffic lights (after 1.397)**: owner asked for "intersection stop lights like Flitsmeister". Live SPaT (red/green,
  countdown) from iVRIs via UDAP is **not public** in NL (certified service providers only) — told the owner; only
  *where* lights stand is used, from OSM. `tools/roads/build_signals.py` → `signals-nl.bin` ("DMTL" v1, in the `roads`
  prerelease, auto-fetched on Wi-Fi: `MapPackStore.autoInstall`), `roads/SignalPack` + `SignalPackStore`,
  `RoadAhead.compute(..., signals)` → `Result.signals` (on the road ahead ≤150 m, within road half-width + 3 m, facing
  filter ±60°, one per 25 m), `MapRoad.signals` (stop line across the car's half, pole 1.2 m right of the edge),
  `DriveCar3DView.drawSignals` (pole + dark head, lamps faint/unlit) + stop line in `drawRoad` + chip under the speed
  sign (`DriveCar.signalDistance`). Setting "Traffic lights on the road ahead" (`Prefs.trafficLights`, default on).
  Never draw a light as red/green — the state isn't known.

- **Route prediction + roundabouts (after 1.398)**: the road ahead decides at every junction (`RoadAhead.Net.decide`,
  only for the ahead walk; behind keeps `choose`): indicator stalk (`Body.indicatorLeft/Right`, via `MapRoadFeed` →
  `RoadTracker.onFix(hint)`) takes the first road off that side 3–70 m ahead; else straightest + stay on the bigger
  road (class step +6°, service +30, slip +25, same way −8). Roundabouts: exit planned on entry (`planRing`) = the one
  leaving closest to the entry heading (straight on), right indicator = next exit; on the ring the pre-ring heading is
  remembered in `RoadTracker` (memory only). Whole rings drawn (`Result.rings` → side roads with `ring = true`, ignored
  by `sideRoadThatWay`). Learning usual routes: owner decided yes (8 Dec 2026) — see the next item.
  Tests `RoutePredictTest`.
- **Fine-tune (after 1.400)**: a light mapped on the junction point gets its stop line pulled back before the junction
  (widest road's half-width + 2 m, 4–12 m; `RoadAhead.signalsAhead` `stops`), pole 2 m past the line
  (`MapRoad.POLE_PAST_M`); `traffic_signals=emergency|blinker` dropped by the builder; the predicted route never
  re-uses an edge (`decide(..., used)`); body read every 3 s while driving (`BODY_EVERY_MOVING_MS`, was 5) so the
  indicator reaches the prediction sooner.
- **Learned routes + live turn cue (after 1.401)** — owner's decision 8 Dec 2026: "I'm not concerned with privacy, this
  app is made by you and not by a third party". `roads/RouteMemory` (file `route-memory.txt` in filesDir, app has
  allowBackup=false; never logged/sent): per junction point (lat/lon e6) + arrival heading (30° steps, neighbour step
  merged) → fading counts (×0.8 per pass) of the way out (10° steps; compass, so it survives monthly map rebuilds);
  says nothing under ~2 passes. `RoadTracker.learn` watches `Result.nextJunction`, and 9–60 m past it picks the
  branch the car is on (`RoadAhead.branchesAt`). `decide` scores: indicator −800 > gyro turn already starting within
  20 m (`turning`, curvature tighter than 35 m, `MapRoadFeed.TURNING_K`) −600 > learned −300×share > geometry;
  `planRing` takes the learned exit. Setting "Learn my usual routes" (`Prefs.learnRoutes`, default on) + "Forget learned
  routes". Saved every 60 s and when Drive Mode closes. Tests `RouteMemoryTest`.
  Plus: slowing (brake pedal or speed −8 km/h over ~2 s, above 12 km/h) gives turns 45–135° at the first junction
  ≤50 m a −35 nudge (tips close calls only); on a ring, turning right = next exit (`planRing` firstExit).

- **Rijkswaterstaat WKD data (after 1.403)**: owner asked for more accurate map data ("road width is really good").
  `tools/roads/wkd.py` + `build_roads.py --speeds/--widths/--lanes`: OSM roads with no maxspeed / width / lanes take
  the WKD's (Wegkenmerkendatabase GeoPackages, CC-0; speed: only 100%-sure, all-day, carriageway rows; widths measured
  from the BGT, reliable only, median; lanes RIJSTRKN, mode). Widths/lanes only on sections the speed table calls
  carriageways (their tables hold cycle paths too). 8 m samples, 7 m / 25 deg, half covered + 3/4 agreeing. OSM wins;
  the build log prints agreement rates. `roads.yml` downloads the newest of each (continue-on-error). No format change.
  Lanes narrower than 2.5 m now drawn as they are (`MapRoad.layout` 1.5..4.5 m). 3D BAG heights: not added (bulk
  download only via a JS page, tens of GB; OSM already got 3D BAG heights through TomTom's import). BGT: later.
- **Live traffic jams (after 1.403)**: owner: "google shows if there is a traffic jam". NDW open data
  `actueel_beeld.xml.gz` (DATEX II, ~350 KB, every minute; AbnormalTraffic records: queue line tail→head in the
  direction of traffic, delay, queue length). `traffic/TrafficFeed` fetches the whole country every 2 min while
  `MapRoadFeed` runs (Drive Mode + real road; nothing about the car is sent), stale after 10 min. `TrafficJams.ahead`:
  along the drawn road (5 m samples, 25 m / 40 deg, not past the line's ends) → `JamAhead.fromM..toM` (the car's half
  of the road tinted red/amber, `RoadShape.band`, `RoadLayout.mineLeft`); beyond it on motorway..secondary, the tail
  straight ahead (cone 15%) and the queue running the car's way, up to 10 km. Chip under the others ("Jam in 2.4 km ·
  +14 min" / "File over ..."; in it: "Jam · 1.2 km to go"). Setting "Traffic jams on the road ahead"
  (`Prefs.trafficJams`, default on). Tests `TrafficJamsTest`. Ideas not done: spoken warning, Android Auto, NDW
  temporary speed limits (`tijdelijke_verkeersmaatregelen_maximum_snelheden`), accidents.

- **Drive modes + gear advice (after 1.408)**: owner asked for Eco / Normal / Performance "to tune fuel usage". Told
  them: engine modes would mean writing to the engine computer — refused (read-only rule); the modes are coaching only.
  `obd/GearAdvisor.kt` (`DriveStyle` rev bands: up-shift point, cruise up-shift, a rev floor per load; owner: "low
  revs in a gear means more fuel" — the car's own shift lamp lugs the engine, so the advice never sends it up into
  lugging and says "Down to 3" when labouring), gears from `GearCoach` learned or the ASX 1.6 ratios. Thinks ahead:
  `roads/RoadEvents` (lower limits, bends/turns from the road's shape at 2 m/s² sideways, roundabouts, lights) from a
  250 m walk (`RoadAhead.PLAN_AHEAD_M`; only 150 m drawn, `clip`), `Result.coming`; "Lift off · 50 zone in 300 m ·
  stay in gear" (Eco/Normal; lights Eco only), "Stay in 3" before slowing / before a higher limit, Performance shift
  light at 6000. Settles 1.2 s, shows ≥2.5 s. Drive Mode Car tab: mode button + advice row (`coachRow`); app OBD page
  "Drive mode" block; fuel per mode (`ModeFuel`, `Prefs.modeFuel`). **Never spoken** (owner, 8 Dec: "the coach speaks, don't please"): the old spoken gear hint is gone, `GearCoach` only learns the gears.
  Tests `GearAdvisorTest`, `RoadEventsTest`, `ModeFuelTest`.
  Big-picture check (8 Dec): the map feed now also starts for the gear advice with the 3D car hidden (it used to
  need the car); `docs/HOW_IT_WORKS.md` brought up to date (name, tab order, road ahead, drive modes, privacy).
  **First drive (8 Dec, 1.414) → retuned**: every GEAR line said "no map" (map feed never ran - it gave up silently;
  now `MapRoadFeed.why` logs `MAP: off - ...` / `no GPS - ...` / `on`, first fix, and a per-drive summary; the Real road
  switch asks for precise location + warn card). Advice nagged ~150x: light-load cruising (60 km/h 5th 1650 rpm 55%)
  called labouring - now lugging only at medium/heavy load (floors Eco 1400/1700, Normal 1500/1800, Perf 2600/3000);
  `upAt` per load (Normal 2700/3000/4000: floored = wants revs); idle < 1100 rpm = no gear (clutch-down read as 5th);
  a gear change clears to nothing (no flashing chain of Downs); Down settles 2 s (load lags); never 1st above 15 km/h.
  Open for the owner: the driving score is the same strict score in every mode (Performance driving scores lower);
  Eco's lift-off for traffic lights can't know green from red.

- **3D car shadow + easter eggs (after 1.415)**: owner saw "lines and squares" on the 3D car: the rendered shadow ran
  into every frame's edges (up to alpha 127 at the bottom of the views from behind), so over the road/bay/buildings the
  cut showed as a hard line + the picture's rectangle. `Car3D.featherShadow` fades pure-black pixels over the last 24 px
  at decode (car untouched, speckle < alpha 6 dropped; `Car3DShadowTest`). Landscape: the drive-mode row moved under
  the car (it squeezed the numbers). **Easter eggs** (owner's pick, `EasterEggs.kt`, drawn in `DriveCar3DView`, only
  standing still with animations on): December snow over Drive Mode's car, New Year's Eve 18:00-03:00 fireworks behind
  it, 7 quick taps on the car = rainbow road 20 s (+ `DoorChime.RAINBOW`), long-press the drive-mode button = "Turbo:
  not fitted" + a dry spoken line + warp streaks 15 s; greetings for 04-01 (V12 "upgrade") and 12-24. Not picked:
  a secret sounds page.

- **Second drive (8 Dec, 1.418, map on) → roundabouts + glitches**: MAP summary "1917 fixes, 100% on the map,
  roundabouts ahead 27x" yet none seen. Cause (reproduced on TestScene's roundabout, top-down render): `RoadShape.build`
  only blended to the map from 25-45 m - up close the road ran on the gyro guess, straight through the ring's island
  while the map went round it; rings drawn without edges in road grey. Now the map takes over at 2-10 m
  (`BLEND_FROM/TO`), rings get edge lines (`RoadGeo.ringEdges`), and curves 25 m before .. 70 m after a roundabout
  are the roundabout in `RoadEvents` (gear advice said "turn in 100 m", never "roundabout"). Gear advice on that drive:
  sensible (lift-offs for bends/limits, few Downs).

- **Road glitch audit (after 1.424)**: owner: "when bends happen or side roads appear the road will glitch". Found by
  simulating whole drives through the pipeline (`RoadDriveSimTest`: curve, left turn at a T, roundabout; GPS noise):
  (1) between fixes the picture moved along the map's lane, so a turn the route didn't predict jumped ~90 deg at the
  next fix - now dead reckoning with the gyro heading (`Glide.shown(..., headingDeg)`, picture turned by heading now -
  `Result.headingDeg`); (2) the drawing eased point by point and trailed the map ~5 m in bends (side roads/lights/
  buildings came loose) - now last frame's road is carried by `Glide.step` first (`RoadShape.follow`); (3) the road
  started where the line first crossed y = 0 (could be the road behind, 45 m off, or nothing at a 90 deg exit) - now
  the point nearest the car; (4) inside edges folded at tight corners - `RoadShape.unloop` (not for closed rings);
  (5) a fix on the junction point swung the route straight on / round the ring and back (99 m) - `RoadTracker` keeps
  the picture up to 2 fixes when `RoadAhead.divergesNearCar` (indicator change = not held; `MapRoadFeed` keeps its fix time).
- **Third drive (9 Dec, 1.425): "still off around intersections and roundabouts"** (MAP 71% on the map). Re-simulated
  with realistic GPS (bearing lagging 1 s, 4 m noise, tangent ring entries): the matcher used the GPS bearing, so turning
  onto a ring / into a side road it kept the car on the road just left - route jumps 39-57 m, folds. Now `MapRoadFeed`
  matches with the gyro heading (`CarMotion.heading`): ring 39 -> 2 m. `RoadDriveSimTest` runs with that realism.
  The MAP summary now says how often it was off the map while driving (>= 11 km/h) vs parked (driveways/parking aisles
  aren't in the map).
- **Every road within 300 m (after 1.426)**: owner: "render 300 m around the car so the road is always available".
  `RoadAhead.Result.network` (all mapped ways within `NETWORK_M` 300, pieces inside the circle, nearest first, max 6000
  points; `LOAD_RADIUS_M` 320), `MapRoad.network` (road-surface outlines once per picture, memo), drawn first in
  `drawRoad` under the side roads and route (opaque paint: overlaps don't show), moved on by the pose into reused buffers.
- **Car park aisles (after 1.427)**: owner: "parking lots need to be added as well". `build_roads.py` now keeps
  `service=parking_aisle` (class service; driveways/alleys/drive-throughs still dropped, private access still dropped), so
  car parks with mapped aisles are drawn and matched (the car stays "on the map" in them). Car parks mapped only as an
  `amenity=parking` area (no aisles) are not drawn - that would need an area layer; offered to the owner.
- **Audit + optimise the 300 m roads (after 1.428)**: `DriveCar.Ground.clipInto` clips into a reused buffer (`clip`
  boxed every point into an ArrayList<Float> - thousands of objects per frame with the network); network pieces get a
  bounding circle once per fix and only those within `DriveCar3DView.NETWORK_DRAW_M` 160 m (after the pose) are moved
  and drawn (the 300 m stay in the data, so a wrong guess at a junction still has its road); `RoadAhead` works out
  each way's distance once instead of inside the sort's comparator.
- **Car park areas + live garage spaces (after 1.429)**: owner suggested the ANWB routeplanner's data (told them: no
  public API, licensed data - not usable) and picked both open alternatives. (1) `build_buildings.py --parking` ->
  `parking-nl.bin` (DMRB format, height 0; `amenity=parking` areas at ground level) in the `roads` prerelease,
  `ParkingPackStore` (autoInstall), `RoadAhead.compute(..., parking)` -> `Result.parking` (<= 250 m, max 80),
  `RoadAround.parking`, drawn first in `drawRoad` (`PARKING_COLOR`, a faint edge) via `DriveCar3DView.Posed` (the
  network's pose/cull code, shared). (2) `tools/roads/build_garages.py` -> `garages-nl.txt` (RDW SPDP v2: public garages
  with live data updated in the last 14 days, ~220; id, entrance, capacity, short name), `GaragePack` +
  `GaragePackStore`; `traffic/GarageFeed` asks `npropendata.rdw.nl/parkingdata/v2/dynamic/<id>` for the <= 3 garages
  within 1.5 km (`MapRoadFeed.GARAGE_NEAR_M`) every 2 min (stale 10 min; the garage's own stamp > 1 h = stuck);
  `GarageNear` -> `Fixed.garage` -> chip under the jam chip "P+R Noord · 230 free" (green / amber under 10% or 10
  spaces / red full or closed), not above 70 km/h. **Privacy note**: asking for nearby garages tells the RDW the town
  (said in the setting's text); the drive log only counts ("garage spaces shown Nx"), never names. Setting "Car parks and
  garage spaces" (`Prefs.parking`, default on). Tests `GaragePackTest`, `BuildingPackTest.carParks...`.
- **Demo drive through Noordwijk (after 1.429)**: owner: "an app demo that shows off how the car works during driving, a
  mock-up ASX that drives a fun little route around Noordwijk". App's Drive Mode page -> "Demo drive through Noordwijk"
  opens Drive Mode with `EXTRA_DEMO`. `drive/DemoDrive.kt`: `DemoRoute` (assets/demo/noordwijk.txt, "DMDR" v1, 2 m steps,
  made by `tools/demo/plan_route.py` from the published roads-nl.bin: 4.7 km, six roundabouts, ~7.5 min, <= 50 km/h,
  1.3/1.6 m/s2, 2 m/s2 sideways, indicators at turns + every roundabout exit; parked 5 s before, engine off 3 s after),
  `DemoCar` (a calm manual: gear/rpm/load/fuel, dipped lights, indicators, brake lights), `DemoDrive` (while `active`:
  `LocationFeed` gets its fixes, `CarMotion` its heading/curvature/trail, `ObdManager.live()/body()` its car,
  `steeringDeg()` null; readings pushed 4x/s via `onLiveChanged`). Drive Mode in demo: 3D car + tiles + gear advice
  forced on, map layers used if installed, badge "Demo drive · Noordwijk" with a progress line (tap = again); stops with
  the screen (not on rotation). Learns nothing (`RouteMemory` off); the trip/score are the adapter's own. Tests
  `DemoDriveTest` (incl. every fix on the real map when roads-nl.bin is at hand, else skipped), androidTest
  `DemoDriveTour` (demo_*.png).
- **Road test bench (after 1.431)**: owner: "a test bench" for road rendering. androidTest `RoadBench` downloads the
  published packs (roads, lights, buildings, car parks) on the emulator, runs the demo and jumps it (`DemoDrive.jumpTo`)
  to 12 set moments (pulling off, turns, junction, two roundabouts, end), 8 s run-in each -> `bench_*.png` + `bench.txt`
  in the screenshots artifact (map or guessed, road middle's distance from the car, side roads / roads around /
  buildings / lights / car parks / limit; `DriveModeActivity.lastRoad`, memory only). Fails only if the map can't be
  had or the road isn't from it at half the moments. Compare bench.txt and the pictures between runs after road work.
- **Road markings (after 1.438)**: owner: "build all four and other lanes if possible". Road pack **v2**
  (`build_roads.py` VERSION 2, `RoadWay.marks: LaneMarks`: turn:lanes arrows both ways, cycle lane / suggestion lane,
  bus lane, hard shoulder per side; readers take v1 and v2, an older app rejects a v2 download and keeps its map) +
  `build_markings.py` -> `markings-nl.bin` ("DMMK", the DMTL layout: zebra / give way / stop points; `RoadMarks`,
  `MarkingPackStore`, autoInstall). `RoadAhead.compute(..., marks, markings)` -> `Result.marks: MarksAround`
  (`roads/Markings.kt` `MarkBuilder`: polygons by paint - white, cycle, cycleShared, bus, shoulder; within
  `MARKS_M` 140; points snapped to the nearest road <= 3.5 m; give way/stop on a junction point pulled back clear of
  the other road; teeth on every roundabout entry; <= 5000 points), drawn in `DriveCar3DView` via `Posed` +
  `fillGround` (one path per paint). Setting "Road markings" (`Prefs.roadMarkings`, default on). Solid/dashed lines
  aren't in open data (told the owner). Tests `MarkingsTest`; RoadBench "marks" column.
- **Demo re-run (9 Dec 2026, 1.441 film)**: the emulator's film showed the route swinging into a side road for 2 s in a
  plain bend (drawn as a road across the car - looks like a parking bay). Fixed: the gyro's "turning" only counts when
  the car's heading is already >= 10 deg off the road's own way that side (`RoadAhead.TURN_LEAVE_DEG`; a road's bend or
  the swing onto a ring no longer counts); the right indicator still on just after leaving a roundabout is ignored for
  up to 4 fixes (`RoadTracker.EXIT_SIGNAL_FIXES`). DemoFilmTest: route changes > 15 m 10 -> 8 (left: indicator news,
  going round a ring past the exit straight on).
  Owner: "the parking seems to come up when the speed goes near zero". A reading without speed or revs (a missed
  question) counted as engine off / no speed: camera to the front, road faded, bay back. Now the 3D view keeps the last
  speed and revs for `DriveCar.READING_GONE_MS` 3 s. (The demo's own end - stop, engine off - parks by design.)
- **Update mid-drive (9 Dec 2026 log, 1.438 -> 1.443)**: the owner tapped Install while driving; the restart stopped the
  music and the monitor, back "mid-drive", left it paused 3.5 min. Now `MainActivity.installUpdate` stamps
  `Prefs.updateMidDriveAt` when `DriveMonitorService.inDrive`, and the monitor coming back within
  `UPDATE_RESTART_MS` 3 min puts the music back on (`startMusic("after the update")`).
- **Cycle paths (9 Dec 2026)**: owner: "there are also bike lanes". `build_roads.py --cycleways` -> `cycleways-nl.bin`
  (road-pack layout, magic "DMCP", class 9 CYCLE; cycleway + paths with bicycle=designated, private dropped) in the
  `roads` prerelease, `CyclePackStore` (autoInstall), `RoadAhead.cyclePathsAround` -> `MarksAround.cyclePath` (strips at
  their width or 2.5 m, <= 140 m, <= 3000 points), drawn under the roads around (`CYCLE_PATH_COLOR`). Setting "Cycle
  paths" (`Prefs.cyclePaths`, default on). Test `MarkingsTest.cyclePathsBesideTheRoad`.
- **Demo film + road fixes (9 Dec 2026)**: owner watched the demo: "roads jump all over the place, the car slides,
  the road only appears very close, the car goes in parking mode and the hazards go on". `DemoFilmTest` (unit test,
  needs roads-nl.bin at -Ddemo.roads or the scratch path, else skipped) plays the whole demo at 30 fps through the
  road pipeline and pins it. Found + fixed (real drives too): (1) a fix on a way's end point walked nothing, had no
  heading and drew **no road ahead** for a second (`Net.endHeading`) - 1759 frames; (2) below 7 km/h the matcher
  ignored the heading, so parked / pulling away the road was drawn **backwards** - now the gyro heading is trusted at
  any speed (`MapMatcher.Fix.headingTrusted`, set by `MapRoadFeed` when `CarMotion.hasHeading()`); (3) a new route
  (wrong guess corrected) was eased through the side for ~1 s - now snapped when > 15 m apart (`RoadShape.ease`);
  (4) the indicator's last blink after a turn read as 4 s of **hazards** (`Body.Blinkers` STALK_GRACE_MS); (5) the
  demo indicated right 25 m before a ring exit (often before the previous exit) - `plan_route.py` now as a Dutch
  driver does.
- **Ghost roads + chase-view speed (9 Dec 2026, after 1.447)**: owner watched the demo: "road ahead does not render
  much, major performance issue (better when I turn the camera), roads jump, ghost roads". (1) The route was eased on its
  own while everything round it (roads around, side roads, markings) is drawn exactly from the map: it sat beside its own
  street, > 2 m in 11% of the demo's frames, up to 12.7 m. On the map the route is now drawn exactly (`roadGeometry`:
  `fromMap` -> target; only the gyro guess is eased) and the map takes over at 0-1 m (`RoadShape.BLEND_FROM/TO`).
  DemoFilmTest pins 0 ghost frames. (2) Roads around, side roads, shoulders = one path, one draw; car parks = one path
  (fill + edge); `addGround` drops points < 0.8 dp apart and specks, and winds every contour the same way (opposite
  windings in one path leave holes where roads overlap). (3) The road's fade oval is taller and solid to 60%
  (`ROAD_FADE_RY` 1.0, `ROAD_FADE_SOLID`), so 40-120 m ahead shows. RoadBench now times 4 s at each moment (gfxinfo
  frames/p50/p90 in bench.txt; emulator = software GPU, compare runs only).
- **Street names (9 Dec 2026, after 1.448)**: owner: "a small street name, so you can get the actual data against what
  we simulated". Road pack **v3** (`build_roads.py` VERSION 3: per tile a name table, per way a 1-based index; `name`,
  else `ref`, 48 chars; readers take v1-v3, an older app rejects v3 and keeps its map) -> `RoadWay.name` ->
  `RoadAhead.Result.streetName` (the matched way's) -> `RoadAround.streetName` -> `DriveCar3DView.drawStreetName`
  (small grey, bottom centre of the car's picture, fades out/in on a change). Shown only, never logged (positions are
  never logged). Tests `RoadPackTest.streetNames...` / `aVersionTwoPackStillReads` (`roads-test-v2.bin`).
- **Lane changes (9 Dec 2026)**: owner: "on the highway I might switch lanes, add lane simulation". `roads/LaneTracker`
  (in `RoadTracker`, memory only): at each fix the car's dead-reckoned move since the last one (`CarMotion.position()`,
  gyro + speed; null in the demo) across the road's direction (mid bearing of the two fixes, for bends) -> `off`; over
  0.65 lane (0.45 with the indicator that way in the last 8 s) = a lane over (`lane`, 0 = rightmost, clamped to the
  road's lanes, a dropped lane keeps the car on the road). Gyro heading drift learned (`bias`): fast the first 12 s on a
  multi-lane road (joining = rightmost lane) and when a sideways move never ends (> 9 s), slowly while steady; a
  part-move settles back (8 s). `RoadAhead.compute(laneLeftM)` -> `Result.carOffsetM` (shift) + `laneLeftM` ->
  `MapRoad.layout` -> `RoadLayout.of(..., carLeftM)`. Drive log MAP line: "lane changes followed Nx". Tests
  `LaneTrackerTest` (3-lane motorway, 1 deg heading error, a 1.7 deg/s bend, 10 min: no false change).
- **Traffic signs + municipality borders (9 Dec 2026)**: owner: "municipality borders with a Dutch sign, also general
  traffic signs if the data exist". `tools/roads/build_signs.py` -> `signs-nl.bin` ("DMTS" v1: 12-byte records lat/lon/
  code/facing (1.5 deg)/value + a name table) from NDW's traffic-sign API v4 (whole NL, ~250 MB gz, CC-BY 4.0; `bearing`
  = the direction of travel the sign is for, mostly a compass quarter) and PDOK Gemeentegebied (CC-BY 4.0): kept A1 (km/h
  from the road map's maxspeed 15 m on), B1, B2, B6, B7, C2, E1, E4, H1/H2 (townName), and a BORDER sign each way where a
  car road crosses a municipality border (named after the one ahead). Streams with ijson (json.load of 1.2 GB OOMs);
  shapely 2.2.0 / ijson 3.6.0 pinned (the self-test `cmp`s signs-test.bin). `roads.yml` step continue-on-error.
  App: `roads/SignPack` + `SignPackStore` (autoInstall), `RoadAhead.compute(signs)` -> `Result.signs` (`signsAhead`:
  <= 150 m, within half-width + 7 m, facing +-60 deg, not past the road's end, repeats within 20 m once, max 8),
  `MapRoad.signs` (pole 0.9 m beyond the right edge, signs within 6 m share a pole, `level`), `DriveCar3DView.drawSigns`
  (face-on Dutch sign art; "Gemeente" + name on blue). Setting "Traffic signs and municipality borders"
  (`Prefs.roadSigns`, default on). Tests `SignPackTest` (`tools/roads/test/make_signs_test.py`).
- **Jumpy roads + speed on the phone (9 Dec 2026, after 1.452)**: owner ran the demo: "terrible performance again",
  "the roads look very jumpy". The road geometry is worked out 30x/s (`ROAD_EVERY_MS`) but the A57 draws at 120 Hz: the
  ground (roads around, route, paint, car parks) stood still for 3 frames then stepped. Now `DriveCar.Ground.shiftY`
  (= `signalMoved()`, set in `drawRoad`, reset after) moves every ground point on each frame; dashes take their phase from
  `travelledAtGeo`, stop lines no longer add `on` themselves. Drive Mode asks for 60 Hz (`DriveModeActivity.sixtyHz`,
  `preferredDisplayModeId`). Paint / cycle paths / car parks drawn nearer (`MARKS_DRAW_M` 90, `CYCLE_DRAW_M` 110,
  `PARKING_DRAW_M` 120; roads stay 160). **PERF line** in the drive log once a minute while Drive Mode shows (FrameMetrics:
  frames, Hz, p50/p90/p99, % slow; main-thread drawing per frame: road / buildings / all, `DriveCar3DView.takePerf`) -
  read it in the owner's next log before more speed work. The PERF line also gives render thread and GPU ms per frame (on the emulator the app's own drawing was 2-5 ms of
  60-80 ms frames: the cost is rasterising, not Kotlin). RoadBench's "cost at 04_junction" table times the demo with
  one layer left out at a time (`DriveCar3DView.benchSkip`, `SKIP_*` bits: car parks, cycle paths, roads around, paint,
  buildings, signs/lights, fade layer, antialias) - read it before choosing what to cut.
  **Second bench area, Leiden** (owner, 9 Dec): `RoadBench.theRoadThroughLeiden` drives androidTest asset
  `demo/leiden.txt` (`plan_route.py roads-nl.bin <out> leiden`, 11 km ring + centre, waypoints snapped by street name;
  `DemoDrive.useRoute`) -> `leiden_*.png` + `leiden.txt` (a moment every 100 s + the cost table at the busiest).
  Drive Mode also skips ground pieces wholly outside the fade's oval (`DriveCar3DView.mayShow`).
  **First bench costs (1.455, 04_junction, emulator)**: all on p50 38 / p90 77 ms; no fade layer 34/61; no buildings
  34/61; no AA 36/61; all ground left out 25/53. So the offscreen layers went: road + buildings fade by an oval gradient
  in the paints (`drawFaded` / `fadeShader`; buildings: drawVertices with the points as texture coordinates, colours
  modulated), the scene (light pools) only uses a layer while it fades in/out. Edges and lane lines: one path each.
  Owner: holding the car (camera stays in front) was smooth, letting go (chase view) laggy -> `mayShow` also drops pieces
  whose nearest point is outside the fade oval (the far roads near the horizon from behind); bench rows "front view"
  (`benchFrontView`). 1.460 bench: 04_junction 16/27 ms (was 38/77 at 1.455), front and chase now about equal.
  Garage chip at most ~56% of the view wide (name ellipsized, "· N free" kept): it ran into the fuel chip. RoadBench now also fetches cycle paths + signs ("signs" column).
  **v3 map counted as none (1.452)**: `RoadPack.peek` (the store's "is a map on the phone?") still took versions 1..2
  while the reader took 1..3, so a downloaded v3 road / cycle map showed as not installed (map settings hidden, the demo
  button asking for a download, RoadBench timing out). Both now use `RoadPack.MAX_VERSION`; `RoadPackTest.everyPack...`
  pins every test pack through its peek. **When a pack format goes up, raise the peek with the reader.**
- **Surroundings (10 Dec 2026)**: owner: "missing reference points ... trees? sidewalks?" + water/green. Spec/plan in
  `docs/superpowers/{specs,plans}/2026-12-10-surroundings*.md`. Three packs in the `roads` prerelease (autoInstall):
  `land-nl.bin` (`build_buildings.py --land --near roads-nl.bin`, DMRB v1, height byte = kind 1 water / 2 green /
  3 wood, clipped per tile, line water buffered: ditch 2 m, stream 3, canal 12, river 25, culverts dropped; `LandPackStore`,
  `Result.land: LandAround` <= 200 m max 150, `LAND_DRAW_M` 150), `trees-nl.bin` (`build_trees.py`, "DMTR" point pack,
  rows every 8 m; `TreePack`/`TreePackStore`, `Result.trees` nearest 100 <= 80 m (was 300 / 120: crowns were the costliest layer on the bench), none within 6 m, far -> near;
  `drawTrees`: trunk 1.2 m, crown r 2.2 m at 3.5 m, two bands far/near, faded by the buildings' oval), `sidewalks-nl.bin`
  (`build_roads.py --sidewalks`, "DMSW" class 10, `footway=sidewalk`; `highway=sidewalk` kept OUT of the car pack -
  fixture pins it; `MarksAround.sidewalk`, <= 140 m, width or 1.8 m, `SIDEWALK_DRAW_M` 90). Draw order: water, green,
  wood, car parks, cycle paths, sidewalks, roads around. Switches `Prefs.landAreas` / `trees` / `sidewalks` (default on).
  Bench: `SKIP_LAND` 256, `SKIP_TREES` 512, `SKIP_SIDEWALK` 1024 (all = 0xFFFF), columns land / trees / walk.
  Next (owner's order): zoom -> bird's-eye map, then shops/places from OSM (not Google: licence + MicroG).

- **Shops and places (11 Dec 2026)**: owner: "integrate shops ... even more context". `tools/roads/build_places.py` -> `places-nl.bin`
  ("DMPL" v1, the signs layout without facing: lat/lon/category/name index; named nodes + ways (middle of the nodes) only,
  categories supermarket / fuel / charging / food / pharmacy / bakery / other shop; shop relations skipped), `roads.yml` step
  continue-on-error; app: `roads/PlacePack` + `PlacePackStore` (autoInstall), `RoadAhead.Result.places` (`Spot`: nearest 40
  within 150 m, none within 7 m), `MapRoad.places` (posed buffer), `DriveCar3DView.drawPlaces` (round dark chip with PIN / FUEL
  / BOLT icon + small grey name, upright via `project3`, <= 90 m, <= 12 a frame, overlaps skipped, faded by the buildings' oval,
  `SKIP_PLACES` 2048) and `BirdsEye` dot + name. Setting "Shops and places" (`Prefs.places`, default on). RoadBench "places"
  column. Names and positions never logged. Tests `PlacePackTest`, `RoadAheadSurroundingsTest.placesAreCapped...`.
- **Lanes on the roads around (10 Dec 2026)**: owner: "I'm missing lanes from the opposite direction" (dual carriageways
  showed as blank grey). `RoadAhead.Ring` now carries `lanesTotal` / `lanesPerDirection` / `oneway` for network pieces
  (same `profile` rules as the route). `MapRoad.networkArt` (memoised per picture, `network`/`networkEdges` read from it):
  outlines, the same `AROUND_EDGE_M` 0.15 m wider (drawn first in the route's edge colour, so the tarmac on top leaves an
  outline only round the outer boundary of all roads, never across junctions), and lane lines for pieces with >1 lane by
  `RoadLayout.of`'s rules (dashed between lanes of one direction, middle dashed on 2 lanes / solid wider; dashes from
  `RoadShape.dashes`, fixed to the road, not moving with the car), only for pieces within 130 m of the fix, max 2500
  dashes. Order: edge underlay -> network tarmac -> network lane lines (faint, <= `MARKS_DRAW_M`) -> route surface and its
  own lines, so the route covers its own road's lines. All behind `SKIP_AROUND`. Lines run through junctions (not clipped).
- **Pinch zoom + bird's-eye (11 Dec 2026)**: owner: "zoom out like Google Maps ... when you get to a certain point it becomes a bird's-eye view". Pinch in Drive Mode's 3D view (`Car3DView` `ScaleGestureDetector`, only `pinchEnabled` = `showRoad`): `drive/BirdsEye.kt` `PinchZoom` maps the pinch to `userZoom` 0.35..1 (multiplies `zoom` = `zoomNow`, fade ovals use it) and then `birdsEye` 0..1 over the next 2x; two fingers never turn the car. Past the 3D limit the flat heading-up map (`BirdsEye`: roads around, route, water/green/wood, car parks, building footprints, one cached path per colour per fix, the picture's pose + metres driven since as one matrix, car arrow in the lower third, 150 m -> 450 m view height) fades in over the whole view from `DriveCar3DView.drawOver`. Capped at the 3D limit without a map (`birdsAllowed` = real road on). Double tap or 20 s untouched eases back (`easePinch`). Not done: the 3D scene is still drawn under the full map (cost), no labels/street names, no settings switch. Tests `BirdsEyeTest`.
- **Foundations phases 4-6 released in 1.505 (15 Dec 2026, owner "continue with the remaining phases", no drive log in between)**:
  4 = `AtomicText` (AtomicFile) for trips/draft/last reading/route memory, `Prefs.changes` flow, `BackupRoundTripTest` (five own
  choices were never backed up - now are); 5 = snow/fireworks only the first minute parked (`EasterEggs.AMBIENT_MS`), car frames
  decoded at shown size, half cache parked, `PerfBaseline` fixed (real numbers in perf.txt); 6 = `:core` module (pure logic, plain
  JUnit; DriveBrain/Trip/RoadAhead stayed in :app), lint baseline + warningsAsErrors (version-nag checks off), `showSplash` gone.
- **Foundations phases 1-3 released in 1.495 (15 Dec 2026)** - screens split (`ui/pages`, `drive/tabs`, `drive/scene`),
  drive brain (`brain/DriveBrain`, the service is its adapter), coroutines/flows for OBD and the map feeds. Not yet driven:
  read the next drive log for the start/music/OBD/MAP/trip lines before phase 4.
- **Foundations plan (8 Dec 2026)**: `docs/FOUNDATIONS_PLAN.md` — rebuild the base in place (no Rust, no Compose):
  0 safety net, 1 split the screens, 2 drive brain state machine, 3 coroutines + flows, 4 settings/data, 5 perf by
  measurement, 6 `:core` module. **Owner said wait: start only on "go phase N"**, then follow the Runbook section in that
  file (Phase 1 has a function-by-function move map). **Phase 0 done** (owner allowed it if the app is unaffected):
  `quietly("what") { }` (Quietly.kt - like runCatching, logs `QUIET: <what> failed - <ErrorKind>` once per run; use it
  where a silent failure would hide a real problem, not in parsers or cleanup), `PerfBaseline` androidTest → `perf.txt`
  in the screenshots artifact (compare runs before/after a phase), `DriveFlowTest.aWholeDriveReplaysInOrder`.

## Current state (as of 1.384)

**In progress after 1.384 (built by agents, integrated, not yet tested in the car):**
- **Road under the car bends** (`drive/RoadShape`, `drive/RoadAround`, `DriveCar3DView.drawRoad` on the ground
  homography): steering angle once taught (`DriveCar.steeringCurvature`), else phone gyro (`drive/CarMotion`),
  trail behind; lane layout `RoadLayout`.
- **Road map** (`roads/` package, `tools/roads/build_roads.py`, workflow `roads.yml` → prerelease `roads` with
  `roads-nl.bin`): offline NL OSM roads, map matching on the phone, `drive/MapRoad` turns it into the road shape,
  lanes and side roads. Setting "Real road around the car" (Drive Mode page, off until a map is downloaded).
  GPS only while that is on and Drive Mode shows; positions never logged or stored.
- **Ground effects** (`DriveCar3DView.drawScene`): low/high beam and fog pools, reverse pool + guide lines
  (bend with steering), lane-change chevrons / turn arrow from the indicators, wet road with wipers.
- **Teach steering wheel / handbrake** (Diagnostics → Teach the car → What to teach): `obd/SteeringDecode`,
  generic `Teach.Computer`, block discovery `21 00..FF` (read-only), live `ObdManager.steeringDeg()`.
- Open question to the owner: a "view from behind while driving" option (the curve and lane hint barely show
  from the front three-quarter pose).

- **Opening doors** on the 3D car: every door, the bonnet and the tailgate really swing open (Blender renders
  → overlay sprites, `tools/car3d/doors.py` + `sprites.py`, `CarDoors.kt`, `DriveCar3DView.drawOnCar`). On
  opening, the car turns to that part's show angle and plays 6 opening steps; elsewhere the open part fades in.
- **Door chime** (`DoorChime.kt`, generated, no sound file) when a door/bonnet/tailgate goes shut→open;
  setting "Chime when a door opens" (Drive Mode page, `Prefs.doorChime`). Triggered in `ObdManager.gotBody`.
- **Faster body reads**: parked, the gap between engine rounds is filled with back-to-back body reads
  (`ObdSession.readBurst`, ~450 ms each) and Drive Mode redraws on change (`ObdManager.onBodyChanged`).
- **Parking bay + road at every angle**: ground homography per frame in anchors.json (`tools/car3d/ground.py`,
  `DriveCar.Ground`); the bay slides back and fades over ~10 m as you drive out, the road taking over.

## Current state (as of 1.382)

Latest good CI run was **382 → version 1.382**, sent to the owner. Recent work:

- **Review fixes** (1.382, four Haiku review agents, each finding verified): OBD socket leak on stall,
  score no longer altered by the mid-drive draft (test pins it), greeting audio-focus leak on premium→phone
  voice fallback, rain radar in parallel, Drive Mode keeps its tab on rotation, pager mid-settle jump,
  3D frames kept across home redraws, no launcher re-scan every 5 s, guarded file pickers.
- **4 Dec teach run** decoded low/high beam, rear fog, wipers, a better lock bit; side lights moved to
  2173 byte 0 bit 0 (the 3 Dec 217A bit 7 wasn't seen again). 3D car: parking glow / low / high beam.

- **Audit** (1.377): car-screen host allowlist, Greeter leak fix, handlers cleared on close,
  turntable area reuse, Drive Mode "full screen" log fix.
- **QoL + smoothness** (1.378, from three Haiku brainstorm agents): finger-following pager with
  velocity fling + haptic, background 3D-frame decode, cached car gradients, instant song refresh on
  the Music tab, OBD keeps retrying once a minute instead of giving up after ~2 min, no redraw under a
  finger, OBD/Stats redraw only on change, MicroG app-scan once per visit, log read/share off the main
  thread, text dialogs open keyboard-ready with Done = OK + number keyboards, switch haptics, confirm
  before resetting the radio list, bigger landscape touch targets.

### Open proposals (waiting on the owner's decision)

1. **Night dimming** of Drive Mode when the car's lights are on / after dark (sideLights is decoded).
2. ~~3D car spinning at red lights~~ — settled 4 Dec (no auto-spin in Drive Mode).
3. **Faster music start** — wake the music app *during* the greeting, not after.
4. **Previous track on the Android Auto screen** — it's under "More"; promoting it displaces something (e.g. Call).
5. Remember the **last Drive Mode tab** instead of always opening on Car.
6. "Removed X — **Undo**" row for removing radio stations / call favourites.
7. **Car decoding next steps**: odometer (confirm against the dash), outside temp, steering angle,
   extra Teach steps (main beam, handbrake, wipers) — each needs ~10 min parked, ignition on.

### Style/preferences of the owner

- Updates through the in-app auto-updater; wants a watch ping (PushNotification) when a version is out.
- Wants it to "feel high quality" / "really get that Tesla experience" — smoothness and polish matter.
- Agents: only spawn when asked. When asked, has preferred **Haiku** for brainstorming.
