#!/usr/bin/env python3
"""
Builds the offline places pack ("DMPL" v1): named shops, fuel stations, charging points, food and pharmacies from
OpenStreetMap. Drive Mode draws them as small labelled chips beside the road (the owner: "integrate shops ... even
more context for the screen"; Google's data is not usable).

    pip install osmium
    python3 build_places.py netherlands-latest.osm.pbf places-nl.bin --verify

Nothing personal is in the output: public OpenStreetMap data only. Only named places are kept (name, else brand).
Nodes and ways (closed or not: the middle of its nodes); shops mapped as multipolygon relations are skipped.

Format, little-endian - the traffic-signs pack's layout (build_signs.py) without a facing:
    0  char[4] magic "DMPL"
    4  u32     version = 1
    8  u32     build date, yyyymmdd
   12  u32     count
   16  u32     names (string count)
   20  count x 12-byte records, sorted by latitude then longitude:
         i32 lat (1e-6 deg), i32 lon (1e-6 deg), u8 category (CATEGORIES), u8 name index bits 16-23, u16 name index bits 0-15
   then names x (u16 byte length, UTF-8)
"""
import argparse
import datetime
import os
import struct
import sys

import osmium

from build_signals import q

MAGIC = b"DMPL"
VERSION = 1
HEADER_SIZE = 20
RECORD = 12
NAME_MAX = 40
SUPERMARKET, FUEL, CHARGING, FOOD, PHARMACY, BAKERY, SHOP = 1, 2, 3, 4, 5, 6, 7
CATEGORIES = {SUPERMARKET: "supermarket", FUEL: "fuel", CHARGING: "charging", FOOD: "food", PHARMACY: "pharmacy",
              BAKERY: "bakery", SHOP: "shop"}
AMENITY = {"fuel": FUEL, "charging_station": CHARGING, "restaurant": FOOD, "fast_food": FOOD, "cafe": FOOD,
           "pharmacy": PHARMACY}


def category(tags):
    """The category byte for an OSM tag set, or 0 when it is none of the kept places."""
    shop = tags.get("shop")
    if shop in ("supermarket", "convenience"):
        return SUPERMARKET
    if shop == "bakery":
        return BAKERY
    c = AMENITY.get(tags.get("amenity"))
    if c:
        return c
    return SHOP if shop else 0


def label(tags):
    n = (tags.get("name") or tags.get("brand") or "").strip()
    return n[:NAME_MAX].strip()


def read(path):
    out = set()
    for o in osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY).with_locations():
        if not (o.tags.get("shop") or o.tags.get("amenity")):
            continue
        cat = category(o.tags)
        name = label(o.tags)
        if not cat or not name:
            continue
        if o.is_node():
            if not o.location.valid():
                continue
            out.add((q(o.location.y), q(o.location.x), cat, name))
        elif o.is_way():
            pts = [(nd.location.y, nd.location.x) for nd in o.nodes if nd.location.valid()]
            if pts:
                out.add((q(sum(p[0] for p in pts) // len(pts)), q(sum(p[1] for p in pts) // len(pts)), cat, name))
    print(f"{len(out)} named places", file=sys.stderr)
    return sorted(out)


def index_names(recs):
    names = sorted({r[3] for r in recs})
    index = {n: i for i, n in enumerate(names)}
    assert len(names) < 1 << 24   # the record's spare byte holds the index's top 8 bits (NL has > 65536 names)
    rows = [(la, lo, c, index[n] >> 16, index[n] & 0xFFFF) for la, lo, c, n in recs]
    return rows, names


def write_file(path, rows, names, date):
    with open(path, "wb") as f:
        f.write(MAGIC + struct.pack("<IIII", VERSION, date, len(rows), len(names)))
        for r in rows:
            f.write(struct.pack("<iiBBH", *r))
        for n in names:
            b = n.encode("utf-8")
            f.write(struct.pack("<H", len(b)) + b)


def read_pack(path):
    data = open(path, "rb").read()
    if data[:4] != MAGIC:
        raise ValueError("not a places pack")
    version, date, count, nnames = struct.unpack_from("<IIII", data, 4)
    if version != VERSION:
        raise ValueError("unsupported places pack")
    rows = [struct.unpack_from("<iiBBH", data, HEADER_SIZE + RECORD * i) for i in range(count)]
    pos = HEADER_SIZE + RECORD * count
    names = []
    for _ in range(nnames):
        (ln,) = struct.unpack_from("<H", data, pos)
        names.append(data[pos + 2:pos + 2 + ln].decode("utf-8"))
        pos += 2 + ln
    if pos != len(data):
        raise ValueError("damaged places pack")
    return date, rows, names


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    a = ap.parse_args()
    date = int(a.date) if a.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    recs = read(a.input)
    rows, names = index_names(recs)
    write_file(a.output, rows, names, date)
    print(f"{len(rows)} places, {len(names)} names, {os.path.getsize(a.output) / 1e6:.2f} MB", file=sys.stderr)
    if a.verify:
        d, back, bnames = read_pack(a.output)
        assert d == date and back == rows and bnames == names, "read back differs"
        assert all(r[2] in CATEGORIES and len(bnames[r[3] << 16 | r[4]]) <= NAME_MAX for r in back)
        assert back == sorted(back)
        print(f"verified: {len(back)} places", file=sys.stderr)


if __name__ == "__main__":
    main()
