# Mitsubishi ASX - what we know about talking to its computers

Working notes for Drive Music's car explorer and anything built on it. The car: Mitsubishi ASX 1.6 MIVEC
(4A92 petrol, manual), first generation (platform "GA", sold 2010-2023; also RVR / Outlander Sport). OBD
adapter: Vgate ELM327 v2.3 ("Android-Vlink"), CAN 11-bit 500 kbit/s (ISO 15765-4). Keep this file up to
date: add what the explorer reports and what each value turned out to mean.

**Status: nothing below is confirmed on the ASX yet.** Everything comes from sister models or forums. The
first explorer report will tell which of it holds.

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
roof rails, tow bar, halogen headlights. Reference photos are of an identical car (not stored in the project;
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

**Speed-sensing auto lock on the ASX:** not documented anywhere we found. If the ETACS has it, it's a coding
item (off from the factory in many EU cars). The explorer can't change it; a dealer can. Ask at the next
service.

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

## Confirmed on the ASX

| Computer (request -> reply) | Question | Bytes | Meaning | How we know |
|---|---|---|---|---|
| 7E0 -> 7E8 | standard OBD 01 xx | - | 35 supported values (already in the app) | live since Nov 2026 |

*(fill in from explorer reports)*
