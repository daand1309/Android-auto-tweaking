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

Geometry is quantised to 1e-6 degree (~0.11 m) and simplified with Douglas-Peucker at 1 m in a local metric
projection. A node that is shared with another way (a junction) is **never removed**, so connected roads keep
the identical end point and the app finds junctions by comparing coordinates exactly.

Location index: `osmium` `sparse_file_array` (on disk, ~16 bytes per node, ~5 GB of scratch for the whole
Netherlands) rather than RAM, so the build fits a 7 GB runner. A node missing from the extract
(`location.valid()` false) only drops that point.

## File format

Little-endian. `varint` = unsigned LEB128, `zigzag(n) = (n << 1) ^ (n >> 63)`. The same text is in the
Kotlin reader, `RoadPack.kt`.

```
Header, 48 bytes
   0  char[4] magic "DMRP"
   4  u32     version = 1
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

Map data (c) OpenStreetMap contributors, ODbL.
