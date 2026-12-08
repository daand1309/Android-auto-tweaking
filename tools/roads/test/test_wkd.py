#!/usr/bin/env python3
"""
Self-test for the WKD speed limits, widths and lanes (wkd.py + build_roads.py --speeds / --widths / --lanes) on the invented test scene
(roads-test.osm, see make_test_osm.py; nothing here is a real place or real WKD data).

    python3 test_wkd.py      (needs osmium, numpy, scipy; writes only to a temporary folder)
"""
import math
import os
import subprocess
import sys
import tempfile

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import build_roads  # noqa: E402
from wkd import WkdLines, rd_to_wgs84, wgs84_to_rd, write_test_gpkg  # noqa: E402

LAT0, LON0 = 52.0050, 5.0071   # make_test_osm.py's origin
M_LAT = 111195.0


def ll(x, y):
    return LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0)))


# make_test_osm.py's CURVE, 0.5 m to the side: straight east, a left bend (R = 150 m), then north.
CURVE = [(-400, 0.5), (0, 0.5)] + [(150.5 * math.sin(math.radians(a)), 150 - 150.5 * math.cos(math.radians(a)))
                                   for a in range(5, 91, 5)] + [(150.5, 400)]


def row(points, kmh, **kw):
    lat, lon = zip(*(ll(x, y) for x, y in points))
    return dict(lat=list(lat), lon=list(lon), MAXSHD=kmh, **kw)


def test_rd_round_trip():
    for lat, lon in ((52.0, 5.0), (53.4, 6.9), (50.8, 3.4)):
        x, y = wgs84_to_rd(lat, lon)
        la, lo = rd_to_wgs84(x, y)
        assert abs(la - lat) < 1e-8 and abs(lo - lon) < 1e-8
    # The RD origin (Amersfoort) and a point 10 km north: 10 km of latitude, near enough (the grid isn't true north).
    assert np.allclose(rd_to_wgs84(155000, 463000), (52.15517440, 5.38720621))
    la, _ = rd_to_wgs84(155000, 473000)
    assert abs((la - 52.15517440) * M_LAT - 10000) < 40


def test_build_fills_only_the_gaps():
    with tempfile.TemporaryDirectory() as d:
        gpkg = os.path.join(d, "Snelheden.gpkg")
        write_test_gpkg(gpkg, [
            row([(-390, 16.5), (-40, 16.5)], "30"),                       # PARALLEL (y = 15, no maxspeed): 30
            row(CURVE, "80"),                                             # CURVE has maxspeed=50 in OSM: stays 50
            row([(-980, 2), (-800, 2)], "60", BST_CODE="FP"),             # a cycle path beside the east arm: no
            row([(-900, -100), (-900, 100)], "60"),                       # a road crossing the east arm: no
            row([(-1001, 30), (-1001, 200)], "15", BETRWBHEID="50%"),     # the north arm: only an estimate
            row([(-999, 30), (-999, 200)], "100", BEGINTIJD=6),           # ... and a limit for part of the day
            row([(-1200, 1), (-1020, 1)], "60", KENM_RICHT="H"),          # the west arm (two-way): one direction is
                                                                          # enough to know the road's limit
            row([(-1000, -40), (-1000, -30)], "NVT"),
        ])
        out = os.path.join(d, "roads.bin")
        log = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "build_roads.py"),
                        os.path.join(HERE, "roads-test.osm"), out, "--date", "20261203", "--index", "flex_mem",
                        "--speeds", gpkg], check=True, stdout=subprocess.PIPE, text=True).stdout
        assert "speed: 5 roads from OSM, 2 filled in from the WKD" in log, log
        assert "agrees with OSM on 0 of 1 roads" in log, log            # CURVE: 80 there, 50 in OSM
        _, tiles = build_roads.read_pack(out)
        ways = {w["id"]: w for lst in tiles.values() for w in lst}

        def speed_near(x, y):
            la, lo = ll(x, y)
            best = min(ways.values(), key=lambda w: build_roads.dist_point_polyline_m(
                round(la * 1e6), round(lo * 1e6), w["lat"], w["lon"]))
            return best["speed"]

        assert speed_near(-300, 15) == 30, "PARALLEL takes the WKD limit"
        assert speed_near(-300, 0) == 50, "OSM's own maxspeed wins"
        assert speed_near(-200, 75) == 30, "SIDE keeps its OSM 30"
        assert speed_near(-900, 0) == 0, "no limit from a cycle path or a crossing road"
        assert speed_near(-1000, 120) == 0, "no limit from an estimate or a part-of-day limit"
        assert speed_near(-1100, 0) == 60, "a one-direction limit on a two-way road"


def test_directions_and_disagreement():
    def line(x0, y0, x1, y1, n=30):
        t = np.linspace(0, 1, n)
        la, lo = ll(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
        return np.asarray(la), np.asarray(lo)

    def wkd(*rows):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "s.gpkg")
            write_test_gpkg(p, list(rows))
            return WkdLines.read(p, log=open(os.devnull, "w"))

    east = line(0, 0, 300, 0)
    # A one-way road drawn eastwards (travel 1): a limit for eastbound traffic counts, one for westbound doesn't.
    w = wkd(row([(0, 1), (300, 1)], "50", KENM_RICHT="H"))
    assert w.values_for([(*east, 1)]).tolist() == [50]
    assert w.values_for([(*east, 2)]).tolist() == [0]                # one-way the other way (oneway=-1)
    w = wkd(row([(0, 1), (300, 1)], "50", KENM_RICHT="T"))           # drawn east, for westbound traffic
    assert w.values_for([(*east, 1)]).tolist() == [0]
    assert w.values_for([(*east, 2)]).tolist() == [50]
    assert w.values_for([(*east, 0)]).tolist() == [50]
    # Half 50, half 80 along one OSM road: no clear answer (OSM splits a road where the limit changes; here it doesn't).
    w = wkd(row([(0, 1), (150, 1)], "50"), row([(150, 1), (300, 1)], "80"))
    assert w.values_for([(*east, 0)]).tolist() == [0]
    # Mostly 80 with a short 50 at the start: 80.
    w = wkd(row([(0, 1), (30, 1)], "50"), row([(30, 1), (300, 1)], "80"))
    assert w.values_for([(*east, 0)]).tolist() == [80]
    # Only the first third covered: not enough to say.
    w = wkd(row([(0, 1), (100, 1)], "60"))
    assert w.values_for([(*east, 0)]).tolist() == [0]
    # Too far away (10 m): a different road.
    w = wkd(row([(0, 10), (300, 10)], "60"))
    assert w.values_for([(*east, 0)]).tolist() == [0]
    # A short road (12 m) still gets its middle checked.
    w = wkd(row([(0, 1), (300, 1)], "30"))
    assert w.values_for([(*line(100, 0, 112, 0, 2), 0)]).tolist() == [30]


def test_widths_and_lanes():
    with tempfile.TemporaryDirectory() as d:
        widths = os.path.join(d, "w.gpkg"); lanes = os.path.join(d, "l.gpkg"); speeds = os.path.join(d, "s.gpkg")
        # Which sections are carriageways comes from the speed table (no limit known on them here: NVT).
        write_test_gpkg(speeds, [
            row([(-390, 16), (-40, 16)], "NVT", WVK_ID=1), row(CURVE, "NVT", WVK_ID=2),
            row([(-1200, 1), (-1020, 1)], "NVT", WVK_ID=3), row([(-980, 4), (-800, 4)], "NVT", WVK_ID=4, BST_CODE="FP"),
            row([(-980, 1), (-800, 1)], "NVT", WVK_ID=5),
        ], columns=("WVK_ID", "MAXSHD", "KENM_RICHT", "BST_CODE", "BEGINTIJD", "BETRWBHEID"))
        write_test_gpkg(widths, [
            row([(-390, 16), (-40, 16)], None, WVK_ID=1, BREEDTE="4.6"),         # PARALLEL: 4.6 m measured
            row([(-1200, 1), (-1020, 1)], None, WVK_ID=3, BREEDTE="5.2", BETR="minder betrouwbaar"),   # west arm: unsure
            row([(-980, 4), (-800, 4)], None, WVK_ID=4, BREEDTE="2.5"),           # a cycle path beside the east arm
            row([(-980, 1), (-800, 1)], None, WVK_ID=5, BREEDTE="onbekend"),      # the east arm itself: not known
            row(CURVE, None, WVK_ID=2, BREEDTE="7.9"),                            # CURVE: OSM has no width: 7.9
        ], columns=("WVK_ID", "BREEDTE", "BETR"))
        write_test_gpkg(lanes, [
            row([(-390, 16), (-40, 16)], None, WVK_ID=1, RIJSTRKN=1),
            row(CURVE, None, WVK_ID=2, RIJSTRKN=4),                               # CURVE has lanes=2 in OSM: stays
        ], columns=("WVK_ID", "RIJSTRKN"))
        out = os.path.join(d, "roads.bin")
        log = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "build_roads.py"),
                              os.path.join(HERE, "roads-test.osm"), out, "--date", "20261203", "--index", "flex_mem",
                              "--speeds", speeds, "--widths", widths, "--lanes", lanes], check=True, stdout=subprocess.PIPE, text=True).stdout
        assert "lanes check: where both have one, the WKD agrees with OSM on 0 of 1 roads" in log, log
        _, tiles = build_roads.read_pack(out)
        ways = list({w["id"]: w for lst in tiles.values() for w in lst}.values())

        def way_near(x, y):
            la, lo = ll(x, y)
            return min(ways, key=lambda w: build_roads.dist_point_polyline_m(round(la * 1e6), round(lo * 1e6), w["lat"], w["lon"]))

        assert way_near(-300, 15)["width_dm"] == 46 and way_near(-300, 15)["lanes"] == 1
        assert way_near(-300, 0)["width_dm"] == 79 and way_near(-300, 0)["lanes"] == 2
        assert way_near(-1100, 0)["width_dm"] == 0
        assert way_near(-900, 0)["width_dm"] == 0, "not the cycle path's width"
        assert way_near(300, -250)["width_dm"] == 45                              # REVERSE: OSM's own 4.5 m
        # Without the speed table nothing says which sections are carriageways: widths and lanes are left alone.
        log = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "build_roads.py"),
                              os.path.join(HERE, "roads-test.osm"), out, "--date", "20261203", "--index", "flex_mem",
                              "--widths", widths], check=True, stdout=subprocess.PIPE, text=True).stdout
        assert "skipped" in log and "filled in" not in log, log


def test_width_is_the_middle_value():
    def line(x0, x1, n=30):
        t = np.linspace(0, 1, n)
        la, lo = ll(x0 + (x1 - x0) * t, 0 * t)
        return np.asarray(la), np.asarray(lo)
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, "w.gpkg")
        # 5.0 m for 100 m, 5.4 m for 100 m, 9.0 m (a junction's widening) for 40 m: no single value agrees, the middle one does.
        write_test_gpkg(p, [row([(0, 1), (100, 1)], None, BREEDTE="5.0"), row([(100, 1), (200, 1)], None, BREEDTE="5.4"),
                            row([(200, 1), (240, 1)], None, BREEDTE="9.0")], columns=("BREEDTE", "BETR"))
        w = WkdLines.read(p, "width", log=open(os.devnull, "w"))
        assert w.values_for([(*line(0, 240), 0)]).tolist() == [54]


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_") and callable(fn):
            fn()
            print("ok", name)
    print("all WKD tests passed")
