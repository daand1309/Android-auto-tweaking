# Menus: glass cards and movement, the plan

Spec: `docs/superpowers/specs/2026-12-23-menus-glass-design.md`. Built inline, one step per commit; `[no release]` in the body until the last.

**Constraints:** strings and contentDescriptions the tests look for stay; targets 56 dp (tests: 44); nothing cut off at 1.5x text; Dutch;
black themes; both ways up; "Setting changed: ..." lines stay; lint baseline; Android 10 and up.

1. **Stage.** `Motion` (own bezier, `Handle.finish`, `enter` that can go on halfway), `LineIcon.drawn`, `Style.glass`, `ui/Stack` (a column whose
   parts can be folded), `ui/PageView` (sky, scroll, head), `ui/PageStage` (open, back, melt, settle), `ui/Morph` (old page -> new page),
   `ui/Widgets` (`OnOff`, `Roll`, `Choices`, `Ring`, `Bars`), `PageKit` on top, `MainActivity` on the stage. Music page first; pictures.
   Tests: a redraw halfway goes on; back halfway an opening ends on the right page with one page left; all lands with animations off;
   searching "battery" lands on that heading.
2. **Sheet.** `ui/Sheet`: list, message with up to three buttons, several ticks, text or number, date. Replaces every AlertDialog and
   DatePickerDialog. Tests: three questions after each other all appear; the sheet goes with its screen.
3. **Pages.** The other fifteen; Home on glass; Themes without `recreate()`.
4. **Diagnostics and Logs** on `PageView` and the kit.
5. **Drive Mode**: the panel slides, Go and Radio rise when you come to them (not at each redraw).
6. `docs/DESIGN.md`, CLAUDE.md, full check, CI's pictures, release, ping.

**Most likely to bite:** a refresh every 5 s of live values while something moves; map downloads redrawing the page ten times; a long list
in a sheet; large text in the head; a sheet left open when the screen goes.
