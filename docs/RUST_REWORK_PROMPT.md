# Bijrijder rework: Rust engine, checked logic, new look. The prompt

Status: **being built.** The owner gave the go for every stage on 22 Dec 2026 ("When done build it all"), and a full audit
after the last one. Work stops only where it needs the owner: a log from their phone, their pick of the look, an answer
to a question. Progress is at the end.

---

You are reworking **Bijrijder**, a personal Android app for one owner, in three strands: a Rust
engine, a check that all logic does what it should, and a complete facelift. It goes in stages. Read `CLAUDE.md` first: its
hard rules (read-only toward the car, no service 27, no `10 92`, privacy, GPS traces) apply to every line of Rust too.
Then read `docs/HOW_IT_WORKS.md` and this file. This rework replaces the "no Rust" decision in
`docs/FOUNDATIONS_PLAN.md`; the owner chose it on 22 Dec 2026.

## Goal

A Rust engine holds the app's logic and draws the 3D scene. Kotlin is a thin shell for what Android only offers to
Java/Kotlin. The app looks new from launch to parking. When it is done:

1. Drive Mode's 3D scene holds 55 fps or more on the owner's Samsung A57 (60 Hz), with a finger on the car and let go.
2. The road sits as steadily and as accurately as it does today, or better, by the same measurements.
3. Every feature, setting, saved file and log line the owner uses still works. The owner updates in place.
4. Every feature has a written "this is what it should do", a test for it, and the owner's yes where it was a choice.
5. Every screen is redesigned in one style the owner picked from pictures, with eye candy that never costs smoothness
   or attention on the road.
6. The Kotlin that Rust replaced is deleted. There is one implementation of each thing.

## Why, and what Rust will not fix

- The 1.513 demo log (19 Dec 2026): 59 fps with a finger on the car, 11 fps let go, 2.4 ms of main-thread drawing per
  frame. So Kotlin's speed is not the limit. Frames are not being asked for or not being shown.
- What can fix that is a different **drawing path**: a surface with its own render thread, in place of a `View` that
  must be invalidated for every frame. Rust is a good way to build it, but moving the logic to Rust will not raise the fps.
- Version 1.514 asks Android for 60 fps (`requestedFrameRate`). Get its demo log before stage 2. If it already gives
  about 59 fps let go, stage 2 must show it can carry the eye candy; that, not the stutter, is then its reason.

## What goes where

About 34,700 lines of Kotlin today (`app` 31,300, `core` 3,300), plus 12,700 lines of unit tests. Roughly 16,000 lines
are in the packages that move.

| Rust | Stays in Kotlin, and why |
|---|---|
| Map packs, matching, road ahead, lanes, route memory, events (`roads/`) | `DriveMonitorService`: a NotificationListenerService must be a Java class |
| Road shape, glide, motion filter, demo drive (`drive/`) | Android Auto screens (`car/`): the Car App Library is Java only |
| The 3D scene (`drive/scene/`, `DriveCar3DView`) | Activities, the settings pages (`ui/pages`), Drive Mode's tabs, buttons and text |
| ELM327 protocol, decoding, polling plan, trip, score, health, gear advice (`obd/`) | Bluetooth, GPS and sensor access: they pass raw bytes and readings to Rust |
| `DriveBrain`: events in, commands out | Speech, audio focus, media control, notifications, permissions, the updater |
| Parsing for traffic jams and garages (`traffic/`) | Downloading (keeps Android's certificates and proxy handling) |

The settings pages and Android Auto screens get the new look but stay Kotlin. In Rust they would have to be hand-drawn,
without Android's text scaling, screen reader and keyboard, and Android Auto does not allow it at all.

## Logic check: what is known to be wrong

Found on 22 Dec 2026 in the owner's drive logs of 18 and 19 Dec and the CI screenshots. The last column says how sure each
one is. This is the start of the list, not the whole of it. **All "confirmed" and most "seen" rows were fixed in 1.517;
where each stands now is in `INTENDED.md`.**

| What happened | Cause | State |
|---|---|---|
| 19:56, engine running at a standstill: "The battery check is ready, sir. Do start the engine whenever you like." | One reading without revs counts as "engine not running" (`CarSnapshot.engineRunning`, null rpm = 0), in the first 5 minutes with under 13.2 V (`ObdPoller`, `waitingToStart`) | confirmed in code |
| 09:17, just after Google Assistant: play pressed three times in 14 seconds, once over the navigation voice | The quick replay after a short stop (`Tm.BounceReplay`) skips the "is someone talking" check that the normal resume does (`resumeBlocker`) | confirmed in code |
| "Last reading this drive 13.62 V (engine off)": that is a charging voltage | Missing revs again, or a voltage kept from just before the engine stopped. Also check the reverse: "12.30 V (charging)" | seen; cause open |
| "Outside 29 °C" while the forecast said 7 to 10 °C | The app shows the car's own sensor (PID 46) as it is; it probably sits in warm air. It also decides the **icy road warning**, the thermostat check and the stop-start reasons, so a warm reading can hide ice | seen; sensor to be confirmed |
| "Lift off, bend in 200 m" while accelerating from 89 to 106 km/h | The advice does not seem to know a slip road onto a motorway | seen; cause open |
| "Lift off (60 zone in 200 m)" for 61 s at 82 km/h | Perhaps several advices in a row: a new reason is not logged | log cannot tell |
| Drive Mode opens again for a second after Android Auto disconnects | Unknown | seen |
| "Greeting cancelled" logged twice at the end of every drive, with no greeting going | Logged without checking that one was going | seen |
| Letters cut off at the bottom of lines ("tap it", "Bijrijder") on the Car screen page; "Throttle ·" cut short; a fuel emoji on the 3D car against the app's own rule | Seen on the emulator's small screen; check on the A57 | seen |

Also ask the owner, because only they know what they want: when they pause the music themselves with the steering wheel or
the phone, should the app really start it again after 8 seconds? Today it does.

## New look: what it has to be

**Where it stands.** Tidy but flat: near-black pages of grey cards. The 3D scene, the best thing in the app, sits in a
small box with hard cut edges, a tiny car, and labels lying over the road.

**Direction.** Still a car maker's own app, calm and precise; no neon dashboard, no glow on everything. The car and its
world are the hero and get the space. One strong idea per screen. Existing rules stay: thin-line icons, no emoji, medium
weight, colour only for meaning, touch targets of 56 dp or more, English and Dutch, large text, the owner's themes.

**Eye candy, where the eye may linger:**
- *Scene, always:* edge to edge behind the numbers, no box. Sky, light and haze for the real time of day. Lit windows
  and street lamps at night. Headlight beams that light the road, signs and houses. Real shadows.
- *Scene, weather:* wet, reflecting road with spray when it rains or the wipers run; mist; frost and snow.
- *The car:* a real 3D model in place of 72 pictures, so it turns without steps, with reflecting paint, working lamps
  and doors, and wheels that turn and steer.
- *Moments:* start-up, setting off, arriving, parking, the drive's summary drawn as a glowing line of its speed.
- *Music:* the cover art tints the Music tab; the background moves softly with it.
- *The app:* the home screen opens on the car in its live state. Cards, charts and the score ring draw themselves in.
  Pages grow out of what was tapped. Small touch feedback everywhere.

**Limits, which win over any effect:**
- Calm while driving. Above walking pace nothing flashes, pulses or slides for show. Speed, limit and warnings read in one
  glance, by day and night, and nothing lies over them. Shows are for standing still.
- 55 fps on the A57 is the floor. Effects have three levels and step down by themselves when frames run late or the phone
  gets hot, in a fixed order, least noticed first. Report battery and temperature over a 30-minute demo.
- The app's own animation switch is obeyed by everything, the phone's "remove animations" by decoration only: the road and the
  camera tell where the car is and keep moving (Android reported animations off on the owner's phone, see stage 2). Contrast stays readable in sunlight.
- The 3D model comes from 3D Warehouse and is not stored in this repository. Check its licence for use inside the app
  before it ships in any form. If it does not allow that, keep the pictures and light them better.

## Shape

- Cargo workspace in `rust/`: `engine` (pure logic, no Android, no JNI), `render` (the scene), `bridge` (the only crate
  with JNI; builds `libbijrijder.so`). `engine` and `render` build and test on Linux.
- Android builds: `arm64-v8a` for the phone, `x86_64` for the CI emulator. Built with `cargo-ndk` from Gradle.
- Bridge: the `jni` crate, few and coarse calls: one handle, events in, commands and snapshots out, as `DriveBrain`
  already works. No call per road point, no callback into Kotlin from the render thread.
- Rendering: OpenGL ES 3 through `glow` on Android's `GLSurfaceView`, which brings its own thread, paced by the display.
  (Chosen over `wgpu` in stage 2: Android then looks after the thread and the surface, and the library stays small.)
  The main thread only posts where the car is; Rust moves the road on between two posts (`render/src/motion.rs`), so a late
  main thread does not show. Map geometry is uploaded once per GPS fix and moved with a matrix, not rebuilt per frame.
  Edges are softened in the shader, not by MSAA. Text (street name,
  chips, speed sign) stays Android views on top; text inside the scene is drawn to a bitmap by Android and uploaded.
- No panic may cross JNI: catch it at the bridge, log it, and fall back. `unsafe` only in `bridge` (Java)
  and `render` (OpenGL), each with its reason.
- Few dependencies, versions pinned, `Cargo.lock` committed. Each new crate needs a one-line reason in the commit.

## Rules for every stage

1. **Old and new side by side first.** The stage ships behind a switch on the Drive Mode page, "Rust engine (test)",
   default off, with the Kotlin path untouched. A Rust failure falls back to Kotlin for that run and logs why.
2. **Prove it is the same before switching.** Record inputs and outputs from the Kotlin code as golden files, made from
   the test scenes and the Noordwijk demo, never from a real trace. Rust must match them: exact for text, decisions and
   bytes; within 1 cm and 0.1 degree for geometry. A difference is a bug or a listed, explained improvement.
3. **Port the tests with the code.** A stage's Kotlin tests get a Rust version before the Kotlin is deleted. Never
   loosen a test to pass.
4. **Fix first, then port.** Logic is corrected and pinned in stage 1. After that it is ported as it is: same rules, same
   constants, same comments on why. Never fix and port in one step: then a difference proves nothing. The odd-looking
   cases in `CLAUDE.md` were found on real drives. New ideas go in a list for the owner.
5. **Keep the data.** Package name, settings id `drive-music`, setting keys, trip files, route memory, map pack formats
   and log wording do not change (except a log line that was wrong).
6. **Finish means:** CI green, released, the owner's log from a demo or drive read, numbers compared with stage 0, and
   the owner's "go". Then switch the default to Rust, and delete the Kotlin one version later.
7. After each stage, update `CLAUDE.md` and the table at the end of this file. Work on
   `claude/android-auto-driving-music-0woij0`, no pull requests, watch ping when a version is out.

## Stages

**0. Yardstick and toolchain.** Write down today's numbers: demo fps held and let go, PERF line, `DemoFilmTest`
steadiness, bench table, APK size, start-up time, battery over a 30-minute demo. Set up the workspace, NDK build, CI
(Rust tests, `clippy` with warnings as errors, `cargo fmt`), the test switch and the fallback.
*Done when:* the owner's phone logs the engine's version, and nothing else changed.

**1. Logic check, in today's Kotlin.** Go through the app feature by feature: connecting, greeting, music and resume,
radio, calls, alerts, car reading, trips and score, fuel, gear advice, the map, parking, updates, backup, Android Auto.
For each, write in `docs/INTENDED.md` what it should do in one to three plain sentences, check it against the code, the
tests and the drive logs, and mark it right, wrong or a question. Look hardest at missing and late readings, two things
happening at once, a reconnect mid-drive, and restarts. Every fault gets a failing test first, then the fix. Collect the
questions and ask the owner once.
*Done when:* every row in the table above is settled, every feature has its sentence and a test, the owner has answered
the questions, and two real drives show nothing unexpected. Only now record the golden files.

**2. Drawing trial (decides the scene).** Only the road surface, lane lines and the car, in `render`, edge to edge, fed
by the existing Kotlin road code, demo drive only. Log fps held and let go, and GPU time.
*Done when:* the owner's demo log shows 55 fps or more in both states, with at least 4 ms per frame to spare for the eye
candy. **If not, stop** and report. The other stages can still be done, but say plainly that they will not make it smoother.

**3. Pick the look.** No app code. Two or three clearly different directions as pictures at the A57's size, 1080 x 2340:
Home, Drive Mode's Car tab by day and by night, Music, Trips. Use real content, in English and Dutch. The owner picks, mixes or
rejects. Then write it down in `docs/DESIGN.md`: colours, type sizes, spacing, corners, motion times, and the effects by
level.
*Done when:* the owner has picked.

**4. Road engine to Rust.** Packs, matcher, `RoadAhead`, tracker, lanes, markings, route memory, events, glide, road shape.
*Done when:* golden files match, the `RoadDriveSimTest` and `DemoFilmTest` limits hold in Rust, and a real drive's MAP
line looks like before.

**5. The new scene.** First every layer that exists today, in the new look: water and green, car parks, cycle paths,
sidewalks, roads, markings, signs, lights, trees, places, buildings, bay, ground effects, lamps, doors, bird's-eye,
easter eggs, and the pinch, drag and chase camera. Then the eye candy, one effect per commit, each with its cost in ms.
*Done when:* nothing from today is missing, the owner approves the bench moments as pictures, and a full demo holds 55 fps.

**6. The new app.** Drive Mode's four tabs and prompts first, then Home, then the other pages, a few per version, then
the launch animation and what Android Auto allows. Change the shared kit (`Ui`, `Style`, `Motion`) and let the pages
follow; do not style pages one by one. Every page is checked in both languages, all themes, large text and landscape.
*Done when:* no page is left in the old look, no text is cut off, and the owner has driven with it.

**7. Car reading to Rust.** Protocol, decoding, polling plan, trip, score, health, gear advice. Kotlin owns the socket. The
read-only gate comes first: in Rust the sender accepts only a `ReadOnlyCommand`, which only the gate can create, and
**the Kotlin gate in `ObdLink.kt` stays as the last check before the socket, for good.** Port every gate test, and add
one that tries every service from `00` to `FF`. A missing value stays "missing" all the way; it never becomes 0.
*Done when:* recorded adapter conversations decode the same, both gates pass, and a real drive shows 0 unanswered
questions and the same trip figures in both engines.

**8. The brain to Rust.** `DriveBrain` with its events, commands and timers, and the traffic and garage parsing.
*Done when:* `DriveFlowTest` and the brain tests pass on Rust, and two real drives log the same decisions.

**9. Clean up.** Delete the replaced Kotlin, the switch and the golden recorder. Check battery use, size and start-up
against stage 0. Update the docs.

## How to work

- One stage at a time, in small commits that each build. Start by listing the files and tests the stage touches.
- Measure before and after. A claim about speed needs a number from the owner's phone; the CI emulator draws in
  software and does not reproduce the stutter.
- Say what was not checked. Stop and ask only for a stage's "go", a decision that is the owner's (above all: taste),
  or anything that touches the hard rules.

## Progress

| Stage | State | Version | Numbers |
|---|---|---|---|
| 0 | done: "ENGINE: Rust 0.1.0 loaded" in the phone's log of 22 Dec 2026 | 1.519 | Engine 415 KB; demo 59 fps held, 11 fps let go (1.513) |
| 1 | done: faults fixed, three real drives on 23 Dec 2026 without a surprise in how it decides; the owner's question is answered: a pause of your own stays (`INTENDED.md`) | 1.517 | |
| 2 | **passed on the phone** (22 and 23 Dec 2026, 1.524 and 1.540): 60 fps held and let go, worst gap 21 ms; a frame costs 1.1 ms on its own thread and 6.8 ms of GPU | 1.524, 1.540 | the old scene, repaired in 1.523: also 60, worst gap 32 ms |
| 3 | done: the owner picked look 1, "Outside" (22 Dec 2026), written down in `DESIGN.md` | - | |
| 6 | built ahead of 4 and 5 (the owner had picked): Drive Mode, Home and Trips in the new look, the other pages under its sky; not driven with yet | 1.529 | |
| 5 | every layer of the old scene is drawn, plus shadows, lit windows, stars, lamplight on the road and a wet road. **The normal scene since 23 Dec 2026**, on real drives too; the old one stays as the way back. On two real drives (23 Dec 2026, 1.547 and 1.553): 60 fps let go over 17 minutes, one gap over 50 ms, 3.7 ms of GPU a frame, battery 21.5 to 26.7 °C, heat 0 of 6 | after 1.540 | a new map picture is ready in 4 ms, worst 11 |
| 4 | the road engine is in Rust (`rust/engine`) and gives the same picture as Kotlin's on 20,100 random fixes in ten Dutch cities, both demo drives and the test maps. Three real drives (1,679 fixes): 0 differ. **Rust's picture is the one drawn since 23 Dec 2026** (after 1.553); Kotlin's engine runs beside it as the spare and takes over at the first failure ("ENGINE: roads by Rust, N fixes, 0 differ from Kotlin's"). Kotlin's goes after a few real drives with that line. Road shape, glide and the demo stay in Kotlin (they work per frame on Android's clock and sensors) | after 1.529 | On this machine 0.2-0.6 ms a fix, Kotlin the same: no speed won here. On the phone Rust takes 4.1 to 4.4 ms, Kotlin 2.5 to 2.8 (once a second): it is not a speed-up |
| 7 | the car reading is in Rust (`rust/engine/src/car`): the read-only gate, the adapter's language, the values, the conversation with the car, the trip and its score, health, alerts, learned gears and gear advice. On 10,520 made-up connections (good, poor, bad and hostile adapters) and 400 whole drives the two never differ. In the app Rust gets the adapter's answers played back and is only compared: "ENGINE: car compared, N questions and M readings, 0 differ". Kotlin's `ReadOnly` stays the last gate. Gate passed: three real drives (8,504 questions, 985 readings), 0 differ. **Stay in Kotlin**: the poll loop and its small timing rules (it owns the socket), the texts, and the parked tools (Explorer, Teach, diagnostics) | after 1.535 | |
| 8 | the drive's brain is in Rust (`rust/engine/src/brain`): connecting, the hold, starting, pausing, resuming, the watchdog, alerts and updates. All brain tests and 3,000 random drives (1.1 million events, every kind of event, command and timer) run through both: 0 differ. In the app Kotlin's brain is the one used and Rust hears the same answers: "ENGINE: brain compared, N events, 0 differ" at the drive's end. Found on the way and fixed in both: a car warning around a short Android Auto drop was lost, a pause within 5 s of the return was undone, and with auto-resume off the first stop after a start was not. Gate passed: three real drives (430 events, a dropped and returned Android Auto among them), 0 differ | after 1.537 | |
| 4b | live traffic and garages are in Rust (`rust/engine/src/traffic`), compared like the rest: "ENGINE: traffic compared, N lists and M looks, 0 differ". Gate: a real drive with 0 differ **and a jam ahead** ("jams ahead" was 0x on all three drives, so only "nothing" was compared with "nothing") | after 1.537 | |
| 9 | going on, one part a version, so a surprise on the road can only come from one thing. Roads: done (row 4). Next the car reading: Rust's `Line` over the real `ObdLink` (`ReadOnly` stays the gate), `log` and `heard` have to reach the drive log and `lastAnswerAt`, a stop while asking is a stop and no failure of Rust, a failure means a new connection with Kotlin's. Then the brain: its state goes back into Kotlin's `DriveBrain` after every event (the service reads and writes it), Kotlin's answers the event when Rust fails. Traffic after a log with a jam in it. Then the replaced Kotlin goes | | |
