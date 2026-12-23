# Offline road map ("DMRP" v1)

Drive Mode can draw the real road around the car (curves, lanes, junctions) from a small offline map of the
Netherlands, built from OpenStreetMap. The pack never contains anything personal: it is public map geometry,
and the app only ever *reads* it. The phone's position is used on the phone to look up roads and is never
stored, logged or sent anywhere.

```
pip install osmium numpy
python3 tools/roads/build_roads.py netherlands-latest.osm.pbf roads-nl.bin --verify
```

`.github/workflows/roads.yml` does this on any push that touches `tools/roads/**`, monthly, and on demand,
and publishes `roads-nl.bin` + `roads-nl.bin.sha256` to the **`roads` prerelease** (a prerelease so the
in-app updater, which reads `/releases/latest`, never sees it). The app downloads
`https://github.com/daand1309/Android-auto-tweaking/releases/download/roads/roads-nl.bin`.

## What is kept

Car roads: `motorway trunk primary secondary tertiary unclassified residential living_street` and their
`*_link` ramps, plus `service` roads **only when they have no `service=*` tag** (through service roads such as
industrial estates; driveways, parking aisles, alleys and drive-throughs are dropped to keep the size down).
Dropped: `area=yes`, `access=no|private` (unless `motor_vehicle=yes|designated|permissive|destination|delivery`),
`motor_vehicle=no|private`, `vehicle=no|private`, `highway=construction`, tracks, paths.

Per way: class, link, oneway (`yes`, `-1`; motorways and roundabouts are implied one-way), lanes, width (dm),
maxspeed (km/h; `NL:urban` = 50, `NL:rural` = 80, `NL:motorway` = 100), roundabout, bridge, tunnel, layer.

### Speed limits, widths and lanes from Rijkswaterstaat (`--speeds`, `--widths`, `--lanes`)

Where OSM has no `maxspeed`, `width` or `lanes`, `build_roads.py` fills it in from Rijkswaterstaat's road features
database (Wegkenmerkendatabase, WKD, CC-0), newest of each under
`https://downloads.rijkswaterstaatdata.nl/wkd/geogegevens/GeoPackage/`:

| flag | file | what is used |
|---|---|---|
| `--speeds` | `Maximum%20snelheden/<dd-mm-yyyy>.zip` → `Snelheden.gpkg` (monthly) | `MAXSHD` where `BETRWBHEID` is 100%, no `BEGINTIJD` (all day), carriageway `BST_CODE`; `KENM_RICHT` H/T = one direction |
| `--widths` | `Wegbreedte/<dd-mm-yyyy>/WKD_WEGBRDTV2.gpkg` | `BREEDTE` (measured from the BGT) rated `zeer betrouwbaar` / `betrouwbaar`; the median along the road |
| `--lanes` | `Rijstroken/<dd-mm-yyyy>/WKD_RIJ_DG_STR.gpkg` | `RIJSTRKN`, the through lanes of the carriageway |

The width and lane tables also hold cycle paths and don't say which is which: only sections (`WVK_ID`) the speed
table calls carriageways are used, so `--widths` / `--lanes` need `--speeds`. OSM's own value always wins.
`wkd.py` does the matching: both sides sampled every 8 m; an OSM road takes a value when at least half its samples
(ends left out: junctions) lie within 7 m of a WKD line running the same way (25 degrees; one-way limits only for that
direction) and, for speeds and lanes, three quarters of those agree. The build log reports how often the WKD agrees
with OSM where both have a value. `pip install scipy` (k-d tree); RD to WGS84 by the usual polynomial (~1 m). The
workflow downloads the three files and builds without any it can't get. Self-test: `python3 tools/roads/test/test_wkd.py`.

## File format

Little-endian. `varint` = unsigned LEB128, `zigzag(n) = (n << 1) ^ (n >> 63)`. The same text is in the
Kotlin reader, `RoadPack.kt`.

```
Header, 48 bytes
   0  char[4] magic "DMRP"
   4  u32     version = 3 (2: no street names; 1: also no u8 X / u8 Y and arrows; the app reads all three)
   8  u32     build date, yyyymmdd
  12  i32     bbox min lat   (1e-6 deg)
  16  i32     bbox min lon
  20  i32     bbox max lat
  24  i32     bbox max lon
  28  u32     tile height, 1e-6 deg of latitude  (10000 = 0.010 deg, ~1.1 km)
  32  u32     tile width,  1e-6 deg of longitude (15000 = 0.015 deg, ~1.0 km at 52 N)
  36  u32     tile count
  40  u32     way count (distinct ways)
  44  u32     reserved, 0
Tile index: tileCount x 12 bytes, sorted ascending by key
  u32 key    = (row << 16) | col       row = floor(lat / tileLat), col = floor(lon / tileLon)   (both >= 0)
  u32 offset of the tile blob from the start of the file
  u32 length of the tile blob
Tile blob
  varint nNames                        (version 3) the tile's street names, each once:
  nNames x (varint byteLength, UTF-8)  the name, else the road number (ref); 48 characters at most
  varint nWays
  nWays x:
    varint idDelta     way id minus the previous way's id in this tile (the first: the id itself)
    u8  A              bits 0-3 class: 0 motorway 1 trunk 2 primary 3 secondary 4 tertiary
                                      5 unclassified 6 residential 7 living_street 8 service
                       bit 4 link   bit 5 roundabout   bit 6 bridge   bit 7 tunnel
    u8  B              bits 0-1 oneway: 0 no, 1 along the drawing direction, 2 against it (oneway=-1)
                       bits 2-4 layer + 4 (0..7)
                       bit 5 has lanes, bit 6 has width, bit 7 has maxspeed
    [u8 lanes]         if B bit 5
    [varint width dm]  if B bit 6
    [u8 maxspeed]      if B bit 7
    u8  X              (version 2) lane paint: bit 0 turn arrows forward follow, bit 1 backward follow,
                       bits 2-3 cycle lane right (0 none, 1 lane, 2 shared/suggestion), bits 4-5 cycle lane left,
                       bit 6 bus lane right, bit 7 bus lane left    (right / left of the drawing direction)
    u8  Y              (version 2) bit 0 hard shoulder right, bit 1 left
    [u8 n, n x u8]     if X bit 0: turn:lanes forward, lanes left to right in the direction of travel; each
                       1 left, 2 through, 4 right, 8 reverse, 16 merge left, 32 merge right
    [u8 n, n x u8]     if X bit 1: the same backward
    varint name        (version 3) 1-based index into the tile's names, 0 = no name
    varint nPoints     (>= 2)
    varint zigzag(lat0 - row * tileLat), varint zigzag(lon0 - col * tileLon)        first point
    (nPoints - 1) x ( varint zigzag(dLat), varint zigzag(dLon) )                    from the previous point
```

A way that crosses tile borders is stored whole in every tile it touches (it has the same id in each), so a
lookup never needs a neighbouring tile. Way ids are indices in build order and change with every build.
`--verify` re-reads the file with the Python reader in this script and checks tile order, offsets, stray bytes
and that a sample of ways round-trips exactly and stays within the tolerance of the source geometry.

## Size

Rule of thumb from the stored data (~4 bytes per simplified point, ~12 bytes per way, ~10 % of ways in two
tiles): a Netherlands extract of roughly 1.2 million kept ways with ~6 simplified points each is about
35 to 50 MB. The build prints the real figures per class.

## Tests

`tools/roads/test/make_test_osm.py` writes `roads-test.osm` (an invented T-junction, a left curve, a dual
carriageway across tile borders, a roundabout, a `oneway=-1` road and five roads the filter must drop). The
committed `app/src/test/resources/roads-test.bin` is its output:

```
python3 tools/roads/build_roads.py tools/roads/test/roads-test.osm app/src/test/resources/roads-test.bin \
    --date 20261203 --index flex_mem --verify
```

If you change the format or the filter, regenerate it and the Kotlin tests (`roads/*Test.kt`) will tell you what moved.

Map data (c) OpenStreetMap contributors, ODbL. Speed limits, widths and lanes where OSM has none: Rijkswaterstaat WKD, CC-0.

## Traffic lights ("DMTL" v1)

`build_signals.py` writes `signals-nl.bin` (a few hundred KB) from the same extract: **where** the traffic lights
on car roads stand, for Drive Mode's stop line, pole and "next light in 120 m" chip. Their live state (red / green,
countdowns) is not in it and cannot be: in the Netherlands that data goes from the smart traffic lights (iVRI)
through UDAP only to certified, contracted service providers.

Kept: nodes with `highway=traffic_signals`, or `crossing=traffic_signals` (kind 1, a pedestrian crossing), that
lie on a car road (the road pack's classes). Lights on cycle paths and footways, and nodes on no way, are dropped.
`traffic_signals:direction=forward|backward` (or `direction=`) becomes the bearing of travel the light is for,
from the way's direction at that node; otherwise 255 (every direction).

```
python3 tools/roads/build_signals.py netherlands-latest.osm.pbf signals-nl.bin --verify
```

Little-endian: `"DMTL"`, u32 version 1, u32 build date (yyyymmdd), u32 count, u32 reserved; then `count` x
10 bytes sorted by latitude: i32 lat, i32 lon (1e-6 deg), u8 kind (0 junction, 1 pedestrian crossing),
u8 facing (1.5 degree steps clockwise from north, 0..239; 255 = any). The Kotlin reader is `SignalPack.kt`.
Test scene: `test/make_signals_test_osm.py` -> `test/signals-test.osm` -> `app/src/test/resources/signals-test.bin`
(CI checks the committed one matches).

## Road markings ("DMMK" v1)

`build_markings.py` writes `markings-nl.bin` the same way as the traffic lights (same layout, magic `"DMMK"`):
the painted points OSM knows on car roads. Kind 0 zebra crossing (`crossing=zebra|marked`, `crossing_ref=zebra`,
`crossing:markings=zebra|yes|ladder`; not at traffic signals), 1 give way (`highway=give_way`: shark's teeth),
2 stop (`highway=stop`: a stop line); facing from `direction=` like the lights. The lanes' paint (turn arrows,
cycle / bus lanes, hard shoulders) is per way in `roads-nl.bin` v2. The app also paints shark's teeth on every way
onto a roundabout (always there in the Netherlands) unless the map has a give way there. Not in open data: solid
versus dashed lines and exact paint positions, so lane lines stay laid out from the lane count.

```
python3 tools/roads/build_markings.py netherlands-latest.osm.pbf markings-nl.bin --verify
```

## Cycle paths (`cycleways-nl.bin`, the road pack's layout with magic "DMCP")

`build_roads.py --cycleways` writes the separate cycle paths (fietspaden) in the road pack's own format (v2), magic
`"DMCP"` so a road reader never takes it for roads: `highway=cycleway`, and `path`/`footway`/`bridleway`/`track` with
`bicycle=designated`; private ones dropped; every way class 9 (`cycleway`), its width when mapped. The road map itself
never has them (a car isn't matched to a fietspad). The app draws them as a dark red strip beside the road
(`RoadAhead.cyclePathsAround`, within 140 m), setting "Cycle paths".

```
python3 tools/roads/build_roads.py netherlands-latest.osm.pbf cycleways-nl.bin --verify --cycleways
```

## Sidewalks (`sidewalks-nl.bin`, the road pack's layout with magic "DMSW")

`build_roads.py --sidewalks` writes the mapped sidewalks (stoepen) in the road pack's format, magic `"DMSW"`:
`highway=footway|path` with `footway=sidewalk`; `access=private|no` and areas dropped; every way class 10 (`sidewalk`),
its width when mapped. The app draws them as pale strips (1.8 m without a width) beside the road
(`RoadAhead.sidewalksAround`, within 140 m, drawn within 90 m), setting "Sidewalks".

```
python3 tools/roads/build_roads.py netherlands-latest.osm.pbf sidewalks-nl.bin --verify --sidewalks
```

## Road surfaces (`surfaces-nl.bin`, "DMSF" v1)

The real outline of every road, brick street, cycle path, pavement, parking bay, driveway and traffic island, from the BGT
(Basisregistratie Grootschalige Topografie, Kadaster / PDOK, CC-0), with what runs along each side of a road: a kerb, or
the line that belongs to its speed limit. `build_surfaces.py` describes the format. Only the Rust scene reads it
(`rust/engine/src/pack.rs`, `surface.rs`), setting "Roads as they really are"; where it has nothing the roads are drawn by
their width. A job of its own in `roads.yml`: the download is 7 GB.

```
tools/roads/fetch_bgt.sh bgt.zip ["POLYGON((x y, ...))" in RD metres, for a part of the country]
python3 tools/roads/build_surfaces.py bgt.zip surfaces-nl.bin --roads roads-nl.bin --verify
```

## Car parks (`parking-nl.bin`, the buildings pack's "DMRB" v1)

`build_buildings.py --parking` keeps the outlines of `amenity=parking` areas at ground level (not
`parking=underground|multi-storey|rooftop`, not ones that are also a `building`, not `layer` < 0), height 0, in exactly
the buildings pack's format, so the app reads it with `BuildingPack`. Drive Mode draws them flat under the roads.

## Garages with live free spaces (`garages-nl.txt`, "DMGA" v1)

`build_garages.py` reads the RDW's open parking data (SPDP v2, `https://npropendata.rdw.nl/parkingdata/v2/`) and keeps
the public garages / P+R sites that publish live free spaces and updated them in the last 14 days. UTF-8 text:

    DMGA<TAB>1<TAB>yyyymmdd<TAB>count
    id<TAB>latE6<TAB>lonE6<TAB>capacity<TAB>name

The car entrance's position, the capacity and a short name only (no operator, address or contact details). The app
asks `.../v2/dynamic/<id>` for the (at most 3) garages within 1.5 km, every 2 minutes. `--self-test` checks the
parsing offline.
