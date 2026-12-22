#!/usr/bin/env python3
"""
Plans a demo drive on the published road map: the app's loop through Noordwijk, or the test bench's loop through
Leiden's busy centre (dense roads, lights, buildings - the second area the bench times the drawing in).

    python3 tools/demo/plan_route.py roads-nl.bin app/src/main/assets/demo/noordwijk.txt
    python3 tools/demo/plan_route.py roads-nl.bin app/src/androidTest/assets/demo/leiden.txt leiden
    python3 tools/demo/plan_route.py roads-nl.bin app/src/main/assets/demo/leiden-north.txt leiden-north

Routes through the waypoints (six roundabouts) on car roads (residential and up), then gives every 2 m a speed a calm
driver would do: the road's limit (28 km/h on a roundabout), no more than 2 m/s2 sideways in bends, pulling away at
1.3 m/s2 and braking at 1.6 m/s2, standing still at both ends; and the indicator: right after passing the exit before
each roundabout exit (at most ~25 m before it), and the way of each turn of more than 50 degrees at a junction (from
60 m before, but not before an earlier junction). Format:
    DMDR<TAB>1<TAB>step in dm<TAB>count, then per point: lat e6, lon e6, speed km/h x10, indicator (-1 / 0 / 1).
Read by the app's drive/DemoDrive.kt. Map data (c) OpenStreetMap contributors, ODbL.
"""
import os, sys, math
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'roads'))
import build_roads as br
ROUTES = {
    "noordwijk": ((52.222, 4.395, 52.262, 4.480),
                  [(52.2385,4.4300),(52.2412,4.4317),(52.2483,4.4350),(52.2442,4.4411),(52.2411,4.4462),(52.2369,4.4437),(52.2335,4.4377),(52.2385,4.4300)]),
    # Leiden's ring and centre: station, Morsweg, Haagweg, Churchilllaan, Lammenschansweg, the singels, Langegracht,
    # Schipholweg - busy town roads with lights, roundabouts and dense buildings. A third value = snap to that street.
    "leiden": ((52.138, 4.445, 52.180, 4.515),
               [(52.1648,4.4818,"Stationsplein"),(52.1602,4.4762,"Morsweg"),(52.1555,4.4720,"Haagweg"),
                (52.1468,4.4755,"Churchilllaan"),(52.1480,4.4921,"Lammenschansweg"),(52.1532,4.4996,"Zoeterwoudsesingel"),
                (52.1630,4.4960,"Langegracht"),(52.1688,4.4871,"Schipholweg"),(52.1648,4.4818,"Stationsplein")]),
    # The other side of Leiden: the Kooi, the four lanes of the Willem de Zwijgerlaan, Oegstgeest, a stretch of A44
    # motorway, the Leiden-West junction and the Plesmanlaan - many lanes, slip roads and speed, which the others lack.
    "leiden-north": ((52.138, 4.425, 52.200, 4.530),
               [(52.1655,4.50666,"Kooilaan"),(52.1808,4.4809,"Laan van Oud-Poelgeest"),(52.1792,4.4576,"Rijnzichtweg"),(52.1701,4.4529,"A44"),
                (52.1647,4.4700,"Plesmanlaan"),(52.1685,4.4866,"Schipholweg"),
                (52.1662,4.50648,"Kooilaan")]),   # the southbound side: the start is on the other one
}
NAME = sys.argv[3] if len(sys.argv) == 4 else "noordwijk"
BBOX, WPS = ROUTES[NAME]
def load(path):
    hdr, tiles = br.read_pack(path)
    ways = {}
    for (r, c), lst in tiles.items():
        la0, lo0 = r * hdr['tile_lat'] / 1e6, c * hdr['tile_lon'] / 1e6
        if la0 + 0.02 < BBOX[0] or la0 > BBOX[2] or lo0 + 0.02 < BBOX[1] or lo0 > BBOX[3]: continue
        for w in lst: ways[w['id']] = w
    return hdr, ways

import heapq
M = 111195.0
def dist(a, b):
    kx = math.cos(math.radians(a[0] / 1e6))
    return math.hypot((a[0] - b[0]) * M / 1e6, (a[1] - b[1]) * M * kx / 1e6)
CLS_SPEED = {0: 100, 1: 80, 2: 70, 3: 60, 4: 50, 5: 50, 6: 30, 7: 15, 8: 15}
def graph(ways, allow=lambda w: w['cls'] <= 6):
    g = {}
    info = {}
    for w in ways.values():
        if not allow(w): continue
        pts = list(zip(w['lat'], w['lon']))
        for i in range(len(pts) - 1):
            a, b = pts[i], pts[i + 1]
            if a == b: continue
            d = dist(a, b)
            v = w['speed'] or CLS_SPEED[w['cls']]
            cost = d / v * (1.0 if w['cls'] <= 4 else 1.15)
            if w['oneway'] in (0, 1): g.setdefault(a, []).append((b, cost, w['id']))
            if w['oneway'] in (0, 2) and not w['roundabout']: g.setdefault(b, []).append((a, cost, w['id']))
            elif w['oneway'] == 2: g.setdefault(b, []).append((a, cost, w['id']))
    return g
def nearest(g, p, want=None):
    return min((n for n in g if want is None or want(n)), key=lambda n: dist(n, p))
def dijkstra(g, s, t, banned_first=None):
    best = {s: 0}; prev = {}
    q = [(0, s)]
    while q:
        c, n = heapq.heappop(q)
        if n == t: break
        if c > best.get(n, 1e18): continue
        for m, w, wid in g.get(n, []):
            if banned_first and n == s and m == banned_first: continue
            nc = c + w
            if nc < best.get(m, 1e18):
                best[m] = nc; prev[m] = (n, wid); heapq.heappush(q, (nc, m))
    if t not in best: return None
    path = [t]
    while path[-1] != s: path.append(prev[path[-1]][0])
    return path[::-1]

# ---- the drive ----
if len(sys.argv) not in (3, 4):
    raise SystemExit(__doc__)
hdr, ways = load(sys.argv[1])
g = graph(ways)
def dij(s, t):
    best = {s: 0}; prev = {}; q = [(0, s)]
    while q:
        c, n = heapq.heappop(q)
        if n == t: break
        if c > best.get(n, 1e18): continue
        for m, w, wid in g.get(n, []):
            if c + w < best.get(m, 1e18): best[m] = c + w; prev[m] = (n, wid); heapq.heappush(q, (c + w, m))
    path = [(t, None)]
    while path[-1][0] != s: n = path[-1][0]; path.append(prev[n]); 
    # path entries: (node, wid of the edge leaving it towards the next)
    out = []
    for i in range(len(path) - 1, 0, -1):
        out.append((path[i][0], path[i - 1][1] if i - 1 > 0 else prev[path[0][0]][1]))
    return out
# Waypoints snap to the road network's main part: nodes reachable from the middle and back (a snapped dead end or a
# one-way stub otherwise leaves no route).
def _reach(adj, s):
    seen = {s}; todo = [s]
    while todo:
        for m, _, _ in adj.get(todo.pop(), []):
            if m not in seen: seen.add(m); todo.append(m)
    return seen
_mid = nearest(g, (int((BBOX[0] + BBOX[2]) / 2 * 1e6), int((BBOX[1] + BBOX[3]) / 2 * 1e6)))
_rev = {}
for a, es in g.items():
    for b, c, w in es: _rev.setdefault(b, []).append((a, c, w))
_main = _reach(g, _mid) & _reach(_rev, _mid)
_named = {}
for w in ways.values():
    if w.get('name'):
        for p in zip(w['lat'], w['lon']): _named.setdefault(p, set()).add(w['name'])
nodes = [nearest(g, (int(wp[0] * 1e6), int(wp[1] * 1e6)),
                 lambda n, wp=wp: n in _main and (len(wp) < 3 or wp[2] in _named.get(n, ()))) for wp in WPS]
segs = []   # (node, wid)
for a, b in zip(nodes, nodes[1:]):
    p = dij(a, b)
    # recompute wid per edge properly: the edge from p[i] to p[i+1]
    segs += p
segs.append((nodes[-1], None))
# fix wids: for each consecutive pair pick the edge
pts = [s[0] for s in segs]
wid = []
for a, b in zip(pts, pts[1:]):
    cands = [e for e in g.get(a, []) if e[0] == b]
    wid.append(min(cands, key=lambda e: e[1])[2] if cands else None)
# resample every STEP m
STEP = 2.0
O_LAT, O_LON = (52.24, 4.43) if NAME == "noordwijk" else ((BBOX[0] + BBOX[2]) / 2, (BBOX[1] + BBOX[3]) / 2)
kx = math.cos(math.radians(O_LAT)); M = 111195.0
def xy(p): return ((p[1] / 1e6 - O_LON) * M * kx, (p[0] / 1e6 - O_LAT) * M)
def ll(x, y): return (O_LAT + y / M, O_LON + x / (M * kx))
X = [xy(p) for p in pts]
res = []   # (x, y, way)
acc = 0.0
for i in range(len(X) - 1):
    (x0, y0), (x1, y1) = X[i], X[i + 1]
    L = math.hypot(x1 - x0, y1 - y0)
    if L < 1e-6: continue
    t = acc
    while t < L:
        res.append((x0 + (x1 - x0) * t / L, y0 + (y1 - y0) * t / L, wid[i]))
        t += STEP
    acc = t - L
res.append((X[-1][0], X[-1][1], wid[-1]))
n = len(res)
print('points', n, 'length', round(n * STEP))
# limits
lim = []
for x, y, w in res:
    W = ways.get(w)
    v = (W['speed'] or CLS_SPEED[W['cls']]) if W else 30
    if W and W['roundabout']: v = min(v, 28)
    lim.append(v / 3.6)
# curvature: heading change over +-5 points (10 m)
def hd(i, j):
    return math.atan2(res[j][0] - res[i][0], res[j][1] - res[i][1])
curv = [0.0] * n
for i in range(5, n - 5):
    a = hd(i - 5, i); b = hd(i, i + 5)
    d = (b - a + math.pi) % (2 * math.pi) - math.pi
    curv[i] = d / 10.0   # rad per m, + = right (compass)
v = [min(lim[i], math.sqrt(2.0 / max(abs(curv[i]), 1e-4))) for i in range(n)]
v[0] = 0.0; v[-1] = 0.0
ACC, DEC = 1.3, 1.6
for i in range(1, n): v[i] = min(v[i], math.sqrt(v[i - 1] ** 2 + 2 * ACC * STEP))
for i in range(n - 2, -1, -1): v[i] = min(v[i], math.sqrt(v[i + 1] ** 2 + 2 * DEC * STEP))
deg = {}
for w in ways.values():
    if w['cls'] > 8: continue
    for p in zip(w['lat'], w['lon']): deg[p] = deg.get(p, 0) + 1
for w in ways.values():
    deg[(w['lat'][0], w['lon'][0])] = deg.get((w['lat'][0], w['lon'][0]), 0)
jx = [xy(p) for p, c in deg.items() if c >= 2]
def near_junction(i):
    x, y, _ = res[i]
    return any(abs(a - x) < 12 and abs(b - y) < 12 for a, b in jx)
# indicators: turns at junction-ish places: cumulative heading change over 30 m > 40 deg, and leaving a roundabout = right
ind = [0] * n
ring = [bool(ways.get(w) and ways[w]['roundabout']) for _, _, w in res]
def junction_at(i, r):
    x, y, _ = res[i]
    return any(abs(a - x) < r and abs(b - y) < r and math.hypot(a - x, b - y) < r for a, b in jx)
for i in range(1, n):
    if ring[i - 1] and not ring[i]:
        # Right from just after the exit before this one (as a Dutch driver does: the app takes a right indicator on a
        # roundabout as "the next exit"), at most ~25 m before it, never before driving onto the ring.
        start = max(0, i - 12)
        for k in range(i - 4, start - 1, -1):
            if not ring[k]: start = k + 1; break
            if junction_at(k, 3.0): start = k + 2; break
        for k in range(start, min(n, i + 4)): ind[k] = 1
turn = [0] * n
for i in range(15, n - 15):
    if ring[i]: continue
    a = hd(i - 8, i); b = hd(i, i + 8)
    d = math.degrees((b - a + math.pi) % (2 * math.pi) - math.pi)
    if abs(d) > 50 and not any(ring[i - 15:i + 15]) and near_junction(i):
        turn[i] = 1 if d > 0 else -1
i = 0
while i < n:
    if turn[i] == 0: i += 1; continue
    g0 = i
    while i < n and turn[i] == turn[g0]: i += 1
    g1 = i - 1; side = turn[g0]
    # The turn's own junction: the route point nearest a junction inside the turn.
    cands = [k for k in range(max(0, g0 - 6), min(n, g1 + 7)) if junction_at(k, 4.0)]
    j = min(cands, key=lambda k: abs(k - (g0 + g1) // 2)) if cands else (g0 + g1) // 2
    # From ~60 m before it, but not before passing an earlier junction (the app takes the first road off that side).
    start = max(0, j - 30)
    k = j - 1
    while k >= start and junction_at(k, 4.0): k -= 1   # the own junction's points
    while k >= start:
        if junction_at(k, 4.0): start = k + 3; break
        k -= 1
    for k in range(start, min(n, g1 + 6)):
        if ind[k] == 0: ind[k] = side
# write
HEAD = ['# Bijrijder demo drive: a loop through ' + NAME.title() + ' on OpenStreetMap roads ((c) OpenStreetMap contributors, ODbL).',
        '# Made by tools/demo/plan_route.py from the road map. Columns: lat e6, lon e6, speed km/h x10, indicator (-1 left, 1 right).']
out = HEAD + ['DMDR\t1\t%d\t%d' % (int(STEP * 10), n)]
for i, (x, y, w) in enumerate(res):
    la, lo = ll(x, y)
    out.append('%d\t%d\t%d\t%d' % (round(la * 1e6), round(lo * 1e6), round(v[i] * 3.6 * 10), ind[i]))
open(sys.argv[2], 'w').write('\n'.join(out) + '\n')
t = sum(STEP / max((v[i] + v[i + 1]) / 2, 0.3) for i in range(n - 1))
print('time s', round(t), 'avg kmh', round(n * STEP / t * 3.6, 1), 'max kmh', round(max(v) * 3.6))
print('indicator points', sum(1 for k in ind if k), 'left', sum(1 for k in ind if k < 0))
