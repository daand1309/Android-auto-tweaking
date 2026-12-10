#!/usr/bin/env python3
"""
Writes trees-test.osm: a small invented scene for the tree pack (nothing here is a real place).
Same ORIGIN and flat conversion as make_markings_test_osm.py (x east, y north, metres).

  MAIN   secondary road along y=0, x=-300..300 (not read by the tree builder; context only).
  Single trees (natural=tree):  (-100,0) on the road's centre line, (-60,4) 4 m off it, (-20,20) 20 m off.
  ROW    natural=tree_row from (50,10) to (90,10): 40 m -> 6 trees (every 8 m, both ends included in the walk: 0..40).
  PARK   a 20 x 20 grid of natural=tree, 5 m apart, x=100..195, y=30..125 -> 400 trees 30-100+ m from the road.

Run:  python3 make_trees_test_osm.py > trees-test.osm
Then: python3 ../build_trees.py trees-test.osm ../../../app/src/test/resources/trees-test.bin --date 20261210 --verify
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


TREE = {"natural": "tree"}
main = [node(-300, 0), node(300, 0)]
node(-100, 0, TREE)
node(-60, 4, TREE)
node(-20, 20, TREE)
row = [node(50, 10), node(90, 10)]
for i in range(20):
    for j in range(20):
        node(100 + 5 * i, 30 + 5 * j, TREE)
ways = [(main, {"highway": "secondary", "name": "Main"}), (row, {"natural": "tree_row"})]

print('<?xml version="1.0" encoding="UTF-8"?>')
print('<osm version="0.6" generator="make_trees_test_osm.py">')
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
