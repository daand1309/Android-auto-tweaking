# What Bijrijder should do

Stage 1 of the rework (`RUST_REWORK_PROMPT.md`), 22 Dec 2026. One line per feature: what it should do, the tests that hold
it to that, and how it was checked. **Seen** = also right in the owner's drive logs of 8 to 19 Dec. **Tests** = only the
tests say so; no log showed it. **Fixed** = was wrong, put right on 22 Dec, waiting for a drive. **Open** = not settled.
How each works is in `HOW_IT_WORKS.md`.

| Feature | What it should do | Held by | Checked |
|---|---|---|---|
| Connecting | Android Auto connects: one drive starts, once. A drop is held (stall, engine start) and carries on as the same drive; with the ignition off it ends. | `DriveBrainConnectionTest`, `DriveHoldTest`, `IgnitionTest`, `DriveFlowTest` | Seen |
| Greeting | One line, "Co-driver loaded." (owner, 23 Dec 2026; the longer ones are a switch away), plus a birthday, a holiday or what the car needs. No weather question and no "now playing" with it. Spoken once, before the music, not again within 10 minutes. Stopped when the car goes, and not started again when Android Auto comes back (owner, 23 Dec 2026). | `GreetingTest`, `DriveBrainConnectionTest` | Seen; the "cancelled" line without a greeting is fixed |
| Natural voice | George (English) or Daan (Dutch) says everything, on the phone, each word right and not rushed. The phone's own voice takes over when it is missing, fails or keeps you waiting over 9 s. Nothing it says is sent. | `LocalVoiceTest`, `SpokenAudioTest`, `DutchWordsTest`, `SpokenLinesTest`, `NaturalVoiceTest` | Not yet heard on the phone; its speed there shows in the VOICE log lines |
| Music start | Starts after the greeting, unless another app or the radio plays. | `StartRulesTest`, `DriveBrainConnectionTest` | Seen |
| Music resume | An unwanted stop is undone after the set delay, at most 4 times in 10 minutes. Never over a call, the Assistant, the navigation voice or a question. A pause stays a pause: on the car screen, in Drive Mode, on the steering wheel or in the music app (owner, 22 Dec 2026). | `DriveBrainMusicTest`, `ResumeToggleTest`, `MusicStatusTest` | Fixed: the quick replay talked over the navigation. Fixed: a pause with the steering wheel or in the music app was undone after 8 s. YouTube Music's own stops say STOPPED or ERROR, or are back within about a second; a PAUSED one that lasts with nothing to explain it is yours. Not told apart: "Hey Google, pause", and a pause while the app itself is talking (still undone). |
| Radio | Takes over from the music when chosen, comes back next drive if that is on, never both at once. | `RadioTest`, `RadioPlaybackTest` | Tests |
| Calls from Drive Mode | A tap calls the favourite (or opens the dialler when the app may not call by itself); numbers never in the log or a backup. | `LogPrivacyTest`, `BackupTest` | Tests |
| Updates during a drive | From 8 minutes on, every 10: weather, road and news, only when important; asks first. | `NewsTest`, `DriveBrainAlertsTest` | Seen |
| Car alerts | A fault, heat, a weak battery: said once, at a calm moment, also when Android Auto drops out just then. A missing reading is not a zero. | `CarCheckTest`, `DriveBrainAlertsTest`, `ObdFeaturesTest` | Fixed: "start the engine whenever you like" with the engine running |
| Faults and slow wear | A code counts once it keeps coming back; it says what may be behind it on this engine, and goes to "no longer there" when the car counts none. Slow wear is told before a code, never from one odd drive or from rolling to a stop. | `WatchListTest`, `HealthTrendTest`, `FaultCausesTest`, `FaultSearchTest`, `RustCarTest` | Fixed (23 Dec): the "rough idle" of 18 Dec was most likely falling revs at stops, so only settled idle counts now. Open: the limits of 35 and 60 rpm were set for the old way of measuring, check them against the next logs; P0421 was called "slow to warm up" |
| Icy road | Warns at 3 °C or below, by the weather service, or by the car when it is colder there. | `OutsideTempTest`, `CarCheckTest` | Fixed: the car's sensor reads far too warm (13 to 31 °C this month), so it stayed silent when it froze. Expect the warning this winter |
| Reading the car | Asks only what `ReadOnly` lets through. Reconnects by itself. | `ObdTest`, `HostileAdapterTest`, `ExplorerTest`, `ObdTimingsTest` | Seen: 0 unanswered questions |
| Battery | Says whether the engine was running, off, or not known with each voltage. | `BatteryLogTest`, `LastReadingTest`, `CrankCheckTest` | Fixed: "13.62 V (engine off)" |
| Trips and score | Distance, use and a strict score per drive; a restart mid-drive loses nothing. | `DrivingScoreTest`, `TripDraftTest`, `TripStatsTest` | Seen |
| Gear advice | Shown, never spoken. Calm: no advice a driver would call wrong. | `GearAdvisorTest`, `GearCoachTest` | Fixed: "lift off, bend" while pressing on. Fixed: wide curves read as sharp bends. Open: one advice stood for 61 s; the log now shows why |
| Fuel price | Price near you, for the fuel you use, looked up at most every 6 hours. | `FuelPricesTest`, `FuelStopsTest`, `FuelLogTest` | Seen |
| Road around the car | From the map, where the car really is, moving with it. | `RoadDriveSimTest`, `DemoFilmTest`, `MapMatcherTest`, `RoutePredictTest`, `LaneTrackerTest` | Was wrong at roundabouts and where the map cuts a road in two; fixed. The stutter when let go is found and fixed (1.523); the phone's numbers are to confirm it |
| Jams, garages, lights | Where they are; never a light's colour, that is not known. | `TrafficJamsTest`, `GaragePackTest`, `SignalPackTest` | Seen |
| Drive Mode | Opens by itself on connecting, closes on leaving. | `DriveBrainConnectionTest`, `ScreenshotTour` | Open: opens again for a second after Android Auto drops; the log now tells a turned screen from a second opening |
| Parking | The spot is saved when the drive ends, removed when it goes on. | `ParkingTest` | Seen |
| App updates | Checked daily, verified (checksum and signature), installed on a tap. After an update mid-drive the music comes back. | `UpdaterTest`, `DailyUpdateCheckTest`, `DriveBrainConnectionTest` | Seen |
| Backup | Every setting the owner chose; never places, numbers, the plate, keys or recorded drives. | `BackupRoundTripTest`, `BackupTest` | Tests |
| Recorded drives | Only while switched on, last three that went anywhere, start and end cut when shared. | `TraceTest`, `TraceRecorderTest` | Tests |
| Android Auto screens | Music, call, fuel and places within what Android Auto allows while driving. | `CarScreenTest`, `CarTemplateTest`, `MediaMenuTest` | Tests |
