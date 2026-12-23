# The look: "Outside" (picked by the owner, 22 Dec 2026)

The screen is a window: the real sky over the real road, by the real light. Words stand straight on it. No cards on the
road, no frames, no decoration that says nothing.

## Light
`core/.../drive/Daylight.kt` works out the sun's height for the Netherlands and gives every colour outside (`Tint`): sky,
haze, grass, water, road, houses, trees. `Outside.light()` is the light now; the demo runs a day in a few minutes
(`Daylight.demo`); the two black themes always have the night. Never write a colour of the world anywhere else.
Only drawn by Rust: shadows while the sun is up, about one window in three lit after dark, stars, lamplight that brings out the
colours of what it falls on, and rain (wipers on): darker roads that mirror the sky and the rear lamps.
Where there is no road (Go, Radio, questions, sheets) `SkyDrawable` paints the same sky, darkened for white words.

## Words
- Font Hanken Grotesk (`res/font`, licence in `assets/licences`), through `Ui.LIGHT` / `Ui.MEDIUM`. Never bold.
- White (`Style.TEXT`) and white at 78% (`Style.SOFT`).
- In the menus an explanation is white at 69% (`Style.QUIET`).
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

## The phone's pages
Look 1, "Glass" (picked by the owner from a preview, 23 Dec 2026).
- `ui/PageStage` holds the page you are on (and the one you leave), `ui/PageView` is one page: the sky, which stays put (Trips the
  whole sky, the others only the deep of it, `haze = false`; Home brings its own scene), the column that scrolls over it, and the
  head: icon 34, name 31, one line of state. The head shrinks into a bar of 64 while you scroll; the name always fits on one line.
- Rows stand in cards of glass (`Style.glass`, corners 22, `PageKit.addRow`), 64 high or more: icon 26, name 16, value or switch at
  the end, hairlines from the words on. Icons for every row of a card or for none.
- `PageKit` is the only way to make them: `switch`, `setting` (a value you change), `statRow` (a value), `stepper`, `button` (a row; `accent` = the
  page's one big light button; `danger` = soft red), `navRow` (another page), `choices` + `tile`, `warnCard`, `text`.
- An explanation belongs to its switch (`help`) and is folded under it, as is what can wait (`more`: a map's date); a small arrow says
  so. What depends on a switch and has to be seen is a row of its own after it. No setting is ever only behind an explanation.
- Every question and list is a `ui/Sheet`, never Android's own dialog; in Drive Mode `GoTab.showSheet` (big rows, same paper).
- Diagnostics and the log are screens of their own on the same kit (`KitActivity`).
- **Home**: the parked car on the road in the same scene (`DriveCar3DView.atHome`), three quarters from the front, up to the
  screen's edges (`PageKit.addBleed`); its foot runs into the page (`Style.BG`). Name 44 and one line on the sky, then range and
  fuel as one line, four glass pills (icon only), rows of 62 and up with a white icon, a title of 17 and a line of 14. Tapping
  the car fades the world and carries the car into Drive Mode. No 3D car: the same page on the sky alone; your own photo
  fades away at its edges.
- **Trips**: the last drive's score at 104 with two words for it (`TripStats.style`), its speed as one white line across the
  screen (`SpeedLineView`; speeds only, never where, kept for the newest drive alone), this month in three numbers, then the week,
  the months and the totals.
- Cards are for the menus only.

## Movement
`Motion` only, on the frames' own clock (it also moves with the phone's animations off; the app's own switch lands everything at once).
In the menus everything goes on from where it is, also halfway:
- another page opens out of the row you tapped: its icon and name fly to the head (460 ms), the blocks rise 55 ms after each other,
  line icons draw themselves. Back: the same way into the row, if that can be seen; else it fades;
- a page is still built again from the settings after every change (`render()`); `ui/Morph` knows the rows by their key (`Morph.key`, the
  name by default), so a switch, number, frame or fold goes on from the old one, new rows unfold and gone ones fold away. A part that
  has to go on implements `Keeps`;
- numbers roll, the frame round a choice glides, another theme melts over the page (`recolour`);
- a sheet slides up while the page steps back, follows your finger down, and closes before it does what you picked.
Curves: `Motion.OUT` for what comes to rest, `Motion.SPRING` for what you let go of. `MenusMoveTest` holds all this by a stepped clock.

In Drive Mode, what drives (road, camera, fades) hangs on `flowing()`; decoration on `moving()`. The car flies in from the
home screen and back (`Car3DView.flyTo` / `flown`) while the world comes up around it (`worldShown`).

## Look before you push
`LookPreview` draws the real Drive Mode on this machine:
`./gradlew testDebugUnitTest --tests '*LookPreview.driveMode' -Ppreview=...`, and `.pages` for the phone's pages (see the file).
`.pages` also taps and scrolls (`MUSIC/tap:Playing_from/f4` = four frames after it), `.checks` is Diagnostics and the log.
Check day, dusk and night, both ways up, large text (`big...`), Dutch (`nl...`) and a black theme (`black...`).
`[no release]` in the body of a commit message (not its first line, that is the changelog): CI builds, tests and makes the emulator's pictures, but nothing goes to the phone.
