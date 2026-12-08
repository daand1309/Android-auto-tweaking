#!/usr/bin/env python3
"""
Rijkswaterstaat's road features database (Wegkenmerkendatabase, WKD, CC-0) for the road pack: where an
OpenStreetMap road has no maxspeed, lanes or width, the WKD's value for that stretch of road fills it in.
OSM's own value always wins (a speed limit there is usually taken from the signs themselves).

    https://downloads.rijkswaterstaatdata.nl/wkd/geogegevens/GeoPackage/
      Maximum%20snelheden/<dd-mm-yyyy>.zip -> Snelheden.gpkg     (speed limits, monthly)
      Wegbreedte/<dd-mm-yyyy>/WKD_WEGBRDTV2.gpkg                 (road widths, measured from the BGT)
      Rijstroken/<dd-mm-yyyy>/WKD_RIJ_DG_STR.gpkg                (lanes, main roads)

Widths: only those the WKD rates reliable ("zeer betrouwbaar" / "betrouwbaar"); the median of an OSM road's samples.
Lanes: the through lanes of a carriageway (RIJSTRKN), the most common along the road.

The GeoPackage holds one row per part of a road section of the national road register (NWB), each with its own
line (Dutch RD coordinates, EPSG:28992) and its limit (MAXSHD, km/h, or NVT / NOA). Used: rows the database is
sure of (BETRWBHEID 100%; the 50% ones are its own estimates), limits that hold all day (no BEGINTIJD), on
carriageways (BST_CODE, not cycle paths, footpaths, bus lanes or parking).

Matching: both are sampled every few metres; an OSM road takes a limit when most of its samples lie within
[NEAR_M] of a WKD line running the same way (within [ANGLE_DEG]; a one-way limit only for that direction)
and those samples agree on one limit. Nothing personal is involved: public road data only.

    pip install numpy scipy
"""
import math
import sqlite3
import struct
import sys

import numpy as np

# Carriageway kinds (BST_CODE): rijbaan, hoofdrijbaan, parallel / secondary carriageway, woonerf, slip roads
# (afrit, oprit), connecting roads (verbindingsweg / -baan), lanes (parallelstrook, doorsteek), tunnel.
CAR_KINDS = {"RB", "HR", "NRB", "ERF", "AFR", "OPR", "PST", "DST", "TN",
             "VBW", "VBR", "VBD", "VBS", "VBI", "VBK", "VDF", "VDA", "VDV"}

NEAR_M = 7.0           # an OSM road and the WKD line of the same road: a few metres apart at most
ANGLE_DEG = 25.0
STEP_M = 8.0           # sample spacing
END_SKIP_M = 6.0       # samples this close to a way's ends sit in junctions: left out
MIN_MATCHED = 0.5      # share of an OSM way's samples that must find a limit
MIN_AGREE = 0.75       # share of those that must agree on it

# Flat metres around the middle of the Netherlands (good to a few % over the country, plenty for 7 m).
LAT_MID = 52.2
M_LAT = 111195.0
M_LON = M_LAT * math.cos(math.radians(LAT_MID))


# ------------------------------------------------------------------ RD (EPSG:28992) <-> WGS84

# Schreutelkamp & Strang van Hees' polynomial approximation, good to about a metre in the Netherlands.
_K = [(0, 1, 3235.65389), (2, 0, -32.58297), (0, 2, -0.24750), (2, 1, -0.84978), (0, 3, -0.06550),
      (2, 2, -0.01709), (1, 0, -0.00738), (4, 0, 0.00530), (2, 3, -0.00039), (4, 1, 0.00033), (1, 1, -0.00012)]
_L = [(1, 0, 5260.52916), (1, 1, 105.94684), (1, 2, 2.45656), (3, 0, -0.81885), (1, 3, 0.05594),
      (3, 1, -0.05607), (0, 1, 0.01199), (3, 2, -0.00256), (1, 4, 0.00128), (0, 2, 0.00022), (2, 0, -0.00022),
      (5, 0, 0.00026)]
X0, Y0, PHI0, LAM0 = 155000.0, 463000.0, 52.15517440, 5.38720621


def rd_to_wgs84(x, y):
    """RD x, y (metres; numpy arrays or floats) -> (lat, lon) in degrees."""
    dx = (np.asarray(x, dtype=np.float64) - X0) * 1e-5
    dy = (np.asarray(y, dtype=np.float64) - Y0) * 1e-5
    lat = sum(c * dx ** p * dy ** q for p, q, c in _K)
    lon = sum(c * dx ** p * dy ** q for p, q, c in _L)
    return PHI0 + lat / 3600.0, LAM0 + lon / 3600.0


def wgs84_to_rd(lat, lon):
    """The inverse, by a few Newton steps on [rd_to_wgs84] (tests only need it)."""
    lat = np.asarray(lat, dtype=np.float64); lon = np.asarray(lon, dtype=np.float64)
    x = X0 + (lon - LAM0) * M_LON; y = Y0 + (lat - PHI0) * M_LAT
    for _ in range(6):
        la, lo = rd_to_wgs84(x, y)
        la1, lo1 = rd_to_wgs84(x + 1.0, y)
        la2, lo2 = rd_to_wgs84(x, y + 1.0)
        a, b, c, d = la1 - la, la2 - la, lo1 - lo, lo2 - lo     # d(lat)/dx, d(lat)/dy, d(lon)/dx, d(lon)/dy
        det = a * d - b * c
        rla, rlo = lat - la, lon - lo
        x = x + (d * rla - b * rlo) / det
        y = y + (a * rlo - c * rla) / det
    return x, y


def to_xy(lat, lon):
    return np.asarray(lon, dtype=np.float64) * M_LON, np.asarray(lat, dtype=np.float64) * M_LAT


# ------------------------------------------------------------------ GeoPackage geometry

def gpkg_line(blob):
    """A GeoPackage LineString / MultiLineString blob -> list of (xs, ys) numpy arrays (2D; Z / M dropped)."""
    if blob is None or blob[:2] != b"GP":
        return []
    env = (blob[3] >> 1) & 7
    off = 8 + (0, 32, 48, 48, 64)[env] if env <= 4 else None
    if off is None:
        return []
    return _wkb(blob, off)[0]


def _wkb(b, off):
    bo = "<" if b[off] == 1 else ">"
    t = struct.unpack_from(bo + "I", b, off + 1)[0]
    off += 5
    base = t % 1000
    dims = 2 + (1 if (t // 1000) in (1, 2) else 2 if (t // 1000) == 3 else 0)
    if base == 2:
        n = struct.unpack_from(bo + "I", b, off)[0]
        off += 4
        a = np.frombuffer(b, dtype=np.dtype(bo + "f8"), count=n * dims, offset=off).reshape(n, dims)
        return [(a[:, 0].copy(), a[:, 1].copy())], off + 8 * n * dims
    if base == 5:
        n = struct.unpack_from(bo + "I", b, off)[0]
        off += 4
        out = []
        for _ in range(n):
            parts, off = _wkb(b, off)
            out += parts
        return out, off
    return [], off


# ------------------------------------------------------------------ sampling

def sample_line(xs, ys, step=STEP_M, skip=0.0):
    """Points every [step] metres along a polyline (and the bearing there, degrees clockwise from north),
    leaving out [skip] metres at both ends; a line too short for that gives its middle."""
    dx = np.diff(xs); dy = np.diff(ys)
    seg = np.hypot(dx, dy)
    total = float(seg.sum())
    if total <= 0:
        return np.empty(0), np.empty(0), np.empty(0)
    if total <= 2 * skip + step:
        at = np.array([total / 2])
    else:
        at = np.arange(skip + step / 2, total - skip, step)
    cum = np.concatenate(([0.0], np.cumsum(seg)))
    i = np.clip(np.searchsorted(cum, at, side="right") - 1, 0, len(seg) - 1)
    ok = seg[i] > 0
    i, at = i[ok], at[ok]
    t = (at - cum[i]) / seg[i]
    px = xs[i] + dx[i] * t; py = ys[i] + dy[i] * t
    brg = np.degrees(np.arctan2(dx[i], dy[i])) % 360.0
    return px, py, brg


# ------------------------------------------------------------------ the WKD side

def _speed(r):
    """A speed-limit row: km/h for all day on a carriageway, when the WKD is sure of it."""
    if r.get("BST_CODE") not in CAR_KINDS or r.get("BEGINTIJD") is not None or (r.get("BETRWBHEID") or "100%").strip() != "100%":
        return None
    try:
        kmh = int(str(r.get("MAXSHD")).strip())
    except (TypeError, ValueError):
        return None                                     # NVT (not applicable), NOA (not known)
    return kmh if 5 <= kmh <= 130 else None


def _width(r):
    """A road-width row (measured from the BGT): decimetres, when the WKD rates it reliable."""
    if (r.get("BETR") or "").strip().lower() not in ("zeer betrouwbaar", "betrouwbaar"):
        return None
    try:
        dm = int(round(float(str(r.get("BREEDTE")).replace(",", ".")) * 10))
    except (TypeError, ValueError):
        return None                                     # onbekend
    return dm if 20 <= dm <= 300 else None


def _lanes(r):
    """A lanes row: the through lanes of the carriageway (the road's both directions when it is one)."""
    try:
        n = int(r.get("RIJSTRKN"))
    except (TypeError, ValueError):
        return None
    return n if 1 <= n <= 8 else None


# name -> (the row's value, how an OSM road's samples become one value, the columns read)
LAYERS = {
    "speed": (_speed, "mode", ("MAXSHD", "KENM_RICHT", "BST_CODE", "BEGINTIJD", "BETRWBHEID")),
    "width": (_width, "median", ("BREEDTE", "BETR")),
    "lanes": (_lanes, "mode", ("RIJSTRKN",)),
}


def carriageway_ids(path, log=sys.stderr):
    """The road sections (WVK_ID) that are carriageways, from the speed-limit GeoPackage (its BST_CODE)."""
    c = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    table = c.execute("select table_name from gpkg_contents where data_type = 'features'").fetchone()[0]
    ids = {i for i, k in c.execute(f"select WVK_ID, BST_CODE from '{table}'") if k in CAR_KINDS}
    c.close()
    print(f"WKD: {len(ids)} carriageway sections", file=log, flush=True)
    return ids


class WkdLines:
    """One WKD layer (speed limits, road widths or lane counts) as samples along its lines in a k-d tree;
    [values_for] gives each OSM road the value of the WKD line it runs along (or 0)."""

    def __init__(self, xs, ys, brg, directed, value, layer="speed"):
        from scipy.spatial import cKDTree
        self.xs, self.ys, self.brg, self.directed, self.value = xs, ys, brg, directed, value
        self.layer = layer
        self.tree = cKDTree(np.column_stack((xs, ys))) if len(xs) else None

    @staticmethod
    def read(path, layer="speed", log=sys.stderr, only=None):
        """[only]: road sections (WVK_ID) to use, e.g. [carriageway_ids]: the width and lane tables don't say
        whether a section is a carriageway or a cycle path."""
        value_of, _, wanted = LAYERS[layer]
        if only is not None:
            wanted = wanted + ("WVK_ID",)
        c = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        table = c.execute("select table_name from gpkg_contents where data_type = 'features'").fetchone()[0]
        cols = {r[1] for r in c.execute(f"pragma table_info('{table}')")}
        geom = c.execute("select column_name from gpkg_geometry_columns where table_name = ?", (table,)).fetchone()[0]
        srs = c.execute("select srs_id from gpkg_contents where table_name = ?", (table,)).fetchone()[0]
        if srs != 28992:
            raise ValueError(f"expected RD coordinates (28992), got {srs}")
        have = [n for n in wanted if n in cols]
        select = ", ".join(f'"{n}"' for n in have)
        xs, ys, bs, ds, vs = [], [], [], [], []
        parts = ([], [], [], [], [])         # every few thousand rows folded into one array (small arrays cost)

        def fold():
            for dst, src in zip(parts, (xs, ys, bs, ds, vs)):
                if src:
                    dst.append(np.concatenate(src))
                    src.clear()
        rows = used = 0
        for rec in c.execute(f'select "{geom}", {select} from \'{table}\''):
            rows += 1
            r = dict(zip(have, rec[1:]))
            if only is not None and r.get("WVK_ID") not in only:
                continue
            v = value_of(r)
            if v is None:
                continue
            richt = (r.get("KENM_RICHT") or "B").strip().upper()
            for lx, ly in gpkg_line(rec[0]):
                if len(lx) < 2:
                    continue
                lat, lon = rd_to_wgs84(lx, ly)
                px, py, brg = sample_line(*to_xy(lat, lon))
                if not len(px):
                    continue
                if richt == "T":
                    brg = (brg + 180.0) % 360.0             # against the drawing direction
                xs.append(px); ys.append(py); bs.append(brg.astype(np.float32))
                ds.append(np.full(len(px), richt in ("H", "T"))); vs.append(np.full(len(px), v, dtype=np.uint16))
            used += 1
            if len(xs) >= 20000:
                fold()
        c.close()
        fold()
        cat = (lambda a, t: np.concatenate(a) if a else np.empty(0, dtype=t))
        w = WkdLines(*(cat(a, t) for a, t in zip(parts, (np.float64, np.float64, np.float32, bool, np.uint16))), layer=layer)
        print(f"WKD {layer}: {used} of {rows} road parts used, {len(w.xs)} samples", file=log, flush=True)
        return w

    def values_for(self, ways, log=sys.stderr):
        """[ways]: list of (lat_deg array, lon_deg array, travel) where travel is 0 two-way, 1 one-way along the
        drawing, 2 one-way against it. Returns one value per way, 0 where there is no clear answer."""
        how = LAYERS[self.layer][1]
        out = np.zeros(len(ways), dtype=np.int32)
        if self.tree is None or not ways:
            return out
        qx, qy, qb, qd, qw = [], [], [], [], []
        for wi, (lat, lon, travel) in enumerate(ways):
            px, py, brg = sample_line(*to_xy(lat, lon), skip=END_SKIP_M)
            if not len(px):
                continue
            if travel == 2:
                brg = (brg + 180.0) % 360.0
            qx.append(px); qy.append(py); qb.append(brg); qd.append(np.full(len(px), travel != 0))
            qw.append(np.full(len(px), wi, dtype=np.int64))
        if not qx:
            return out
        qx = np.concatenate(qx); qy = np.concatenate(qy); qb = np.concatenate(qb)
        qd = np.concatenate(qd); qw = np.concatenate(qw)
        got = np.zeros(len(qx), dtype=np.int32)
        n = len(self.xs)
        chunk = 1_000_000
        for s in range(0, len(qx), chunk):
            e = min(len(qx), s + chunk)
            dist, idx = self.tree.query(np.column_stack((qx[s:e], qy[s:e])), k=6, distance_upper_bound=NEAR_M)
            found = idx < n
            j = np.where(found, idx, 0)
            diff = np.abs((self.brg[j] - qb[s:e, None] + 180.0) % 360.0 - 180.0)
            both = self.directed[j] & qd[s:e, None]                        # both one-way: the same direction
            axis = np.minimum(diff, 180.0 - diff)                           # otherwise either way along the road
            ok = found & np.where(both, diff < ANGLE_DEG, axis < ANGLE_DEG)
            first = np.argmax(ok, axis=1)                                   # neighbours come nearest first
            hit = ok[np.arange(e - s), first]
            got[s:e] = np.where(hit, self.value[j[np.arange(e - s), first]], 0)
        # Per way: enough samples found a value, and (mode) they agree on it, or (median) their middle value.
        samples = np.bincount(qw, minlength=len(ways))
        matched = got > 0
        order = np.lexsort((got[matched], qw[matched]))
        mw, mv = qw[matched][order], got[matched][order]
        filled = 0
        if len(mw):
            starts = np.concatenate(([0], np.flatnonzero(np.diff(mw) != 0) + 1))
            ends = np.concatenate((starts[1:], [len(mw)]))
            for a, b in zip(starts.tolist(), ends.tolist()):
                w = int(mw[a]); total = b - a
                if total < MIN_MATCHED * samples[w]:
                    continue
                vals = mv[a:b]                                              # sorted
                if how == "median":
                    v = int(vals[total // 2])
                else:
                    change = np.flatnonzero(np.diff(vals) != 0) + 1
                    rs = np.concatenate(([0], change)); re_ = np.concatenate((change, [total]))
                    k = int(np.argmax(re_ - rs))
                    if re_[k] - rs[k] < MIN_AGREE * total:
                        continue
                    v = int(vals[rs[k]])
                out[w] = v
                filled += 1
        print(f"WKD {self.layer}: {filled} of {len(ways)} roads matched", file=log, flush=True)
        return out


# ------------------------------------------------------------------ tests: write a small GeoPackage

def write_test_gpkg(path, rows, columns=("MAXSHD", "KENM_RICHT", "BST_CODE", "BEGINTIJD", "BETRWBHEID"),
                    defaults=None):
    """rows: list of dicts with lat/lon lists (WGS84) and the [columns] (missing ones from [defaults]).
    Only what [WkdLines.read] reads; a real GeoPackage has far more."""
    defaults = {"KENM_RICHT": "B", "BST_CODE": "RB", "BETRWBHEID": "100%", "BETR": "zeer betrouwbaar"} | (defaults or {})
    c = sqlite3.connect(path)
    c.executescript(f"""
        create table gpkg_contents (table_name text primary key, data_type text, srs_id integer);
        create table gpkg_geometry_columns (table_name text, column_name text);
        create table T (id integer primary key, geom blob, {", ".join(f'"{n}"' for n in columns)});
        insert into gpkg_contents values ('T', 'features', 28992);
        insert into gpkg_geometry_columns values ('T', 'geom');
    """)
    for r in rows:
        x, y = wgs84_to_rd(r["lat"], r["lon"])
        env = struct.pack("<dddd", float(np.min(x)), float(np.max(x)), float(np.min(y)), float(np.max(y)))
        wkb = struct.pack("<BII", 1, 2, len(x)) + b"".join(struct.pack("<dd", a, b) for a, b in zip(x, y))
        blob = b"GP" + bytes([0, 0x03]) + struct.pack("<i", 28992) + env + wkb
        c.execute(f"insert into T (geom, {', '.join(columns)}) values (?{', ?' * len(columns)})",
                  (blob, *[r.get(n, defaults.get(n)) for n in columns]))
    c.commit()
    c.close()
