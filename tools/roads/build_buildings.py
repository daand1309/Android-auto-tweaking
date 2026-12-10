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

With --land it builds the land pack instead (`land-nl.bin`, the same format): water, green and wood areas at ground
level. The height byte holds the kind (1 water, 2 green, 3 wood). Areas come from closed ways and multipolygon
relations (outer rings only, holes dropped); ditches, streams, canals and rivers mapped only as lines become strips
of water. Every piece is clipped to the map tile it lies in. With --near roads-nl.bin only pieces within about
150 m of a car road are kept (the file stays small).

    pip install osmium numpy shapely==2.2.0
    python3 build_buildings.py netherlands-latest.osm.pbf land-nl.bin --land --near roads-nl.bin --verify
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

LAND_WATER, LAND_GREEN, LAND_WOOD = 1, 2, 3
LAND_NAMES = {LAND_WATER: "water", LAND_GREEN: "green", LAND_WOOD: "wood"}
LINE_WATER_M = {"ditch": 2.0, "drain": 2.0, "stream": 3.0, "canal": 12.0, "river": 25.0}   # width when `width` is missing
LINE_PIECE_M = 200.0   # lines are cut into pieces this long before they get their width
NEAR_CELL_M = 150.0    # --near: a piece is kept when it touches a cell with a car road, or one next to it
NEAR_LAT = int(NEAR_CELL_M / M_PER_UDEG)
NEAR_LON = int(NEAR_CELL_M / (M_PER_UDEG * math.cos(math.radians(52.2))))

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


def land_kind(tags):
    """1 water, 2 green, 3 wood for an area's tags, else None."""
    if tags.get("location") in ("underground", "underwater") or tags.get("tunnel") in ("yes", "culvert", "building_passage"):
        return None
    if tags.get("natural") == "water" or tags.get("waterway") == "riverbank" or tags.get("landuse") in ("basin", "reservoir"):
        return LAND_WATER
    if tags.get("landuse") == "forest" or tags.get("natural") == "wood":
        return LAND_WOOD
    if tags.get("landuse") in ("grass", "meadow", "village_green", "recreation_ground") \
            or tags.get("leisure") == "park" or tags.get("natural") == "grassland":
        return LAND_GREEN
    if tags.get("leisure") == "garden" and tags.get("access") in ("yes", "permissive"):
        return LAND_GREEN   # only gardens open to the public
    return None


LAND_KINDS = land_kind


def line_water_width(tags):
    """Width in metres of a waterway mapped as a line, or None when it should not be drawn (tunnel, culvert, unknown)."""
    kind = tags.get("waterway")
    if kind not in LINE_WATER_M:
        return None
    if tags.get("tunnel") not in (None, "no") or tags.get("covered") == "yes" or tags.get("location") == "underground":
        return None
    try:
        if int(str(tags.get("layer", "0")).split(";")[0]) < 0:
            return None
    except ValueError:
        pass
    return parse_m(tags.get("width")) or LINE_WATER_M[kind]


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
        self.kinds = {}   # height byte -> pieces (land mode: the kinds)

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
        self.put(la, lo, tags, None)

    def put(self, la, lo, tags, kind):
        """Stores one ring (no repeated last point; 1e-6 deg). `kind` is the land kind (land mode) or None."""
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
        if kind is not None:
            hh = kind
        else:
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
        self.kinds[hh] = self.kinds.get(hh, 0) + 1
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


def near_cells(roads_path):
    """--near: the set of grid cells (NEAR_CELL_M) that have a car road in them, from a road pack (DMRP).
    Segments are walked every <= 75 m so a long straight piece of road marks the cells under it too."""
    sys.path.insert(0, __import__("os").path.dirname(__import__("os").path.abspath(__file__)))
    import build_roads
    _hdr, tiles = build_roads.read_pack(roads_path)
    cells = set()
    for ways in tiles.values():
        for w in ways:
            la, lo = w["lat"], w["lon"]
            for i in range(len(la)):
                steps = 1
                if i + 1 < len(la):
                    dm = max(abs(la[i + 1] - la[i]) * M_PER_UDEG, abs(lo[i + 1] - lo[i]) * M_PER_UDEG * 0.62)
                    steps = max(1, int(dm / 75.0) + 1)
                for k in range(steps if i + 1 < len(la) else 1):
                    f = k / steps
                    a = la[i] + (la[i + 1] - la[i]) * f if i + 1 < len(la) else la[i]
                    b = lo[i] + (lo[i + 1] - lo[i]) * f if i + 1 < len(la) else lo[i]
                    cells.add((int(a // NEAR_LAT), int(b // NEAR_LON)))
    return cells


def near_road(cells, la0, lo0, la1, lo1):
    """True if the box (1e-6 deg) touches a road cell or one next to it."""
    for r in range(int(la0 // NEAR_LAT) - 1, int(la1 // NEAR_LAT) + 2):
        for c in range(int(lo0 // NEAR_LON) - 1, int(lo1 // NEAR_LON) + 2):
            if (r, c) in cells:
                return True
    return False


def add_land_geometry(t, geom, frame, kind, near):
    """Clips a shapely geometry (metres in `frame` = (lat0, lon0, kx)) to every map tile it touches and stores the pieces."""
    import shapely
    from shapely.geometry import box
    la0, lo0, kx = frame
    if geom.is_empty:
        return
    if not geom.is_valid:
        geom = geom.buffer(0)
    minx, miny, maxx, maxy = geom.bounds
    # tile rows / columns the bounds cover (frame metres -> 1e-6 deg)
    r0, r1 = int((la0 + miny / M_PER_UDEG) // TILE_LAT), int((la0 + maxy / M_PER_UDEG) // TILE_LAT)
    c0, c1 = int((lo0 + minx / kx) // TILE_LON), int((lo0 + maxx / kx) // TILE_LON)
    for row in range(r0, r1 + 1):
        for col in range(c0, c1 + 1):
            b = box((col * TILE_LON - lo0) * kx, (row * TILE_LAT - la0) * M_PER_UDEG,
                    ((col + 1) * TILE_LON - lo0) * kx, ((row + 1) * TILE_LAT - la0) * M_PER_UDEG)
            if not geom.intersects(b):
                continue
            piece = geom.intersection(b)
            for poly in getattr(piece, "geoms", [piece]):
                if poly.geom_type != "Polygon" or poly.is_empty:
                    continue
                coords = list(poly.exterior.coords)[:-1]   # outer ring only
                la = [la0 + y / M_PER_UDEG for _x, y in coords]
                lo = [lo0 + x / kx for x, _y in coords]
                if len(la) < 3:
                    continue
                if near is not None and not near_road(near, min(la), min(lo), max(la), max(lo)):
                    t.dropped_far += 1
                    continue
                t.put(la, lo, None, kind)


def read_land(path, index, near=None):
    """The land pack's pieces: water / green / wood areas (closed ways + multipolygons) and line water as strips."""
    from shapely.geometry import LineString, Polygon
    t = Tiles()
    t.dropped_far = 0
    areas = lines = 0
    # Only objects with a land-relevant key reach the Python loop (areas inherit their tags from the way / relation).
    # Locations are still cached from every node, and the area assembler still sees the untagged member ways.
    fp = (osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY | osmium.osm.RELATION)
          .with_locations(index).with_areas()
          .with_filter(osmium.filter.KeyFilter("natural", "waterway", "landuse", "leisure")))
    for o in fp:
        if isinstance(o, osmium.osm.Area):
            tags = {x.k: x.v for x in o.tags}
            kind = land_kind(tags)
            if kind is None:
                continue
            try:
                if int(str(tags.get("layer", "0")).split(";")[0]) < 0:
                    continue
            except ValueError:
                pass
            for ring in o.outer_rings():
                la = [n.location.y / 10.0 for n in ring if n.location.valid()]
                lo = [n.location.x / 10.0 for n in ring if n.location.valid()]
                if len(la) >= 2 and la[0] == la[-1] and lo[0] == lo[-1]:
                    la.pop(); lo.pop()
                if len(la) < 3:
                    t.dropped_other += 1
                    continue
                kx = M_PER_UDEG * math.cos(math.radians(la[0] / 1e6))
                frame = (la[0], lo[0], kx)
                poly = Polygon([((v - lo[0]) * kx, (u - la[0]) * M_PER_UDEG) for u, v in zip(la, lo)])
                areas += 1
                add_land_geometry(t, poly, frame, kind, near)
        elif isinstance(o, osmium.osm.Way) and "waterway" in o.tags:
            tags = {x.k: x.v for x in o.tags}
            w = line_water_width(tags)
            if w is None:
                continue
            la = [n.location.y / 10.0 for n in o.nodes if n.location.valid()]
            lo = [n.location.x / 10.0 for n in o.nodes if n.location.valid()]
            if len(la) < 2:
                continue
            kx = M_PER_UDEG * math.cos(math.radians(la[0] / 1e6))
            frame = (la[0], lo[0], kx)
            pts = [((v - lo[0]) * kx, (u - la[0]) * M_PER_UDEG) for u, v in zip(la, lo)]
            lines += 1
            for piece in cut_line(pts, LINE_PIECE_M):
                strip = LineString(piece).buffer(w / 2, cap_style="flat")
                add_land_geometry(t, strip, frame, LAND_WATER, near)
    print(f"read {areas} land areas and {lines} water lines: kept {t.count} pieces ({t.points} points), "
          f"{t.dropped_small} under {MIN_AREA_M2:.0f} m2, {t.dropped_far} too far from a car road, {t.dropped_other} other")
    print("kinds: " + ", ".join(f"{LAND_NAMES[k]} {t.kinds.get(k, 0)}" for k in sorted(LAND_NAMES)))
    return t


def cut_line(pts, max_len):
    """Cuts a polyline (metres) into runs of at most max_len, each sharing its end point with the next."""
    out, cur, run = [], [pts[0]], 0.0
    for p in pts[1:]:
        q = cur[-1]
        seg = math.hypot(p[0] - q[0], p[1] - q[1])
        while run + seg > max_len and seg > 0:
            f = (max_len - run) / seg
            mid = (q[0] + (p[0] - q[0]) * f, q[1] + (p[1] - q[1]) * f)
            cur.append(mid)
            out.append(cur)
            cur, run = [mid], 0.0
            q = mid
            seg = math.hypot(p[0] - q[0], p[1] - q[1])
        if seg > 0:
            cur.append(p)
            run += seg
    if len(cur) >= 2:
        out.append(cur)
    return out


def parse_expect(text):
    """--expect "water>=4,green=2,wood=1" -> [(kind, op, n)]."""
    names = {v: k for k, v in LAND_NAMES.items()}
    out = []
    for part in text.split(","):
        part = part.strip()
        op = ">=" if ">=" in part else "="
        name, n = part.split(op)
        out.append((names[name.strip()], op, int(n)))
    return out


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
    kinds = {}
    for key, (off, ln) in index.items():
        for _pts, hh in decode_tile(key[0], key[1], data[off:off + ln]):
            kinds[hh] = kinds.get(hh, 0) + 1
    assert kinds == t.kinds, (kinds, t.kinds)
    print(f"verify: {n} tiles, {total} buildings decoded, {len(t.sample)} samples found exactly")
    return kinds


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    ap.add_argument("--index", default="sparse_file_array")
    ap.add_argument("--parking", action="store_true", help="build the car parks pack (amenity=parking areas) instead")
    ap.add_argument("--land", action="store_true", help="build the land pack (water, green, wood; height byte = kind) instead")
    ap.add_argument("--near", metavar="ROADS_BIN", help="with --land: keep only pieces within ~150 m of a car road in this road pack")
    ap.add_argument("--expect", help='with --land --verify: assert the pieces per kind, e.g. "water>=4,green=2,wood=1"')
    args = ap.parse_args()
    if args.land and args.parking:
        ap.error("--land and --parking exclude each other")
    if (args.near or args.expect) and not args.land:
        ap.error("--near and --expect go with --land")
    date = int(args.date) if args.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    if args.land:
        t = read_land(args.input, args.index, near_cells(args.near) if args.near else None)
    else:
        t = read_buildings(args.input, args.index, args.parking)
    if not t.count:
        raise SystemExit("no land found" if args.land else "no car parks found" if args.parking else "no buildings found")
    size, biggest = write_pack(args.output, t, date)
    print(f"{t.count} buildings in {len(t.tiles)} tiles, {size / 1e6:.3f} MB (largest tile {biggest / 1e3:.1f} kB compressed)")
    with open(args.output, "rb") as f:
        print("sha256", hashlib.sha256(f.read()).hexdigest())
    if args.verify:
        kinds = verify(args.output, t)
        if args.land:
            print("verify kinds: " + ", ".join(f"{LAND_NAMES[k]} {kinds.get(k, 0)}" for k in sorted(LAND_NAMES)))
            assert set(kinds) <= set(LAND_NAMES), kinds
            for k, op, n in parse_expect(args.expect) if args.expect else []:
                got = kinds.get(k, 0)
                assert got >= n if op == ">=" else got == n, f"{LAND_NAMES[k]}: expected {op}{n}, got {got}"
            if args.expect:
                print("verify: kind counts as expected")


if __name__ == "__main__":
    main()
