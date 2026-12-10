#!/usr/bin/env python3
"""
Writes roads-test.osm: a small invented scene for the road-pack tests (nothing here is a real place).

Local metres (x east, y north) around ORIGIN; the Kotlin tests use the same ORIGIN and the same flat
conversion (111195 m per degree of latitude, scaled by cos(lat) for longitude).

  CURVE   tertiary-ish "secondary" two-way road: east along y=0 from x=-400 to 0, then a left curve (R=150 m)
          to (150,150), then north to (150,400). Junction vertex at (-200,0).
  SIDE    residential road leaving CURVE at (-200,0) to the north (a T-junction) to (-200,150).
  PARALLEL plain service road 15 m north of CURVE's straight part (not connected to it).
  NORTHBOUND / SOUTHBOUND  motorway dual carriageway 12 m apart (x=1000 north-bound, x=988 south-bound),
          y -700..500; it crosses the lat/lon tile boundaries.
  RING    residential roundabout, R=20 m at (-1000,0), counter-clockwise, with three arms (east/north/west).
  REVERSE residential oneway=-1 road (300,-300) to (300,-200), lanes=1, width=4.5, maxspeed=30.
  PARKING  a parking aisle (500,0)-(500,60): kept (car parks are drawn).
  Not kept by the builder: a driveway, a private road, a footway, an area, a construction road, cycle paths.
  WALK    (--sidewalks only) sidewalks beside CURVE (-380..-50) at y=+6 and y=-5 (width 2), a private one at y=12.
  CYCLE   (--cycleways only) a cycleway 8 m south of CURVE (-380..-50), a path with bicycle=designated at x=560.

Run:  python3 make_test_osm.py > roads-test.osm
Then: python3 ../build_roads.py roads-test.osm ../../../app/src/test/resources/roads-test.bin --date 20261203 --index flex_mem --verify
And:  python3 ../build_roads.py roads-test.osm ../../../app/src/test/resources/cycle-test.bin --date 20261209 --index flex_mem --verify --cycleways
And:  python3 ../build_roads.py roads-test.osm ../../../app/src/test/resources/sidewalk-test.bin --date 20261210 --index flex_mem --verify --sidewalks
"""
import math

LAT0, LON0 = 52.0050, 5.0071
M_LAT = 111195.0


def ll(x, y):
    return LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0)))


nodes = {}   # (x, y) rounded -> id
order = []


def nid(x, y):
    k = (round(x, 3), round(y, 3))
    if k not in nodes:
        nodes[k] = len(nodes) + 1
        order.append(k)
    return nodes[k]


ways = []


def way(points, tags):
    ways.append(([nid(x, y) for x, y in points], tags))


def line(a, b, step):
    n = max(1, int(round(math.hypot(b[0] - a[0], b[1] - a[1]) / step)))
    return [(a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n) for i in range(n + 1)]


# CURVE
curve = line((-400, 0), (-200, 0), 10) + line((-200, 0), (0, 0), 10)[1:]
curve += [(150 * math.sin(math.radians(a)), 150 - 150 * math.cos(math.radians(a))) for a in range(5, 91, 5)]
curve += line((150, 150), (150, 400), 10)[1:]
way(curve, {"highway": "secondary", "lanes": "2", "maxspeed": "50", "name": "Curve",
            # Lane markings (road pack v2): turn arrows each way, a cycle lane on both sides, a bus lane one side.
            "turn:lanes:forward": "left;through", "turn:lanes:backward": "through;right",
            "cycleway:both": "lane", "busway:right": "lane"})
# SIDE (T-junction on CURVE's vertex at (-200,0))
way(line((-200, 0), (-200, 150), 10), {"highway": "residential", "maxspeed": "30"})
# PARALLEL service road
way(line((-380, 15), (-50, 15), 10), {"highway": "service"})
# Motorway dual carriageway
way(line((1000, -700), (1000, 500), 25), {"highway": "motorway", "ref": "A99", "lanes": "2", "maxspeed": "100", "shoulder": "right",
                                          "turn:lanes": "through|through;right"})
way(line((988, 500), (988, -700), 25), {"highway": "motorway", "lanes": "2", "maxspeed": "100", "oneway": "yes"})
# Roundabout
ring = [(-1000 + 20 * math.cos(math.radians(a)), 20 * math.sin(math.radians(a))) for a in range(0, 360, 22)]
ring = [(round(x, 3), round(y, 3)) for x, y in ring]
ring.append(ring[0])
way(ring, {"highway": "residential", "junction": "roundabout"})
way(line((-980, 0), (-800, 0), 15), {"highway": "residential"})
north_start = ring[[i for i, p in enumerate(ring) if abs(p[0] + 1000) < 2.5 and p[1] > 0][0]]
way(line(north_start, (north_start[0], 200), 15), {"highway": "residential"})
west_start = ring[8]   # 176 deg
way(line(west_start, (-1200, west_start[1]), 15), {"highway": "residential"})
# oneway=-1
way(line((300, -300), (300, -200), 10), {"highway": "residential", "oneway": "-1", "lanes": "1", "width": "4.5", "maxspeed": "30"})
# A car park's aisle: kept
way(line((500, 0), (500, 60), 10), {"highway": "service", "service": "parking_aisle"})
# Dropped by the builder
way(line((510, 0), (510, 60), 10), {"highway": "service", "service": "driveway"})
way(line((520, 0), (520, 60), 10), {"highway": "residential", "access": "private"})
way(line((540, 0), (540, 60), 10), {"highway": "footway"})
# Cycle paths (only in the cycle-path pack, --cycleways): a fietspad along CURVE's south side, a shared path, and a
# private one (dropped there too).
way(line((-380, -8), (-50, -8), 10), {"highway": "cycleway", "width": "2.5", "oneway": "no"})
way(line((560, 0), (560, 60), 10), {"highway": "path", "bicycle": "designated", "foot": "designated"})
way(line((580, 0), (580, 60), 10), {"highway": "cycleway", "access": "private"})
way([(560, 0), (600, 0), (600, 40), (560, 40), (560, 0)], {"highway": "residential", "area": "yes"})
way(line((580, 100), (580, 160), 10), {"highway": "construction"})
# Sidewalks (only in the sidewalk pack, --sidewalks): one each side of CURVE, and a private one (dropped there too).
way(line((-380, 6), (-50, 6), 10), {"highway": "footway", "footway": "sidewalk"})
way(line((-380, -5), (-50, -5), 10), {"highway": "footway", "footway": "sidewalk", "width": "2"})
way(line((-380, 12), (-50, 12), 10), {"highway": "footway", "footway": "sidewalk", "access": "private"})
# Regression: a (non-standard) highway=sidewalk is in no pack - "sidewalk" is a pack class name, not a car road.
way(line((-380, 20), (-50, 20), 10), {"highway": "sidewalk"})

out = ['<?xml version="1.0" encoding="UTF-8"?>', '<osm version="0.6" generator="make_test_osm.py">']
for k in order:
    lat, lon = ll(*k)
    out.append(f'  <node id="{nodes[k]}" version="1" timestamp="2026-12-01T00:00:00Z" lat="{lat:.7f}" lon="{lon:.7f}"/>')
for i, (refs, tags) in enumerate(ways, 1):
    out.append(f'  <way id="{i}" version="1" timestamp="2026-12-01T00:00:00Z">')
    out += [f'    <nd ref="{r}"/>' for r in refs]
    out += [f'    <tag k="{k}" v="{v}"/>' for k, v in tags.items()]
    out.append('  </way>')
out.append('</osm>')
print("\n".join(out))
