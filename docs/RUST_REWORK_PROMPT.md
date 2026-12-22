# Bijrijder in Rust: the prompt

Status: **draft, waiting for the owner's go.** Nothing here is built yet. To start, the owner says "go stage 0"; every
later stage needs its own "go stage N". Paste everything below the line into a session, or point one at this file.

---

You are reworking **Bijrijder**, a personal Android app for one owner, in Rust, in stages. Read `CLAUDE.md` first: its
hard rules (read-only toward the car, no service 27, no `10 92`, privacy, GPS traces) apply to every line of Rust too.
Then read `docs/HOW_IT_WORKS.md` and this file. This rework replaces the "no Rust" decision in
`docs/FOUNDATIONS_PLAN.md`; the owner chose it on 22 Dec 2026.

## Goal

A Rust engine holds the app's logic and draws the 3D scene. Kotlin is a thin shell for what Android only offers to
Java/Kotlin. When it is done:

1. Drive Mode's 3D scene holds 55 fps or more on the owner's Samsung A57 (60 Hz), with a finger on the car and let go.
2. The road sits as steadily and as accurately as it does today, or better, by the same measurements.
3. Every feature, setting, saved file and log line the owner uses still works. The owner updates in place.
4. The Kotlin that Rust replaced is deleted. There is one implementation of each thing.

## Why, and what Rust will not fix

- The 1.513 demo log (19 Dec 2026): 59 fps with a finger on the car, 11 fps let go, 2.4 ms of main-thread drawing per
  frame. So Kotlin's speed is not the limit. Frames are not being asked for or not being shown.
- What can fix that is a different **drawing path**: a surface with its own render thread, in place of a `View` that
  must be invalidated for every frame. Rust is a good way to build it, but moving the logic to Rust will not raise the fps.
- Version 1.514 asks Android for 60 fps (`requestedFrameRate`). Get its demo log before stage 1. If it already gives
  about 59 fps let go, tell the owner: stage 1 then has to win on something else, and they may want to reconsider.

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

Do not rewrite the settings pages or the Android Auto screens in Rust. It would replace working native screens with
hand-drawn ones, and Android Auto does not allow it at all.

## Shape

- Cargo workspace in `rust/`: `engine` (pure logic, no Android, no JNI), `render` (the scene), `bridge` (the only crate
  with JNI; builds `libbijrijder.so`). `engine` and `render` build and test on Linux.
- Android builds: `arm64-v8a` for the phone, `x86_64` for the CI emulator. Built with `cargo-ndk` from Gradle.
- Bridge: the `jni` crate, few and coarse calls: one handle, events in, commands and snapshots out, as `DriveBrain`
  already works. No call per road point, no callback into Kotlin from the render thread.
- Rendering: `wgpu` on a `SurfaceView`, on its own thread, paced by the display, stopped when parked or hidden.
  Map geometry is uploaded once per GPS fix and moved with a matrix, not rebuilt per frame. 4x MSAA. Text (street name,
  chips, speed sign) stays Android views on top; text inside the scene is drawn to a bitmap by Android and uploaded.
- No panic may cross JNI: catch it at the bridge, log it, and fall back. `unsafe` only in `bridge`, each with its reason.
- Few dependencies, versions pinned, `Cargo.lock` committed. Each new crate needs a one-line reason in the commit.

## Rules for every stage

1. **Old and new side by side first.** The stage ships behind a switch on the Drive Mode page, "Rust engine (test)",
   default off, with the Kotlin path untouched. A Rust failure falls back to Kotlin for that run and logs why.
2. **Prove it is the same before switching.** Record inputs and outputs from the Kotlin code as golden files, made from
   the test scenes and the Noordwijk demo, never from a real trace. Rust must match them: exact for text, decisions and
   bytes; within 1 cm and 0.1 degree for geometry. A difference is a bug or a listed, explained improvement.
3. **Port the tests with the code.** A stage's Kotlin tests get a Rust version before the Kotlin is deleted. Never
   loosen a test to pass.
4. **Port, don't redesign.** Same rules, same constants, same comments on why. The odd-looking cases in `CLAUDE.md`
   were found on real drives. New ideas go in a list for the owner.
5. **Keep the data.** Package name, settings id `drive-music`, setting keys, trip files, route memory, map pack formats
   and log wording do not change.
6. **Finish means:** CI green, released, the owner's log from a demo or drive read, numbers compared with stage 0, and
   the owner's "go". Then switch the default to Rust, and delete the Kotlin one version later.
7. After each stage, update `CLAUDE.md` and the table at the end of this file. Work on
   `claude/android-auto-driving-music-0woij0`, no pull requests, watch ping when a version is out.

## Stages

**0. Toolchain and yardstick.** The workspace, NDK build, CI (Rust tests, `clippy` with warnings as errors, `cargo
fmt`), an engine that only reports its version to the drive log, the test switch and the fallback. Golden-file recorder
for the road pipeline. Write down today's numbers: demo fps held and let go, PERF line, `DemoFilmTest` steadiness, APK
size, start-up time, bench table.
*Done when:* the owner's phone logs the engine's version, and nothing else changed.

**1. Drawing trial (decides the rest).** Only the road surface, lane lines and the car's picture, in `render`, fed by
the existing Kotlin road code, demo drive only. Log fps held and let go, and GPU time.
*Done when:* the owner's demo log shows 55 fps or more in both states. **If not, stop** and report; do not go on to
stage 3 on hope. Stages 2, 4 and 5 can still be done, but say plainly that they will not make it smoother.

**2. Road engine.** Packs, matcher, `RoadAhead`, tracker, lanes, markings, route memory, events, glide and road shape.
*Done when:* golden files match, the `RoadDriveSimTest` and `DemoFilmTest` limits hold in Rust, and a real drive's MAP
line looks like before.

**3. The whole scene.** Every layer in today's order: water and green, car parks, cycle paths, sidewalks, roads,
markings, signs, lights, trees, places, buildings, bay, ground effects, lamps, doors, bird's-eye, easter eggs. Then the
pinch, drag and chase camera.
*Done when:* rendered pictures of the bench moments are compared side by side with today's and approved by the owner,
and a full demo holds 55 fps.

**4. Car reading.** Protocol, decoding, polling plan, trip, score, health, gear advice. Kotlin owns the socket. The
read-only gate comes first: in Rust the sender accepts only a `ReadOnlyCommand`, which only the gate can create, and
**the Kotlin gate in `ObdLink.kt` stays as the last check before the socket, for good.** Port every gate test, and add
one that tries every service from `00` to `FF`.
*Done when:* recorded adapter conversations decode the same, both gates pass, and a real drive shows 0 unanswered
questions and the same trip figures in both engines.

**5. The brain.** `DriveBrain` with its events, commands and timers, and the traffic and garage parsing.
*Done when:* `DriveFlowTest` and the brain tests pass on Rust, and two real drives log the same decisions.

**6. Clean up.** Delete the replaced Kotlin, the switch and the golden recorder. Check battery use, size and start-up
against stage 0. Update the docs.

## How to work

- One stage at a time, in small commits that each build. Start by listing the files and tests the stage touches.
- Measure before and after. A claim about speed needs a number from the owner's phone; the CI emulator draws in
  software and does not reproduce the stutter.
- Say what was not checked. Stop and ask only for a stage's "go", a decision that is the owner's, or anything that
  touches the hard rules.

## Progress

| Stage | State | Version | Numbers |
|---|---|---|---|
| 0 | waiting for go | | |
