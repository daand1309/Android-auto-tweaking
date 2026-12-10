#!/usr/bin/env python3
"""
Writes land-test.osm: a small invented scene for the land pack (water, green, wood; nothing here is a real place).
Same ORIGIN and flat conversion as make_test_osm.py (x east, y north, metres). The map tiles are 10000 x 15000
microdegrees, so the tile border in the east falls at about x = +198 m.

  ROAD    residential road along y=0, x=-300..300.
  POND    closed way natural=water, 25 x 15 m, by the road                        -> water
  PARK    closed way leisure=park, 60 x 40 m                                       -> green
  WOOD    multipolygon (landuse=forest) with a hole                                -> wood (the hole is dropped)
  LAKE    closed way natural=water x 150..260, y 60..160, over the tile border     -> water, 2 pieces (one per tile)
  DITCH   waterway=ditch line, 150 m, no width                                     -> water strip 2 m wide
  CANAL   waterway=canal line, 140 m, width=8                                      -> water strip 8 m wide
  CULVERT waterway=ditch line with tunnel=culvert                                  -> dropped
  MEADOW  landuse=meadow 60 x 40 m, 500 m from the road                            -> green; kept without --near, dropped with it
  SHED    leisure=garden (private, no access tag)                                  -> dropped

Run:  python3 make_land_test_osm.py > land-test.osm
Then: python3 ../build_buildings.py land-test.osm ../../../app/src/test/resources/land-test.bin --land --date 20261210 \\
          --index flex_mem --verify --expect "water>=4,green=2,wood=1"
"""
import math

LAT0, LON0 = 52.0050, 5.0071
M_LAT = 111195.0


def ll(x, y):
    return LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0)))


nodes = []   # (id, x, y)


def node(x, y):
    nodes.append((len(nodes) + 1, x, y))
    return len(nodes)


def rect(x0, y0, x1, y1):
    a, b, c, d = node(x0, y0), node(x1, y0), node(x1, y1), node(x0, y1)
    return [a, b, c, d, a]


ways = []   # (refs, tags)


def way(refs, tags):
    ways.append((refs, tags))
    return len(ways)


way([node(-300, 0), node(0, 0), node(300, 0)], {"highway": "residential"})
way(rect(20, 20, 45, 35), {"natural": "water"})
way(rect(-120, 30, -60, 70), {"leisure": "park"})
outer = way(rect(-250, -120, -150, -40), {})
inner = way(rect(-220, -100, -180, -60), {})
way(rect(150, 60, 260, 160), {"natural": "water"})
way([node(-100, -80), node(-25, -80), node(50, -80)], {"waterway": "ditch"})
way([node(60, -150), node(130, -150), node(200, -150)], {"waterway": "canal", "width": "8"})
way([node(-100, -200), node(-50, -200), node(0, -200)], {"waterway": "ditch", "tunnel": "culvert"})
way(rect(-200, 500, -140, 540), {"landuse": "meadow"})
way(rect(-40, 200, 0, 230), {"leisure": "garden"})

print('<?xml version="1.0" encoding="UTF-8"?>')
print('<osm version="0.6" generator="make_land_test_osm.py">')
for i, x, y in nodes:
    lat, lon = ll(x, y)
    print(f'  <node id="{i}" version="1" lat="{lat:.7f}" lon="{lon:.7f}"/>')
for j, (refs, tags) in enumerate(ways, start=1):
    print(f'  <way id="{j}" version="1">')
    for r in refs:
        print(f'    <nd ref="{r}"/>')
    for k, v in tags.items():
        print(f'    <tag k="{k}" v="{v}"/>')
    print('  </way>')
print('  <relation id="1" version="1">')
print(f'    <member type="way" ref="{outer}" role="outer"/>')
print(f'    <member type="way" ref="{inner}" role="inner"/>')
print('    <tag k="type" v="multipolygon"/>')
print('    <tag k="landuse" v="forest"/>')
print('  </relation>')
print('</osm>')
