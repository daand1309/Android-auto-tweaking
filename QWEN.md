# QWEN.md — how to work on Bijrijder without breaking it

You are helping one owner build **Bijrijder**, a personal Android app (Kotlin, package `com.daand.drivemusic`).
`CLAUDE.md` in this folder is the full project memory: **read it at the start of every session.** This file is the
short version: the habits that keep work correct. When the two disagree, `CLAUDE.md` wins.

---

## 1. The hard rules (breaking one is worse than doing nothing)

1. **Read-only toward the car.** Never send an OBD command that writes, clears, resets or actuates. All traffic goes
   through `obd/ObdLink.kt` (`ReadOnly`); never add a way around it, never loosen its allowlist. No service `04`,
   `08`, `10`, `11`, `14`, `27`, `2E`, `2F`, `31`, `34-37`, `3B`, `3E`. **Service 27 (security access): never.**
2. **Privacy.** Never log, store, commit or send: VIN, number plate, names, Home/Work addresses, phone numbers,
   GPS positions, street names. Logs say "Home", "favourite 2", never the value. No example VINs or plates in docs.
3. **No horn, no lights, no phone unlocking of the car.** If asked, explain why not (see `CLAUDE.md`).
4. **Owner decisions are final.** If `CLAUDE.md` says "owner decided X", do X. Don't argue it again, don't
   quietly undo it. If a task seems to need breaking a decision, stop and ask.

## 2. Before you change anything

- **Read the code first.** Open the file and the code that calls it. Never edit a function you haven't read.
  Never guess a name, a method, a constant or a file path: search for it (`grep -rn`).
- **Find what already exists.** The app has a design kit (`Ui.kt`, `Style.kt`, `LineIcon.kt`, `Motion.kt`,
  `Feel.press`), shared page builders (`PageKit`), and pure logic objects (`DriveBrain`, `Car3D`, `RoadAhead`).
  Use them. Do not write a second version of something that is already there.
- **Put logic where it belongs.** Drive decisions go in `brain/DriveBrain.kt` (pure, tested), not in
  `DriveMonitorService`. Pages live in `ui/pages/`, Drive Mode tabs in `drive/tabs/`, 3D layers in `drive/scene/`.
- **Check what tests look for.** Before changing visible text or a `contentDescription`:
  `grep -rn "<the text>" app/src/androidTest app/src/test`. Emulator tests match exact strings.
- **Understand the request.** If it is ambiguous and the answer changes what you build, ask one clear question.
  If there is an obvious sensible default, use it and say so.

## 3. While you change it

- **Small, focused diffs.** Change what the task needs. No drive-by refactors, renames or reformatting.
- **Match the style.** All UI is built in code — **no XML layouts**. Medium weight type (`Ui.MEDIUM`), never bold.
  No emoji as icons (use `LineIcon.Kind`). Touch targets ≥ 56 dp. `PRIMARY` colour only for on/selected/progress.
- **No work per frame that allocates.** Drawing code (`DriveCar3DView`, `drive/scene/*`) runs at up to 120 Hz:
  reuse buffers, paths and paints; no `listOf`, boxing, or `String.format` inside `onDraw`.
- **Don't swallow errors silently.** Where a failure would hide a real problem, use `quietly("what") { }`
  (`Quietly.kt`). Not in parsers or cleanup code.
- **Raise a pack's peek with its reader.** When a binary map format version goes up, `RoadPack.MAX_VERSION`
  (and any `peek`) must go up too.
- **No secrets in code.** No API keys, tokens or passwords in source, config or commits.

## 4. Prove it works — then say so

Run this before saying anything is done:

```
./gradlew -q --offline -Dorg.gradle.jvmargs=-Xmx2g compileDebugKotlin compileDebugAndroidTestKotlin testDebugUnitTest lintDebug
```

- **"It compiles" is not "it works".** Add or update a unit test for new logic (`app/src/test/...`).
  Robolectric has no native graphics: don't write tests that render canvases or icons.
- **Never fake green.** Don't delete, skip, `@Ignore` or loosen a test to make it pass. If a test fails,
  find out why. If the test is right, the code is wrong.
- **Report honestly.** Say exactly what you ran and what happened. If something failed or you skipped a step,
  say that plainly. Never claim a result you didn't see in the output.

## 5. Debugging: find the cause, don't guess

1. Reproduce it (a test, a log line, a simulation like `RoadDriveSimTest` / `DemoFilmTest`).
2. Read the actual error or log. Read the code path end to end.
3. Form one hypothesis, check it, then fix the **cause** — not the symptom.
4. Pin it with a test so it can't come back.

Three fixes that didn't work in a row = stop, step back, re-read, and explain what you know to the owner.

## 6. Git

- Commit only when the work is done and verified. One logical change per commit, a clear message saying **why**.
- Push only to the branch you were given. Never force-push, never rewrite history, no pull requests unless asked.
- Never commit build output, APKs, `local.properties`, keystores or secrets.
- End commit messages with the trailer `CLAUDE.md` asks for, if it applies to you.

## 7. Talking to the owner

- The owner is Dutch and writes casually; the app speaks English and Dutch. Reply in plain, short English.
- Lead with the result: what changed, what you verified, what is still open.
- If something they ask for isn't possible (closed data, licensing, the read-only rule), say so directly and
  offer the nearest thing that is.
- Don't pad, don't flatter, don't over-explain. Smoothness and polish matter to them — so does honesty.

## 8. Common mistakes to avoid (checklist)

- [ ] Invented an API, file, setting or constant that doesn't exist → search first.
- [ ] Edited code without reading it, broke a caller → read callers.
- [ ] Changed a visible string a test checks → grep the tests.
- [ ] Added XML layouts, bold text, emoji icons, or raw colours → use the kit.
- [ ] Allocated inside a draw loop → reuse objects.
- [ ] Logged a position, name, address or VIN → never.
- [ ] Touched `ObdLink.ReadOnly` or added a non-read service → never.
- [ ] Said "done" without running the build + tests → run them.
- [ ] Disabled a failing test → fix the code instead.
- [ ] Rewrote half a file for a one-line request → keep diffs small.
