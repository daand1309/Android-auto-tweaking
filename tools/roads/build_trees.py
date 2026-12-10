#!/usr/bin/env python3
"""
Builds the offline tree pack ("DMTR" v1): single trees (natural=tree) and tree rows (natural=tree_row, sampled
every 8 m along the line) from OpenStreetMap. Drive Mode draws them as upright trees beside the road.

    pip install osmium
    python3 build_trees.py netherlands-latest.osm.pbf trees-nl.bin --verify

Nothing personal is in the output: it is public OpenStreetMap data only.

Format, little-endian - the traffic-lights pack's (build_signals.py), with its own magic:
    0  char[4] magic "DMTR"
    4  u32     version = 1
    8  u32     build date, yyyymmdd
   12  u32     count
   16  u32     reserved (0)
   20  count x 10-byte records, sorted by latitude then longitude:
         i32 lat (1e-6 deg), i32 lon (1e-6 deg), u8 kind = 0 (tree), u8 facing = 255 (trees have none)
"""
import argparse
import datetime
import math
import struct
import sys

import osmium

from build_signals import NO_FACING, q

MAGIC = b"DMTR"
VERSION = 1
HEADER_SIZE = 20
RECORD = 10
TREE = 0
ROW_STEP_M = 8.0
M_LAT = 111195.0


def sample_row(pts, step=ROW_STEP_M, tol=0.5):
    """Points every `step` metres along a polyline of (lat, lon) 1e-6 deg ints, starting at its first point. A sample
    that would land within `tol` metres beyond the end is put on the end point (a 40 m row gives 0, 8, ..., 40)."""
    if not pts:
        return []
    segs = []   # (start distance, length, p0, p1)
    total = 0.0
    for (la0, lo0), (la1, lo1) in zip(pts, pts[1:]):
        dy = (la1 - la0) * 1e-6 * M_LAT
        dx = (lo1 - lo0) * 1e-6 * M_LAT * math.cos(math.radians(la0 / 1e6))
        seg = math.hypot(dx, dy)
        segs.append((total, seg, (la0, lo0), (la1, lo1)))
        total += seg
    out = [pts[0]]
    k = 1
    si = 0
    while k * step <= total + tol and segs:
        d = min(k * step, total)
        while si < len(segs) - 1 and d > segs[si][0] + segs[si][1]:
            si += 1
        start, seg, (la0, lo0), (la1, lo1) = segs[si]
        f = 0.0 if seg == 0 else min(1.0, max(0.0, (d - start) / seg))
        out.append((la0 + int(round((la1 - la0) * f)), lo0 + int(round((lo1 - lo0) * f))))
        k += 1
    return out


def read(path):
    out = set()
    singles = rows = 0
    for o in osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY).with_locations().with_filter(
            osmium.filter.TagFilter(("natural", "tree"), ("natural", "tree_row"))):
        nat = o.tags.get("natural")
        if o.is_node():
            if nat == "tree" and o.location.valid():
                out.add((q(o.location.y), q(o.location.x)))
                singles += 1
        elif o.is_way() and nat == "tree_row":
            pts = [(q(nd.location.y), q(nd.location.x)) for nd in o.nodes if nd.location.valid()]
            if len(pts) >= 2:
                rows += 1
                out.update(sample_row(pts))
    print(f"{singles} single trees, {rows} tree rows -> {len(out)} trees", file=sys.stderr)
    return sorted((la, lo, TREE, NO_FACING) for la, lo in out)


def write_pack(path, recs, date):
    with open(path, "wb") as f:
        f.write(MAGIC + struct.pack("<IIII", VERSION, date, len(recs), 0))
        for lat, lon, kind, face in recs:
            f.write(struct.pack("<iiBB", lat, lon, kind, face))


def read_pack(path):
    data = open(path, "rb").read()
    if data[:4] != MAGIC:
        raise ValueError("not a tree pack")
    version, date, count, _ = struct.unpack_from("<IIII", data, 4)
    if version != VERSION or len(data) != HEADER_SIZE + RECORD * count:
        raise ValueError("damaged tree pack")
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
        assert all(r[2] == TREE and r[3] == NO_FACING for r in back)
        assert back == sorted(back)
        print(f"verified: {len(back)} trees", file=sys.stderr)


if __name__ == "__main__":
    main()
