# Surroundings (water and green, trees, sidewalks) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Drive Mode shows water, green areas, trees and sidewalks around the car, each from its own monthly map.

**Architecture:** Three new map files built in `roads.yml`, each in an existing format, each with its own store, switch
and draw layer. Land areas reuse the buildings pack (DMRB, height byte = kind). Trees reuse the traffic-lights point
pack (new magic "DMTR"). Sidewalks reuse the road-pack layout (new magic "DMSW", like the cycle paths). Everything flows
the way the car parks / cycle paths already do: `MapRoad.start` → `RoadTracker` → `RoadAhead.compute` → `Result` →
`RoadAround` → `DriveCar3DView.roadGeometry` (`Posed`) → `drawRoadShifted` (`unionGround` + `drawFaded`).

**Tech Stack:** Kotlin (Android, Robolectric unit tests), Python 3 + pyosmium 4.3 + shapely 2.2.0 (builders), GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-10-surroundings-design.md`

## Global Constraints

- Hard rules in `CLAUDE.md` hold: public OSM data only; nothing about the car or its position is logged or sent.
- Commit trailer from the session's attribution reminder; push only to `claude/android-auto-driving-music-0woij0`.
- Full check before each commit: `./gradlew -q --offline -Dorg.gradle.jvmargs=-Xmx2g compileDebugKotlin compileDebugAndroidTestKotlin testDebugUnitTest lintDebug`.
- Every pack: `peek` accepts exactly the versions the reader accepts (the 1.452 lesson).
- Colours: water `#14222E` (faint lighter edge `#1C2E3C`), green `#16221A`, wood `#132019`, sidewalk `#2C3036`, tree crown `#1E3324` (top `#26402D`), trunk `#2A2622`.
- Distances: land kept in pack only within 150 m of a car road; `Result.land` ≤ 200 m, max 150 pieces; `LAND_DRAW_M` 150;
  trees ≤ 120 m, max 300, none within 6 m of the car; sidewalks ≤ 140 m, strip at `width` or 1.8 m, `SIDEWALK_DRAW_M` 90.
- Tree shape: trunk 1.2 m tall; crown circle radius 2.2 m centred 3.5 m up; tree rows sampled every 8 m.
- Line water widths when `width` is missing: ditch/drain 2 m, stream 3 m, canal 12 m, river 25 m.
- Settings text (EN / NL): "Water and green areas" / "Water en groen"; "Trees along the road" / "Bomen langs de weg";
  "Sidewalks" / "Stoepen". Prefs `landAreas`, `trees`, `sidewalks` (default true) + `landCheckedAt`, `treesCheckedAt`, `sidewalksCheckedAt`.
- Draw order (bottom → top): water, green, wood, car parks, cycle paths, sidewalks, roads around, route, paint. Trees: with the signs (camera, upright).
- Smoothness: RoadBench 04_junction must stay within ~20% of 1.460 (16/27 ms); each layer gets a `SKIP_*` bit and row.

## Review Focus

1. A lake far bigger than one tile (IJsselmeer) — expect only the pieces of the tiles near the car, never the whole lake; test: a lake across two tiles yields one piece per tile.
2. A ditch mapped as a line in a culvert/tunnel — expect it dropped; test in the builder fixture.
3. A tree standing on the road itself (mapped badly) or right next to the car — expect none within 6 m of the car; test in `RoadAheadSurroundingsTest`.
4. Phone with the old app reading a newer pack — expect "not installed", no crash; covered by peek/reader version tests per pack.
5. Many trees in a park (hundreds within 120 m) — expect the nearest 300 only; test the cap.

---

### Task 1: Land pack builder (`--land`)

**Files:**
- Modify: `tools/roads/build_buildings.py` (new `--land` and `--near ROADS_BIN` options, `LAND_KINDS`, area reading via `with_areas()`, tile clipping, line-water strips)
- Create: `tools/roads/test/make_land_test_osm.py` → `tools/roads/test/land-test.osm`
- Create: `app/src/test/resources/land-test.bin` (built from the fixture with `--date 20261210 --index flex_mem`)
- Modify: `.github/workflows/roads.yml` (self-test `cmp` like parking; "Build land-nl.bin" step, continue-on-error, after roads-nl.bin; publish + notes)

**Interfaces:**
- Produces: `land-nl.bin` in DMRB v1; per polygon the height byte = kind: `1` water, `2` green, `3` wood.

- [ ] **Step 1:** Write `make_land_test_osm.py` producing: a pond (closed way `natural=water`), a park (`leisure=park`), a wood multipolygon relation, a lake polygon spanning two tiles (tile 10000 × 15000 µdeg), a ditch line (`waterway=ditch`, no width), a canal line with `width=8`, a ditch line with `tunnel=culvert`, a far meadow > 150 m from the one road, and one `highway=residential` road (for `--near`).
- [ ] **Step 2:** Implement in `build_buildings.py`:
  - `LAND_KINDS(tags) -> int | None` per the spec's tag lists.
  - `read_land(path, index, near_cells)` using `osmium.FileProcessor(...).with_areas()` for areas (outer rings only), plus ways for line water (buffer with shapely `LineString.buffer(w/2, cap_style="flat")` in a local metric frame; lines first cut into ≤ 200 m pieces).
  - Clip every polygon to each tile box it touches (shapely `intersection`), then simplify (0.5 m, 60-point limit per piece as today), drop pieces < 30 m².
  - `--near roads-nl.bin`: build a set of 150 m grid cells around every car-road point (`build_roads.read_pack`); keep a piece only if its bbox touches a road cell or a neighbouring one. Without `--near`, keep all (the fixture can still use the road in the fixture via a second run).
- [ ] **Step 3:** Run `python3 tools/roads/build_buildings.py tools/roads/test/land-test.osm /tmp/.../land-test.bin --land --date 20261210 --index flex_mem --verify` — expect: pond kind 1, park kind 2, wood kind 3, the lake as 2 pieces (one per tile), both lines as kind 1 strips, culvert dropped. Print a per-kind count and assert it in the script's `--verify` (counts: water ≥ 4 incl. 2 lake pieces, green 2 (park + far meadow without `--near`), wood 1).
- [ ] **Step 4:** Copy to `app/src/test/resources/land-test.bin`; add the workflow self-test `cmp` and the build step (`--land --near dist/roads-nl.bin --verify`), publish `land-nl.bin` + sha256, notes mention water/green.
- [ ] **Step 5:** Commit.

### Task 2: Land in the app

**Files:**
- Modify: `app/src/main/java/com/daand/drivemusic/roads/BuildingPack.kt` (`val Building.kind: Int get() = Math.round(heightM * 2)`)
- Modify: `roads/RoadPackStore.kt` (`object LandPackStore : MapPackStore<BuildingPack>("land-nl.bin", "water and green map")`, `wanted = realRoad && landAreas`, autoInstall)
- Modify: `Prefs.kt`, `App.kt` (maybeUpdate), `drive/MapRoad.kt` (open in `start()` like parking), `roads/RoadTracker.kt` (pass `land`)
- Modify: `roads/RoadAhead.kt` (`compute(..., land: BuildingSource? = null)` → `Result.land: LandAround`; `LAND_RADIUS_M 200.0`, `MAX_LAND 150`)
- Create: `roads/LandAround.kt` (`class LandAround(val water: List<FloatArray>, val green: List<FloatArray>, val wood: List<FloatArray>)` + `NONE`, `count`)
- Modify: `drive/RoadAround.kt` (`val land: LandAround = LandAround.NONE`), `DriveModeActivity.kt` (pass `map?.land`)
- Modify: `DriveCar3DView.kt` (`RoadGeo.land`, three `Posed`, `LAND_DRAW_M 150f`, paints `WATER_COLOR`/`WATER_EDGE_COLOR`/`GREEN_COLOR`/`WOOD_COLOR`, draw first in `drawRoadShifted` behind `SKIP_LAND = 256`; `SKIP_ALL` used by the bench becomes 0xFFFF)
- Modify: `MainActivity.kt` (switch + `mapPackRows(LandPackStore, ...)` under car parks)
- Modify: `app/src/androidTest/.../RoadBench.kt` (fetch LandPackStore, pref on, "land" column = `r?.land?.count`, cost row "no water/green")
- Test: `app/src/test/java/com/daand/drivemusic/roads/LandPackTest.kt`, `RoadAheadSurroundingsTest.kt` (new)

**Interfaces:**
- Consumes: `land-test.bin` (Task 1).
- Produces: `LandAround`, `RoadAhead.Result.land`, `DriveCar3DView.SKIP_LAND`.

- [ ] **Step 1:** `LandPackTest`: `kindsReadBack` (fromBytes(land-test.bin) → near the pond: one kind 1; park kind 2; wood kind 3), `aLakeIsOnePiecePerTile` (two kind-1 pieces whose points lie each inside its own tile), `peekMatchesReader` (peek(version) in 1..MAX).
- [ ] **Step 2:** `RoadAheadSurroundingsTest.landLandsInTheCarFrame`: with the test road pack + land-test.bin, compute at the road → `land.water` non-empty, every point within 200 m + piece size, and the far meadow absent when > 200 m.
- [ ] **Step 3:** Run both — fail.
- [ ] **Step 4:** Implement the files above.
- [ ] **Step 5:** Run the full check — pass. Commit.

### Task 3: Trees

**Files:**
- Create: `tools/roads/build_trees.py` (based on `build_markings.py`'s record writer: magic "DMTR", v1, kind 0, facing 255; `natural=tree` nodes + `natural=tree_row` ways sampled every 8 m)
- Create: `tools/roads/test/make_trees_test_osm.py` → `trees-test.osm`; `app/src/test/resources/trees-test.bin`
- Modify: `.github/workflows/roads.yml` (self-test cmp, build step, publish)
- Modify: `roads/SignalPack.kt` (`object TreePack { const val MAGIC = "DMTR"; open/fromBytes/peek }` like `MarkingPack`)
- Modify: `roads/RoadPackStore.kt` (`TreePackStore`), `Prefs.kt`, `App.kt`, `drive/MapRoad.kt`, `roads/RoadTracker.kt`
- Modify: `roads/RoadAhead.kt` (`compute(..., trees: SignalSource? = null)` → `Result.trees: FloatArray` x,y pairs in the car frame, nearest 300 within 120 m, none within 6 m, sorted far → near; `TREES_M 120.0`, `MAX_TREES 300`, `TREE_CLEAR_M 6.0`)
- Modify: `drive/RoadAround.kt` (`val trees: FloatArray`), `drive/MapRoad.kt` (`fun trees(r, pose, drivenM): FloatArray` moved by the pose into a reused buffer)
- Modify: `DriveCar3DView.kt` (`drawTrees(canvas, dst, frame, alpha)` next to `drawSigns`; per tree `project3` base, trunk top 1.2 m and crown centre 3.5 m + radius by projecting a point 2.2 m higher; skip when crown < 2 dp; trunks into one path drawn with `TRUNK_COLOR`, crowns into one path drawn via `drawFaded` with the buildings' oval (`fadeM` set as in `drawBuildings`, solid 0.4); `SKIP_TREES = 512`)
- Modify: `MainActivity.kt` (switch + map rows), RoadBench ("trees" column, "no trees" row)
- Test: `roads/TreePackTest.kt`, `RoadAheadSurroundingsTest` (add)

**Interfaces:**
- Consumes: `SignalSource.signalsNear(lat, lon, radiusM)`.
- Produces: `TreePack`, `TreePackStore`, `RoadAhead.Result.trees`, `DriveCar3DView.SKIP_TREES`.

- [ ] **Step 1:** Fixture: 3 single trees (one on the road's centre line, one 4 m off it, one 20 m off), a 40 m tree row, 400 trees in a park grid 30–100 m from the road.
- [ ] **Step 2:** `TreePackTest.rowsAreSampled` (the 40 m row gives 6 points ±1), `peekMatchesReader`.
- [ ] **Step 3:** `RoadAheadSurroundingsTest.treesNearestCappedAndClearOfTheCar` (with the car on the road at the single trees: size ≤ 600 floats, none within 6 m, list ordered far → near).
- [ ] **Step 4:** Run — fail. Implement. Run full check — pass. Commit.

### Task 4: Sidewalks

**Files:**
- Modify: `tools/roads/build_roads.py` (`--sidewalks`: magic `b"DMSW"`, class 10 `SIDEWALK_CLASS`; keep `footway=sidewalk` on `highway=footway|path`, drop `access=private|no`; reuse the cycleways writer)
- Modify: `tools/roads/test/make_test_osm.py` (add two sidewalks beside the test road, one private) → regenerate `roads-test.osm`; new `app/src/test/resources/sidewalk-test.bin`; check `roads-test.bin` / `cycle-test.bin` are unchanged (`cmp`) or regenerate them in the same commit
- Modify: `.github/workflows/roads.yml` (self-test cmp, build step, publish)
- Modify: `roads/RoadPack.kt` (`const val SIDEWALK_MAGIC = "DMSW"`; peek/open accept it), `roads/RoadPackStore.kt` (`SidewalkPackStore`), `Prefs.kt`, `App.kt`, `drive/MapRoad.kt`, `roads/RoadTracker.kt`
- Modify: `roads/Markings.kt` (`MarksAround.sidewalk`, counted), `roads/RoadAhead.kt` (`compute(..., sidewalks: RoadSource? = null)`; `sidewalksAround` = `cyclePathsAround` with width default 1.8 m, ≤ 140 m)
- Modify: `DriveCar3DView.kt` (`markPosed` grows to 7, `SIDEWALK_DRAW_M 90f`, `SIDEWALK_COLOR`, drawn after the cycle paths; `SKIP_SIDEWALK = 1024`)
- Modify: `MainActivity.kt`, RoadBench ("walk" column, "no sidewalks" row)
- Test: `RoadPackTest.sidewalkPackReads`, `MarkingsTest.sidewalksBesideTheRoad`

**Interfaces:**
- Consumes: `RoadSource`, `MarkBuilder.strip` (as the cycle paths).
- Produces: `MarksAround.sidewalk`, `SidewalkPackStore`, `DriveCar3DView.SKIP_SIDEWALK`.

- [ ] **Step 1:** Tests: `sidewalkPackReads` (2 ways kept, the private one not; magic DMSW), `sidewalksBesideTheRoad` (strips within 140 m, half-width 0.9 m without a width tag).
- [ ] **Step 2:** Run — fail. Implement. Full check — pass. Commit.

### Task 5: Ship and measure

**Files:** `CLAUDE.md` (a "Surroundings" entry: packs, magics, kinds, colours, switches, bench rows), `docs/HOW_IT_WORKS.md` (one paragraph).

- [ ] **Step 1:** Push; wait for CI (build, unit, emulator, release). Trigger `roads.yml` (workflow_dispatch) so the three maps publish; confirm `land-nl.bin`, `trees-nl.bin`, `sidewalks-nl.bin` are in the `roads` prerelease with sizes in the estimate.
- [ ] **Step 2:** Re-run the emulator job (or the next push) so RoadBench fetches them; read `bench.txt` + `leiden.txt`: land/trees/walk columns non-zero in Noordwijk and Leiden, 04_junction within ~20% of 16/27 ms; look at `bench_*.png` / `leiden_*.png` (water blue, green, trees upright, sidewalks pale).
- [ ] **Step 3:** If a layer costs too much, lower its distance / cap and re-measure. Then PushNotification "Bijrijder 1.<run> is out - open the app to update".
