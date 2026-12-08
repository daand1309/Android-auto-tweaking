#!/usr/bin/env python3
"""
Builds the offline traffic-lights pack ("DMTL" v1): where the traffic lights on car roads stand, and which
way of travel they face when the map says so. Drive Mode shows the ones on the road ahead.

    pip install osmium
    python3 build_signals.py netherlands-latest.osm.pbf signals-nl.bin --verify

Only WHERE the lights are: their live state (red / green, the countdown) is not public in the Netherlands -
it goes from the smart traffic lights (iVRI) through UDAP to certified service providers only.

Nothing personal is in the output: it is public OpenStreetMap data only.

Format, little-endian:
    0  char[4] magic "DMTL"
    4  u32     version = 1
    8  u32     build date, yyyymmdd
   12  u32     count
   16  u32     reserved (0)
   20  count x 10-byte records, sorted by latitude then longitude:
         i32 lat (1e-6 deg), i32 lon (1e-6 deg),
         u8  kind: 0 = traffic lights at a junction / on the road, 1 = lights at a pedestrian crossing
         u8  facing: the direction of travel the lights are for, in 1.5 degree steps clockwise from north
             (0..239), or 255 = every direction / unknown
"""
import argparse
import datetime
import math
import struct
import sys

import osmium

MAGIC = b"DMTL"
VERSION = 1
HEADER_SIZE = 20
RECORD = 10
NO_FACING = 255

# The road pack's car roads (build_roads.py CLASSES + links): lights on cycle paths and footways are left out.
CAR_ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
             "living_street", "service", "motorway_link", "trunk_link", "primary_link", "secondary_link",
             "tertiary_link", "road"}

# Lights that are dark or only flash amber in normal traffic (fire-station lights, warning blinkers): no stop line.
NOT_A_STOP = {"emergency", "blinker"}


def q(v7):
    """1e-7 deg -> 1e-6 deg, rounded half away from zero."""
    return (v7 + 5) // 10 if v7 >= 0 else -((-v7 + 5) // 10)


def bearing(lat0, lon0, lat1, lon1):
    """Degrees clockwise from north, from point 0 to point 1 (1e-6 deg ints; flat earth is fine over metres)."""
    dy = lat1 - lat0
    dx = (lon1 - lon0) * math.cos(math.radians(lat0 / 1e6))
    return math.degrees(math.atan2(dx, dy)) % 360.0


def facing_code(deg):
    return int(round((deg % 360.0) / 1.5)) % 240


def kind_of(tags):
    """1 = lights for a pedestrian crossing, 0 = junction / other road lights."""
    return 1 if tags.get("crossing") == "traffic_signals" or tags.get("highway") == "crossing" else 0


def direction_of(tags):
    """forward / backward from the way's drawing direction, or None (both, unknown)."""
    d = (tags.get("traffic_signals:direction") or tags.get("direction") or "").strip().lower()
    return d if d in ("forward", "backward") else None


def read(path):
    # Pass 1: the signal nodes themselves (tags + position).
    signals = {}   # id -> [lat, lon, kind, direction]
    for n in osmium.FileProcessor(path, osmium.osm.NODE).with_filter(osmium.filter.KeyFilter("highway", "crossing")):
        t = {x.k: x.v for x in n.tags}
        hw = t.get("highway")
        if t.get("traffic_signals") in NOT_A_STOP:
            continue
        if (hw == "traffic_signals" or t.get("crossing") == "traffic_signals") and n.location.valid():
            signals[n.id] = [q(n.location.y), q(n.location.x), kind_of(t), direction_of(t)]
    print(f"{len(signals)} traffic-light nodes", file=sys.stderr)

    # Pass 2: which of them sit on car roads, and for the directed ones the neighbour node that gives the way's
    # direction at that point.
    on_car_road = set()
    need = {}      # signal id -> (neighbour id, neighbour is before it in the way)
    for w in osmium.FileProcessor(path, osmium.osm.WAY).with_filter(osmium.filter.KeyFilter("highway")):
        if w.tags.get("highway") not in CAR_ROADS or w.tags.get("area") == "yes":
            continue
        refs = [nd.ref for nd in w.nodes]
        for i, ref in enumerate(refs):
            s = signals.get(ref)
            if s is None:
                continue
            on_car_road.add(ref)
            if s[3] is not None and ref not in need and len(refs) >= 2:
                need[ref] = (refs[i - 1], True) if i > 0 else (refs[i + 1], False)

    # Pass 3: the neighbours' positions.
    wanted = {nb for nb, _ in need.values()}
    pos = {}
    if wanted:
        for n in osmium.FileProcessor(path, osmium.osm.NODE).with_filter(osmium.filter.IdFilter(wanted)):
            if n.location.valid():
                pos[n.id] = (q(n.location.y), q(n.location.x))

    out = []
    for sid in on_car_road:
        lat, lon, kind, direction = signals[sid]
        face = NO_FACING
        if direction is not None and sid in need and need[sid][0] in pos:
            nb, before = need[sid]
            nlat, nlon = pos[nb]
            # The way's own direction at the signal (from the node before it, or towards the one after it).
            along = bearing(nlat, nlon, lat, lon) if before else bearing(lat, lon, nlat, nlon)
            face = facing_code(along if direction == "forward" else along + 180.0)
        out.append((lat, lon, kind, face))
    out.sort()
    print(f"{len(out)} on car roads, {sum(1 for o in out if o[3] != NO_FACING)} with a direction, "
          f"{sum(1 for o in out if o[2] == 1)} at pedestrian crossings", file=sys.stderr)
    return out


def write_pack(path, recs, date):
    with open(path, "wb") as f:
        f.write(MAGIC + struct.pack("<IIII", VERSION, date, len(recs), 0))
        for lat, lon, kind, face in recs:
            f.write(struct.pack("<iiBB", lat, lon, kind, face))


def read_pack(path):
    data = open(path, "rb").read()
    if data[:4] != MAGIC:
        raise ValueError("not a traffic-lights pack")
    version, date, count, _ = struct.unpack_from("<IIII", data, 4)
    if version != VERSION or len(data) != HEADER_SIZE + RECORD * count:
        raise ValueError("damaged traffic-lights pack")
    return date, [struct.unpack_from("<iiBB", data, HEADER_SIZE + RECORD * i) for i in range(count)]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    a = ap.parse_args()
    date = int(a.date) if a.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    recs = read(a.input)
    write_pack(a.output, recs, date)
    if a.verify:
        d, back = read_pack(a.output)
        assert d == date and back == [tuple(r) for r in recs], "read back differs"
        assert all(r[3] == NO_FACING or 0 <= r[3] < 240 for r in back)
        assert back == sorted(back)
        print(f"verified: {len(back)} traffic lights", file=sys.stderr)


if __name__ == "__main__":
    main()
