#!/usr/bin/env python3
"""
Builds the offline traffic-signs pack ("DMTS" v1): the road signs Drive Mode draws beside the road ahead, and a
sign where the road crosses into another municipality (owner, 9 Dec 2026: "municipality borders with a Dutch sign,
and general traffic signs if the data exist").

    pip install shapely==2.2.0 ijson==3.6.0
    python3 build_signs.py ndw-signs.json.gz gemeenten.json roads-nl.bin signs-nl.bin --verify

Sources (all open data; nothing personal is in the output):
  - NDW's national traffic-sign database (`data.ndw.nu/api/rest/static-road-data/traffic-signs/v4/current-state`,
    GeoJSON; every sign with its RVV code, where it stands, the direction of travel it is for, and the town it
    stands in). It has no sign values: an A1's speed is taken from the road map's maxspeed just past the sign.
  - PDOK's municipality areas (Kadaster, `bestuurlijkegebieden` WFS, `Gemeentegebied`, EPSG:4326 GeoJSON).
  - The road pack (`roads-nl.bin`, built first): where its roads cross from one municipality into the next.

Kept sign codes (the ones drawn; see CODES): A1 speed limit, B1 / B2 priority road (end), B6 give way, B7 stop,
C2 no entry, E1 no parking, E4 parking, H1 / H2 built-up area (begin / end, with the town's name), and BORDER:
a municipality border (the municipality entered). A sign without a direction is dropped (it could face either way).

Format, little-endian:
    0  char[4] magic "DMTS"
    4  u32     version = 1
    8  u32     build date, yyyymmdd
   12  u32     count
   16  u32     names (string count)
   20  count x 12-byte records, sorted by latitude then longitude:
         i32 lat (1e-6 deg), i32 lon (1e-6 deg)
         u8  code (CODES)
         u8  facing: the direction of travel the sign is for, 1.5 degree steps clockwise from north (0..239)
         u16 value: A1 km/h (0 = not known); H1 / H2 / BORDER the index of the name; else 0
   then names x (u16 byte length, UTF-8)
"""
import argparse
import datetime
import gzip
import json
import math
import os
import struct
import sys

MAGIC = b"DMTS"
VERSION = 1
HEADER_SIZE = 20
RECORD = 12

CODES = {"A1": 1, "B1": 2, "B2": 3, "B6": 4, "B7": 5, "C2": 6, "E1": 7, "E4": 8, "H1": 9, "H2": 10}
BORDER = 20
NAMED = {CODES["H1"], CODES["H2"], BORDER}
# Car roads whose crossing into another municipality gets a sign (the road pack's classes 0..7: not service roads).
BORDER_CLASSES = set(range(8))
M_PER_DEG = 111_320.0


def facing_code(deg):
    return int(round((deg % 360.0) / 1.5)) % 240


def read_ndw(path):
    # Streamed (the whole country is over a gigabyte of JSON): one sign at a time.
    import ijson
    opener = gzip.open if path.endswith(".gz") else open
    out = []
    dropped = 0
    total = 0
    with opener(path, "rb") as f:
        for ft in ijson.items(f, "features.item"):
            total += 1
            sign = _one(ft)
            if sign is None:
                continue
            if sign is False:
                dropped += 1
                continue
            out.append(sign)
    print(f"NDW: {total} signs, {len(out)} kept ({dropped} without a direction / place)", file=sys.stderr)
    return out


def _one(ft):
    """A kept sign as (lat, lon, code, facing, town); None: not a kept code; False: kept code, unusable."""
    if True:
        p = ft.get("properties") or {}
        code = CODES.get(p.get("rvvCode"))
        if code is None:
            return None
        if p.get("status") not in (None, "PLACED"):
            return None
        b = p.get("bearing")
        try:
            lon, lat = (float(v) for v in ft["geometry"]["coordinates"][:2])
        except (KeyError, TypeError, ValueError):
            return False
        if b is None:
            return False
        town = (p.get("townName") or "").strip() if code in NAMED else ""
        if code in NAMED and not town:
            return False
        return (int(round(lat * 1e6)), int(round(lon * 1e6)), code, facing_code(float(b)), town)


class Roads:
    """The road pack's ways (each once), with a coarse grid of their segments for nearest-road questions."""

    def __init__(self, path):
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        import build_roads
        _, tiles = build_roads.read_pack(path)
        seen = {}
        for lst in tiles.values():
            for w in lst:
                seen.setdefault(w["id"], w)
        self.ways = list(seen.values())
        self.grid = {}
        for wi, w in enumerate(self.ways):
            for i in range(len(w["lat"]) - 1):
                la = (w["lat"][i] + w["lat"][i + 1]) // 2
                lo = (w["lon"][i] + w["lon"][i + 1]) // 2
                self.grid.setdefault((la // 2000, lo // 3000), []).append((wi, i))
        print(f"road map: {len(self.ways)} ways", file=sys.stderr)

    def nearest(self, lat, lon, max_m):
        """(way, metres) of the nearest road to (lat, lon) in 1e-6 deg, or None."""
        kx = math.cos(math.radians(lat / 1e6)) * M_PER_DEG / 1e6
        ky = M_PER_DEG / 1e6
        best = None
        for dr in (-1, 0, 1):
            for dc in (-1, 0, 1):
                for wi, i in self.grid.get((lat // 2000 + dr, lon // 3000 + dc), ()):
                    w = self.ways[wi]
                    ax = (w["lon"][i] - lon) * kx; ay = (w["lat"][i] - lat) * ky
                    bx = (w["lon"][i + 1] - lon) * kx; by = (w["lat"][i + 1] - lat) * ky
                    vx, vy = bx - ax, by - ay
                    l2 = vx * vx + vy * vy
                    t = 0.0 if l2 == 0 else max(0.0, min(1.0, -(ax * vx + ay * vy) / l2))
                    d = math.hypot(ax + vx * t, ay + vy * t)
                    if d <= max_m and (best is None or d < best[1]):
                        best = (w, d)
        return best


def speed_values(signs, roads):
    """A1's value: the road map's maxspeed 15 m past the sign in its direction (the limit it starts)."""
    out = []
    found = 0
    for lat, lon, code, face, town in signs:
        value = 0
        if code == CODES["A1"] and roads is not None:
            th = math.radians(face * 1.5)
            dn = 15.0 * math.cos(th); de = 15.0 * math.sin(th)
            la = lat + int(dn / M_PER_DEG * 1e6)
            lo = lon + int(de / (M_PER_DEG * math.cos(math.radians(lat / 1e6))) * 1e6)
            hit = roads.nearest(la, lo, 15.0)
            if hit and hit[0]["speed"]:
                value = hit[0]["speed"]
                found += 1
        out.append((lat, lon, code, face, value, town))
    n = sum(1 for s in signs if s[2] == CODES["A1"])
    print(f"A1 speed limits: {found} of {n} got a value from the road map", file=sys.stderr)
    return out


def borders(gemeenten_path, roads):
    """Where the road map's car roads cross from one municipality into another: two signs a crossing, one each way."""
    import shapely
    from shapely.geometry import shape, LineString, Point
    from shapely.strtree import STRtree
    with open(gemeenten_path, encoding="utf-8") as f:
        gj = json.load(f)
    areas, names = [], []
    for ft in gj["features"]:
        n = (ft["properties"].get("naam") or "").strip()
        if not n:
            continue
        areas.append(shape(ft["geometry"]))
        names.append(n)
    tree = STRtree(areas)
    print(f"municipalities: {len(areas)}", file=sys.stderr)

    def where(lon, lat):
        pt = Point(lon, lat)
        for i in tree.query(pt, predicate="intersects"):
            return int(i)
        return None

    edges = []
    for a in areas:
        b = a.boundary
        for g in (getattr(b, "geoms", None) or [b]):
            cs = list(g.coords)
            for k in range(0, len(cs) - 1, 50):
                edges.append(LineString(cs[k:k + 51]))
    etree = STRtree(edges)
    out = []
    seen = set()
    for w in roads.ways:
        if w["cls"] not in BORDER_CLASSES:
            continue
        cs = [(lo / 1e6, la / 1e6) for la, lo in zip(w["lat"], w["lon"])]
        if len(cs) < 2:
            continue
        line = LineString(cs)
        hits = etree.query(line, predicate="intersects")
        if len(hits) == 0:
            continue
        for i in range(len(cs) - 1):
            seg = LineString([cs[i], cs[i + 1]])
            for e in etree.query(seg, predicate="intersects"):
                x = seg.intersection(edges[int(e)])
                for p in (getattr(x, "geoms", None) or [x]):
                    if p.is_empty or p.geom_type != "Point":
                        continue
                    lon, lat = p.x, p.y
                    kx = math.cos(math.radians(lat))
                    dx = (cs[i + 1][0] - cs[i][0]) * kx; dy = cs[i + 1][1] - cs[i][1]
                    l = math.hypot(dx, dy)
                    if l == 0:
                        continue
                    ux, uy = dx / l, dy / l
                    step = 12.0 / M_PER_DEG
                    ahead = where(lon + ux * step / kx, lat + uy * step)
                    behind = where(lon - ux * step / kx, lat - uy * step)
                    if ahead is None or behind is None or ahead == behind:
                        continue
                    key = (round(lat * 1e4), round(lon * 1e4), w["id"])
                    if key in seen:
                        continue
                    seen.add(key)
                    bearing = math.degrees(math.atan2(ux, uy)) % 360.0
                    la6, lo6 = int(round(lat * 1e6)), int(round(lon * 1e6))
                    if w["oneway"] != 2:
                        out.append((la6, lo6, BORDER, facing_code(bearing), 0, names[ahead]))
                    if w["oneway"] != 1:
                        out.append((la6, lo6, BORDER, facing_code(bearing + 180.0), 0, names[behind]))
    print(f"municipality borders: {len(out)} signs where roads cross", file=sys.stderr)
    return out


def write_pack(path, recs, date):
    names = sorted({r[5] for r in recs if r[5]})
    index = {n: i for i, n in enumerate(names)}
    recs = sorted((r[0], r[1], r[2], r[3], index[r[5]] if r[2] in NAMED else r[4]) for r in recs)
    with open(path, "wb") as f:
        f.write(MAGIC + struct.pack("<IIII", VERSION, date, len(recs), len(names)))
        for r in recs:
            f.write(struct.pack("<iiBBH", *r))
        for n in names:
            b = n.encode("utf-8")
            f.write(struct.pack("<H", len(b)) + b)
    return recs, names


def read_pack(path):
    data = open(path, "rb").read()
    if data[:4] != MAGIC:
        raise ValueError("not a traffic-signs pack")
    version, date, count, nnames = struct.unpack_from("<IIII", data, 4)
    if version != VERSION:
        raise ValueError("unsupported traffic-signs pack")
    recs = [struct.unpack_from("<iiBBH", data, HEADER_SIZE + RECORD * i) for i in range(count)]
    pos = HEADER_SIZE + RECORD * count
    names = []
    for _ in range(nnames):
        (ln,) = struct.unpack_from("<H", data, pos)
        names.append(data[pos + 2:pos + 2 + ln].decode("utf-8"))
        pos += 2 + ln
    if pos != len(data):
        raise ValueError("damaged traffic-signs pack")
    return date, recs, names


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("signs", help="NDW traffic signs, GeoJSON (.gz allowed); '-' for none")
    ap.add_argument("gemeenten", help="PDOK Gemeentegebied, GeoJSON EPSG:4326; '-' for none")
    ap.add_argument("roads", help="the road pack (roads-nl.bin); '-' for none")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    a = ap.parse_args()
    date = int(a.date) if a.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    raw = read_ndw(a.signs) if a.signs != "-" else []
    roads = Roads(a.roads) if a.roads != "-" else None
    signs = speed_values(raw, roads)
    del raw
    if a.gemeenten != "-" and roads is not None:
        signs += borders(a.gemeenten, roads)
    recs, names = write_pack(a.output, signs, date)
    print(f"{len(recs)} signs, {len(names)} names, {os.path.getsize(a.output) / 1e6:.2f} MB", file=sys.stderr)
    if a.verify:
        d, back, bnames = read_pack(a.output)
        assert d == date and back == [tuple(r) for r in recs] and bnames == names, "read back differs"
        assert all(0 <= r[3] < 240 for r in back)
        assert all(r[4] < len(names) for r in back if r[2] in NAMED)
        print(f"verified: {len(back)} signs", file=sys.stderr)


if __name__ == "__main__":
    main()
