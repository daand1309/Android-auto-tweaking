#!/usr/bin/env python3
"""
Builds the road surfaces pack ("DMSF" v1) that Drive Mode draws the ground round the car from: the real outline of every
road, brick street, cycle path, pavement, parking bay, driveway and traffic island in the Netherlands.

    pip install numpy shapely==2.2.0
    ./fetch_bgt.sh extract.zip
    python3 build_surfaces.py extract.zip surfaces-nl.bin --roads roads-nl.bin --verify

Input: the BGT (Basisregistratie Grootschalige Topografie, Kadaster/PDOK, open data, CC-0), feature types wegdeel and
ondersteunendwegdeel, format gmllight, as https://api.pdok.nl/lv/bgt/download/v1_0/full/custom gives it. Only what
exists now is used (the file also holds every earlier version). roads-nl.bin says how fast one drives where: that decides
which line runs along a road's edge.

Format, little-endian: the 48-byte header and tile index of the buildings pack (magic "DMSF", step 1), and per tile, zlib:
    varint n, then n times
      u8       kind (1 road, 2 brick road, 3 cycle path, 4 pavement, 5 parking, 6 driveway, 7 island)
               + 16 above the ground, + 32 below it
      varint   points; the outline runs anticlockwise, has no holes and isn't closed
      zigzag   first point (lat, lon in 1e-6 degrees) from the previous piece's first point (the first: from the tile's
               corner), then every point from the one before
      roads only: runs of varint (sides * 8 + edge) until all sides are named, side i going from point i to the next:
               0 none (goes on in the next piece, or into something as flat), 1 kerb, 2 unbroken line (90 km/h and more),
               3 broken line (70, 80), 4 short dashes (60)
A tile is cut into 8 x 8 cells, so no piece is large. Pieces further than 60 m from any road for cars are left out.
"""
import argparse, collections, datetime, hashlib, math, multiprocessing, os, re, shutil, struct, sys, tempfile, time, zipfile, zlib

import numpy as np
import shapely

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_roads
import wkd
from build_buildings import put_varint, get_varint, unzigzag

MAGIC, VERSION = b"DMSF", 1
TILE_LAT, TILE_LON = 10000, 15000
CELLS = 8
BLOCK = 10              # tiles handled together, each way
M_PER_UDEG = 0.111195
NEAR_ROAD_M = 60.0
SIMPLIFY_M = 0.25       # as shapely.coverage_simplify takes it: the square root of the triangle a dropped point makes
ARC_OFF_M = 0.05
MIN_AREA_M2 = 0.5

ROAD, BRICK, CYCLE, WALK, PARKING, DRIVEWAY, ISLAND = range(1, 8)
NAMES = {ROAD: "road", BRICK: "brick", CYCLE: "cycle", WALK: "walk", PARKING: "parking", DRIVEWAY: "driveway", ISLAND: "island"}
DRIVE = {"rijbaan lokale weg", "rijbaan regionale weg", "rijbaan autosnelweg", "rijbaan autoweg", "OV-baan", "overweg", "woonerf"}
OTHER = {"fietspad": CYCLE, "voetpad": WALK, "voetgangersgebied": WALK, "voetpad op trap": WALK, "parkeervlak": PARKING, "inrit": DRIVEWAY,
         "verkeerseiland": ISLAND}
FLAT = {ROAD, BRICK, CYCLE, PARKING}     # beside a road: no kerb between them

TAG = {t: re.compile(rb"<imgeo-s:" + t + rb"[^>]*>([^<]*)<") for t in (b"bgt-functie", b"bgt-fysiekVoorkomen", b"relatieveHoogteligging", b"bgt-status")}
RING = re.compile(rb"<gml:(exterior|interior)>(.*?)</gml:\1>", re.S)
PART = re.compile(rb"<gml:(Arc|LineStringSegment|LinearRing)[^>]*>\s*<gml:posList[^>]*>([^<]*)<")


def kind_of(function, looks):
    if function in DRIVE:
        return BRICK if looks == "open verharding" else ROAD
    if function == "berm":
        return WALK if looks in ("open verharding", "gesloten verharding") else 0
    if function == "verkeerseiland" and looks in ("groenvoorziening", "onverhard"):
        return 0          # grass: the ground shows, with the road's kerb round it
    return OTHER.get(function, 0)


def arc(p):
    """Three points on a circle -> as many as it takes to stay within ARC_OFF_M of it."""
    (ax, ay), (bx, by), (cx, cy) = p
    d = 2 * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
    if abs(d) < 1e-6:
        return p
    ux = ((ax * ax + ay * ay) * (by - cy) + (bx * bx + by * by) * (cy - ay) + (cx * cx + cy * cy) * (ay - by)) / d
    uy = ((ax * ax + ay * ay) * (cx - bx) + (bx * bx + by * by) * (ax - cx) + (cx * cx + cy * cy) * (bx - ax)) / d
    r = math.hypot(ax - ux, ay - uy)
    if r > 5000:
        return p
    a, b, c = (math.atan2(y - uy, x - ux) for x, y in p)
    turn = (c - a) % (2 * math.pi)
    if (b - a) % (2 * math.pi) > turn:
        turn -= 2 * math.pi
    n = max(2, math.ceil(abs(turn) / (2 * math.acos(max(0.0, 1 - ARC_OFF_M / max(r, ARC_OFF_M))) or 1)))
    return [(ax, ay)] + [(ux + r * math.cos(a + turn * i / n), uy + r * math.sin(a + turn * i / n)) for i in range(1, n)] + [(cx, cy)]


def ring_points(gml):
    out = []
    for kind, text in PART.findall(gml):
        v = [float(x) for x in text.split()]
        p = list(zip(v[::2], v[1::2]))
        p = arc(p) if kind == b"Arc" and len(p) == 3 else p
        out += p[1:] if out and out[-1] == p[0] else p
    return out


def members(f):
    buf = b""
    while chunk := f.read(1 << 23):
        parts = (buf + chunk).split(b"</gml:featureMember>")
        buf = parts.pop()
        yield from parts


def pieces(path):
    """(kind, level, rings in RD metres) of everything that exists now."""
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if not name.endswith(".gml"):
                continue
            with z.open(name) as f:
                for m in members(f):
                    if b"<imgeo-s:eindRegistratie>" in m or b"<imgeo-s:objectEindTijd>" in m:
                        continue
                    t = {k: (r.search(m) or [b"", b""])[1].decode() for k, r in TAG.items()}
                    kind = kind_of(t[b"bgt-functie"], t[b"bgt-fysiekVoorkomen"])
                    if not kind or t[b"bgt-status"] != "bestaand":
                        continue
                    rings = [ring_points(r) for _, r in RING.findall(m)]
                    rings = [r for r in rings if len(r) >= 4]
                    if rings:
                        yield kind, int(t[b"relatieveHoogteligging"] or 0), rings


def sort_into_blocks(path, folder, log=sys.stderr):
    """Pass 1: every piece into the file of each block of tiles it touches, as degrees."""
    waiting, held, count = collections.defaultdict(bytearray), 0, collections.Counter()

    def flush():
        for (r, c), b in waiting.items():
            with open(f"{folder}/{r}_{c}", "ab") as f:
                f.write(b)
        waiting.clear()

    batch = []

    def convert():
        nonlocal held
        flat = np.array([p for _, _, rings in batch for r in rings for p in r])
        lat, lon = wkd.rd_to_wgs84(flat[:, 0], flat[:, 1])
        at = 0
        for kind, level, rings in batch:
            n = sum(map(len, rings))
            la, lo = lat[at:at + n] * 1e6, lon[at:at + n] * 1e6
            at += n
            rec = struct.pack("<BbHI", kind, max(-1, min(1, level)), len(rings), n) + struct.pack(f"<{len(rings)}I", *map(len, rings)) + np.column_stack([la, lo]).tobytes()
            h, w = TILE_LAT * BLOCK, TILE_LON * BLOCK
            for r in range(int((la.min() - 300) // h), int((la.max() + 300) // h) + 1):
                for c in range(int((lo.min() - 400) // w), int((lo.max() + 400) // w) + 1):
                    waiting[(r, c)] += rec
                    held += len(rec)
        batch.clear()
        if held > 256 << 20:
            flush()
            held = 0

    for p in pieces(path):
        count[NAMES[p[0]]] += 1
        batch.append(p)
        if len(batch) == 20000:
            convert()
    if batch:
        convert()
    flush()
    print("pieces that exist now:", dict(count), file=log)


def read_block(path):
    out = []
    with open(path, "rb") as f:
        b = f.read()
    at = 0
    while at < len(b):
        kind, level, nr, n = struct.unpack_from("<BbHI", b, at)
        at += 8
        sizes = struct.unpack_from(f"<{nr}I", b, at)
        at += 4 * nr
        pts = np.frombuffer(b, "<f8", 2 * n, at).reshape(-1, 2)
        at += 16 * n
        out.append((kind, level, np.split(pts, np.cumsum(sizes)[:-1])))
    return out


def polygons(g):
    return [p for p in shapely.get_parts(shapely.get_parts(g)) if p.geom_type == "Polygon" and p.area >= MIN_AREA_M2]


def without_holes(p):
    """Cut through its first hole, and again, until none is left."""
    if not len(p.interiors):
        return [p]
    x0, y0, x1, y1 = p.bounds
    hx0, hy0, hx1, hy1 = p.interiors[0].bounds
    x, y = (hx0 + hx1) / 2, (hy0 + hy1) / 2
    halves = (shapely.box(x0 - 1, y0 - 1, x, y1 + 1), shapely.box(x, y0 - 1, x1 + 1, y1 + 1)) if x1 - x0 >= y1 - y0 else \
        (shapely.box(x0 - 1, y0 - 1, x1 + 1, y), shapely.box(x0 - 1, y, x1 + 1, y1 + 1))
    return [q for h in halves for part in polygons(shapely.intersection(p, h)) for q in without_holes(part)]


class Roads:
    """Where the car roads are, and how fast one drives there."""

    def __init__(self, path):
        _, tiles = build_roads.read_pack(path)
        self.tiles = tiles

    def near(self, block, kx, y0, x0):
        r0, c0 = block[0] * BLOCK, block[1] * BLOCK
        ways = {w["id"]: w for r in range(r0 - 1, r0 + BLOCK + 1) for c in range(c0 - 1, c0 + BLOCK + 1) for w in self.tiles.get((r, c), ())}
        lines, limit = [], []
        for w in ways.values():
            lines.append(shapely.LineString(np.column_stack([(np.array(w["lon"]) - x0) * kx, (np.array(w["lat"]) - y0) * M_PER_UDEG])))
            v = w["speed"] or (100 if w["cls"] <= 1 else 50)
            limit.append(1 if v < 60 or w["roundabout"] else 2 if v >= 90 or w["cls"] == 0 else 3 if v >= 70 else 4)
        return shapely.STRtree(lines), np.array(limit)


ROADS = None


def do_block(job):
    path, block = job
    r0, c0 = block[0] * BLOCK, block[1] * BLOCK
    y0, x0 = r0 * TILE_LAT, c0 * TILE_LON
    kx = M_PER_UDEG * math.cos(math.radians((y0 + TILE_LAT * BLOCK / 2) / 1e6))
    tree, limit = ROADS.near(block, kx, y0, x0)
    if not len(limit):
        return block, {}, {}
    tiles, count = {}, collections.Counter()
    geoms, kinds, levels = [], [], []
    for kind, level, rings in read_block(path):
        m = [np.column_stack([(r[:, 1] - x0) * kx, (r[:, 0] - y0) * M_PER_UDEG]) for r in rings]
        try:
            g = shapely.Polygon(m[0], m[1:])
            geoms.append(g if g.is_valid else shapely.make_valid(g))
        except (shapely.errors.GEOSException, ValueError) as e:
            print("a piece left out: %s" % e, flush=True)
            continue
        kinds.append(kind)
        levels.append(level)
    geoms, kinds, levels = np.array(geoms, dtype=object), np.array(kinds), np.array(levels)
    keep = np.zeros(len(geoms), bool)
    keep[np.unique(tree.query(geoms, predicate="dwithin", distance=NEAR_ROAD_M)[0])] = True
    geoms, kinds, levels = geoms[keep], kinds[keep], levels[keep]
    if not len(geoms):
        return block, {}, {}
    index = shapely.STRtree(geoms)
    ch, cw = TILE_LAT * M_PER_UDEG / CELLS, TILE_LON * kx / CELLS

    def do_tile(ti, tj):
        by, bx = ti * TILE_LAT * M_PER_UDEG, tj * TILE_LON * kx
        tile = shapely.box(bx, by, bx + cw * CELLS, by + ch * CELLS)
        near = np.sort(index.query(shapely.buffer(tile, 15), predicate="intersects"))
        if not len(near):
            return
        whole, tags = [], []
        for level in (0, 1, -1):
            for kind in NAMES:
                of = near[(kinds[near] == kind) & (levels[near] == level)]
                if len(of):
                    whole.append(shapely.union_all(geoms[of], grid_size=0.01))
                    tags.append((kind, level))
        out, layers = [], {}
        for level in (0, 1, -1):
            k = [i for i, t in enumerate(tags) if t[1] == level]
            if k:
                shapes = shapely.coverage_simplify([whole[i] for i in k], SIMPLIFY_M)
                parts, of = shapely.get_parts(shapes, return_index=True)
                layers[level] = parts, np.array([tags[k[i]][0] for i in of]), shapely.STRtree(parts)
        for level, (parts, part_kind, here) in layers.items():
            for ci in range(CELLS):
                for cj in range(CELLS):
                    cell = shapely.box(bx + cj * cw, by + ci * ch, bx + (cj + 1) * cw, by + (ci + 1) * ch)
                    hit = np.sort(here.query(cell, predicate="intersects"))
                    for i, cut in zip(hit, shapely.intersection(parts[hit], cell)):
                        for p in polygons(cut):
                            out += [(part_kind[i], level, q) for q in without_holes(p)]
            # What runs along a road's sides: what lies just outside, and how fast one drives there.
            mine = [i for i, (kind, lv, *_) in enumerate(out) if lv == level and kind <= BRICK]
            rows = [np.array(shapely.geometry.polygon.orient(out[i][2]).exterior.coords) for i in mine]
            if not rows:
                continue
            a = np.concatenate([r[:-1] for r in rows])
            b = np.concatenate([r[1:] for r in rows])
            d = b - a
            ln = np.maximum(np.hypot(d[:, 0], d[:, 1]), 1e-9)
            mid = (a + b) / 2
            outside = shapely.points(mid + np.column_stack([d[:, 1], -d[:, 0]]) / ln[:, None] * 0.12)
            flat = np.zeros(len(mid), bool)
            q, t = here.query(outside, predicate="intersects")
            flat[q[np.isin(part_kind[t], list(FLAT))]] = True
            code = np.where(flat, 0, limit[tree.nearest(shapely.points(mid))])
            # A bridge is on another level than the road it carries on: they only touch there, one doesn't pass over the other.
            for other, (o_parts, o_kind, o_tree) in layers.items():
                if other != level:
                    q2, t2 = o_tree.query(outside, predicate="intersects")
                    road = o_kind[t2] <= BRICK
                    q2, t2 = q2[road], t2[road]
                    code[q2[shapely.distance(outside[q2], shapely.boundary(o_parts[t2])) < 0.3]] = 0
            # Beside a pavement there is a kerb, whatever the limit.
            walk = np.zeros(len(mid), bool)
            walk[q[np.isin(part_kind[t], [WALK, ISLAND])]] = True
            code[walk & (code > 0)] = 1
            at = 0
            for i, r in zip(mine, rows):
                out[i] = (*out[i][:2], r, code[at:at + len(r) - 1])
                at += len(r) - 1
        blob, n = encode(out, y0 + ti * TILE_LAT, x0 + tj * TILE_LON, y0, x0, kx, count)
        if n:
            tiles[(r0 + ti, c0 + tj)] = (blob, n)

    for ti in range(BLOCK):
        for tj in range(BLOCK):
            try:
                do_tile(ti, tj)
            except (shapely.errors.GEOSException, ValueError) as e:
                # One bad outline somewhere in the country costs its own tile, not the map (see build()).
                count["failed"] += 1
                print("tile %d %d: %s" % (r0 + ti, c0 + tj, e), flush=True)
    return block, tiles, dict(count)


def encode(out, corner_lat, corner_lon, y0, x0, kx, count):
    raw, n = bytearray(), 0
    pla, plo = corner_lat, corner_lon
    for kind, level, shape, *code in out:
        xy = shape if code else np.array(shapely.geometry.polygon.orient(shape).exterior.coords)
        la = np.rint(xy[:-1, 1] / M_PER_UDEG + y0).astype(int)
        lo = np.rint(xy[:-1, 0] / kx + x0).astype(int)
        keep = (la != np.roll(la, 1)) | (lo != np.roll(lo, 1))
        la, lo = la[keep], lo[keep]
        if len(la) < 3:
            continue
        n += 1
        count[NAMES[kind]] += 1
        count["points " + NAMES[kind]] += len(la)
        raw.append(int(kind) + (16 if level > 0 else 32 if level < 0 else 0))
        put_varint(raw, len(la))
        a, b = pla, plo
        pla, plo = int(la[0]), int(lo[0])
        for y, x in zip(la.tolist(), lo.tolist()):
            for v in (y - a, x - b):
                put_varint(raw, v << 1 if v >= 0 else -v * 2 - 1)
            a, b = y, x
        if code:
            c = code[0][keep]
            i = 0
            while i < len(c):
                j = i
                while j < len(c) and c[j] == c[i]:
                    j += 1
                put_varint(raw, (j - i) * 8 + int(c[i]))
                i = j
    head = bytearray()
    put_varint(head, n)
    return zlib.compress(bytes(head + raw), 9), n


def build(src, out, roads, date, jobs):
    global ROADS
    t0 = time.time()
    folder = tempfile.mkdtemp(prefix="bgt-")      # in $TMPDIR: some GBs for the whole country
    try:
        sort_into_blocks(src, folder)
        print("sorted, %.0f s" % (time.time() - t0), flush=True)
        ROADS = Roads(roads)
        work = sorted(((f"{folder}/{f}", tuple(map(int, f.split("_")))) for f in os.listdir(folder)), key=lambda j: -os.path.getsize(j[0]))
        tiles, count = {}, collections.Counter()
        with multiprocessing.get_context("fork").Pool(jobs) as pool:
            for i, (_, t, c) in enumerate(pool.imap_unordered(do_block, work)):
                tiles.update(t)
                count.update(c)
                if i % 20 == 0:
                    print("block %d of %d, %.0f s" % (i + 1, len(work), time.time() - t0), flush=True)
    finally:
        shutil.rmtree(folder)
    if count["failed"] * 200 > len(tiles):
        sys.exit("%d of %d tiles failed" % (count["failed"], len(tiles)))
    keys = sorted(tiles)
    rows, cols = [k[0] for k in keys], [k[1] for k in keys]
    header = struct.pack("<4sII4iIIIII", MAGIC, VERSION, date, min(rows) * TILE_LAT, min(cols) * TILE_LON, (max(rows) + 1) * TILE_LAT, (max(cols) + 1) * TILE_LON,
                         TILE_LAT, TILE_LON, len(keys), sum(tiles[k][1] for k in keys), 1)
    at = len(header) + 12 * len(keys)
    with open(out, "wb") as f:
        f.write(header)
        for k in keys:
            f.write(struct.pack("<III", k[0] << 16 | k[1], at, len(tiles[k][0])))
            at += len(tiles[k][0])
        for k in keys:
            f.write(tiles[k][0])
    print(dict(count))
    print("%d tiles, %.1f MB, %.0f s" % (len(keys), at / 1e6, time.time() - t0))


def read_header(path):
    with open(path, "rb") as f:
        h = struct.unpack("<4sII4iIIIII", f.read(48))
    assert h[0] == MAGIC and h[1] == VERSION
    return h


def read_tiles(path):
    """-> (row, col), [(kind, level, [(lat, lon)], [edge per side])], one tile after the other: the country doesn't fit in memory."""
    f = open(path, "rb")
    index = np.frombuffer(f.read(48 + 12 * read_header(path)[9])[48:], "<u4").reshape(-1, 3).tolist()
    for key, at, n in index:
        f.seek(at)
        raw = zlib.decompress(f.read(n))
        r, c = key >> 16, key & 0xFFFF
        many, p = get_varint(raw, 0)
        fa, fo, got = r * TILE_LAT, c * TILE_LON, []
        for _ in range(many):
            head = raw[p]
            m, p = get_varint(raw, p + 1)
            a, o, pts = fa, fo, []
            for j in range(m):
                v, p = get_varint(raw, p)
                w, p = get_varint(raw, p)
                a, o = a + unzigzag(v), o + unzigzag(w)
                if j == 0:
                    fa, fo = a, o
                pts.append((a, o))
            code = []
            while head & 15 <= BRICK and len(code) < m:
                v, p = get_varint(raw, p)
                code += [v & 7] * (v >> 3)
            assert len(code) in (0, m)
            got.append((head & 15, head >> 4, pts, code))
        assert p == len(raw)
        yield (r, c), got


def verify(path):
    h = read_header(path)
    n = area = 0
    for (r, c), got in read_tiles(path):
        for kind, level, pts, code in got:
            n += 1
            assert 1 <= kind <= 7 and level in (0, 1, 2) and len(pts) >= 3
            assert all(r * TILE_LAT - 1 <= a <= (r + 1) * TILE_LAT + 1 and c * TILE_LON - 1 <= o <= (c + 1) * TILE_LON + 1 for a, o in pts)
            area += sum(pts[i][1] * pts[(i + 1) % len(pts)][0] - pts[(i + 1) % len(pts)][1] * pts[i][0] for i in range(len(pts))) > 0
    assert n == h[10], (n, h[10])
    assert area >= n * 0.999, "outlines the wrong way round"
    print("verified: %d pieces in %d tiles, sha256 %s" % (n, h[9], hashlib.sha256(open(path, "rb").read()).hexdigest()[:16]))


if __name__ == "__main__":
    a = argparse.ArgumentParser()
    a.add_argument("src")
    a.add_argument("out")
    a.add_argument("--roads", required=True)
    a.add_argument("--date", type=int, default=int(datetime.date.today().strftime("%Y%m%d")))
    a.add_argument("--jobs", type=int, default=os.cpu_count())
    a.add_argument("--verify", action="store_true")
    o = a.parse_args()
    build(o.src, o.out, o.roads, o.date, o.jobs)
    if o.verify:
        verify(o.out)
