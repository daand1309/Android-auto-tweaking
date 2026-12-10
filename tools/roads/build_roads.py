#!/usr/bin/env python3
"""
Builds the offline road pack ("DMRP" v1) that Drive Music draws the real road from.

    pip install osmium numpy
    python3 build_roads.py netherlands-latest.osm.pbf roads-nl.bin --verify

Input is any file pyosmium reads (.osm.pbf, or a small .osm XML for tests). The binary format is
documented in README.md and in app/src/main/java/com/daand/drivemusic/roads/RoadPack.kt.

Nothing personal is in the output: it is public OpenStreetMap geometry only.
"""
import argparse
import datetime
import hashlib
import math
import random
import struct
import sys
from array import array

import numpy as np
import osmium

MAGIC = b"DMRP"
VERSION = 3   # 2: lane markings per way; 3: street names (a name table per tile); readers take 1 and 2 too
TILE_LAT = 10000   # 0.010 deg  (~1.1 km)
TILE_LON = 15000   # 0.015 deg  (~1.0 km at 52 N)
HEADER_SIZE = 48
INDEX_ENTRY = 12

CLASSES = ["motorway", "trunk", "primary", "secondary", "tertiary",
           "unclassified", "residential", "living_street", "service", "cycleway", "sidewalk"]
CYCLE_CLASS = 9
SIDEWALK_CLASS = 10
# --cycleways: the cycle-path pack ("DMCP", same layout, class 9 only) instead of the car roads.
CYCLE_MAGIC = b"DMCP"
CYCLE_MODE = False
# --sidewalks: the sidewalk pack ("DMSW", same layout, class 10 only): highway=footway|path + footway=sidewalk.
SIDEWALK_MAGIC = b"DMSW"
SIDEWALK_MODE = False
CLASS_ID = {n: i for i, n in enumerate(CLASSES)}
LINKS = {n + "_link": n for n in ("motorway", "trunk", "primary", "secondary", "tertiary")}

# Metres per micro-degree (1e-6 deg) of latitude; longitude is scaled by cos(lat).
M_PER_UDEG = 0.111195


# ------------------------------------------------------------------ tag parsing

def _first_int(v):
    if not v:
        return 0
    for part in str(v).replace(",", ";").split(";"):
        part = part.strip().split(" ")[0]
        try:
            return int(float(part))
        except ValueError:
            continue
    return 0


def parse_lanes(v):
    n = _first_int(v)
    return n if 0 < n <= 15 else 0


def parse_width_dm(v):
    """OSM width is metres ("7", "7.5", "7 m"); stored in decimetres. 0 = unknown."""
    if not v:
        return 0
    s = str(v).strip().lower().replace(",", ".")
    for suffix in ("meters", "metres", "m"):
        if s.endswith(suffix):
            s = s[: -len(suffix)].strip()
            break
    try:
        dm = int(round(float(s) * 10))
    except ValueError:
        return 0
    return dm if 10 <= dm <= 600 else 0


_NAMED_SPEEDS = {"nl:urban": 50, "nl:rural": 80, "nl:motorway": 100, "nl:trunk": 100, "walk": 7, "nl:living_street": 15}


def parse_maxspeed(v):
    if not v:
        return 0
    s = str(v).strip().lower()
    if s in _NAMED_SPEEDS:
        return _NAMED_SPEEDS[s]
    try:
        if s.endswith("mph"):
            return min(255, int(round(float(s[:-3].strip()) * 1.609)))
        return min(255, int(float(s.replace("km/h", "").strip())))
    except ValueError:
        return 0


# ------------------------------------------------------------------ lane markings (version 2)

# turn:lanes values -> bits of one lane's arrow (slight / sharp turns drawn as the plain turn).
TURN_BITS = {"left": 1, "slight_left": 1, "sharp_left": 1, "through": 2, "right": 4, "slight_right": 4,
             "sharp_right": 4, "reverse": 8, "merge_to_left": 16, "merge_to_right": 32}
CYCLE_LANE = {"lane": 1, "opposite_lane": 1, "shared_lane": 2}   # 1 a marked cycle lane, 2 a suggestion lane
BUS_LANE = {"lane", "opposite_lane"}


def parse_turn_lanes(v):
    """'left|through;right|right' -> [1, 6, 4] (left to right in the direction of travel); None if none / unusable."""
    if not v:
        return None
    lanes = str(v).split("|")
    if not 1 <= len(lanes) <= 8:
        return None
    out = []
    for lane in lanes:
        m = 0
        for part in lane.split(";"):
            m |= TURN_BITS.get(part.strip(), 0)
        out.append(m)
    return out if any(out) else None


def _sides(tags, key, value_of, oneway):
    """(right, left) of the way's drawing direction for cycleway= / busway= style tags."""
    both = value_of(tags.get(key + ":both"))
    right = value_of(tags.get(key + ":right")) or both
    left = value_of(tags.get(key + ":left")) or both
    plain_v = tags.get(key)
    plain = value_of(plain_v)
    if plain:
        if plain_v == "opposite_lane":                 # against a one-way street: on its left
            left = left or plain
        elif oneway == 1:
            right = right or plain
        elif oneway == 2:                              # one-way against the drawing: its right is the way's left
            left = left or plain
        else:
            right = right or plain
            left = left or plain
    return right or 0, left or 0


def markings_of(tags, oneway):
    """The lane markings OSM gives for a car road (version 2): a dict, all empty when there are none."""
    fwd = parse_turn_lanes(tags.get("turn:lanes:forward"))
    bwd = parse_turn_lanes(tags.get("turn:lanes:backward"))
    plain = parse_turn_lanes(tags.get("turn:lanes"))
    if plain and oneway == 1:
        fwd = fwd or plain
    elif plain and oneway == 2:
        bwd = bwd or plain
    cyc_r, cyc_l = _sides(tags, "cycleway", lambda v: CYCLE_LANE.get(v or "", 0), oneway)
    bus_r, bus_l = _sides(tags, "busway", lambda v: 1 if v in BUS_LANE else 0, oneway)
    sh = (tags.get("shoulder") or "").lower()
    sh_r = sh in ("yes", "right", "both") or tags.get("shoulder:right") == "yes" or tags.get("shoulder:both") == "yes"
    sh_l = sh in ("left", "both") or tags.get("shoulder:left") == "yes" or tags.get("shoulder:both") == "yes"
    return dict(turn_fwd=fwd, turn_bwd=bwd, cycle_r=cyc_r, cycle_l=cyc_l, bus_r=bus_r, bus_l=bus_l,
                shoulder_r=sh_r, shoulder_l=sh_l)


def marking_bytes(m):
    """Version 2's extra bytes after the attributes: X, Y, then the turn lanes forward / backward if any."""
    x = (1 if m["turn_fwd"] else 0) | (2 if m["turn_bwd"] else 0) | (m["cycle_r"] << 2) | (m["cycle_l"] << 4) \
        | (0x40 if m["bus_r"] else 0) | (0x80 if m["bus_l"] else 0)
    y = (1 if m["shoulder_r"] else 0) | (2 if m["shoulder_l"] else 0)
    out = bytearray([x, y])
    for lanes in (m["turn_fwd"], m["turn_bwd"]):
        if lanes:
            out.append(len(lanes))
            out.extend(lanes)
    return bytes(out)


NO_MARKS = bytes(2)


def compact_marks(m):
    """The version 2 bytes, kept per way while the build runs (a shared object for the many ways without any)."""
    b = marking_bytes(m)
    return NO_MARKS if b == NO_MARKS else b


def cycle_attrs(tags):
    """Returns (CYCLE_CLASS, flags dict) for a separate cycle path (fietspad), or None."""
    hw = tags.get("highway")
    if hw == "cycleway":
        pass
    elif hw in ("path", "footway", "bridleway", "track") and tags.get("bicycle") == "designated":
        pass
    else:
        return None
    if tags.get("area") == "yes" or tags.get("access") in ("no", "private") or tags.get("bicycle") in ("no", "private"):
        return None
    ow = tags.get("oneway:bicycle", tags.get("oneway", ""))
    oneway = 1 if ow in ("yes", "true", "1") else 2 if ow in ("-1", "reverse") else 0
    bridge = tags.get("bridge", "no") not in ("no", "")
    tunnel = tags.get("tunnel", "no") not in ("no", "")
    layer = max(-4, min(3, _first_int(tags.get("layer"))))
    return CYCLE_CLASS, dict(link=False, oneway=oneway, roundabout=False, bridge=bridge, tunnel=tunnel, layer=layer,
                             lanes=None, width_dm=parse_width_dm(tags.get("width")), speed=None, marks=None,
                             name=street_name(tags))


def sidewalk_attrs(tags):
    """Returns (SIDEWALK_CLASS, flags dict) for a mapped sidewalk (stoep), or None. Carries no street name on purpose (not drawn)."""
    if tags.get("highway") not in ("footway", "path") or tags.get("footway") != "sidewalk":
        return None
    if tags.get("area") == "yes" or tags.get("access") in ("no", "private"):
        return None
    bridge = tags.get("bridge", "no") not in ("no", "")
    tunnel = tags.get("tunnel", "no") not in ("no", "")
    layer = max(-4, min(3, _first_int(tags.get("layer"))))
    return SIDEWALK_CLASS, dict(link=False, oneway=0, roundabout=False, bridge=bridge, tunnel=tunnel, layer=layer,
                                lanes=None, width_dm=parse_width_dm(tags.get("width")), speed=None, marks=None,
                                name=None)


def way_attrs(tags):
    """Returns (class_id, flags dict) for a car road, or None if the way is not kept."""
    if SIDEWALK_MODE:
        return sidewalk_attrs(tags)
    if CYCLE_MODE:
        return cycle_attrs(tags)
    hw = tags.get("highway")
    if not hw or hw in ("cycleway", "sidewalk"):   # "sidewalk" is a pack class here, not a car road tag
        return None
    link = hw in LINKS
    base = LINKS.get(hw, hw)
    if base not in CLASS_ID:
        return None  # also drops highway=construction / proposed / track / footway ...
    if tags.get("area") == "yes":
        return None
    if base == "service" and tags.get("service") and tags.get("service") != "parking_aisle":
        # Driveways, alleys, drive-throughs, ...: only plain service roads (size!). Parking aisles are kept (owner,
        # 9 Dec 2026): car parks are drawn, and the car is still on the map in one (private ones are dropped below).
        return None
    ok_override = tags.get("motor_vehicle") in ("yes", "designated", "permissive", "destination", "delivery")
    if not ok_override:
        if tags.get("access") in ("no", "private"):
            return None
        if tags.get("motor_vehicle") in ("no", "private"):
            return None
        if tags.get("vehicle") in ("no", "private"):
            return None
    roundabout = tags.get("junction") in ("roundabout", "circular")
    ow = tags.get("oneway", "")
    if ow in ("yes", "true", "1"):
        oneway = 1
    elif ow in ("-1", "reverse"):
        oneway = 2
    elif ow in ("no", "false", "0"):
        oneway = 0
    else:
        oneway = 1 if (roundabout or base == "motorway") else 0
    bridge = tags.get("bridge", "no") not in ("no", "")
    tunnel = tags.get("tunnel", "no") not in ("no", "")
    layer = max(-4, min(3, _first_int(tags.get("layer"))))
    return CLASS_ID[base], dict(
        link=link, oneway=oneway, roundabout=roundabout, bridge=bridge, tunnel=tunnel, layer=layer,
        lanes=parse_lanes(tags.get("lanes")), width_dm=parse_width_dm(tags.get("width")),
        speed=parse_maxspeed(tags.get("maxspeed")), marks=compact_marks(markings_of(tags, oneway)),
        name=street_name(tags))


def street_name(tags):
    """The name Drive Mode shows under the car: the street's name, else its road number (N206, A44); None without."""
    n = (tags.get("name") or tags.get("ref") or "").strip()
    if not n:
        return None
    n = n.split(";")[0].strip()
    return sys.intern(n[:48]) if n else None


# ------------------------------------------------------------------ varints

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
    shift = 0
    n = 0
    while True:
        b = buf[pos]
        pos += 1
        n |= (b & 0x7F) << shift
        if b < 0x80:
            return n, pos
        shift += 7


# ------------------------------------------------------------------ geometry

def douglas_peucker(xs, ys, keep, tol):
    """Indices to keep: both ends, every index in `keep` (junctions), and what DP needs (tolerance in metres)."""
    n = len(xs)
    if n <= 2:
        return list(range(n))
    marks = [False] * n
    fixed = sorted({0, n - 1} | set(keep))
    for k in fixed:
        marks[k] = True
    for a, b in zip(fixed, fixed[1:]):
        stack = [(a, b)]
        while stack:
            i, j = stack.pop()
            if j - i < 2:
                continue
            x1, y1, x2, y2 = xs[i], ys[i], xs[j], ys[j]
            dx, dy = x2 - x1, y2 - y1
            seg2 = dx * dx + dy * dy
            if j - i > 12:
                px = np.asarray(xs[i + 1:j]) - x1
                py = np.asarray(ys[i + 1:j]) - y1
                if seg2 == 0:
                    d = np.hypot(px, py)
                else:
                    t = np.clip((px * dx + py * dy) / seg2, 0.0, 1.0)
                    d = np.hypot(px - t * dx, py - t * dy)
                m = int(np.argmax(d))
                dmax = float(d[m])
                idx = i + 1 + m
            else:
                dmax, idx = -1.0, -1
                for k in range(i + 1, j):
                    px, py = xs[k] - x1, ys[k] - y1
                    if seg2 == 0:
                        dd = math.hypot(px, py)
                    else:
                        t = max(0.0, min(1.0, (px * dx + py * dy) / seg2))
                        dd = math.hypot(px - t * dx, py - t * dy)
                    if dd > dmax:
                        dmax, idx = dd, k
            if dmax > tol:
                marks[idx] = True
                stack.append((i, idx))
                stack.append((idx, j))
    return [i for i, m in enumerate(marks) if m]


def tiles_of_polyline(lat, lon):
    """Every tile (row, col) the polyline touches: segments that leave a tile are walked through the grid exactly."""
    out = set()
    prev = None
    for la, lo in zip(lat, lon):
        r, c = la // TILE_LAT, lo // TILE_LON
        out.add((r, c))
        if prev is not None:
            pla, plo, pr, pc = prev
            if pr != r or pc != c:
                dla, dlo = la - pla, lo - plo
                ts = [0.0, 1.0]
                for rr in range(min(pr, r) + 1, max(pr, r) + 1):
                    ts.append((rr * TILE_LAT - pla) / dla)
                for cc in range(min(pc, c) + 1, max(pc, c) + 1):
                    ts.append((cc * TILE_LON - plo) / dlo)
                ts.sort()
                for t0, t1 in zip(ts, ts[1:]):
                    tm = (t0 + t1) / 2
                    out.add((int((pla + dla * tm) // TILE_LAT), int((plo + dlo * tm) // TILE_LON)))
        prev = (la, lo, r, c)
    return out


# ------------------------------------------------------------------ pass 1: read the pbf

class Collector:
    def __init__(self):
        self.attrs = []          # (cls, flags) per kept way
        self.starts = array("q", [0])
        self.lat7 = array("i")   # 1e-7 deg, as osmium gives them
        self.lon7 = array("i")
        self.refs = array("q")
        self.skipped_nodes = 0

    def add(self, cls, flags, nodes):
        n0 = len(self.refs)
        for nd in nodes:
            loc = nd.location
            if not loc.valid():     # node outside the extract: drop the point, not the road
                self.skipped_nodes += 1
                continue
            self.refs.append(nd.ref)
            self.lat7.append(loc.y)
            self.lon7.append(loc.x)
        if len(self.refs) - n0 < 2:
            del self.refs[n0:], self.lat7[n0:], self.lon7[n0:]
            return
        self.attrs.append((cls, flags))
        self.starts.append(len(self.refs))


def read_roads(path, index):
    col = Collector()
    # with_locations(sparse_file_array): node positions go to an on-disk sparse index (16 bytes per node,
    # ~5 GB scratch for the Netherlands) instead of RAM, which keeps a 7 GB runner happy. The key filter
    # means Python only ever sees the highway ways.
    fp = (osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY)
          .with_locations(index)
          .with_filter(osmium.filter.KeyFilter("highway")))
    seen = 0
    for w in fp:
        seen += 1
        a = way_attrs({t.k: t.v for t in w.tags})
        if a is not None:
            col.add(a[0], a[1], w.nodes)
        if seen % 500000 == 0:
            print(f"  ... {seen} highway ways read, {len(col.attrs)} kept", file=sys.stderr, flush=True)
    print(f"read {seen} highway ways, kept {len(col.attrs)} car roads "
          f"({len(col.refs)} points, {col.skipped_nodes} points outside the extract)")
    return col


# ------------------------------------------------------------------ speed limits, widths, lanes from the WKD

# Layer -> the road's field it fills in, and how close two values must be to count as agreeing (the log's check).
WKD_FIELDS = {"speed": ("speed", 0), "width": ("width_dm", 5), "lanes": ("lanes", 0)}


def fill_wkd(col, layers):
    """Roads OSM gives no maxspeed / width / lanes take Rijkswaterstaat's (wkd.py); OSM's own always wins.
    [layers]: {"speed" | "width" | "lanes": GeoPackage path}."""
    import os
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from wkd import WkdLines, carriageway_ids
    # Widths and lanes only for carriageways (their tables also hold cycle paths); the speed table says which.
    if "speed" not in layers:
        layers = {k: v for k, v in layers.items() if k == "speed"}
        print("WKD widths and lanes need the speed-limit file too (it says which sections are carriageways): skipped")
    cars = carriageway_ids(layers["speed"]) if len(layers) > 1 else None
    lat7 = np.frombuffer(col.lat7, dtype=np.int32)
    lon7 = np.frombuffer(col.lon7, dtype=np.int32)
    ways = [(lat7[col.starts[wi]:col.starts[wi + 1]] / 1e7, lon7[col.starts[wi]:col.starts[wi + 1]] / 1e7,
             col.attrs[wi][1]["oneway"]) for wi in range(len(col.attrs))]
    if not layers:
        return
    for layer, path in layers.items():
        field, tol = WKD_FIELDS[layer]
        wkd = WkdLines.read(path, layer, only=None if layer == "speed" else cars)
        # Every road is matched: the ones OSM already has a value for keep it, and show how well the two agree.
        got = wkd.values_for(ways).tolist()
        del wkd
        had = filled = both = same = 0
        for wi, v in enumerate(got):
            f = col.attrs[wi][1]
            if f[field]:
                had += 1
                if v:
                    both += 1
                    same += abs(v - f[field]) <= tol
            elif v:
                f[field] = v
                filled += 1
        print(f"{field}: {had} roads from OSM, {filled} filled in from the WKD, {len(got) - had - filled} unknown "
              f"(of {len(got)})")
        if both:
            print(f"{field} check: where both have one, the WKD agrees with OSM on {same} of {both} roads "
                  f"({100.0 * same / both:.1f}%)")


# ------------------------------------------------------------------ encode

def q(v7):
    """1e-7 deg -> 1e-6 deg, rounded half away from zero."""
    return (v7 + 5) // 10 if v7 >= 0 else -((-v7 + 5) // 10)


def attr_bytes(cls, f):
    a = cls | (0x10 if f["link"] else 0) | (0x20 if f["roundabout"] else 0) | (0x40 if f["bridge"] else 0) | (0x80 if f["tunnel"] else 0)
    b = f["oneway"] | ((f["layer"] + 4) << 2)
    out = bytearray()
    if f["lanes"]:
        b |= 0x20
    if f["width_dm"]:
        b |= 0x40
    if f["speed"]:
        b |= 0x80
    out.append(a)
    out.append(b)
    if f["lanes"]:
        out.append(f["lanes"])
    if f["width_dm"]:
        put_varint(out, f["width_dm"])
    if f["speed"]:
        out.append(f["speed"])
    out += f.get("marks") or NO_MARKS
    return bytes(out)


class Way:
    __slots__ = ("cls", "attr", "lat", "lon", "tiles", "raw", "name")


def simplify_all(col, tol, keep_raw=False):
    """Quantise and simplify every way; junction nodes (shared with another way) are never removed."""
    refs = np.frombuffer(col.refs, dtype=np.int64)
    uniq, counts = np.unique(refs, return_counts=True)
    shared = uniq[counts >= 2]
    del uniq, counts
    print(f"{len(shared)} shared (junction) nodes")
    is_shared = np.isin(refs, shared)
    del shared
    lat7 = np.frombuffer(col.lat7, dtype=np.int32)
    lon7 = np.frombuffer(col.lon7, dtype=np.int32)
    ways = []
    for wi in range(len(col.attrs)):
        s, e = col.starts[wi], col.starts[wi + 1]
        junction = set(np.flatnonzero(is_shared[s:e]).tolist())
        la, lo, keep = [], [], []
        raw_la, raw_lo = [], []
        for i, (a7, b7) in enumerate(zip(lat7[s:e].tolist(), lon7[s:e].tolist())):
            a, b = q(a7), q(b7)
            raw_la.append(a)
            raw_lo.append(b)
            if la and la[-1] == a and lo[-1] == b:   # duplicate after quantising
                if i in junction and (len(la) - 1) not in keep:
                    keep.append(len(la) - 1)
                continue
            if i in junction:
                keep.append(len(la))
            la.append(a)
            lo.append(b)
        if len(la) < 2:
            continue
        kx = math.cos(math.radians(la[0] / 1e6)) * M_PER_UDEG
        idx = douglas_peucker([v * kx for v in lo], [v * M_PER_UDEG for v in la], keep, tol)
        w = Way()
        w.cls = col.attrs[wi][0]
        w.attr = attr_bytes(*col.attrs[wi])
        w.name = col.attrs[wi][1].get("name")
        w.lat = [la[i] for i in idx]
        w.lon = [lo[i] for i in idx]
        w.tiles = tiles_of_polyline(w.lat, w.lon)
        w.raw = (raw_la, raw_lo) if keep_raw and len(ways) % 7 == 0 else None
        ways.append(w)
    return ways


def encode_delta(w):
    g = bytearray()
    for i in range(1, len(w.lat)):
        put_varint(g, zigzag(w.lat[i] - w.lat[i - 1]))
        put_varint(g, zigzag(w.lon[i] - w.lon[i - 1]))
    return bytes(g)


def build_tiles(ways):
    per_tile = {}
    for wi, w in enumerate(ways):
        for t in w.tiles:
            per_tile.setdefault(t, []).append(wi)
    blobs = {}
    stats = ([0] * len(CLASSES), [0] * len(CLASSES), [0] * len(CLASSES))   # bytes, ways, points per class
    counted = set()
    deltas = {}
    for key in sorted(per_tile):
        row, col = key
        out = bytearray()
        ids = per_tile[key]       # ascending: ways are visited in index order
        # Version 3: the tile's street names first (a street is split into many ways, so each name once per tile).
        names = sorted({ways[wi].name for wi in ids if ways[wi].name})
        name_ix = {n: i + 1 for i, n in enumerate(names)}
        put_varint(out, len(names))
        for n in names:
            b = n.encode("utf-8")
            put_varint(out, len(b))
            out += b
        put_varint(out, len(ids))
        prev = 0
        for wi in ids:
            w = ways[wi]
            d = deltas.get(wi)
            if d is None:
                d = deltas[wi] = encode_delta(w)
            start = len(out)
            put_varint(out, wi - prev)
            prev = wi
            out += w.attr
            put_varint(out, name_ix.get(w.name, 0))
            put_varint(out, len(w.lat))
            put_varint(out, zigzag(w.lat[0] - row * TILE_LAT))
            put_varint(out, zigzag(w.lon[0] - col * TILE_LON))
            out += d
            stats[0][w.cls] += len(out) - start
            if wi not in counted:
                counted.add(wi)
                stats[1][w.cls] += 1
                stats[2][w.cls] += len(w.lat)
        blobs[key] = bytes(out)
    return blobs, stats


def write_pack(path, ways, blobs, date):
    keys = sorted(blobs, key=lambda k: (k[0] << 16) | k[1])
    lats = [v for w in ways for v in w.lat]
    lons = [v for w in ways for v in w.lon]
    header = bytearray(SIDEWALK_MAGIC if SIDEWALK_MODE else CYCLE_MAGIC if CYCLE_MODE else MAGIC)
    header += struct.pack("<IIiiiiIIIII", VERSION, date, min(lats), min(lons), max(lats), max(lons),
                          TILE_LAT, TILE_LON, len(keys), len(ways), 0)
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
    return off


# ------------------------------------------------------------------ reader / verify

def read_pack(path):
    """Decodes a pack: (header dict, {(row, col): [way dict, ...]})."""
    with open(path, "rb") as f:
        buf = f.read()
    if buf[:4] not in (MAGIC, CYCLE_MAGIC, SIDEWALK_MAGIC):
        raise ValueError("not a DMRP / DMCP / DMSW file")
    (version, date, min_lat, min_lon, max_lat, max_lon, tile_lat, tile_lon, tiles, way_count, _res) = \
        struct.unpack_from("<IIiiiiIIIII", buf, 4)
    if version not in (1, 2, 3):
        raise ValueError(f"unsupported version {version}")
    hdr = dict(version=version, date=date, bbox=(min_lat, min_lon, max_lat, max_lon),
               tile_lat=tile_lat, tile_lon=tile_lon, tiles=tiles, ways=way_count)
    out = {}
    last_key = -1
    for i in range(tiles):
        key, off, ln = struct.unpack_from("<III", buf, HEADER_SIZE + INDEX_ENTRY * i)
        if key <= last_key:
            raise ValueError("tile index not sorted")
        last_key = key
        if off + ln > len(buf):
            raise ValueError("tile outside the file")
        row, col = key >> 16, key & 0xFFFF
        pos = off
        names = []
        if version >= 3:
            nn, pos = get_varint(buf, pos)
            for _ in range(nn):
                ln_, pos = get_varint(buf, pos)
                names.append(buf[pos:pos + ln_].decode("utf-8"))
                pos += ln_
        n, pos = get_varint(buf, pos)
        wid = 0
        lst = []
        for _ in range(n):
            d, pos = get_varint(buf, pos)
            wid += d
            a, b = buf[pos], buf[pos + 1]
            pos += 2
            lanes = width = speed = 0
            if b & 0x20:
                lanes = buf[pos]
                pos += 1
            if b & 0x40:
                width, pos = get_varint(buf, pos)
            if b & 0x80:
                speed = buf[pos]
                pos += 1
            marks = dict(turn_fwd=None, turn_bwd=None, cycle_r=0, cycle_l=0, bus_r=0, bus_l=0, shoulder_r=False, shoulder_l=False)
            if version >= 2:
                x, y = buf[pos], buf[pos + 1]
                pos += 2
                marks.update(cycle_r=(x >> 2) & 3, cycle_l=(x >> 4) & 3, bus_r=(x >> 6) & 1, bus_l=(x >> 7) & 1,
                             shoulder_r=bool(y & 1), shoulder_l=bool(y & 2))
                for bit, k in ((1, "turn_fwd"), (2, "turn_bwd")):
                    if x & bit:
                        n = buf[pos]
                        marks[k] = list(buf[pos + 1:pos + 1 + n])
                        pos += 1 + n
            name = None
            if version >= 3:
                ni, pos = get_varint(buf, pos)
                if ni > len(names):
                    raise ValueError("name index outside the tile's names")
                name = names[ni - 1] if ni else None
            npts, pos = get_varint(buf, pos)
            z, pos = get_varint(buf, pos)
            lat = row * tile_lat + unzigzag(z)
            z, pos = get_varint(buf, pos)
            lon = col * tile_lon + unzigzag(z)
            la, lo = [lat], [lon]
            for _ in range(npts - 1):
                z, pos = get_varint(buf, pos)
                lat += unzigzag(z)
                z, pos = get_varint(buf, pos)
                lon += unzigzag(z)
                la.append(lat)
                lo.append(lon)
            lst.append(dict(id=wid, cls=a & 15, link=bool(a & 0x10), roundabout=bool(a & 0x20), bridge=bool(a & 0x40),
                            tunnel=bool(a & 0x80), oneway=b & 3, layer=((b >> 2) & 7) - 4, lanes=lanes,
                            width_dm=width, speed=speed, marks=marks, name=name, lat=la, lon=lo))
        if pos != off + ln:
            raise ValueError(f"tile {key} has {off + ln - pos} stray bytes")
        out[(row, col)] = lst
    return hdr, out


def dist_point_polyline_m(la, lo, plat, plon):
    kx = math.cos(math.radians(la / 1e6)) * M_PER_UDEG
    best = 1e18
    for i in range(len(plat) - 1):
        x1, y1 = (plon[i] - lo) * kx, (plat[i] - la) * M_PER_UDEG
        x2, y2 = (plon[i + 1] - lo) * kx, (plat[i + 1] - la) * M_PER_UDEG
        dx, dy = x2 - x1, y2 - y1
        s2 = dx * dx + dy * dy
        t = 0.0 if s2 == 0 else max(0.0, min(1.0, -(x1 * dx + y1 * dy) / s2))
        best = min(best, math.hypot(x1 + t * dx, y1 + t * dy))
    return best


def verify(path, ways, tol, samples=300):
    hdr, tiles = read_pack(path)
    by_id = {}
    for lst in tiles.values():
        for w in lst:
            by_id.setdefault(w["id"], []).append(w)
    if hdr["ways"] != len(ways):
        raise SystemExit(f"verify: header says {hdr['ways']} ways, built {len(ways)}")
    rnd = random.Random(1)
    picks = rnd.sample(range(len(ways)), min(samples, len(ways)))
    picks += [i for i, w in enumerate(ways) if w.raw is not None][:samples]
    worst_exact = worst_raw = 0.0
    for wi in picks:
        w = ways[wi]
        got = by_id.get(wi)
        if not got:
            raise SystemExit(f"verify: way {wi} missing")
        if len(got) != len(w.tiles):
            raise SystemExit(f"verify: way {wi} is in {len(got)} tiles, expected {len(w.tiles)}")
        for g in got:
            if g["cls"] != w.cls or len(g["lat"]) != len(w.lat):
                raise SystemExit(f"verify: way {wi} differs after the round trip")
            for a, b, c, d in zip(g["lat"], g["lon"], w.lat, w.lon):
                worst_exact = max(worst_exact, math.hypot((a - c) * M_PER_UDEG, (b - d) * M_PER_UDEG))
        if w.raw is not None:   # the source road must stay within the tolerance of what was stored
            for a, b in zip(*w.raw):
                worst_raw = max(worst_raw, dist_point_polyline_m(a, b, w.lat, w.lon))
    if worst_exact > 0.2:
        raise SystemExit(f"verify: round trip is off by {worst_exact:.2f} m")
    if worst_raw > tol + 0.3:
        raise SystemExit(f"verify: simplified road strays {worst_raw:.2f} m from the source")
    print(f"verify OK: {len(set(picks))} sample ways, worst round-trip error {worst_exact:.3f} m, "
          f"source within {worst_raw:.2f} m of the stored line, {hdr['tiles']} tiles sorted, no stray bytes")


# ------------------------------------------------------------------ main

def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--verify", action="store_true", help="re-read the output and check a sample of ways")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    ap.add_argument("--tolerance", type=float, default=1.0, help="Douglas-Peucker tolerance in metres")
    ap.add_argument("--speeds", help="Rijkswaterstaat WKD speed limits (Snelheden.gpkg): fills in roads without a maxspeed")
    ap.add_argument("--widths", help="WKD road widths (WKD_WEGBRDTV2.gpkg): fills in roads without a width")
    ap.add_argument("--lanes", help="WKD lanes (WKD_RIJ_DG_STR.gpkg): fills in roads without a lane count")
    ap.add_argument("--cycleways", action="store_true",
                    help="build the cycle-path pack (DMCP: highway=cycleway, paths with bicycle=designated) instead")
    ap.add_argument("--sidewalks", action="store_true",
                    help="build the sidewalk pack (DMSW: footway=sidewalk on highway=footway|path) instead")
    ap.add_argument("--index", default="sparse_file_array",
                    help="osmium node location index (sparse_file_array is on-disk; flex_mem is fine for tiny files)")
    args = ap.parse_args()
    global CYCLE_MODE, SIDEWALK_MODE
    CYCLE_MODE = args.cycleways
    SIDEWALK_MODE = args.sidewalks

    date = int(args.date) if args.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    col = read_roads(args.input, args.index)
    if not col.attrs:
        raise SystemExit("no roads found")
    layers = {k: v for k, v in (("speed", args.speeds), ("width", args.widths), ("lanes", args.lanes)) if v}
    if layers:
        fill_wkd(col, layers)
    ways = simplify_all(col, args.tolerance, keep_raw=args.verify)
    n_src_points = len(col.refs)
    del col
    blobs, (cb, cw, cp) = build_tiles(ways)
    size = write_pack(args.output, ways, blobs, date)

    print(f"\n{len(ways)} ways, {sum(len(w.lat) for w in ways)} points kept (of {n_src_points}), "
          f"{len(blobs)} tiles, {size / 1e6:.3f} MB")
    print(f"{'class':<14}{'ways':>10}{'points':>12}{'MB':>9}")
    for i, name in enumerate(CLASSES):
        print(f"{name:<14}{cw[i]:>10}{cp[i]:>12}{cb[i] / 1e6:>9.3f}")
    print(f"header + index: {(HEADER_SIZE + INDEX_ENTRY * len(blobs)) / 1e6:.3f} MB "
          f"(ways crossing tiles are stored in each tile, so class MB counts them every time)")
    with open(args.output, "rb") as f:
        print("sha256", hashlib.sha256(f.read()).hexdigest())
    if args.verify:
        verify(args.output, ways, args.tolerance)


if __name__ == "__main__":
    main()
