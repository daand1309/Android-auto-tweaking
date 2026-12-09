#!/usr/bin/env python3
"""
Writes markings-test.osm: a small invented scene for the road-markings pack (nothing here is a real place).
Same ORIGIN and flat conversion as make_test_osm.py (x east, y north, metres).

  MAIN   secondary road drawn west -> east along y=0, x=-300..300.
           (-200,0) crossing=uncontrolled + crossing_ref=zebra   -> kept, zebra
           (-100,0) highway=crossing + crossing=zebra             -> kept, zebra
           (150,0)  crossing=traffic_signals                      -> dropped (lights, not a zebra)
           (250,0)  crossing=unmarked                             -> dropped
  SIDE   residential road drawn from (0,0) north to (0,200).
           (0,30)   highway=give_way + direction=backward         -> kept, give way, facing south (180 -> code 120)
           (0,60)   highway=stop                                  -> kept, stop, facing 255
  PATH   footway (50,100)-(150,100) with a zebra at (100,100)     -> dropped (not a car road)

Run:  python3 make_markings_test_osm.py > markings-test.osm
Then: python3 ../build_markings.py markings-test.osm ../../../app/src/test/resources/markings-test.bin --date 20261209 --verify
"""
import math

LAT0, LON0 = 52.0050, 5.0071
M_LAT = 111195.0


def ll(x, y):
    return LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0)))


nodes = []   # (id, x, y, tags)


def node(x, y, tags=None):
    nodes.append((len(nodes) + 1, x, y, tags or {}))
    return len(nodes)


main = [node(-300, 0), node(-200, 0, {"highway": "crossing", "crossing": "uncontrolled", "crossing_ref": "zebra"}),
        node(-100, 0, {"highway": "crossing", "crossing": "zebra"}), node(0, 0),
        node(150, 0, {"highway": "crossing", "crossing": "traffic_signals"}),
        node(250, 0, {"highway": "crossing", "crossing": "unmarked"}), node(300, 0)]
side = [main[3], node(0, 30, {"highway": "give_way", "direction": "backward"}), node(0, 60, {"highway": "stop"}), node(0, 200)]
path = [node(50, 100), node(100, 100, {"highway": "crossing", "crossing": "zebra"}), node(150, 100)]
ways = [(main, {"highway": "secondary", "name": "Main"}), (side, {"highway": "residential"}),
        (path, {"highway": "footway"})]

print('<?xml version="1.0" encoding="UTF-8"?>')
print('<osm version="0.6" generator="make_markings_test_osm.py">')
for i, x, y, tags in nodes:
    lat, lon = ll(x, y)
    if tags:
        print(f'  <node id="{i}" version="1" lat="{lat:.7f}" lon="{lon:.7f}">')
        for k, v in tags.items():
            print(f'    <tag k="{k}" v="{v}"/>')
        print('  </node>')
    else:
        print(f'  <node id="{i}" version="1" lat="{lat:.7f}" lon="{lon:.7f}"/>')
for j, (refs, tags) in enumerate(ways, start=1):
    print(f'  <way id="{j}" version="1">')
    for r in refs:
        print(f'    <nd ref="{r}"/>')
    for k, v in tags.items():
        print(f'    <tag k="{k}" v="{v}"/>')
    print('  </way>')
print('</osm>')
