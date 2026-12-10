# Surroundings in Drive Mode: water and grass, trees, sidewalks

Part 1 of 3 (owner, 10 Dec 2026). Part 2: zoom out, from 3D into a bird's-eye map. Part 3: shops and places
(OpenStreetMap, not Google: Google's places may only be shown on Google's own map, which doesn't work reliably
under the owner's MicroG). Each part gets its own design.

## Why

Owner: "I'm missing reference points on the map, it's very unclear where the car is driving on a quick glance -
maybe add trees? Sidewalks?" They chose all three: water and grass, trees, sidewalks. Today Drive Mode shows grey
roads, see-through buildings, car parks and cycle paths, and a quick look doesn't match the view through the
windscreen. Success: at a glance the picture matches what's outside, for example the canal on the left, the trees
along the right and the grass verge.

## Goals

- **Water and grass areas** near the road, flat on the ground. Water: canals, ditches, ponds, rivers and lakes.
  Green: grass, verges, parks, meadows, woods.
- **Trees:** single trees, plus rows of trees, standing beside the road.
- **Sidewalks:** the separately mapped ones, as pale strips beside the road.
- Each one has its own switch on the Drive Mode settings page (default on), and its map downloads by itself on
  Wi‑Fi like the other maps.
- Drive Mode stays as smooth as it is now (1.460 bench at 04_junction: 16/27 ms). Every layer is measured in
  RoadBench (Noordwijk + Leiden), with its own `SKIP_*` row in the cost table.

## Non-goals

- Sidewalks guessed from the roads. They would be wrong on country roads, which defeats the point.
- Sidewalks from `sidewalk=*` tags on roads: that would need a road-pack v4. It may come later.
- Tree species, sizes or seasons. Every tree looks the same.
- Fields and farmland (`landuse=farmland`): they cover most of the countryside and add bytes without adding
  reference points.

## Anti-goals

- Anything that makes Drive Mode laggy again.
- Clutter that hides the road or the car: everything stays under the road and the car, and fades with the oval.
- Drawing things that aren't there.

## Approaches (owner picked A)

- **A. Three separate small maps, each built like an existing one (picked).** Trees as a point map (like the
  traffic lights), sidewalks as a path map (like the cycle paths), and water and grass as an area map (like the car
  parks). Each has its own switch, and if one build fails the others still publish.
- **B. One combined "surroundings" map.** This means a new format, and one failure would block all three.
- **C. Sidewalks guessed from the roads.** This was rejected (see the non-goals).

## Design

### Data, built monthly in `roads.yml` (each step continue-on-error, published to the `roads` prerelease)

1. **`land-nl.bin`**: `build_buildings.py --land`, in the DMRB format. The height byte holds the kind:
   1 = water, 2 = grass/green, 3 = wood.
   - **Sources:** `natural=water`, `waterway=riverbank`, `landuse=basin|reservoir` (water);
     `landuse=grass|meadow|village_green|recreation_ground`, `leisure=park|garden(public)`, `natural=grassland`
     (green); `landuse=forest`, `natural=wood` (wood).
   - **Assembly:** areas come from closed ways and from multipolygon relations, via osmium's area assembler (the
     buildings builder reads ways only). Big lakes and rivers are clipped to the map tiles, so each tile stores only
     its own piece. The 60-point limit applies per piece, after clipping. Holes (islands) are dropped.
   - **Lines:** ditches and canals mapped only as lines (`waterway=ditch|drain|canal|river|stream`, not in a tunnel
     or culvert) become strips of water. The width comes from `width`, else ditch/drain 2 m, stream 3 m, canal
     12 m, river 25 m.
   - **Kept:** pieces within 150 m of any car road only, to keep the file small. Estimate 40–80 MB.
2. **`trees-nl.bin`**: point layout like `build_markings.py`, new magic "DMTR", kind 0 = tree. Sources:
   `natural=tree`, plus a point every 8 m along `natural=tree_row`. Estimate 10–15 MB.
3. **`sidewalks-nl.bin`**: `build_roads.py --sidewalks`, in the road-pack layout like the cycle paths, magic
   "DMSW", class 10. Sources: `footway=sidewalk` and `highway=footway` with `footway=sidewalk`; private ways are
   dropped. Estimate 5–10 MB.

### App

- **Stores** (autoInstall on Wi‑Fi): `LandPackStore` (the BuildingPack reader with kinds), `TreePackStore`,
  `SidewalkPackStore`. Remember the peek rule: when a format goes up, raise the peek with the reader.
- **Data near the car:** `RoadAhead.compute(...)` gets `land`, `trees` and `sidewalks` sources, giving
  `Result.land` (≤ 200 m, max 150 pieces), `Result.trees` (≤ 120 m, max 300) and `MarksAround.sidewalk` (strips at
  their width or 1.8 m, ≤ 140 m), all in the car's frame like the car parks.
- **Drawing order** in `DriveCar3DView.drawRoadShifted`, from the bottom up: land (water, then green, then wood,
  each one `unionGround` + `drawFaded`), car parks, cycle paths, sidewalks, roads, and the rest. Each layer is
  posed and culled with `Posed` and `mayShow`, and has its own `*_DRAW_M`: land 150, sidewalks 90.
- **Colours** (calm, dark, under the road's `#24282E`):
  - water: dark blue-grey `#14222E`, with a faint lighter edge
  - green: `#16221A`
  - wood: `#132019`
  - sidewalk: `#2C3036`, a little paler than the road
- **Trees:** drawn with the camera (like the signs and the traffic lights), standing up.
  - Each tree is a thin trunk (1.2 m) under a soft round crown (radius 2.2 m, 3.5 m up), with a dark green crown
    `#1E3324` and a slightly lighter top.
  - They fade with the buildings' oval, nearest drawn last, and none within 6 m of the car.
  - All trees go into one path per paint (crowns, trunks), so there are only two draws.
- **Settings:** "Water and green areas", "Trees along the road" and "Sidewalks" (`Prefs.landAreas`,
  `Prefs.trees`, `Prefs.sidewalks`), each showing its download status like the other maps.
- **Bench:** RoadBench fetches all three, adds columns (land, trees, sidewalk) and `SKIP_LAND`, `SKIP_TREES` and
  `SKIP_SIDEWALK` rows. Pictures are checked in Noordwijk (dunes, canals) and Leiden (canals, trees).
- **Tests:**
  - `make_*_test` fixtures and pack tests for each reader (land kinds, a lake clipped across two tiles, a ditch
    line as a strip, tree rows sampled, a sidewalk strip).
  - A `RoadAhead` test that land, trees and sidewalks land in the car's frame and are limited by distance.

### Privacy

Public OSM map data only. Nothing about the car or its position is sent; the maps download whole.

## Left to the builder

The exact draw distances and maximum counts (tuned on the bench), the crown's shading, how far apart the samples
along a tree row are (8 m as a start), and the line-water default widths.
