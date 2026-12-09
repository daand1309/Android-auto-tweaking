#!/usr/bin/env python3
"""
Builds the offline road-markings pack ("DMMK" v1): the markings OpenStreetMap places as points on car roads -
zebra crossings, give-way lines (shark's teeth) and stop lines - and the way of travel a give-way or stop is for
when the map says so. Drive Mode paints them on the road around the car. (Lane arrows, cycle and bus lanes and
hard shoulders belong to the roads themselves: they are in the road pack, version 2. Shark's teeth at roundabout
entries are placed by the app, from the roads: every Dutch roundabout has them.)

    pip install osmium
    python3 build_markings.py netherlands-latest.osm.pbf markings-nl.bin --verify

Nothing personal is in the output: it is public OpenStreetMap data only.

Format, little-endian - the traffic-lights pack's (build_signals.py), with its own magic and kinds:
    0  char[4] magic "DMMK"
    4  u32     version = 1
    8  u32     build date, yyyymmdd
   12  u32     count
   16  u32     reserved (0)
   20  count x 10-byte records, sorted by latitude then longitude:
         i32 lat (1e-6 deg), i32 lon (1e-6 deg),
         u8  kind: 0 = zebra crossing, 1 = give way, 2 = stop
         u8  facing: the direction of travel a give way / stop is for, in 1.5 degree steps clockwise from north
             (0..239), or 255 = not given (a zebra is for both directions)
"""
import argparse
import datetime
import sys

import osmium

from build_signals import CAR_ROADS, NO_FACING, bearing, facing_code, q

MAGIC = b"DMMK"
VERSION = 1
HEADER_SIZE = 20
RECORD = 10
ZEBRA, GIVE_WAY, STOP = 0, 1, 2

# crossing:markings values that are not stripes across the road.
NOT_STRIPES = {"no", "dots", "surface", "dashes", "lines", "pictograms"}


def kind_of(t):
    """ZEBRA / GIVE_WAY / STOP for a node's tags, or None."""
    hw = t.get("highway")
    if hw == "give_way":
        return GIVE_WAY
    if hw == "stop":
        return STOP
    if hw == "crossing" or "crossing" in t:
        c = t.get("crossing", "")
        if c == "traffic_signals":
            return None          # at lights: two dashed lines in the Netherlands, not a zebra (the lights pack has them)
        m = t.get("crossing:markings", "")
        if m in NOT_STRIPES:
            return None
        if c in ("zebra", "marked") or t.get("crossing_ref") == "zebra" or m in ("zebra", "yes", "ladder", "ladder:skewed"):
            return ZEBRA
    return None


def direction_of(t):
    d = (t.get("direction") or "").strip().lower()
    return d if d in ("forward", "backward") else None


def read(path):
    marks = {}   # id -> [lat, lon, kind, direction]
    for n in osmium.FileProcessor(path, osmium.osm.NODE).with_filter(osmium.filter.TagFilter(
            ("highway", "crossing"), ("highway", "give_way"), ("highway", "stop"), ("crossing", "zebra"),
            ("crossing", "marked"), ("crossing", "uncontrolled"))):
        t = {x.k: x.v for x in n.tags}
        k = kind_of(t)
        if k is not None and n.location.valid():
            marks[n.id] = [q(n.location.y), q(n.location.x), k, direction_of(t) if k != ZEBRA else None]
    print(f"{len(marks)} marking nodes", file=sys.stderr)

    on_car_road = set()
    need = {}
    for w in osmium.FileProcessor(path, osmium.osm.WAY).with_filter(osmium.filter.KeyFilter("highway")):
        if w.tags.get("highway") not in CAR_ROADS or w.tags.get("area") == "yes":
            continue
        refs = [nd.ref for nd in w.nodes]
        for i, ref in enumerate(refs):
            m = marks.get(ref)
            if m is None:
                continue
            on_car_road.add(ref)
            if m[3] is not None and ref not in need and len(refs) >= 2:
                need[ref] = (refs[i - 1], True) if i > 0 else (refs[i + 1], False)

    wanted = {nb for nb, _ in need.values()}
    pos = {}
    if wanted:
        for n in osmium.FileProcessor(path, osmium.osm.NODE).with_filter(osmium.filter.IdFilter(wanted)):
            if n.location.valid():
                pos[n.id] = (q(n.location.y), q(n.location.x))

    out = []
    for mid in on_car_road:
        lat, lon, kind, direction = marks[mid]
        face = NO_FACING
        if direction is not None and mid in need and need[mid][0] in pos:
            nb, before = need[mid]
            nlat, nlon = pos[nb]
            along = bearing(nlat, nlon, lat, lon) if before else bearing(lat, lon, nlat, nlon)
            face = facing_code(along if direction == "forward" else along + 180.0)
        out.append((lat, lon, kind, face))
    out.sort()
    print(f"{len(out)} on car roads: {sum(1 for o in out if o[2] == ZEBRA)} zebra crossings, "
          f"{sum(1 for o in out if o[2] == GIVE_WAY)} give way, {sum(1 for o in out if o[2] == STOP)} stop, "
          f"{sum(1 for o in out if o[3] != NO_FACING)} with a direction", file=sys.stderr)
    return out


def write_pack(path, recs, date):
    import struct
    with open(path, "wb") as f:
        f.write(MAGIC + struct.pack("<IIII", VERSION, date, len(recs), 0))
        for lat, lon, kind, face in recs:
            f.write(struct.pack("<iiBB", lat, lon, kind, face))


def read_pack(path):
    import struct
    data = open(path, "rb").read()
    if data[:4] != MAGIC:
        raise ValueError("not a road-markings pack")
    version, date, count, _ = struct.unpack_from("<IIII", data, 4)
    if version != VERSION or len(data) != HEADER_SIZE + RECORD * count:
        raise ValueError("damaged road-markings pack")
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
        assert all(r[2] in (ZEBRA, GIVE_WAY, STOP) for r in back)
        assert all(r[3] == NO_FACING or 0 <= r[3] < 240 for r in back)
        assert back == sorted(back)
        print(f"verified: {len(back)} road markings", file=sys.stderr)


if __name__ == "__main__":
    main()
