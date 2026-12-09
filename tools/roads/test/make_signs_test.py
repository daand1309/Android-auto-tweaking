#!/usr/bin/env python3
"""
Writes signs-test.json (NDW-style traffic signs) and gemeenten-test.json (two municipalities) for the
traffic-signs pack test (nothing here is a real place). Same ORIGIN and flat conversion as make_test_osm.py.

  On CURVE's straight part (east along y = 0, x = -400..0):
    A1 at (-300,-5) for eastbound cars (bearing 90)     -> kept, 50 km/h from the road map
    A1 at (-300, 5) for westbound cars (bearing 270)    -> kept (filtered out for an eastbound car)
    H1 at (-250,-5) eastbound, town "Testdorp"          -> kept, with the name
    B6 at (-150,-5) eastbound                           -> kept
    C2 at (-120,-5) bearing 0 (for the crossing road)   -> kept (filtered out for a car on CURVE)
    L2 at (-50,-5) (a code the app doesn't draw)        -> dropped
    B7 at (-60,-5) with no bearing                       -> dropped (no direction)
    E4 at (-40,-5) status REMOVED                        -> dropped
  Municipalities: "Westgem" x < -100, "Oostgem" x > -100 (y -800..800): every car road crossing x = -100
  gets two border signs, one each way, named after the municipality it leads into.

Run:  python3 make_signs_test.py   (writes both files here)
Then: python3 ../build_signs.py signs-test.json gemeenten-test.json ../../../app/src/test/resources/roads-test.bin \
          ../../../app/src/test/resources/signs-test.bin --date 20261209 --verify
"""
import json
import math
import os

LAT0, LON0 = 52.0050, 5.0071
M_LAT = 111195.0


def ll(x, y):
    return LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0)))


def sign(x, y, code, bearing, **extra):
    lat, lon = ll(x, y)
    p = {"rvvCode": code, "status": "PLACED"}
    if bearing is not None:
        p["bearing"] = bearing
    p.update(extra)
    return {"type": "Feature", "geometry": {"type": "Point", "coordinates": [round(lon, 7), round(lat, 7)]}, "properties": p}


signs = [
    sign(-300, -5, "A1", 90), sign(-300, 5, "A1", 270), sign(-250, -5, "H1", 90, townName="Testdorp"),
    sign(-150, -5, "B6", 90), sign(-120, -5, "C2", 0), sign(-50, -5, "L2", 90), sign(-60, -5, "B7", None),
    sign(-40, -5, "E4", 90, status="REMOVED"),
]


def area(name, x0, x1):
    ring = [ll(x, y)[::-1] for x, y in ((x0, -800), (x1, -800), (x1, 800), (x0, 800), (x0, -800))]
    return {"type": "Feature", "properties": {"naam": name}, "geometry": {"type": "Polygon", "coordinates": [[list(c) for c in ring]]}}


here = os.path.dirname(os.path.abspath(__file__))
with open(os.path.join(here, "signs-test.json"), "w") as f:
    json.dump({"type": "FeatureCollection", "features": signs}, f, indent=0)
with open(os.path.join(here, "gemeenten-test.json"), "w") as f:
    json.dump({"type": "FeatureCollection", "features": [area("Westgem", -1500, -100), area("Oostgem", -100, 1500)]}, f, indent=0)
