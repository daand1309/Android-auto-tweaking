#!/usr/bin/env python3
"""
Writes surfaces-test.zip: a small invented scene for the road-surfaces pack (nothing here is a real place), in the BGT's
own words (gmllight). Same ORIGIN and flat conversion as make_test_osm.py (x east, y north, metres), beside its CURVE,
which runs along y=0.

  ROAD     x -380..-100, y -4..3: the real road's middle lies half a metre south of the map's. Two holes:
  ISLAND     (-300..-290, -1..1), paved                              -> an island
  GRASS      (-250..-244, -1..1), a green island                     -> nothing: the ground shows
  BRIDGE   x -100..-60, y -4..3, one level up                        -> a road above the ground, no kerb where they meet
  OVER     x -353..-347, y -40..40, one level up, a pavement beside it -> a viaduct across ROAD, with its own kerbs
  WALK     y 3..5 along ROAD                                         -> a pavement, so a kerb between them
  VERGE    y 5..9 along ROAD, unpaved                                -> dropped
  CYCLE    y -9..-6 along ROAD                                       -> a cycle path
  BAY      a half-round parking bay at (-200,-4), R=5 (an arc)       -> parking
  OLD      y -30..-20, no longer there (eindRegistratie)             -> dropped
  FAR      a footpath at y 100..102, x -340..-300                    -> dropped (over 60 m from any road)

Run:  python3 make_surfaces_test.py surfaces-test.zip
Then: python3 ../build_surfaces.py surfaces-test.zip ../../../core/src/test/resources/surfaces-test.bin \\
          --roads ../../../core/src/test/resources/roads-test.bin --date 20261223 --jobs 1 --verify
"""
import math, os, sys, zipfile

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
from wkd import wgs84_to_rd

LAT0, LON0 = 52.0050, 5.0071
M_LAT = 111195.0


def rd(points):
    out = []
    for x, y in points:
        a, b = wgs84_to_rd(LAT0 + y / M_LAT, LON0 + x / (M_LAT * math.cos(math.radians(LAT0))))
        out += ["%.3f" % a, "%.3f" % b]
    return " ".join(out)


def box(x0, y0, x1, y1):
    return "<gml:LinearRing><gml:posList>%s</gml:posList></gml:LinearRing>" % rd([(x0, y0), (x1, y0), (x1, y1), (x0, y1), (x0, y0)])


def piece(kind, function, looks, outer, holes=(), level=0, extra=""):
    rings = "<gml:exterior>%s</gml:exterior>" % outer + "".join("<gml:interior>%s</gml:interior>" % h for h in holes)
    return f"""<gml:featureMember><imgeo-s:{kind}><imgeo-s:creationDate>2020-01-01</imgeo-s:creationDate>{extra}
<imgeo-s:relatieveHoogteligging>{level}</imgeo-s:relatieveHoogteligging><imgeo-s:bgt-status codeSpace="x">bestaand</imgeo-s:bgt-status>
<imgeo-s:bgt-functie codeSpace="x">{function}</imgeo-s:bgt-functie><imgeo-s:bgt-fysiekVoorkomen codeSpace="x">{looks}</imgeo-s:bgt-fysiekVoorkomen>
<imgeo-s:geometrie2d><gml:Polygon>{rings}</gml:Polygon></imgeo-s:geometrie2d></imgeo-s:{kind}></gml:featureMember>
"""


HARD, BRICKS = "gesloten verharding", "open verharding"
bay = "<gml:Ring><gml:curveMember><gml:Curve><gml:segments><gml:Arc><gml:posList>%s</gml:posList></gml:Arc><gml:LineStringSegment><gml:posList>%s</gml:posList></gml:LineStringSegment></gml:segments></gml:Curve></gml:curveMember></gml:Ring>" % (
    rd([(-205, -4), (-200, -9), (-195, -4)]), rd([(-195, -4), (-205, -4)]))
road = "rijbaan regionale weg"
scene = [
    piece("TrafficArea", road, HARD, box(-380, -4, -100, 3), [box(-300, -1, -290, 1), box(-250, -1, -244, 1)]),
    piece("AuxiliaryTrafficArea", "verkeerseiland", BRICKS, box(-300, -1, -290, 1)),
    piece("AuxiliaryTrafficArea", "verkeerseiland", "groenvoorziening", box(-250, -1, -244, 1)),
    piece("TrafficArea", road, HARD, box(-100, -4, -60, 3), level=1),
    piece("TrafficArea", "voetpad", BRICKS, box(-380, 3, -100, 5)),
    piece("TrafficArea", "rijbaan lokale weg", HARD, box(-353, -40, -347, 40), level=1),
    piece("TrafficArea", "voetpad", BRICKS, box(-347, -40, -345, 40), level=1),
    piece("AuxiliaryTrafficArea", "berm", "groenvoorziening", box(-380, 5, -100, 9)),
    piece("TrafficArea", "fietspad", HARD, box(-380, -9, -206, -6)),
    piece("TrafficArea", "parkeervlak", HARD, bay),
    piece("TrafficArea", road, HARD, box(-380, -30, -100, -20), extra="<imgeo-s:eindRegistratie>2021-01-01T00:00:00.000</imgeo-s:eindRegistratie>"),
    piece("TrafficArea", "voetpad", BRICKS, box(-340, 100, -300, 102)),
]
with zipfile.ZipFile(sys.argv[1], "w") as z:
    z.writestr(zipfile.ZipInfo("bgt_wegdeel.gml"), "<gml:FeatureCollection>\n" + "".join(scene) + "</gml:FeatureCollection>\n")
