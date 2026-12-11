#!/usr/bin/env python3
"""
Writes places-test.osm: a small invented scene for the places pack (nothing here is a real place).
Same ORIGIN and flat conversion as make_trees_test_osm.py (x east, y north, metres).

  Kept (7):  supermarket node (30,20) "Test Market"; fuel node (-40,15) "Test Fuel"; charging node (60,-25) "Test Charge";
             bakery node (-80,30) "Test Bakery"; restaurant node (20,-30) "Test Food"; pharmacy node (150,0) "Test Pharmacy";
             other shop (shop=florist) as a way, the middle of its nodes (100,40), named by brand only ("Test Flowers").
  Dropped:   an unnamed shop (0,40); a non-shop amenity (amenity=bench) with a name (0,-40).

Run:  python3 make_places_test_osm.py > places-test.osm
Then: python3 ../build_places.py places-test.osm ../../../app/src/test/resources/places-test.bin --date 20261211 --verify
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


node(30, 20, {"shop": "supermarket", "name": "Test Market"})
node(-40, 15, {"amenity": "fuel", "name": "Test Fuel"})
node(60, -25, {"amenity": "charging_station", "name": "Test Charge"})
node(-80, 30, {"shop": "bakery", "name": "Test Bakery"})
node(20, -30, {"amenity": "restaurant", "name": "Test Food"})
node(150, 0, {"amenity": "pharmacy", "name": "Test Pharmacy"})
node(0, 40, {"shop": "clothes"})
node(0, -40, {"amenity": "bench", "name": "Test Bench"})
box = [node(95, 35), node(105, 35), node(105, 45), node(95, 45)]
ways = [(box + [box[0]], {"shop": "florist", "brand": "Test Flowers"})]

print('<?xml version="1.0" encoding="UTF-8"?>')
print('<osm version="0.6" generator="make_places_test_osm.py">')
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
