#!/usr/bin/env python3
"""
Writes signals-test.osm: a small invented scene for the traffic-lights pack (nothing here is a real place).
Same ORIGIN and flat conversion as make_test_osm.py (x east, y north, metres).

  MAIN   secondary road drawn west -> east along y=0, x=-300..300, a vertex every 100 m.
           (0,0)    highway=traffic_signals, no direction        -> kept, facing 255 (junction with SIDE)
           (-100,0) traffic_signals:direction=forward           -> kept, facing east  (90 deg  -> code 60)
           (100,0)  traffic_signals:direction=backward          -> kept, facing west  (270 deg -> code 180)
           (200,0)  highway=crossing + crossing=traffic_signals -> kept, kind 1 (pedestrian crossing)
  SIDE   residential road from (0,0) north to (0,200).
  PATH   footway from (50,100) to (150,100) with lights at (100,100)  -> dropped (not a car road)
  LONE   a highway=traffic_signals node on no way at (500,500)        -> dropped
  FIRE   (-250,0) on MAIN, traffic_signals=emergency (fire station)   -> dropped (dark in normal traffic)

Run:  python3 make_signals_test_osm.py > signals-test.osm
Then: python3 ../build_signals.py signals-test.osm ../../../app/src/test/resources/signals-test.bin --date 20261208 --verify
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


main = [node(-300, 0), node(-250, 0, {"highway": "traffic_signals", "traffic_signals": "emergency"}), node(-200, 0), node(-100, 0, {"highway": "traffic_signals", "traffic_signals:direction": "forward"}),
        node(0, 0, {"highway": "traffic_signals"}),
        node(100, 0, {"highway": "traffic_signals", "traffic_signals:direction": "backward"}),
        node(200, 0, {"highway": "crossing", "crossing": "traffic_signals"}), node(300, 0)]
side = [main[4], node(0, 100), node(0, 200)]
path = [node(50, 100), node(100, 100, {"highway": "traffic_signals"}), node(150, 100)]
node(500, 500, {"highway": "traffic_signals"})
ways = [(main, {"highway": "secondary", "name": "Main"}), (side, {"highway": "residential"}),
        (path, {"highway": "footway"})]

print('<?xml version="1.0" encoding="UTF-8"?>')
print('<osm version="0.6" generator="make_signals_test_osm.py">')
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
