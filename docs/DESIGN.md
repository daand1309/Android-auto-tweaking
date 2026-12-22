# The look: "Outside" (picked by the owner, 22 Dec 2026)

The screen is a window: the real sky over the real road, by the real light. Words stand straight on it. No cards on the
road, no frames, no decoration that says nothing.

## Light
`core/.../drive/Daylight.kt` works out the sun's height for the Netherlands and gives every colour outside (`Tint`): sky,
haze, grass, water, road, houses, trees. `Outside.light()` is the light now; the demo runs a day in a few minutes
(`Daylight.demo`); the two black themes always have the night. Never write a colour of the world anywhere else.
Where there is no road (Go, Radio, questions, sheets) `SkyDrawable` paints the same sky, darkened for white words.

## Words
- Font Hanken Grotesk (`res/font`, licence in `assets/licences`), through `Ui.LIGHT` / `Ui.MEDIUM`. Never bold.
- White (`Style.TEXT`) and white at 78% (`Style.SOFT`). Grey only in the settings pages, on their dark ground.
- They always stand on something dark enough: the deep of the sky at the top, the ink at the bottom (`SkyLayer.drawInk`),
  a pill of `0xB80F1B30` in between, or a soft black shadow (street name, callouts).
- Colour means something: red is stop, amber is look at this, blue is the chosen theme's accent. All is well = white.
- Number large, unit small beside it, label above. Digits of equal width (`Style.TABULAR`).

## Sizes (dp)
| What | Upright | On its side |
|---|---|---|
| Speed | 132, light | 104, light |
| Speed limit | 54 round, 50 from the top, 24 from the right | the same, 20 from the top |
| Advice pill | 60 high, 20 from the left | the same |
| Values | 24, unit 15, label 14 | the same, one per line |
| Tab names | 66 high, icon 25 over 13 | 56 high, icon 22 beside 15 |
| Buttons on glass (`Style.GLASS`) | 56 high or more, corners 28 | the same |
| Play | 92, white | 84 |

Screen edges 24. Nothing that can be tapped is under 56.

## Layers of Drive Mode, back to front
1. `SkyDrawable`, only seen where the road isn't.
2. The scene (`DriveCar3DView`, or Rust's with it on top): sky, land, houses and trees, road, car, ink, signs and chips.
   Behind Car and Music; it glides up a little for Music and takes the song's own colour (`behindMusic`, `musicInk`).
3. The pages, clear; then the tab names and the small numbers (`CarTab.strip`).
4. The demo's line, questions.

The car's own fingers: `CarTab.window`, the part of the page it is seen through. Everywhere else a swipe changes tabs.

## Movement
`Motion` only. What drives (road, camera, fades) hangs on `flowing()`; decoration on `moving()`. The car flies in from the
home screen and back (`Car3DView.flyTo` / `flown`) while the world comes up around it (`worldShown`).

## Look before you push
`LookPreview` draws the real Drive Mode on this machine:
`./gradlew testDebugUnitTest --tests '*LookPreview*' -Ppreview=...` (see the file). Check day, dusk and night, both ways up.
`[no release]` in the body of a commit message (not its first line, that is the changelog): CI builds, tests and makes the emulator's pictures, but nothing goes to the phone.
