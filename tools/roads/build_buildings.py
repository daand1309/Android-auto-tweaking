#!/usr/bin/env python3
"""
Builds the offline buildings pack ("DMRB" v1) that Drive Mode draws the 3D buildings round the car from.

    pip install osmium numpy
    python3 build_buildings.py netherlands-latest.osm.pbf buildings-nl.bin --verify

Input is any file pyosmium reads (.osm.pbf, or a small .osm XML for tests). The format is in README.md and
in app/src/main/java/com/daand/drivemusic/roads/BuildingPack.kt.

Only public OpenStreetMap footprints and a height (from `height`, `building:levels`, or a guess from the
building type) are kept: no names, no addresses, nothing personal.

With --parking it builds the car parks pack instead (`parking-nl.bin`, the same format): the outlines of
amenity=parking areas at ground level (not underground, multi-storey or rooftop ones), height 0. Drive Mode
draws them as flat car-park surface, including the many car parks whose aisles aren't mapped.
"""
import argparse
import datetime
import hashlib
import math
import random
import struct
import sys
import zlib

import osmium

MAGIC = b"DMRB"
VERSION = 1
TILE_LAT = 10000   # 1e-6 deg, the same tiles as the road pack
TILE_LON = 15000
STEP = 4           # coordinates stored in steps of 4e-6 deg (~0.45 m north-south, ~0.27 m east-west at 52 N)
HEADER_SIZE = 48
INDEX_ENTRY = 12
M_PER_UDEG = 0.111195
MIN_AREA_M2 = 30.0   # garden sheds and the like: not worth the bytes
SIMPLIFY_M = 0.5
MAX_POINTS = 60

PARKING_SKIP = {"underground", "multi-storey", "rooftop"}

SKIP = {"no", "roof", "carport", "ruins", "construction", "proposed", "demolished", "bunker", "canopy"}
LOW = {"garage", "garages", "shed", "hut", "cabin", "kiosk", "toilets", "bicycle_shed", "boathouse", "allotment_house"}
HOUSE = {"house", "detached", "semidetached_house", "terrace", "residential", "bungalow", "farm", "houseboat"}
TALL_TYPE = {"apartments": 14.0, "hotel": 15.0, "hospital": 16.0, "office": 12.0, "church": 18.0,
             "cathedral": 30.0, "chapel": 9.0, "mosque": 12.0, "dormitory": 12.0, "civic": 10.0}
WIDE = {"industrial": 8.0, "warehouse": 9.0, "barn": 7.5, "farm_auxiliary": 6.0, "greenhouse": 5.0,
        "retail": 7.0, "commercial": 9.0, "supermarket": 7.0, "school": 9.0, "university": 12.0,
        "sports_hall": 9.0, "stable": 6.0, "cowshed": 7.0, "service": 4.0, "transportation": 8.0,
        "train_station": 10.0, "parking": 10.0, "public": 10.0, "government": 10.0}


def parse_m(v):
    if not v:
        return None
    s = str(v).strip().lower().replace(",", ".").split(";")[0].strip()
    for suffix in ("meters", "metres", "meter", "m"):
        if s.endswith(suffix):
            s = s[: -len(suffix)].strip()
            break
    try:
        x = float(s)
    except ValueError:
        return None
    return x if 0.5 <= x <= 300 else None


def height_m(tags, area):
    """The building's height in metres: tagged height, else levels, else a guess by type and size."""
    h = parse_m(tags.get("height"))
    if h:
        return h
    try:
        lv = float(str(tags.get("building:levels", "")).replace(",", ".").split(";")[0])
    except ValueError:
        lv = 0.0
    kind = tags.get("building", "yes")
    if 0 < lv <= 80:
        roof = 2.5 if kind in HOUSE or kind == "yes" and lv <= 3 else 1.0
        return lv * 3.0 + roof
    if kind in LOW:
        return 3.0
    if kind in HOUSE:
        return 8.5
    if kind in TALL_TYPE:
        return TALL_TYPE[kind]
    if kind in WIDE:
        return WIDE[kind]
    # building=yes and anything else: by footprint
    if area < 40:
        return 3.5
    if area < 400:
        return 8.0
    return 9.0


def ring_area_m2(xs, ys):
    a = 0.0
    n = len(xs)
    for i in range(n):
        j = (i + 1) % n
        a += xs[i] * ys[j] - xs[j] * ys[i]
    return a / 2


def simplify_ring(xs, ys, tol):
    """Douglas-Peucker on a closed ring (no repeated last point): indices to keep, at least 3."""
    n = len(xs)
    if n <= 3:
        return list(range(n))
    # split at the point farthest from point 0
    far = max(range(n), key=lambda i: (xs[i] - xs[0]) ** 2 + (ys[i] - ys[0]) ** 2)
    keep = [False] * n
    keep[0] = keep[far] = True

    def dp(i, j):   # i < j, indices mod n handled by the caller giving j up to n
        stack = [(i, j)]
        while stack:
            a, b = stack.pop()
            if b - a < 2:
                continue
            ax, ay = xs[a % n], ys[a % n]
            bx, by = xs[b % n], ys[b % n]
            dx, dy = bx - ax, by - ay
            l2 = dx * dx + dy * dy
            best, at = -1.0, -1
            for k in range(a + 1, b):
                px, py = xs[k % n] - ax, ys[k % n] - ay
                if l2 == 0:
                    d = math.hypot(px, py)
                else:
                    d = abs(px * dy - py * dx) / math.sqrt(l2)
                if d > best:
                    best, at = d, k
            if best > tol:
                keep[at % n] = True
                stack.append((a, at))
                stack.append((at, b))

    dp(0, far)
    dp(far, n)
    idx = [i for i in range(n) if keep[i]]
    if len(idx) < 3:
        # a sliver: keep the three points spanning the most area
        idx = sorted({0, far, max(range(n), key=lambda k: abs((xs[far] - xs[0]) * (ys[k] - ys[0]) - (ys[far] - ys[0]) * (xs[k] - xs[0])))})
    return idx


def put_varint(out, n):
    while n >= 0x80:
        out.append((n & 0x7F) | 0x80)
        n >>= 7
    out.append(n)


def zigzag(n):
    return (n << 1) ^ (n >> 63)


def unzigzag(z):
    return (z >> 1) ^ -(z & 1)


def get_varint(buf, pos):
    n = shift = 0
    while True:
        b = buf[pos]
        pos += 1
        n |= (b & 0x7F) << shift
        if b < 0x80:
            return n, pos
        shift += 7


class Tiles:
    def __init__(self):
        # (row, col) -> bytearray of records, kept compact so ten million buildings fit in memory:
        #   i32 first latQ, i32 first lonQ, u16 length, then the building as encode_tile writes it after its first point
        self.tiles = {}
        self.count = 0
        self.points = 0
        self.dropped_small = 0
        self.dropped_other = 0
        self.bbox = [1 << 31, 1 << 31, -(1 << 31), -(1 << 31)]
        self.sample = []

    parking = False   # True: car parks (amenity=parking areas at ground level), height 0

    def add(self, tags, nodes):
        if self.parking:
            if tags.get("amenity") != "parking" or tags.get("parking") in PARKING_SKIP \
                    or tags.get("location") in ("underground", "underwater", "rooftop") or "building" in tags:
                self.dropped_other += 1
                return
        elif tags.get("building", "no") in SKIP or tags.get("location") in ("underground", "underwater"):
            self.dropped_other += 1
            return
        try:
            if int(str(tags.get("layer", "0")).split(";")[0]) < 0:
                self.dropped_other += 1
                return
        except ValueError:
            pass
        la, lo = [], []
        for nd in nodes:
            loc = nd.location
            if not loc.valid():
                continue
            la.append(loc.y / 10.0)   # 1e-6 deg (float)
            lo.append(loc.x / 10.0)
        if len(la) >= 2 and la[0] == la[-1] and lo[0] == lo[-1]:
            la.pop(); lo.pop()
        if len(la) < 3:
            self.dropped_other += 1
            return
        kx = M_PER_UDEG * math.cos(math.radians(la[0] / 1e6))
        xs = [(v - lo[0]) * kx for v in lo]
        ys = [(v - la[0]) * M_PER_UDEG for v in la]
        area = abs(ring_area_m2(xs, ys))
        if area < MIN_AREA_M2:
            self.dropped_small += 1
            return
        idx = simplify_ring(xs, ys, SIMPLIFY_M)
        if len(idx) > MAX_POINTS:
            idx = simplify_ring(xs, ys, SIMPLIFY_M * 4)
            if len(idx) > MAX_POINTS:
                idx = idx[:: -(-len(idx) // MAX_POINTS)]
        pts = []
        for i in idx:
            q = (int(round(la[i] / STEP)), int(round(lo[i] / STEP)))
            if not pts or pts[-1] != q:
                pts.append(q)
        if len(pts) >= 2 and pts[0] == pts[-1]:
            pts.pop()
        if len(pts) < 3:
            self.dropped_other += 1
            return
        hh = 0 if self.parking else max(1, min(255, int(round(height_m(tags, area) * 2))))
        cla = sum(p[0] for p in pts) * STEP / len(pts)
        clo = sum(p[1] for p in pts) * STEP / len(pts)
        key = (int(cla // TILE_LAT), int(clo // TILE_LON))
        rec = bytearray()
        put_varint(rec, len(pts))
        rec.append(hh)
        for i in range(1, len(pts)):
            put_varint(rec, zigzag(pts[i][0] - pts[i - 1][0]))
            put_varint(rec, zigzag(pts[i][1] - pts[i - 1][1]))
        buf = self.tiles.get(key)
        if buf is None:
            buf = self.tiles[key] = bytearray()
        buf += struct.pack("<iiH", pts[0][0], pts[0][1], len(rec))
        buf += rec
        self.count += 1
        self.points += len(pts)
        b = self.bbox
        b[0] = min(b[0], int(cla)); b[1] = min(b[1], int(clo)); b[2] = max(b[2], int(cla)); b[3] = max(b[3], int(clo))
        if len(self.sample) < 400 or random.random() < 400.0 / self.count:
            if len(self.sample) >= 400:
                self.sample[random.randrange(400)] = (key, pts, hh)
            else:
                self.sample.append((key, pts, hh))


def read_buildings(path, index, parking=False):
    t = Tiles()
    t.parking = parking
    fp = (osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY)
          .with_locations(index)
          .with_filter(osmium.filter.TagFilter(("amenity", "parking")) if parking else osmium.filter.KeyFilter("building")))
    seen = 0
    for w in fp:
        if not isinstance(w, osmium.osm.Way):
            continue
        seen += 1
        t.add({x.k: x.v for x in w.tags}, w.nodes)
        if seen % 1000000 == 0:
            print(f"  ... {seen} building ways read, {t.count} kept", file=sys.stderr, flush=True)
    what = "car park" if parking else "building"
    print(f"read {seen} {what} ways: kept {t.count} ({t.points} points), "
          f"{t.dropped_small} under {MIN_AREA_M2:.0f} m2, {t.dropped_other} other (no walls, underground, broken)")
    return t


def encode_tile(row, col, buf):
    """Blob before compression, from a tile's records. Buildings sorted south-north in ~45 m strips, then west-east."""
    items = []
    pos = 0
    while pos < len(buf):
        a, b, ln = struct.unpack_from("<iiH", buf, pos)
        pos += 10
        items.append((a, b, pos, ln))
        pos += ln
    items.sort(key=lambda it: (it[0] // 100, it[1]))
    out = bytearray()
    put_varint(out, len(items))
    pla, plo = row * TILE_LAT // STEP, col * TILE_LON // STEP
    for a, b, at, ln in items:
        n, p = get_varint(buf, at)
        put_varint(out, n)
        out.append(buf[p])
        put_varint(out, zigzag(a - pla))
        put_varint(out, zigzag(b - plo))
        pla, plo = a, b
        out += buf[p + 1:at + ln]
    return out


def decode_tile(row, col, blob):
    raw = zlib.decompress(blob)
    n, pos = get_varint(raw, 0)
    out = []
    pla, plo = row * TILE_LAT // STEP, col * TILE_LON // STEP
    for _ in range(n):
        k, pos = get_varint(raw, pos)
        hh = raw[pos]; pos += 1
        z, pos = get_varint(raw, pos); a = pla + unzigzag(z)
        z, pos = get_varint(raw, pos); b = plo + unzigzag(z)
        pla, plo = a, b
        pts = [(a, b)]
        for _ in range(k - 1):
            z, pos = get_varint(raw, pos); a += unzigzag(z)
            z, pos = get_varint(raw, pos); b += unzigzag(z)
            pts.append((a, b))
        out.append((pts, hh))
    assert pos == len(raw), "trailing bytes"
    return out


def write_pack(path, t, date):
    keys = sorted(t.tiles, key=lambda k: (k[0] << 16) | k[1])
    blobs = {}
    for k in keys:
        blobs[k] = zlib.compress(bytes(encode_tile(k[0], k[1], t.tiles[k])), 9)
        t.tiles[k] = None
    b = t.bbox
    header = bytearray(MAGIC)
    header += struct.pack("<IIiiiiIIIII", VERSION, date, b[0], b[1], b[2], b[3], TILE_LAT, TILE_LON, len(keys), t.count, STEP)
    assert len(header) == HEADER_SIZE
    off = HEADER_SIZE + INDEX_ENTRY * len(keys)
    index = bytearray()
    for k in keys:
        index += struct.pack("<III", (k[0] << 16) | k[1], off, len(blobs[k]))
        off += len(blobs[k])
    with open(path, "wb") as f:
        f.write(header)
        f.write(index)
        for k in keys:
            f.write(blobs[k])
    return off, max((len(v) for v in blobs.values()), default=0)


def verify(path, t):
    with open(path, "rb") as f:
        data = f.read()
    assert data[:4] == MAGIC
    ver, date, a, b, c, d, tla, tlo, n, count, step = struct.unpack_from("<IIiiiiIIIII", data, 4)
    assert ver == VERSION and tla == TILE_LAT and tlo == TILE_LON and step == STEP and count == t.count
    index = {}
    last = -1
    total = 0
    for i in range(n):
        k, off, ln = struct.unpack_from("<III", data, HEADER_SIZE + INDEX_ENTRY * i)
        assert k > last, "index not sorted"
        last = k
        index[(k >> 16, k & 0xFFFF)] = (off, ln)
    for key, (off, ln) in index.items():
        total += len(decode_tile(key[0], key[1], data[off:off + ln]))
    assert total == t.count, (total, t.count)
    for key, pts, hh in t.sample:
        off, ln = index[key]
        got = decode_tile(key[0], key[1], data[off:off + ln])
        assert (pts, hh) in got, "a sampled building did not come back"
    print(f"verify: {n} tiles, {total} buildings decoded, {len(t.sample)} samples found exactly")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    ap.add_argument("--index", default="sparse_file_array")
    ap.add_argument("--parking", action="store_true", help="build the car parks pack (amenity=parking areas) instead")
    args = ap.parse_args()
    date = int(args.date) if args.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    t = read_buildings(args.input, args.index, args.parking)
    if not t.count:
        raise SystemExit("no car parks found" if args.parking else "no buildings found")
    size, biggest = write_pack(args.output, t, date)
    print(f"{t.count} buildings in {len(t.tiles)} tiles, {size / 1e6:.3f} MB (largest tile {biggest / 1e3:.1f} kB compressed)")
    with open(args.output, "rb") as f:
        print("sha256", hashlib.sha256(f.read()).hexdigest())
    if args.verify:
        verify(args.output, t)


if __name__ == "__main__":
    main()
