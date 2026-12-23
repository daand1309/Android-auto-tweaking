# Bijrijder – how the app works

*Bijrijder* is Dutch for co-driver; until 8 Dec 2026 the app was called Drive Music (the installed app, its
package and the `DriveMusic.apk` file keep that name so updates still install over it).

A guide for a new user. Written for a Mitsubishi ASX (2011, 1.6 MIVEC) with a Senzo head unit,
Android Auto and patched YouTube Music, but most of it works in any car with Android Auto.

---

## 1. What it is

Bijrijder runs quietly in the background on your phone. When Android Auto connects in the car it:

- **starts your music** (YouTube Music) by itself;
- **keeps it playing**: if something pauses it (a glitch, an app, a lost connection) it puts it back on
  a few seconds later, but never during a call or while the Google Assistant is talking;
- **greets you** like a butler or a cheeky friend: time of day, weather, road conditions, which song is up;
- **keeps you posted during the drive**: weather turning, closed roads or major news, and asks first;
- with an **OBD adapter** (Vgate iCar Pro 2S) it also **reads the car**: temperature, battery, fuel,
  warning lights and fault codes explained in plain words, trips and costs, and early warnings
  before something breaks.

When you park, it pauses the music, writes down how the drive went and (optionally) where you parked.

---

## 2. Installing and first setup

**Installing.** Install the APK from the app's GitHub Releases page. After that the app updates
itself: it checks daily and asks before installing a new version.

**The Setup checklist.** The home screen's *Needs you* card shows "Setup: N step(s) left" until everything is done.
Tap it. Each item has a button that opens the right Android setting:

| Step | Why |
|---|---|
| **Notification access** (required) | This is how the app sees and controls your music, and it keeps the app running. The notifications themselves never reach it: the app tells Android to hand over none. |
| **Bijrijder: battery Unrestricted** | So Android doesn't put it to sleep. On Samsung also check *Settings → Battery → Background usage limits*: Bijrijder must not be under *Sleeping apps*. |
| **YouTube Music: battery Unrestricted** | Same for the music app. |
| **Android Auto: battery Unrestricted** | Same for Android Auto. |
| **MicroG: battery Unrestricted** | Only with patched YouTube Music: keeps you signed in. |
| **Keep permissions when unused** | Stops Android from switching the app off if you don't open it for a while. |
| **Notifications** | For the Drive Mode pop-up and update questions. |
| **Nearby devices** (optional) | Shows your car's Bluetooth name in the log. Required for the OBD adapter. |

You do **not** need a routine or automation to start the app: it starts by itself when Android Auto connects.

**Android Auto car screen.** Android Auto hides apps that don't come from the Play Store. To see
Bijrijder on the car screen: *Settings → Car screen* in the app explains the steps (developer
settings → *Unknown sources*, then *Customise launcher* → tick Bijrijder).

**Personalising** (all optional), from the home screen:

- *Welcome greeting*: just "Co-driver loaded" (as it comes), or a longer one with your name, the weather, the roads and
  the first song; birthday, Dutch or English.
  **Set your town (Location)** here – weather is on by default but needs a place; until then the
  app has none (the home screen's car card shows it, and the icy road warning uses it).
- *Voice & style*: **Sassy** (cheeky one-liners) or **Butler** (refined, British); pick a voice and hear it. The app
  speaks with a **natural voice** on the phone itself: George (English) or Daan (Dutch), fetched once over Wi-Fi (281 /
  119 MB). Until it is there, or when it can't speak in time, the phone's own voice does.
- *Music & driving*: which music app, how long to wait before starting/resuming, volume on connect.
- *Drive Mode*: open it automatically when the car connects.

---

## 3. Getting in the car

What happens, in order:

1. **Android Auto connects.** The app notices within a second or two.
2. **The greeting** (on by default) is spoken first, about 2 s after connecting. While it speaks, the
   car screen shows it as a pop-up, which disappears when it's finished. It is one line, "Co-driver loaded"; the longer
   greeting (*Just say "Co-driver loaded"* off) takes about 15–20 s.
3. **Music starts** as soon as the greeting is done. After the longer greeting the first song is announced ("Now playing: …").
   After a cold start *The oil is ready* follows once the engine has idled long enough, unless you have driven off by then.
4. **Drive Mode** opens on the phone if you switched that on.
5. **During the drive:**
   - if the music stops by itself, it is put back on after the resume delay (default 8 s) – shown in the log as an auto-resume;
   - a pause you make yourself (in the car, on the steering wheel, in Drive Mode or in the music app) stays until you press play;
   - phone calls: music pauses for the call and comes back after it;
   - from about 8 minutes in, every 10 minutes: weather/road changes and important news (see 5).
6. **Stalling.** Restarting the engine can make the radio reboot and Android Auto drop out. The app
   waits for it to come back (up to 90 s, longer with the OBD adapter, which can tell whether the
   ignition is really on) and carries on with the same drive.
7. **Leaving the car.** Music pauses, the drive is written down ("Last drive" on the home screen),
   and – if switched on – the parking spot is saved.

---

## 4. The screens

**Home**, top to bottom:

- **The car**, on the sky as it is outside now: its name and status ("Parked · 6° light rain", green "Driving · 25 km so
  far") above the 3D car. Tap the car = Drive Mode; long-press it for your own photo instead.
- **Range and fuel** on one line, when the car shares them (tap = Car stats).
- **The song** with ⏮ ⏯ ⏭ while driving (the station while the radio is on).
- **Round buttons**: *Music* (start it now), *Greeting* (or *Stop*), *Find car* (where you parked), *Stats*.
- **One line each** for Car stats, Last drive, Location, Faults and Service, each saying what it is now. Without the 3D
  car also one for Drive Mode.
- **Needs you** – only when something waits: music app missing, the adapter question, a fault code,
  setup steps, full-screen permission, an update. Each line is one tap to fix.
- **Search settings** – type "pitch", "fuel price", "brandstof"…; the page opens at the right section.
- **The icons**, in three groups, each with its state underneath and an orange dot when it needs you:
  *Music*: Music & driving, Greeting, Voice, Drive Mode · *Car*: Car data, Car stats, Diagnostics, Trips & costs,
  Service, Car screen · *App*: Themes, Setup, Updates, Backup, Logs, Help.

Every page behind an icon looks the same way: its icon, name and state at the top, settings in one card
per section, and long explanations folded to their first sentence ("More ›" opens them; never for
warnings, the setup checklist or the Help page). Back on any page returns to Home. New features and themes are one entry each (`HomeFeatures`,
`Style.ALL_THEMES`).

**Backup car check:** the drive starts and ends on Android Auto's "connected / not connected" announcement
(CarConnection). After a drop the app also asks Android Auto directly (content://androidx.car.app.connection,
the same question CarConnection asks) every 20 s for 30 minutes, and a "connected" answer brings the drive back
- 26 Nov 12:26 Android Auto (just updated to 18.1) reconnected after the engine start without announcing it,
and the app sat out the whole drive.

**Stop & Go watcher** (obd/StopGo): log lines only. A stop of 8 s+ with the engine running -> "STOPGO: ... kept running -
blocked by" the car's own rules the app can read (outside <= 0 C, coolant < 60 C, < 3 min since start, never 5 km/h; ASX
workshop manual), else what it can't see. Engine at 0 rpm while the car still answers = an auto stop (counted, restart
timed) or a stall. Every drive where the engine ran ends with a STOPGO summary; without an 8 s stop it says so and gives
the longest standstill.

**Home and Drive Mode share the car** (ui/pages/HomePage.carCard): Home shows the same DriveCar3DView as Drive Mode without
the labels, so its lamps light while the car is powered; it is kept across home redraws (homeStage). Opening Drive Mode is
one move: everything round the car fades and the car glides from where it is to its place there (HomePage.openDriveMode,
DriveModeActivity.arrive), and back again on closing. Straight in and out with animations off.

**3D car in Drive Mode** (DriveCar3DView, DriveCar): on the Car tab, above the tiles (beside them in landscape), unless "Hide the turning car" is on. Live values are pinned to the car - engine temperature and battery on the bonnet (or "Stop & Go: engine resting"), outside temperature on the roof, fuel and range on the tailgate - at spots projected into every frame by tools/car3d/anchors.py (assets/car3d/anchors.json: where each spot lands, and whether the car hides it, so a label fades when its spot turns away). A glow under the car: blue turning green while the engine warms up (20 -> 60 °C), amber = get it checked, red = stop. Parked, the car stands with its front to you in its bay; while driving the view swings round behind it and follows it (DriveCar.chase), also at a red light: back to the front when the engine is off, the driver's door opens, or after 5 minutes standing still. It never turns by itself. A drag still turns it; it never glides against your finger. Lamps: while the car is powered (the adapter connected and the engine computer answering) the headlights and taillights glow - taillights first, then the headlights sweep on - each as bright as it points at you and dark when the car hides it (lamp spots and their facing in anchors.json). Slowing down by 5 km/h or more per second lights the brake lights and the high third brake light for 1.5 s. Turning (home card too): the car moves on with every screen refresh and the nearest frame is drawn, sharp (blending the two nearest left a ghost outline while turning, 3 Dec), with the lamps and labels on that same frame.

**Car stats page** (obd/LastReading, home grid "Car stats"): the last reading the car answered is written to `last_reading.json` in the app's storage every 30 s while driving and once more when the drive ends (car values only: no VIN, no position). The page shows it live while the car answers, otherwise with how long ago it was read: battery (engine off or charging), fuel and range, engine and outside temperature, check-engine light and codes, then every value the car shared. At the end of each drive it compares this drive's last reading with the drive before's and logs `STATS: since the drive before (14 h earlier): battery 12.46 → 12.31 V (engine off), fuel 43 → 40%, ...` (battery, fuel/fill-up, warning light, fault/pending/permanent codes, emissions self-tests, outside temperature; small wobbles left out). The same list is on the page; a new code or the light coming on counts as a problem in the log viewer.
**3D car:** when assets/car3d has its frames, the car screen shows Car3DView instead of the photos: 72 frames
5 degrees apart rendered from a 3D model of the 2010-2012 ASX tuned to the owner's car (titanium grey, no roof
rails) - drag to spin, flick to keep it turning; on the Car data page it turns slowly until touched. On the home card the 3D car comes first, even when an own photo was added earlier; long-press it for "Show my
own photo" (and long-press the photo for "Show the 3D car"). How the frames are made (and
how to re-render them): tools/car3d/README.md.

**Car screen** (top of Car data; also the home card when you have no photo of your own): the car as a
turntable - six views of an identical grey first-generation ASX (front, front-left, rear-left, rear,
rear-right, right side; res/drawable-nodpi/car_view_1..6.webp, ~170 KB), cut out with rembg (isnet) and the
number plate blanked by finding the yellow Dutch plate plus the blue EU strip. Swipe to walk around it; it
turns slowly by itself until touched (not with animations off). Tiles: battery, fuel, engine temperature,
parked since (opens the map), faults, APK date - live while driving, last known while parked. Long-press the
home card to use your own photo or hide it. A real 3D model can take its place later.

**Car explorer** (Diagnostics → Explore the car): finds the car's computers and what each shares, to learn
what can be added to the app. Read questions only: ReadOnly now also allows 21 xx (Mitsubishi read-by-local-id),
22 xxxx (UDS read-by-identifier), 1A xx (KWP read identification), 19 02 FF / 18 02 FF 00 (each computer's stored fault codes - read, never
cleared), 09 00/04/0A, and the adapter settings to
address other computers (ATH1, ATSH hhh, ATCRA hhh, ATCF/ATCM hhh, ATST hh, ATAR). Still refused: 04, 08, 10, 11, 14,
27, 2E, 2F, 31, 34-37, 3B, 3E - tests pin both lists. Steps: standard info (no VIN); one probe (22 F187) to
every request id 400-7F7 - any answer, even "not supported", means a computer is there; for each computer its
identification (never F190 VIN / F18C serial; VIN-like text is hidden) and a sweep of 21 00-FF. Request ids 400-7F7, replies heard from 400-7FF (Mitsubishi body computers sit below 7xx). Battery guard: stops below 11.5 V. What we know about the ASX lives in docs/ASX_CAR_RESEARCH.md. Runs on the
poll thread (readings pause, the "car went quiet" logic is told the car is on), ATZ afterwards. The report goes
into the drive log as EXPLORE: lines and can be shared.

**Teach the car** (Diagnostics → Teach the car, obd/Teach): parked with the ignition on, the app holds the adapter
(like the explorer), points it at the body computer (ATH1, ATSH620, ATCF504 + ATCM7FF) and reads its 53 data blocks
(21 xx, read questions only) on each tap. First three readings hands-off: bits that change by themselves (counters,
sensors) are left out. First you tick what to teach (the steps not taught yet are ticked). Then step by step - each door,
tailgate, bonnet, each light, indicators, hazards, brake, handbrake, reverse, wipers, locking: do it, Read, undo it,
Read. Steps whose thing needs something else on (fog lights and high beam need the headlights, the handbrake a foot
on the brake) first read the car set up like that, and read it again once everything is back to off, so only the
thing itself is found. Every instruction is one plain action; any step can be redone if it went wrong. The bits that changed are kept for that
step; any that didn't go back are marked and not trusted; anything else that moved meanwhile joins the noisy set.
Any step can be skipped; a later run keeps earlier steps it skipped. Saved on the phone (not in backups), logged as
TEACH: lines and shown as a shareable report (bits only). Stops by itself when the car moves, after 10 minutes without a reading (or of recording), below
11.5 V, or when the adapter goes; the normal set-up is put back afterwards (resetAdapter). The taught bits are in
docs/ASX_CAR_RESEARCH.md.

**Doors and lamps on the 3D car** (obd/Body): while a 3D car is on screen (home or Drive Mode) and the car answers,
the poll loop reads 3 blocks of the body computer (and the taught ones) between its normal rounds - every 2 s standing, every 3 s
moving: header 620, ATCRA504 (hear only the body computer), 21 7E / 7A / 73, then ATAR + ATSH7DF + ATH0
put the normal set-up back. If the engine computer is quiet in the round straight after, or the body computer
doesn't answer 3 times, it stops for that connection (logged as BODY:). The car then shows: side lights (head
and tail lamps; without a body reading they still light while the car answers), brake lights from the pedal
(from hard slowing down without one), reverse lights, amber indicators blinking on their own side (hazards
counted for 4 s after the blinking lamp bit was last seen lit), and what's open as an amber label where it is -
"Open: driver's door" on the roof, "Tailgate open", "Bonnet open" - with the glow under the car amber. The home
screen's car shows only those open labels.

**Into Drive Mode with the car** (MainActivity.openDriveMode, DriveModeActivity.arrive / flyHome): tapping the car on
the home screen (or the hint under it - there's no separate Drive Mode row while the 3D car is shown) fades
everything else away while the car stays put, then opens Drive Mode with no window animation. Drive Mode opens
on the Car tab and draws its car exactly where the home car was - same spot and size on screen (scaled and moved
from its own place), turned the same way, lamps and road as they were (DriveCar3DView.Handoff, a plain object in
the same process, only used for 3 s) - then glides it into place while the rest fades in and the labels appear.
Closing does the reverse: the rest fades, the car flies back to its home spot, and the home screen carries on
from exactly that car while its other parts fade back in. No intro in between; with animations off, a plain open.

**The road** (Drive Mode only): anchors.py also projects a road through the render camera - its right edge just
right of the car, the dashed centre line on its left, the far edge - so it lines up with every frame. While the
engine runs or the car moves, and the car faces the way it holds while driving, the car stands on it: the
dashes (3 m line, 9 m gap) slide past at your real speed (1 model unit = 3.95 m), and it all fades out away
from the car. The engine running makes the body tremble very slightly, a little more as it revs. Open doors get
an amber glow on the door itself with "Driver's door open" next to it; a door on the side you can't see is
named on the roof. The road, the camera and their fades move on every frame unless the app's own Animations switch is off; the
engine's trembling and other decoration also stop with the phone's "remove animations".

**Diagnostics** (home grid, and a button on Car data): health checks on demand through the OBD adapter,
read-only like everything else (the ReadOnly allow-list is unchanged; mode 06 questions were already on it).
- *Quick check* (~30 s, ignition on or engine running): one reading of every value plus the fault codes
  (asked for at once instead of waiting for their 10 minutes) and the misfire counters (mode 06 A2-A5):
  codes, engine light, emissions self-tests, codes cleared recently, battery or charging, fuel trim (warm,
  closed loop), cold-engine temperature sensors agreeing, engine temperature, catalyst, misfires.
- *Full test* (~5 min, parked, engine running): four guided steps - idle 60 s, electrical load 30 s
  (lights, rear heater, fan), 2500 rpm 30 s, a quick tap - with a countdown and live numbers. Judges idle
  steadiness, mixture at idle and at 2500 (lean at idle only = air leak), oxygen sensors (front switching,
  rear steady = catalyst storing oxygen), air flow at idle, voltage under load and the return to idle.
  Moving faster than 3 km/h stops it. Mixture numbers are only judged with the engine above 75 °C.
- While a check runs, ObdManager reads every value each round at the live pace (`diagnosing`); work that
  needs the adapter (mode 06) is queued and runs on the poll thread, so the link is never shared between
  threads. The judging is pure (`obd/Diagnostics.kt`, thresholds in the design doc, unit tested). The last
  10 results are kept (not in backups) and can be shared as text.

**Themes:** nine colour sets, most built around a grey ASX with a grey/black interior: Red & silver (default),
Titanium, Titanium red, Night drive (darkest, dimmed text), Steel blue, Copper, Dial green, Midnight black (true
black, saves battery on an OLED screen) and Classic blue. Each theme also says which text colour goes on its accent
(dark on the silver, white, copper and green ones). The phone app, Drive Mode and the launch animation follow it;
the car screen always uses Google's own colours. Warning colours (red, amber, green) are the same in every theme.
Tests check the contrast of every theme.

**Drive Mode opening by itself:** Android doesn't let an app in the background put a screen in front of
you while you're using the phone - then Drive Mode only gets a banner to tap (locked phone: it opens).
Android's own exception: an app linked to a *companion device*. *Drive Mode* page → **Link**: a one-time
Android confirmation that links the OBD adapter (or, without one, a Bluetooth device in the car such as
the screen); after that Drive Mode opens by itself every time. The log says at each start whether it's linked.

**Drive Mode** (full-screen, keeps the screen on, four tabs you can swipe between: Car · Music · Go · Radio; it opens
on Car, rising in out of the dark - there is no intro screen any more).
With the OBD adapter, **live numbers** (speed, range, engine, battery) sit above the tabs on Music and
Go - tap them for the Car tab.

- **Music tab:** the song with 👍 / 👎 (like it in YouTube Music / dislike and skip), huge previous /
  play-pause / next buttons; behind ⋯: *Welcome* (hear the greeting again), *Auto-resume* on/off for
  this drive, and *Close Drive Mode*.
- **Go tab:** big buttons for *Find fuel* (searched as soon as you open the tab), *Home*, *Work* (Waze
  on the car screen) and your up to 3 favourite contacts (one tap calls, hands-free through the car).
  Home, Work and favourites are set on the app's *Car screen* page.
  Under them *How are we doing?*: tap it and the co-driver tells you, about the car, the fuel and the traffic.
- **Radio tab:** internet radio - a Dutch set to start with (NPO Radio 1/2, 3FM, Qmusic, 538, Sky,
  Radio 10, Veronica, 100% NL, SLAM!, NPO Klassiek, FunX, BNR). Tap a station to tune in, tap again to
  stop. Switching is seamless: YouTube Music keeps playing until the station actually sounds, then waits
  paused in the background (same song and spot; auto-resume leaves it alone). The Music tab has a
  one-tap switch ("📻 Radio 2" / "🎵 Back to YouTube Music"), and while the radio is on its big buttons
  work for the radio: ⏮ ⏭ change station, ⏸ stops it.
  Back to music works the same way round: the radio keeps playing until YouTube Music takes the sound (from
  cold that can take ~10 s; the button shows "⏳ Music…" and further taps are ignored), and only after 12 s
  without YouTube Music is the radio ended anyway.
  The song title costs a second connection (NPO Radio 2: ~62 KB a check), so it's fetched once a minute
  and only while a screen shows it (Drive Mode in front or the car's media screen).
  It shows the song the station is playing (when the station sends it, as NPO and Talpa do), keeps
  playing with the phone locked, and rides out tunnels: a dropped stream is retried (2, 4, 8, 15 s);
  if the station stays gone, YouTube Music takes over so the car doesn't go silent. Radio on when you
  parked? It starts again next drive (switch in *Music & driving → Radio*). "Hey Google, play Radio 2
  on Bijrijder" picks the station. Stations that only stream unencrypted (http) can't be added -
  Android won't play them; most also answer on https, which the app tries first.
  **📍 Near you** (Radio tab, and a folder in the car's Radio menu): local stations within 40 km of
  where you are (80 km where there are few), anywhere in Europe, from radio-browser.info - most
  listened first, with the distance; tap to listen, *Keep* to add it to your stations. Only your
  position rounded to ~10 km is sent; looked up again after 10 minutes on the road. Checked 19 Nov:
  12-15 of the top 15 play around Noordwijk, Utrecht, Antwerp and Düsseldorf; the north has fewer.
  Every station is tried before it's listed (a few KB each, in parallel): only ones that answer in
  a format Android plays (MP3 / plain AAC) appear; an AAC+ stream (which Android's player can't
  always open - Radio Rijnmond AAC+, 19 Nov) is swapped for the station's MP3 stream, or left out.
  "Add a station" uses the same filter. A station that still fails is hidden for the rest of the day. Our own voice and navigation dip the radio. Add stations in
  *Music & driving → Radio* (searched in the free radio-browser.info directory). ~60 MB an hour.
- **Car tab** (with the OBD adapter): speed, RPM, engine temperature (blue cold / green good / red hot),
  fuel use now, this trip (km and L/100), battery, range left, outside and intake temperature.
  Warnings appear on top: amber = get it checked, red = stop or be careful.
  Besides the live values the app reads, once per connection: the **fuel type** the car reports (sets
  Euro 95 / diesel / LPG for prices unless you picked one), the **catalytic converter's own self-test**
  (mode 06: how close it is to its limit - shown in *Possible issues* from 85%, with its trend over drives),
  and, when a fault code is stored, the **freeze frame** (mode 02: speed, rpm, temperature, fuel correction… at that moment).
  Codes are read every ten minutes, and at once when the car's own count of them changes.
  All read-only.
  *⛽ Find fuel* (Go tab): the nearest station with a good price (at most 5 cents a litre
  above the cheapest) and the cheapest within 15 km, for your fuel type - motorway stations (often 20+
  cents dearer, recognised by the A-road in their address) are left out; tap one and Waze (or Google
  Maps) navigates there. Uses the ANWB station prices; your exact position stays on the phone.
- **The question:** when there's an update (see 5) a big green *Go ahead* / red *No thanks* appears.

Landscape works too (side by side). Controls dip slightly and give a short vibration when pressed.

**Android Auto car screen** (*Bijrijder* in the car's app list): play, *Welcome briefing*,
*Auto-resume* on/off, *Weather*, *Any news?*, and *Car status* (with the OBD adapter). Update
questions appear there as a pop-up with *Go ahead* / *Not interested*.

**Radio and the steering wheel:** Android doesn't let an app read the wheel - Android Auto sends its
buttons to the media app open on the car screen. Open *Bijrijder* there (instead of YouTube Music)
and the wheel comes to us: with music it works as always (passed on to YouTube Music); with the radio
on, next / previous change station, pause stops it and play brings the radio back. Its menu has a
*📻 Radio* folder with your stations, and the car screen shows the station. Every press is logged
(`BUTTON: next from Android Auto -> next station`, and raw keys as `BUTTON KEY: ...` with the device),
so a drive log shows what this car's buttons really send.

**FM to the car** (*Car screen* page): the car has no Bluetooth or AUX, so the Android Auto screen
sends the sound to the car radio over FM. *Find the best FM frequency here* checks your frequency and
suggests the three quietest where you drive (here, Home, Work), from a built-in list of all ~780 Dutch
FM transmitters (radios.nl, Nov 2026; places © OpenStreetMap): the same frequency as a station within
reach is what crackles. In the Randstad nothing is truly free; around Noordwijk/Leiden 99.2 is the
quietest (nearest station on it: Vlissingen, 109 km), while 107.9 and 106.0 have stations 12-17 km away.
Note: the car's own seek buttons retune the car radio - leave it on the screen's frequency.

**Bijrijder car app** (the other icon, so the phone can stay in its holder): *Play/Pause* (with
what's playing), *Next*, *Find fuel* (nearest good price / cheapest, no motorway stations - one tap
starts Waze on the car screen), *Navigate* (Home / Work, set on the phone's *Car screen* page),
*Call* (up to 3 favourites you pick - only that contact is read, calls go hands-free through the car)
and *More* (previous, like / dislike, auto-resume, weather). Places and favourites stay on the phone
and are never logged.

---

**The road ahead** (Drive Mode, *Real road around the car* on; an offline map of the Netherlands, downloaded once
from the app's GitHub page and refreshed monthly). The phone's GPS places the car on the map (only while Drive
Mode shows; positions are never stored or sent). Under the 3D car: the real road with its lanes, side roads and
roundabouts, 3D buildings, and the route it expects you to take (indicator, turning already, the roads you usually
take - *Learn my usual routes*, kept on the phone only). On top: the speed limit (OpenStreetMap, gaps filled from
Rijkswaterstaat's road database, which also gives road widths and lanes), traffic lights ahead (where they stand -
whether they're red or green isn't public in the Netherlands), and live traffic jams from NDW's open feed ("Jam in
2.4 km · +14 min"; the whole country's feed is fetched every 2 minutes, nothing about the car is sent).
Around the road, as landmarks for a quick glance: water (canals, ditches, ponds) in dark blue, grass and parks
in dark green, woods a shade darker, trees standing beside the road, and mapped sidewalks as pale strips - each from
its own OpenStreetMap download, each with its own switch (*Water and green areas*, *Trees along the road*, *Sidewalks*).
With *Roads as they really are* on (a big map, by itself over Wi-Fi), the outline of every road, pavement, parking bay and
traffic island is the real one, from the Dutch large-scale base map (BGT), and the car stands in its own half of it. The
lines on the road are the ones that belong to its speed limit in the Netherlands, not that road's own paint: nobody
publishes that.

**Drive modes and gear advice** (Car tab: the button under the speed; also on the app's car data page). Eco ·
Normal · Performance change the *advice*, not the engine - the app never writes to the car. Each mode has a rev
band for the 1.6 MIVEC: where to shift up (Eco ~2,500 rpm, Normal ~3,000, Performance 6,000 with the bar lighting
up) and the fewest revs for the load - so it never sends you up into a gear that would labour (low revs under load
cost fuel and strain the engine) and says "Down to 3" when the engine is labouring (one gear when that is enough). With the real road on it looks
250 m ahead: a lower limit, a bend or turn, a roundabout (and in Eco, traffic lights) gets "Lift off · 50 zone in
300 m · stay in gear" (in gear the engine uses no fuel), and it won't say "shift up" just before you'll slow down.
The app keeps the fuel used per mode, so you can see what Eco saves. Advice is on screen only, never spoken; the
gears are learned from your steady driving (until then, the ASX 1.6's ratios).

## 5. The butler

**Styles.** *Sassy* is playful; *Butler* is a refined British gentleman ("Good morning, sir…") who
uses "sir" two or three times per greeting, not every sentence. English or Dutch.

**The greeting** is one line, "Co-driver loaded", with something added only on a birthday or holiday, or when the car needs
something (service, APK, an early warning). The longer one includes some of: time of day, your name, birthday, the weather for the next hours
(once your town is set), road conditions (ice, fog, gusts), a service reminder or early warning about
the car if there is one, and a few playful lines. The very first one says "Welcome", after that
"Welcome back". The first song is announced right after the music starts.

**Updates during the drive** (*Updates* menu):

- *Weather or roads change*: rain or snow starting, ice, fog, strong gusts.
- *Breaking news*: only what you need to know in the Netherlands – alerts, disasters, big outages,
  closed motorways, major politics. Sport, celebrities, animals and other soft news are filtered out.
  At most 3 per drive, never during a call. Only trusted Dutch newsrooms (NU.nl, NOS, NL Times, regional).
- *Follow a story*: give keywords (e.g. "kabinet, coalitie") and new headlines about it are told
  during your drives for 3 days.
- *Ask first*: the butler politely asks ("I do apologise, sir, but there is an update…") and you
  answer with the green/red buttons on the phone or car screen. No answer within 10 s = go ahead.

---

## 6. Car data with the OBD adapter

**Setting it up.** Plug the Vgate iCar Pro 2S into the OBD port (under the dashboard), ignition on,
pair "Android-Vlink" in the phone's Bluetooth settings (PIN 1234). In the app: *Car data (OBD)* →
switch it on → *Choose* the adapter → *Test connection*. Set the engine size (1.6 L), and under
*Your car* the tank size (63 L) and fuel price for costs.

**Read-only.** The app only ever *asks* the car questions. It never clears fault codes or changes
anything – that's enforced at the lowest level, before anything is sent.

**What it tells you** (spoken, at a safe moment):

- **Ready to drive**: after a cold start, when the engine has idled long enough (30 s, longer in the cold).
- **Engine warm**, **low fuel** (with the range left), **icy roads** (from the car's outside temperature).
- **Overheating**, **check-engine light** with the fault code explained in plain words and what to do
  (drive gently / get it checked soon / stop when safe). About 120 codes are explained, including the
  ASX/4A92-specific ones; unknown codes are explained by their area.
- **Weak battery or charging**, **thermostat stuck open**.
- **What matters on the way** (*Greeting → Mention what matters on the way*, each said once): a traffic jam on your road with its
  delay (while Drive Mode shows the real road), a door, the boot or the bonnet still open as you drive off, dark and no lights on
  (needs the AUTO lights taught once), the cheapest fuel nearby after the low fuel warning, a break every two hours, and after
  you switch off the drive in one line: distance and fuel cost, plus your lights if the car says they are still on. That last
  one comes from the phone itself, because the car's sound is gone by then; a phone on silent stays silent.
  During a drive a quiet notification ("Your co-driver is with you") shows: without it Android 17 would silence the co-driver
  whenever another app is in front.
- **"How are we doing?"** (Drive Mode's Go tab, or the car screen's media menu): the car, the fuel and the road ahead, when you ask.

A faulty reading can't trigger a warning: values must make physical sense and hold for a while, and
fault codes must agree with the car's own count or keep coming back over several reads.

**Trips & costs.** Every drive with the adapter is saved on the phone: distance, fuel, L/100,
costs, duration and a **driving score** (0–100: every pull-away and stop is graded – braking
stays strict, but the 1.6 MIVEC's active style of revving to ~4,500 is free; only near-flat-out
starts, revs towards the red line and long idling cost points – not the motorway, traffic or the
warm-up. Since 3 Dec it's stricter: every pull-away and stop quicker than properly calm (0–50 in
~11 s, 50–0 in ~9 s) costs a little, so ordinary driving lands around 85–95 and 100 means really
gentle; older scores aren't mixed into the averages. The summary says what cost points). After parking a quiet
notification sums it up. The *Trips & costs* page opens with the stats header – the last 30 days' score
in a ring, this month's km, fuel use and drives, this week's drive days with the streak, and km per
month as bars – then this week, month and all time.

**Fill-ups** (*Trips & costs*): a fuel level 10+ points higher at the start of a drive than where the
last ended is a fill-up (litres from the jump and the tank size, priced with the local price). After two:
the real L/100 between fill-ups (fuel gone by the level / km driven) and fuel cost per km.

**Last month** (*Trips & costs*, and once in the first greeting of a month): km, drives, litres, euros
and the driving score, against the month before.

**Starting test** (battery): with the adapter connected before the start, the voltage is watched
while the starter turns - 10.0 V+ good, 9.6-10.0 tired, below 9.6 replace soon. In winter, once a
week, the voice says when the check is ready. (The Senzo connects after the start, so wait 20-30 s.)

**APK & recalls** (*Service*): with your number plate the RDW's open data gives the APK expiry date
and open recalls; reminded in the greeting from 30 days before. Only the plate is sent, weekly.

**Early warnings.** The app learns what's normal for your car and warns when something slowly changes,
before a warning light: fuel mixture drifting (air leak, sensors), charging voltage sagging
(alternator), idle getting shaky (plugs, coils), slower warm-up (thermostat), running hotter on the
road (cooling). The last five drives are compared with the fifteen before them *and* with the oldest ones kept, so that
wear too slow to notice from month to month still shows (not the charging voltage: that is always higher in winter). Also *pending* fault codes – ones the car noticed but hasn't
confirmed yet. It needs about 8 drives to judge. Told once after parking and in the next greeting; then at most every 2 weeks.
Idle counts only once the revs have settled (5 s into a stop) and with nobody on the pedal.

**Possible issues** (the Fault box on Home, or *Car data*): everything being watched in one list - faults, codes seen but not
confirmed, early codes, slow changes, the battery, and for 30 days what is over again ("the car no longer reports it").
Tap one and it opens: what to look at first, what may be behind it (the codes come from Mitsubishi's workshop manual for
this engine; the causes from that manual and general workshop knowledge, in our own order: cheap and common first), what the
car saved at that moment, and *Search the web*. When several things point the same way, that is said on top.
When the fuel mixture or the catalytic converter's own test clearly heads for the car's limit, it says in about how many weeks
at this pace; nothing clear within half a year: no guess. *Search the web* asks Bing and Mechanics Stack Exchange, only when
you tap it; the pages are shown as they are and never spoken.

**Service reminder.** Type in what the car's dashboard says (km and time left) and the app counts down
with your drives, so both remind you together. Or set the last service date and interval.

---

## 7. Other features

- **Where's my car**: switch on *Remember where I park* – the spot is saved when you leave the car
  and deleted when you drive again. Opens in Maps or your tracker app (e.g. SmartThings Find).
- **Backup & restore**: save your settings to a file and restore them on a new phone.
- **Updates**: daily check on GitHub, asks before installing.
- **Logs**: what happened on each drive (pauses, resumes, greetings, car data). Share it when
  something goes wrong – your VIN and exact location are never in it.

---

## 8. Privacy and safety

- Internet is used only for:
  - update checks (GitHub), and the map files from the app's GitHub page;
  - weather: Open-Meteo, location rounded to ~10 km; in NL/BE also the Buienradar rain radar at ~5 km, and its national
    feed - no position - when Open-Meteo is down; then MET Norway (told the app's name and GitHub page, as its terms
    require) and wttr.in, both at ~10 km. A town you type is looked up at Open-Meteo;
  - fuel prices: ANWB's station database, a box of about 15 km around a position rounded to ~1 km;
  - news, if on: Dutch newsrooms; Google News is searched for your town name only;
  - traffic jams: NDW's list, the same file for everyone;
  - *Search the web* on Possible issues, when you tap it: the fault code and "Mitsubishi ASX 1.6" go to Bing, the code
    to Mechanics Stack Exchange;
  - garages near you, if on: the RDW is asked for up to three by number, which tells it the town;
  - internet radio: the station you play; radio-browser.info gets the words you type, or a position rounded to ~10 km for
    stations near you;
  - APK and recalls, if you enter your plate: the plate goes to the RDW, weekly;
  - the natural voice: fetched once from Hugging Face; what it says never leaves the phone. It runs on Google's MediaPipe,
    which would report its own use (never the words) to Google: the app leaves its reporter out and lets nothing reach it;
  - the premium voice, if you set it up: the spoken text goes to Microsoft, your name in the greeting included;
  - a Home or Work address you type is looked up by Android's own geocoder (Google); it also names the town when you set the
    weather to where you are, from a position rounded to ~1 km.
- GPS: while Drive Mode shows the real road; and a single position for the weather, fuel prices, radio near you and, if on,
  the parking spot. Positions are never logged. Two things keep places, on the phone only: *Learn my usual routes* (which
  way you go at junctions; *Forget learned routes* wipes it) and, if you switch it on, *Record my drives (GPS)* (the last
  three; you share one yourself, with its start and end cut off).
- Logs, trips, photos and your parking spot stay on the phone unless you share them.
- No ads, no tracking, no accessibility or overlay permissions, no access to contacts or SMS.
- Towards the car: read-only, always.

---

## 9. Theory vs practice

The guide above was written first (theory). Then a new user was played on an Android 14 emulator:
a clean install, following only what the screens say, then a first drive with Android Auto
simulated and a stand-in for YouTube Music. Every step was photographed and logged
(`NewUserJourney` in the app's tests; it runs in CI on every change).

**What matched**

| Step | Theory | Practice |
|---|---|---|
| First open | Setup checklist with buttons to Android settings | ✓ "Setup: 5 step(s) left"; 7 items, each with an *Open* button |
| Granting access | App starts working once notification access is on | ✓ monitor running within seconds; checklist ticks update |
| Defaults | Auto-start, auto-resume (8 s), greeting on, sassy, Drive Mode not automatic, OBD off | ✓ exactly these |
| Car connects | Greeting, shown on the car screen, then music | ✓ greeting spoken, car-screen pop-up shown and removed, music playing |
| The music stops by itself mid-drive | Back on by itself after ~8 s | ✓ playing again 11 s after the stop (8 s wait + detection) |
| Home while driving | Status "Driving", Now playing tile | ✓ "Driving · Android Auto connected", "Mr. Brightside – The Killers" |
| Drive Mode | Song, like / dislike, big buttons, Welcome / Resume / Close; Go tab (fuel, Home, Work, Call); Car tab | ✓ all there; Car tab without adapter shows dashes and "Set up Car data (OBD)…" |
| Leaving the car | Music pauses, drive written down | ✓ paused immediately; Last drive tile "Under a minute" |
| Car data page (new) | Switch it on, then choose the adapter | ✓ explanation and the switch |

**What didn't match – and what was done**

| Found | Fix |
|---|---|
| The guide said music starts ~2 s after connecting; in practice ~20 s, because the greeting comes first | Guide corrected (section 3). Behaviour is as designed. |
| Weather is on by default but needs a town; without it the greeting silently had no weather, and the Weather tile kept promising "After your next drive" | App: tile now says *Set your town*, the greeting menu says "set your town for weather". Guide: says so in sections 2 and 5. |
| A brand-new user's very first greeting said "Welcome back" | App: first greeting says "Welcome" / "Welcome aboard, sir". |
| The setup reminder sat below the buttons and the update card – easy to miss on first open | App: setup (and "music app not found") now come first on the home screen. |
| Last-drive pop-up said "0 min" while the tile said "Under a minute" | App: says "under a minute" everywhere. |
| Help page listed fewer news sources than the app uses | App: now names NU.nl, NOS, NL Times and regional newsrooms. |

**Not tested in practice yet** (needs the real car): the real Senzo head unit and Android Auto, the
car-screen app list, the OBD adapter with the ASX, stalling and the radio rebooting, phone calls,
breaking news during a drive. These are covered by automated tests with simulated parts, but a real
drive is the final check – the first drive log with the iCar will tell.
