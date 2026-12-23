# Mitsubishi ASX - what we know about talking to its computers

Working notes for Drive Music's car explorer and anything built on it. The car: Mitsubishi ASX 1.6 MIVEC
(4A92 petrol, manual), first generation (platform "GA", sold 2010-2023; also RVR / Outlander Sport). OBD
adapter: Vgate ELM327 v2.3 ("Android-Vlink"), CAN 11-bit 500 kbit/s (ISO 15765-4). Keep this file up to
date: add what the explorer reports and what each value turned out to mean.

**Status:** what is confirmed on this car is in the table "Confirmed on the ASX" and in "The car itself";
everything else comes from sister models, manuals or forums.

## The family (which sister models' findings are likely to carry over)

- **GS platform:** Lancer (CY, 2007-2017), Outlander 2nd generation (CW, 2006-2012), ASX/RVR/Outlander Sport
  (GA, 2010-2023). Shared electrical architecture: ETACS body computer as CAN gateway, M.U.T.-III dealer tool.
  Lancer / CW-Outlander findings are the best first guesses for the ASX.
- **Outlander 3rd generation / PHEV (GF/GG, 2012+):** newer platform; Mitsubishi tends to keep its diagnostic
  conventions, so its ids are hints, not facts.
- **Space Star / Mirage (2012+):** different, smaller platform; has an ETACS with similar settings (the Mirage
  forum list), but different part numbers and data layouts.
- **ClearTec** (owner's suggestion, partly right): Mitsubishi Europe's name for a fuel-saving package (Auto
  Stop & Go, brake-energy charging, low-friction parts) across ASX, Lancer, Outlander, Colt, Space Star - a
  feature set, not a shared computer. Worth knowing for battery readings: with brake-energy charging the
  charging voltage varies on purpose (could explain 13.18 V vs 13.7 V on different drives), so judge charging
  over a whole drive, not one reading. **Confirmed by the owner: this car is ClearTec, with Auto Stop & Go.**
  The app's charging checks already fit this: judged only while moving and past the post-start grace, a
  low voltage must hold before the alert, and the health trend compares with the car's own normal.
- **Stop & Go stopped working this winter** (owner, Dec 2026; fine in summer). Auto Stop & Go is inhibited
  when the battery state of charge is low (current sensor on the battery minus terminal), the engine is
  cold, it's very cold outside, or the heater/demister is working hard. Matches the readings: 11.35 V
  ignition-on (24 Nov), 12.2-12.3 V after 3 km trips. Advice given: a night on a smart charger; if Stop & Go
  doesn't come back, a battery test. Stop & Go cars need an EFB or AGM battery - check the type if it was
  ever replaced. If the explorer finds a battery state-of-charge value in a computer, it'd be the most
  useful thing to add to the app.

## The car itself (owner, Dec 2026)

First-generation ASX (2010-2012 look), titanium grey, 16" 10-spoke alloys, front fog lights, roof spoiler, no
roof rails, tow bar, halogen headlights. **Trim: Intro Edition** (owner, 22 Dec 2026), the launch version between Inform
and Intense: https://www.autozine.nl/mitsubishi/asx-2010-2021/nieuws/mitsubishi-asx-nu-bij-de-dealer

- **On it:** climate control (automatic), **rain and light sensor** (so AUTO lights and wipers exist: Teach steps
  `lights_auto`, `auto_lamps`), multi colour display, leather steering wheel, 16" alloys; and as on every ASX then: 7
  airbags, stability control (ASTC), ClearTec with Auto Stop & Go, electric power steering, LED tail lights.
- **Not on it** (Intense only), so don't look for them: keyless entry and start button, parking sensors, glass roof,
  xenon, 17" wheels. Computer 600 is therefore the immobiliser alone.
- **Factory numbers:** 86 kW / 117 hp, 154 Nm at 4000 rpm, 5 gears, front-wheel drive, 5.9 L/100 km, 135 g/km CO2, 0-100 in
  11.4 s, 183 km/h. Tank **63 L** (Autozine, Parkers and auto-data agree; the app assumed 60).
- **Stop & Go and the lights:** the manual's auto stop test wants the lamps off, but they don't seem to block it on the road: the car
  auto-stopped at 19:14 on 20 Dec 2026, well after dark, 16 min after the greeting (the log doesn't record the lamps themselves). The same drive's stop at 19:31
  and the one of 22 Dec 12:24 (engine 64 °C, battery 12.23 V) stay unexplained: battery, heater/demister or clutch.

Reference photos are of an identical car (not stored in the project;
the number plate is never stored or shown).

## Rules we keep

- **Read questions only.** `ReadOnly` (app/src/main/java/com/daand/drivemusic/obd/ObdLink.kt) is the single
  gate; tests pin what's allowed and what's refused. Allowed for exploring: `21 xx`, `22 xxxx`, `1A xx`,
  `09 00/02/04/0A`, and adapter settings `ATH1`, `ATSH hhh`, `ATCF hhh`, `ATCM hhh`, `ATST hh`, `ATAR`.
  Refused: `04` clear codes, `08` control, `10` sessions, `11` reset, `14` clear, `27` security access,
  `2E`/`3B` write, `2F` actuators, `31` routines, `34-37` download, `3E` tester present.
- **Never write to the car from the app.** Changing settings (ETACS coding) belongs to a dealer tool
  (M.U.T.-III). The owner decided against unlocking by phone (insurance / SCM alarm).
- **No VIN, no serial numbers** in logs or reports (`22 F190`, `22 F18C`, `09 02` aren't asked by the
  explorer; VIN-like text is hidden).
- **Battery.** The owner's battery runs low on short winter trips (11.35 V ignition-on on 24 Nov,
  12.2-12.3 V after 3 km trips). The explorer stops below 11.5 V; run it with the engine idling in winter.

## The car's networks (sister models, service manuals)

Mitsubishi service manuals for models of this era describe three CAN networks with the **ETACS-ECU (body
computer) as the gateway** between them:

- **CAN-B** (middle speed, body): keyless / KOS-ECU, SRS (airbag), occupant classification, CAN box unit,
  hands-free module, combination meter (dashboard).
- **CAN-C** (high speed, powertrain): engine ECU, ASC-ECU (stability/ABS), gearbox (TC-SST on some).
- **Diagnosis CAN-C**: the OBD port. The ETACS passes diagnostic questions on, so a scan tool on the OBD
  port reaches the other networks through it.

The ETACS and engine ECU are the "dominant" ECUs. DTC U0141 = lost communication with the ETACS.
Sources: [Scribd ETACS manual excerpts](https://www.scribd.com/document/584413700/Etacs-Mitsubishi-5100-54a),
[i-MiEV CAN diagnostics table](https://mmc-manuals.ru/manuals/i-miev/online/Service_Manual/2011/54/html/M154830020175700ENG.HTM),
[NHTSA TSB on U0141](https://static.nhtsa.gov/odi/tsbs/2019/MC-10158957-9999.pdf).

**For Drive Music:** with only the OBD port, the app talks to the diagnosis CAN; normal car traffic
(door/light messages) stays behind the gateway. Live body data therefore has to be *asked for* (21/22 reads
to the ETACS), not overheard.

## Diagnostic addresses (Outlander PHEV, AEVA forum)

A thread on the Australian EV forum lists the Outlander PHEV's diagnostic CAN ids (the page blocks automated
reading; values as quoted in search results, not re-checked):

| Module | Ids |
|---|---|
| ETACS-ECU (body computer) | 620 / 504 |
| KOS (keyless operation) | 600 / 500 |
| Steering wheel sensor | 622 / 484 |
| Climate control | 688 / 511 |
| Engine ECU (PHEV) | 7E2 / 7EA |

The thread also says modules there enter diagnostic mode with `10 92` (answer `50 92`) and go back with
`10 81`, and clear codes with `14 FF 00`. Our app sends neither (sessions and clearing are refused). If plain
reads (21/22) don't answer on the ASX, a diagnostic session may be what's missing - that would be a separate,
deliberate decision (a non-default session can change how a module behaves; never while driving).
Source: [AEVA forum - Outlander PHEV diagnostic CAN ids](https://forums.aeva.asn.au/viewtopic.php?t=7198).

**Explorer consequence:** it probes request ids **400-7F7** (not only 7xx) and listens to replies from
**400-7FF**.

## Mitsubishi read-by-local-id (mode 21)

Mitsubishi uses KWP2000-style `21 xx` (read data by local identifier) next to standard OBD. An Outlander
(2007) owner's Torque list has engine items on header **7E0** and **CVT temperature as `2103` on 7E1** with a
cubic formula. The ASX 1.6 is manual, so 7E1 may not exist on it.
Source: [torque-bhp forum - 07 Outlander](https://torque-bhp.com/community/main-forum/07-mitsubishi-outlander/).

The Evo X service manual (same engine family generation, 4B11) has a "data list reference table" (the
M.U.T.-III data items) - a guide to what an engine ECU can report (oil temperature isn't standard OBD).
Sources: [Evoscan-hosted Evo X manuals](https://evoscan.com/wp-content/uploads/simple-file-list/Manuals/EvoX/10_GS41EVO_MMNA_SM/GR00002000-00.pdf),
[Cobb Mitsubishi monitor list](https://cobbtuning.atlassian.net/wiki/spaces/PRS/pages/39518304/Mitsubishi+Data+Monitor+Support).

## ETACS settings (what a dealer can change)

From sister models (M.U.T.-III "ETACS customize"): comfort flasher (indicator flashes on a light tap) and
its timing, hazard answer-back when locking/unlocking, timer re-lock duration, door unlock mode (driver /
all), ACC power auto-cut timer (off / 30 / 60 min), buzzer answer-back, wiper behaviour, turn-signal power
source. Settings survive a battery disconnect. Some sources list 200+ items; aftermarket tools (Lexia-3
clones) claim to change some, including auto door lock.
Sources: [Mirage forum - ETACS tweaks](https://mirageforum.com/forum/showthread.php/2302-ETACS-tweaks?p=22105),
[M.U.T.-III ETACS reference](https://citroens-club.ru/applications/core/interface/file/attachment.php?id=86905),
[Lexia-3 on Mitsubishi](https://www.slideshare.net/uobd2/experience-with-china-lexia-3-on-mitsubishi-disable-tpms-drl-seatbelt-warning-59305463).

**Speed-sensing auto lock on the ASX:** not in the ASX's customisation list (2013 manual, below) - the ASX
ETACS only offers automatic *unlocking* when the ignition goes to LOCK.

## Limits found

- On ASX versions with Auto Stop & Go, tuners can't program the engine ECU via the OBD port and wire to the
  ECU directly - a sign the gateway filters some traffic.
  Source: [EcuTek - Mitsubishi Diesel Auto Stop and Go](https://ecutek.atlassian.net/wiki/x/T4Bs).
- No public decoded CAN database for the ASX/RVR/Outlander (the community list has only Lancer 2008 and
  i-MiEV for Mitsubishi): [awesome-automotive-can-id](https://www.github.com/iDoka/awesome-automotive-can-id).
  Outlander PHEV reverse engineering (Pen Test Partners) was about its Wi-Fi app, not the CAN:
  [part 2](https://www.pentestpartners.com/security-blog/hacking-the-mitsubishi-outlander-working-out-the-protocol/).

## How we decode (plan)

1. **First scan** (engine idling or right after a drive): which computers answer, their names/part numbers,
   which `21 xx` answer and their bytes.
2. **"What changed" scans** (to build): repeat only the questions that answered, while changing one thing at
   a time - door open/closed, lights on/off, engine off/idle/2000 rpm, heater on/off - and diff the bytes.
3. Each confirmed value gets a line in the table below and, if useful, a place in the app (Car data / the
   3D car screen idea).

## Talking to the computers better (plan, Dec 2026)

Now in the explorer (read-only): each computer's **own fault codes** (UDS `19 02 FF` / KWP `18 02 FF 00` - the
codes stay in the computer; the AS&G-ECU's B1301/B1302 etc. are only visible this way), and **why it refuses**
`21 xx` reads (refusal codes counted per computer). After the first report:

1. **Map the computers** to the manual's list (engine, AS&G, ABS/ASC, EPS, steering sensor, ETACS, meter, SRS,
   A/C, WCM) by part number type and by which answers they give.
2. **"What changed" scans** on the answering ids only, one change at a time, a few seconds each:
   ETACS - open/close the driver's door, bonnet, lights, wipers, brake pedal (data list items 256-290 say
   these exist); meter - odometer/fuel; AS&G - clutch, neutral, belt (its data list items 4-26); engine - warm
   vs cold. Diff the bytes, name the bits, add the useful ones to the app.
3. **If the computers refuse with "not in this session"** (refusal 7E/7F): live data needs a *diagnostic
   session* (`10 92` on Mitsubishi, per the Outlander PHEV thread). A session isn't a write, but it changes how
   the computer behaves until it times out - the owner decides, and only parked with the engine off or idling.
   Not built.
4. **If they refuse with "security access needed"** (33): stop there. Security access is never asked.

## Mitsubishi part numbers (name a computer from its part number)

Mitsubishi part numbers start with a type code. Seen so far: **1860** engine ECU, **8637** ETACS body
computer (e.g. 8637A826, 8637A644), **7820** climate control, **8100** instrument cluster. The explorer names
a computer from the part number it reports.

- **DC/DC converter control unit, 2015 ASX 1.6 MIVEC 4A92** (owner found it at a Dutch dismantler, Dec
  2026): `8638A053`. Part of ClearTec / Auto Stop & Go: steadies the voltage for the electronics during the
  automatic restart. So type code **8638** = DC/DC converter.
- **Auto Stop & Go ECU** (owner's find): `1640A020`, labelled "AS&G ECU", Mitsubishi. The ClearTec ASX has
  a **separate computer for Stop & Go** - type code **1640**. If the explorer finds it, its 21xx data may say
  why Stop & Go is inhibited (battery state of charge, temperatures, ...): the owner's winter question,
  straight from the car. High-priority target for the "what changed" scans (engine warm vs cold, battery
  fresh from a long drive vs after short trips).
- **"Computer diversen" of a 2012 ASX** (owner's find, Japoto): `8750A203`, Mitsubishi Electric, type
  `V-0MW0USB`, 13.2 V, E13 approval 10R-03 10023 (EMC). "USB" in the type: likely the USB/audio interface box
  for the radio - to confirm. Type code **8750** (likely audio/USB). (Its serial number isn't recorded here.)
- A dismantled 2015 ASX at Japoto (2596692) lists 20 parts by name only - no part numbers on the overview;
  numbers are on the individual part pages.
- **Climate control of a 2011 ASX** (owner found it, Dec 2026): label `7820A403` / `CAB501A068` / `YI-29`,
  Mitsubishi Heavy Industries, DC12V, Ver.920A, made in Japan. If the explorer finds a computer answering
  with 7820A403, that address is the climate control (on the Outlander PHEV it's 688/511).

## Auto Stop & Go - how the car decides (ASX service manual, group 17)

From the ASX workshop manual (2017 edition, group 17 "AS&G"; 2010-2012 cars may differ in detail):
[AS&G general information](https://jdmfsm.info/Auto/Japan/Mitsubishi/ASX/Manuals/2017/Service%20Manual%20HTML/SEARCH/2017/17/html/M117700020022700ENG.HTM),
[AS&G data list](https://jdmfsm.info/Auto/Japan/Mitsubishi/ASX/Manuals/2017/Service%20Manual%20HTML/SEARCH/2017/17/html/M117700330018200ENG.HTM),
[Inspection procedure 5 - auto stop not carried out](https://jdmfsm.info/Auto/Japan/Mitsubishi/ASX/Manuals/2017/Service%20Manual%20HTML/SEARCH/2017/17/html/M117700280025800ENG.HTM).

- **A separate AS&G-ECU decides** whether to stop or restart, and asks the engine-ECU over CAN to stop. It also
  drives the starter relay and starter cut relay for the auto start (matches the owner's find, 1640A020).
- **Auto stop is prohibited when any of these is true:** less than ~30 s since a key start; accelerator
  pressed; stopped again within ~10 s of an auto start; ~5 km/h not reached once since the start; the
  **engine-ECU sends "auto stop prohibited"**; the **A/C-ECU sends "auto stop prohibited"**; brake vacuum too
  low; an AS&G fault (engine-ECU or AS&G-ECU); driver's belt unfastened; bonnet open; **ambient temperature
  below about 0 degC**.
- **To enter auto stop:** > 3 minutes since engine start, system ON, bonnet closed, belt on, **lamps and all
  accessories OFF**, engine warmed up, ambient > 0 degC, no fault, drove >= 5 km/h, then neutral with the
  clutch released.
- **Battery:** the engine-ECU judges the battery with a **battery current sensor** and keeps flags: data
  items 152 "Check battery flag", 165 "Charging battery mode flag" (ON after a recharge, OFF within ~10 min),
  166-168 "Battery deteriorated odometer" (last three, OK = 0 km), 169 "Vehicle consumption current" (amps;
  headlamps add ~9 A). The battery life test: load to 30 +/- 2 A for 120 s, item 152 must stay OFF (5 times).
- **Indicator:** lit during auto stop; blinks for bonnet open / belt off / out of neutral during a stop;
  AS&G OFF and AS&G lamps blinking alternately = system fault.

**What this means for the owner's winter question:** in winter several blocks stack up: below ~0 degC
ambient it never stops; headlamps on (dark mornings/evenings) block it; heater/defrost can make the A/C-ECU
block it; a cold engine (short trips) blocks it; and a battery the engine-ECU judges low/"deteriorated"
blocks it. In summer none of these apply - so "worked like a charm in summer" is expected behaviour, not
necessarily a fault. A battery the car marks as deteriorated (items 166-168 not 0 km) would be the one real
problem - a dealer can read those with M.U.T.-III; our explorer may find them in the engine's 21xx data.

**The engine-ECU blocks auto stop** (sends the prohibition signal; 2017 group 13D general information,
[page](https://mmc-manuals.ru/manuals/asx/online/Service_Manual/2017/13/html/M113100010825500ENG.HTM)) when:
coolant **below about 60 degC**; vehicle current consumption above a set value; charging in **"forcible full
charge" mode**; battery discharge current above a set value; **battery judged deteriorated**; DTC P0622,
P1608 or U1004 or any MIL code; < ~30 s since start. (No numbers given for the current limits.)

**Engine-ECU (4A9) data list, battery items** (2015 group 13D,
[data list](https://mmc-manuals.ru/manuals/asx/online/Service_Manual/2015/13/html/M113115200553600ENG.HTM);
read through a summarising tool - check exact wording on the page): 118 battery current sensor learning value
(-2.5..2.5 A), 119 current sensor neutral-point learning (Completed / Not completed), 152 check battery flag
(ON = deteriorated), 164 **starter counter** (0..524,280 starts), 165 charging battery mode flag (ON during
forced full charge), 166-168 battery deteriorated odometer, 169 vehicle consumption current (A). Non-AS&G cars
show OFF/0. Other items: 1 battery volts, 5/6 intake/coolant temp, 8 MAP, 14 TPS learning, 16 ignition
advance, 17 injector time, 26/28 fuel trims, 32/33 knock retard and learning, 36 VVT phase angle, 47 fan duty,
49 purge duty, 68/69 idle learning (A/C off/on), 90 **oil pressure switch**, 105 fuel system status. No oil
temperature item. These are what M.U.T.-III shows; the same numbers likely sit in the engine's 21xx answers.

**Forced auto start** (engine restarts by itself during a stop): coolant below ~55 degC, current
consumption or battery discharge above a set value, DTC P1608. The **DC/DC converter** lifts the voltage
that drops during cranking to 12.2 V (keeps the radio alive on a restart).

**AS&G-ECU fault codes** (2017,
[DTC list](https://jdmfsm.info/Auto/Japan/Mitsubishi/ASX/Manuals/2017/Service%20Manual%20HTML/SEARCH/2017/17/html/M117700070001700ENG.HTM)):
B1301 DC/DC converter performance (probable causes include a failed battery), B1302 DC/DC converter system,
C0047 brake vacuum sensor, C1101 barometric sensor, P081D neutral switch, P0830 clutch monitoring switch,
P0833 clutch interlock switch, U0001 bus off, U0100 engine-ECU time-out, U0121 ASC-ECU time-out, U0141
ETACS time-out, U1180 meter time-out, U1201 speed signal error. These live in the AS&G-ECU, not the engine:
our app's fault check (mode 03, engine only) can't see them. Reading them would need a "read fault codes"
question to the AS&G-ECU (UDS 19 / KWP 18 - read-only, but not in our allow-list yet).

**AS&G data list items (AS&G-ECU, M.U.T.-III):** 1 starter switch, 2 IG, 4 bonnet, 5 AS&G OFF switch, 6/7
clutch switches, 8 neutral switch, 9 DC/DC converter diagnostic signal, 10 driver belt, 11 engine-ECU AS&G
failure, **12 idle stop enable (A/C-ECU)**, **13 idle stop enable (engine-ECU)**, 14 brake vacuum, 15 ambient
temperature, 16 atmospheric pressure, 17 speed, 18 accelerator, 19/20 starter relays, 21 DC/DC control, 22
idle stop enable (speed), 23 idle stop flag, 24/25 lamps, 26 idle stop disable timer (30 -> 0 s), 35 driver
door. Items 12 and 13 answer "who is blocking it" directly - the prime target for the explorer's
"what changed" scans on the AS&G-ECU.

**Coding (2018 manual):** the engine-ECU and ETACS each have an "Auto Stop & Go (AS&G): Not present /
Present" coding item; the ETACS coding has "Auto door lock/unlock: Disable" as the factory value - the
**speed-sensing auto lock exists as a coding item**, off by default (a dealer with M.U.T.-III can enable it).
[Coding list 2018](https://mmc-manuals.ru/manuals/asx/online/Service_Manual/2018/00/html/M100101500409200ENG.HTM).

**Recall (UK R/2018/347, Jan 2019; Austria/Ireland/NL the same campaign):** "Inappropriate ECU program for
battery deterioration judgement (state of charge)" - the AS&G could stop the engine with a battery too weak to
restart it. Remedy: a **software update** (~18 min at the dealer, Austria: ASX MY2011-2018, campaign from
16 Jan 2019). UK build range for the ASX: 8 June 2010 - 29 Sept 2011. RDW vehicle reports of 2011 ASX cars
list it (dated 01-01-2019) as a recall with a done/not-done status. The owner's car shows no *open* recall
at RDW (Dec 2026): most likely the update was already done. **Consequence:** after that update the car judges
the battery more strictly, so a tired battery now *blocks* auto stop rather than risking a non-restart -
which fits the owner's "no Stop & Go since the cold and short trips". Not proven; the engine-ECU's battery
flags (items 152, 166-168) would say. Sources: [OEAMTC](https://www.oeamtc.at/rueckrufaktionen/mitsubishi-kontrolle-des-auto-stop-go-systems-30819980),
[car-recalls.eu ASX](https://car-recalls.eu/common-problems/mitsubishi/asx/), CCPC Ireland notice (Dec 2018,
page no longer shows it).

## From the 2013 ASX workshop manual (read in full, Dec 2026)

Source: the 2013 Europe ASX service manual mirror at mitsubishi.automotive-manuals.com/asx-2013/ (groups 00,
13, 16, 17, 54, 55 read as text by four agents; the pages themselves aren't stored here). File names like
`M113115200553600ENG` are the manual's own page ids.

### Engine-ECU (4A9, group 13D)
- **Data list** (`M113115200553600`): see the battery items above, plus 2 engine speed / 3 target idle (idle
  targets by coolant: -20 C 1400-1600, 0 C 1200-1400, 20 C 950-1150, 40 C 850-1050, 80 C 650-850 rpm), 21 EPS
  current, 74 stop lamp switch, 76 A/C switch, 79 cranking signal, 89 brake switch, 90 oil pressure switch,
  93 A/C relay, 97 fuel pump relay, 102 starter relay; 164 **starter counter includes auto starts**.
- **Fault codes it can store** (2012 edition, index `M113115100606400`, one page per code): the list is in `FaultCausesTest`, the
  causes in `obd/FaultCauses.kt` (partly the manual's, partly general workshop knowledge; order and first checks are ours). Worth knowing: a worn catalyst is **P0421** (P0420 only in Russia); there is
  **no air flow sensor** (none of the pages names one, the mixture codes blame the pressure sensor), no fuel tank leak code and
  no EGR code; P0171 / P0172 come at **12.5% long-term trim**, up or down (or 7-25% short-term, depending on how it was started)
  with the coolant above 79 C; P0421 when the rear oxygen sensor switches more than 0.8 times as often as the front one.
- **Battery current sensor:** on the battery's negative terminal, 3 wires to the engine-ECU (5 V supply,
  earth, output), with a **battery temperature sensor** built in (DTC P0515). Output below 3.5 V =
  discharging, above = charging. DTC P1608 (circuit), P1609 (output doesn't change with the engine running).
  Neutral-point learning (M.U.T.-III, "Battery current SNSR.calibration") only after replacing the sensor or
  the engine-ECU - **not** after a plain battery swap.
- **Disconnecting the battery's negative cable deletes the AS&G backup data** (deterioration history, etc.).
  So after a battery change or a disconnect the car starts learning the battery again.
- **"Check battery flag" (152) ON means "deteriorated for AS&G purposes", not "replace now".** It's a
  Stop & Go safety judgement.
- **Smart charging:** the engine-ECU sets the alternator's target voltage by electrical load (G terminal
  control, FR field feedback). P0620 = the battery voltage stays 0.8 V under or 1.3 V over the target for 30 s
  (also set by using jump leads). So a *lower* voltage while cruising can be deliberate, not a weak alternator.
- **Fail-safe:** with P0515, P0620, P0622, P1608, P1609 or U1004 the alternator runs plain (no smart
  control) and **auto stop is prohibited**. U1004 = AS&G-ECU silent on CAN for 4 s.
- **89 engine DTCs** listed (`M113115100606400`), e.g. P0421 catalyst (Europe; P0420 Russia) - the app's
  P0420 fault from the screenshot tour is the generic code; on the owner's car it would show as P0421.
- **Freeze frame** items match standard OBD (odometer, ignition cycles, fuel status, load, ECT, trims, MAP,
  rpm, speed, advance, IAT, time since start, purge, supply volts...).

### Charging and battery (group 16 / 54A)
- Alternator (4A9): 95 A (85 A Russia). Regulated voltage spec (alternator test): 14.2-15.4 V at -20 C,
  13.9-14.9 V at 20 C, 13.4-14.6 V at 60 C, 13.1-14.5 V at 80 C.
- Battery sizes in the manual: 55D23L (48 Ah), 75D23L (52 Ah), 95D31L (64 Ah), **Q-85 (55 Ah)**, T-105 (64 Ah).
  Q-85 and T-105 are the Japanese **idling-stop (EFB) battery sizes** (our reading of the codes) - the ones
  for AS&G cars. Battery good: >= 12.4 V at rest; load test >= 9.6 V.
- Starter (4A9): 1.2 kW, **11 teeth with AS&G** (10 without) - a reinforced starter for Stop & Go.

### AS&G (group 17) and climate (group 55)
- AS&G-ECU sits with the **DC/DC converter behind the glove box** (connector C-11).
- The engine also restarts by itself above ~3 km/h (rolling), on low brake vacuum, or on request of the
  A/C-ECU/engine-ECU.
- **A/C-ECU blocks auto stop** when: outside air low, **DEF (windscreen demist) mode**, outlet temperature
  high with A/C on, a temperature setting change of 3 degrees or more, interior low, or AUTO at MAX HOT/MAX COOL.
  It forces a restart when the outlet temperature rises, DEF is left, A/C is switched on, or the setting
  changes by 3 degrees. Winter driving with demisting = no Stop & Go.

### ETACS (body computer, group 54A)
- **Customisation** (M.U.T.-III only; `M154500250160200`, default in brackets): ACC power auto cut (30 min) /
  turn signals in ACC (IG1 only) / comfort flasher (on, 0.4 s) / hazard answer-back lock:unlock (1:2) / front
  wiper (speed or rain sensitive) / after-wipe / rear wiper interval (8 s) and with reverse / auto fold mirrors
  / auto lamp sensitivity (level 3 of 5) / **coming home light (30 s)** / welcome light (small lamps) / room
  lamp delay (15 s) / headlamp auto cut (on) / interior lamp auto cut (30 min) / door unlock mode (all doors,
  or driver first) / **auto door unlock** (off; or unlock when the ignition goes to LOCK) / timer re-lock (30 s)
  / deadlock button / alarm options / keyless features.
- **No speed-sensing auto lock** exists in the ASX customisation list; the coding item "Auto door lock/unlock"
  is "Disabled" for the ASX, and the only automatic option is *unlocking* when the ignition is switched off.
  (The earlier note about enabling auto lock at the dealer is withdrawn.)
- **ETACS data list** (`M154500130051600`, ~150 items): CAN-H/L voltages, all door ajar switches (256-260),
  bonnet switch (266), lock/unlock switches, light switches and outputs (head/fog/tail/turn), wipers, brake
  fluid switch (279), reverse (289), brake switch (290), ambient temperature sensor (252), IG voltage (254).
  No speed, no battery voltage item. These are what the explorer's "what changed" scans should find in the
  ETACS's 21xx answers (open a door -> one bit flips).
- **Combination meter data list** (`M154020100083700`): speedometer, tacho, fuel gauge, **odometer**, trip A/B,
  supply voltage, every warning lamp state incl. AS&G and AS&G OFF.
- **Rain/light sensor** (on LIN): part number type **8634** (e.g. 8634A001).
- ETACS DTCs: B2350/B2351 switch levers, B16A2-B16A8 turn/tail lamps, B210A/B210B and B2353/B2354 supply low/
  high, coding codes; CAN U-codes name every ECU on the network: engine (U0100), gearbox (U0101), 4WD (U0114),
  ABS/ASC (U0121), steering sensor (U0126), EPS (U0131), ETACS (U0141), SRS (U0151), meter (U0155), A/C
  (U0164), KOS/WCM (U0168), headlamp levelling (U0181), OSS (U1000), **AS&G (U1004)**, corner sensor (U1005).

### The ASX's networks (group 54C, 2013)
- **CAN-C (powertrain, high speed):** engine-ECU, **AS&G-ECU**, ABS or ASC, EPS (power steering), steering
  wheel sensor, headlamp levelling, corner/back sensors, CVT, 4WD (the last two not on a manual 2WD).
  Terminated (~120 ohm) in the ETACS and the engine-ECU.
- **CAN-B (body):** ETACS, combination meter, SRS (airbags), heater/A/C control panel, WCM (keyless entry;
  KOS-ECU and OSS-ECU on keyless-operation cars).
- **Diagnosis CAN-C:** only the OBD port (pin 6 CAN-H, pin 14 CAN-L), wired to the **ETACS, the gateway**.
- **LIN (ETACS master):** steering column switches, driver's power window switch, rain/light sensor,
  alarm siren and sensor. The battery current sensor is wired straight to the engine-ECU (analogue).
- No CAN ids, message names or diagnostic addresses are given anywhere in the manual - the explorer has to
  find them. Candidates to answer it: engine, AS&G, ABS/ASC, EPS, steering sensor, ETACS, meter, SRS, A/C,
  WCM (and headlamp levelling / corner sensors if fitted).
- **Model code GA1W = ASX 1.6 MPI 4A92** (Europe); 5th character of the model code = gearbox (J 6MT, N 5MT,
  T CVT). M.U.T.-III system names: MPI/GDI/DIESEL, SRS-AIR BAG, ETACS, Meter, KOS&Immobi / Immobi&Keyless.

**What this means for the app:**
- The voltage "charging" check (13.5-14.8 V OK) may flag the smart alternator's deliberate low phases as
  "weak charging" (the owner saw 13.18 V). Worth softening for this car: judge charging over a drive, not one
  reading.
- A Stop & Go helper can say "blocked by: outside < 0 C / engine < 60 C / just started / demisting".
- After a battery change, Stop & Go needs time to learn the battery (backup data cleared); an EFB of the
  Q-85 size is the type to buy.

## Confirmed on the ASX

| Computer (request -> reply) | Question | Bytes | Meaning | How we know |
|---|---|---|---|---|
| 7E0 -> 7E8 | standard OBD 01 xx | - | 35 supported values (already in the app) | live since Nov 2026 |
| 620 -> 504 | 21 xx | 53 blocks (01-03, 22-26, 50-7F, B0-B6, C0, E0-EB) | body computer (ETACS): the place to look for doors, lights, pedals | explorer, 3 Dec 2026: most blocks, no session needed |
| 6A0 -> 514 | 21 xx | 23 blocks (70, A1-EF) | probably the instrument cluster; 21AD / 21BF start with the same 3 bytes, which read low byte first look like the odometer in km (to check against the dash) | explorer, 3 Dec 2026 |
| 600 -> 500 | 21 xx | 10 blocks; 17 refused with "security access needed" | immobiliser (this car has no keyless entry): the refused ones are left alone, for good | explorer, 3 Dec 2026 |
| 688 -> 511 | 21 xx | 18 blocks (10-23, 31-32, 60-61, 70-71, 80-82) | climate control | explorer, 3 Dec 2026 |
| 622 -> 484 | 21 xx | 3 blocks | steering angle sensor | explorer, 3 Dec 2026 |
| 6B0, 6E0, 758, 784, 794 | 21 xx | answered (see the report) | not named yet; 784 (KWP) may be ABS, 794 may be power steering | explorer, 3 Dec 2026 |

No computer gave its name or part number to the identification questions, and none reported fault codes
this way. Which bit in the ETACS blocks is which door or lamp is not in any manual we have: that is what
**Teach the car** (Diagnostics) finds out - it reads 620 -> 504 while the owner opens each door and switches each
light, and keeps the bits that follow. Results go in the table below once taught.

Taught on 3 Dec 2026 and again on 4 Dec 2026 (ignition on, parked; the second run added low/high beam, rear
fog and handbrake, and 30 bits that changed by themselves were left out). Bytes count from the first data
byte after the echoed id.

| Thing | ETACS bit (21 xx, byte, bit) | How we know |
|---|---|---|
| Driver's door | 217E byte 0 bit 1 (1 = shut) | taught twice; went back when shut |
| Front passenger door | 217E byte 0 bit 2 (1 = shut) | taught twice (3 and 4 Dec) |
| Rear left door | 217E byte 0 bit 4 (1 = shut) | taught twice (3 and 4 Dec) |
| Rear right door | 217E byte 0 bit 3 (1 = shut) | taught twice (3 and 4 Dec) |
| Tailgate | 217E byte 0 bit 5 (1 = shut) | taught twice (3 and 4 Dec) |
| Bonnet | 217E byte 1 bit 3 (1 = shut) | taught (the driver's door was open too, to pull the release) |
| Any door open | 2172 byte 0 bit 5; 2178 byte 2 bits 6/5/2 look like the interior lamp, 2178 byte 3 bits 6/5/2 the luggage lamp | taught, not used |
| Light switch | 2173 byte 0: bit 0 side lights (also set on low beam), bit 1 low beam (dimlicht) | taught 4 Dec, both went back; used since 4 Dec |
| Side lights (3 Dec reading) | 217A byte 0 bit 7; 2178 byte 0 bits 6/5/2 | seen 3 Dec only, not on 4 Dec: no longer used |
| High beam | 217A byte 0 bit 0 (lamp); 2173 byte 0 bit 2 and byte 1 bit 4 (stalk) | taught 4 Dec, with low beam on |
| Front fog lights | 217A byte 0 bit 1 | taught twice (4 Dec with low beam on): sure |
| Rear fog light | 217A byte 2 bit 4 (the front fog bit comes on with it) | taught 4 Dec, with low beam on |
| Indicator stalk | 2173 byte 0 bit 3 left, bit 4 right (steady) | taught twice (3 and 4 Dec) |
| Indicator lamps | 217A byte 1 bit 0 - blinks, so a reading can catch it off | lit in the hazards step and once with the right indicator; off in the left one |
| Hazards | only the lamp bit above, without a stalk bit | taught twice (3 and 4 Dec) |
| Brake pedal | 217E byte 4 bit 4 | taught twice (3 and 4 Dec) |
| Reverse gear | 217E byte 4 bit 3 | taught twice (3 and 4 Dec) |
| Front wipers | 217E byte 4 bit 5 (in both runs, went back); 2173 byte 2 bits 0/1 the stalk, 217A byte 3 bit 0 the motor? | decoded since 4 Dec, not shown yet |
| Central locking | 217E byte 2 bit 0 and byte 4 bit 6 (1 = locked) | taught 4 Dec, both went back; used since 4 Dec (2171 byte 1 bit 3, seen once on 3 Dec, wasn't seen again) |
| Driver's seat belt | - | not on the body computer (no change) |
| Handbrake | - | no change on the body computer (4 Dec): probably the instrument cluster (6A0) - Teach only reads 620 |

217C changed in many steps and often didn't go back: a timer or counter, not used.

## Decoding outlook: steering wheel and handbrake (built, not yet run on the car)

Both are read-only (21 xx on 622 -> 484 and 6A0 -> 514), parked, ignition on, engine may idle. Run from
**Diagnostics -> Teach the car -> "What to teach?"**:

- **Steering wheel (stuur):** five steps, each recorded continuously (~5-10 readings a second, tap Done when
  the step is finished): wheel straight - turn fully left - back to straight - turn fully right - back to
  straight. The first time the app also searches 21 00..21 FF on 622 for the sensor's blocks (up to a minute,
  kept afterwards). `SteeringDecode` scores every byte offset of every block (8/16 bit, both byte orders,
  signed and unsigned) on: still and the same value at each straight step, a big excursion one way for left and
  the other way for right, reached steadily. Hypothesis (i-MiEV CAN 0x236, 2007 Outlander Torque 2104 on
  7B6; unverified): 16-bit big-endian, centre 0x1000, 0.5 degree per bit, positive = left. If the winner has
  that shape those numbers are used; otherwise the scale assumes full lock = +-540 degrees (about 3.0 turns
  lock to lock - an assumption, not measured). The result and a shareable report are kept on the phone
  (the mapping is in settings backups); share the report so the field can be checked by hand.
- **Handbrake (handrem):** pull up / put down, reading the cluster 6A0 -> 514 blocks (blocks found the first
  time like above). The bit is kept as Teach step `handbrake_cluster` and shows as `Body.handbrake`.
- **Live:** once taught, `ObdManager.steeringDeg()` (left positive, null when unknown or older than 2 s;
  call `wantSteering()` while it is on screen) and `Body.handbrake` (merged into `ObdManager.body()`).
