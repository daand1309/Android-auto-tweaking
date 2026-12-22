//! The paint on the roads round the car, as flat outlines (`Markings.kt` and `RoadAhead.marksAround` in Kotlin).

use std::collections::HashSet;
use std::f64::consts::FRAC_1_SQRT_2;

use crate::ahead::{Maps, Pt, Turn, profile, runs};
use crate::geo::{self, P, bearing};
use crate::matcher::Match;
use crate::net::Net;
use crate::pack::{RoadPack, Way, nearness};

pub const WHITE: usize = 0;
const CYCLE: usize = 1;
const CYCLE_SHARED: usize = 2;
const BUS: usize = 3;
const SHOULDER: usize = 4;
const CYCLE_PATH: usize = 5;
const SIDEWALK: usize = 6;

/// Outlines per paint.
pub type Marks = [Vec<Vec<Pt>>; 7];

const MARKS_M: f64 = 140.0;
/// A marking this near a road's middle is on it.
const SNAP_M: f64 = 3.5;
/// Mapped on a junction's point: pulled back this far clear of the other road.
const CLEAR_M: f64 = 1.0;
const DUPLICATE_M: f64 = 8.0;
/// Lane arrows this far before a road's end, and once more before that.
const ARROWS_BACK_M: [f64; 2] = [9.0, 29.0];
const SHOULDER_M: f64 = 2.5;
const BUS_LANE_M: f64 = 3.0;
const MAX_POINTS: usize = 5000;
const MAX_PATH_POINTS: usize = 3000;

const ZEBRA: u8 = 0;
const GIVE_WAY: u8 = 1;
const LEFT: u8 = 1;
const THROUGH: u8 = 2;
const RIGHT: u8 = 4;

// Dutch road paint (RVV / CROW sizes, rounded).
const ARROW_LEN: f64 = 5.0;
const ARROW_SHAFT: f64 = 0.2;
const HEAD_LEN: f64 = 1.3;
const HEAD_W: f64 = 0.8;
const BRANCH_U: f64 = -2.6;
const STUB_LEN: f64 = 0.9;
const ZEBRA_BAR: f64 = 0.5;
const ZEBRA_GAP: f64 = 0.5;
const ZEBRA_DEPTH: f64 = 4.0;
const TOOTH_BASE: f64 = 0.45;
const TOOTH_HEIGHT: f64 = 0.6;
const TOOTH_STEP: f64 = 0.9;
const STOP_W: f64 = 0.3;

/// A place on a road and the direction of travel there (a unit vector); right of it is (dy, -dx).
#[derive(Clone, Copy)]
struct Spot {
    at: P,
    dir: P,
}

struct Paint<'a> {
    car: &'a Turn,
    marks: Marks,
    points: usize,
    max: usize,
}

impl Paint<'_> {
    /// So many outlines that a dense town can't slow the drawing down.
    fn full(&self) -> bool {
        self.points >= self.max
    }

    /// An outline at a spot: metres forward and to the right.
    fn white(&mut self, s: Spot, outline: &[P]) {
        if self.full() {
            return;
        }
        let ([x, y], [dx, dy]) = (s.at, s.dir);
        let place = |&[u, v]: &P| self.car.pt([x + dx * u + dy * v, y + dy * u - dx * v]);
        self.marks[WHITE].push(outline.iter().map(place).collect());
        self.points += outline.len();
    }

    /// A strip along a line, from `a` to `b` metres right of its drawing direction.
    fn strip(&mut self, paint: usize, line: &[P], a: f64, b: f64) {
        if self.full() || line.len() < 2 {
            return;
        }
        let car = self.car;
        let side = |by: f64| {
            let shift = move |(i, p): (usize, &P)| {
                let n = normal(line, i);
                car.pt([p[0] + n[0] * by, p[1] + n[1] * by])
            };
            line.iter().enumerate().map(shift)
        };
        let out = side(a).chain(side(b).rev()).collect();
        self.marks[paint].push(out);
        self.points += 2 * line.len();
    }

    /// A lane's arrow, its tip at the spot.
    fn arrow(&mut self, s: Spot, bits: u8) {
        if bits & (LEFT | THROUGH | RIGHT) == 0 {
            return;
        }
        let w = ARROW_SHAFT / 2.0;
        let bar = |from, to| [[from, -w], [from, w], [to, w], [to, -w]];
        self.white(s, &bar(-ARROW_LEN, BRANCH_U));
        if bits & THROUGH != 0 {
            self.white(s, &bar(BRANCH_U, -HEAD_LEN));
            let half = HEAD_W / 2.0;
            self.white(s, &[[-HEAD_LEN, -half], [-HEAD_LEN, half], [0.0, 0.0]]);
        }
        for (turn, side) in [(LEFT, -1.0), (RIGHT, 1.0)] {
            if bits & turn == 0 {
                continue;
            }
            // A stub off the shaft at 45 degrees, then its head.
            let [bu, bv] = [FRAC_1_SQRT_2, FRAC_1_SQRT_2 * side];
            let at =
                |on: f64, across: f64| [BRANCH_U + bu * on - bv * across, bv * on + bu * across];
            self.white(
                s,
                &[at(0.0, -w), at(0.0, w), at(STUB_LEN, w), at(STUB_LEN, -w)],
            );
            let half = HEAD_W / 2.0;
            let tip = at(STUB_LEN + HEAD_LEN, 0.0);
            self.white(s, &[at(STUB_LEN, -half), at(STUB_LEN, half), tip]);
        }
    }

    fn zebra(&mut self, s: Spot, width: f64) {
        let (half, deep) = (width / 2.0, ZEBRA_DEPTH / 2.0);
        let mut v = -half + ZEBRA_GAP / 2.0;
        while v + ZEBRA_BAR <= half {
            let to = v + ZEBRA_BAR;
            self.white(s, &[[-deep, v], [-deep, to], [deep, to], [deep, v]]);
            v += ZEBRA_BAR + ZEBRA_GAP;
        }
    }

    /// Shark's teeth from `v0` to `v1` right of the spot, pointing at the traffic that gives way.
    fn teeth(&mut self, s: Spot, v0: f64, v1: f64) {
        let half = TOOTH_BASE / 2.0;
        let mut v = v0 + TOOTH_STEP / 2.0;
        while v <= v1 - half {
            self.white(s, &[[0.0, v - half], [0.0, v + half], [-TOOTH_HEIGHT, v]]);
            v += TOOTH_STEP;
        }
    }
}

/// To the right of a line at a vertex, longer at a bend so that a strip keeps its width (at most twice).
fn normal(line: &[P], i: usize) -> P {
    let unit = |a: P, b: P| {
        let v = geo::sub(b, a);
        let l = geo::len(v);
        if l > 1e-6 { v.map(|x| x / l) } else { [0.0; 2] }
    };
    let before = i.checked_sub(1).map(|j| unit(line[j], line[i]));
    let after = line.get(i + 1).map(|n| unit(line[i], *n));
    let [a, b] = [before, after].map(Option::unwrap_or_default);
    let v = [a[0] + b[0], a[1] + b[1]];
    let l = geo::len(v);
    if l < 1e-6 {
        return [0.0; 2];
    }
    let [dx, dy] = v.map(|x| x / l);
    let mut longer = 1.0;
    if let (Some(a), Some(_)) = (before, after) {
        let c = a[0] * dx + a[1] * dy;
        if c > 0.5 {
            longer = 1.0 / c;
        }
    }
    [dy * longer, -dx * longer]
}

/// `back` metres before the end of a line that is driven to its last point, or (not `forward`) its first.
fn before(line: &[P], forward: bool, back: f64) -> Option<Spot> {
    let mut left = back;
    let n = line.len();
    for k in 0..n - 1 {
        let (i, j) = if forward {
            (n - 1 - k, n - 2 - k)
        } else {
            (k, k + 1)
        };
        let (to, from) = (line[i], line[j]);
        let l = geo::dist(to, from);
        if l < 1e-6 {
            continue;
        }
        let dir = geo::sub(to, from).map(|x| x / l);
        if left <= l {
            let at = [to[0] - dir[0] * left, to[1] - dir[1] * left];
            return Some(Spot { at, dir });
        }
        left -= l;
    }
    None
}

fn nearest_on(line: &[P]) -> f64 {
    let each = line
        .array_windows()
        .map(|&[a, b]| geo::nearest(a, b, [0.0; 2]).1);
    each.fold(f64::MAX, f64::min)
}

/// The pieces of a line near the car.
fn near(line: &[P]) -> Vec<&[P]> {
    let is_near = |v: usize| nearest_on(&line[v..v + 2]) <= MARKS_M + 20.0;
    let pieces = runs(line.len(), is_near);
    pieces.into_iter().map(|(a, b)| &line[a..=b]).collect()
}

fn half_width(w: &Way) -> f64 {
    profile(w).width / 2.0
}

pub fn around(maps: &Maps, m: &Match, net: &Net, car: &Turn) -> Marks {
    let paint = |max| Paint {
        car,
        marks: Marks::default(),
        points: 0,
        max,
    };
    // Separate paths: their own width, else the usual one; an absurd one is held within bounds.
    let paths = |map: &Option<RoadPack>, kind: usize, usual: f64, least: f64, most: f64| {
        let mut p = paint(MAX_PATH_POINTS);
        let ways = map
            .as_ref()
            .map_or(vec![], |r| r.near(m.lat, m.lon, MARKS_M));
        for w in ways {
            let line: Vec<P> = w.points.iter().map(|x| net.frame.e6(*x)).collect();
            let mapped = f64::from(w.width_dm) / 10.0;
            let width = if w.width_dm > 0 { mapped } else { usual };
            let half = width.clamp(least, most) / 2.0;
            for piece in near(&line) {
                p.strip(kind, piece, -half, half);
            }
        }
        std::mem::take(&mut p.marks[kind])
    };
    let cycle_paths = paths(&maps.cycle_paths, CYCLE_PATH, 2.5, 1.2, 4.5);
    let sidewalks = paths(&maps.sidewalks, SIDEWALK, 1.8, 0.8, 5.0);
    let mut p = paint(MAX_POINTS);
    if maps.marks {
        let mut order: Vec<(f64, usize)> = net
            .lines
            .iter()
            .enumerate()
            .map(|(w, l)| (nearest_on(l), w))
            .filter(|(d, _)| *d <= MARKS_M)
            .collect();
        order.sort_by_key(|(d, w)| nearness(*d, &net.ways[*w]));
        for &(_, w) in &order {
            lanes(&mut p, &net.ways[w], &net.lines[w]);
        }
        let teeth = mapped(&mut p, maps, m, net, &order);
        roundabouts(&mut p, net, &order, &teeth);
    }
    p.marks[CYCLE_PATH] = cycle_paths;
    p.marks[SIDEWALK] = sidewalks;
    p.marks
}

/// A road's lanes: cycle and bus lanes, hard shoulders, and the arrows before its end.
fn lanes(p: &mut Paint, w: &Way, line: &[P]) {
    let half = half_width(w);
    let marks = &w.marks;
    let lane = if half >= 3.5 { 1.5 } else { 1.2 };
    let cycle = marks
        .cycle
        .map(|c| if c != 0 && half >= 2.0 { lane } else { 0.0 });
    let bus = [0, 1].map(|s| marks.bus[s] && half - cycle[s] >= BUS_LANE_M + 1.0);
    if p.full() {
        return;
    }
    for piece in near(line) {
        for (s, side) in [(0, 1.0), (1, -1.0)] {
            // From the outside in, on the right or mirrored.
            let mut strip = |paint, from: f64, to: f64| {
                let (a, b) = (from * side, to * side);
                p.strip(paint, piece, a.min(b), a.max(b));
            };
            let edge = half - cycle[s];
            if cycle[s] > 0.0 {
                let paint = if marks.cycle[s] == 2 {
                    CYCLE_SHARED
                } else {
                    CYCLE
                };
                strip(paint, edge, half);
            }
            if bus[s] {
                strip(BUS, edge - BUS_LANE_M, edge);
            }
            if marks.shoulder[s] {
                strip(SHOULDER, half, half + SHOULDER_M);
            }
        }
    }
    for (s, dir) in [(0, 1), (1, -1)] {
        let Some(arrows) = marks.turn[s].as_ref().filter(|_| w.allows(dir)) else {
            continue;
        };
        // The lanes that way: right of the middle, one-way the whole road.
        let lo = if w.is_oneway() {
            cycle[1 - s] - half
        } else {
            0.0
        };
        let hi = half - cycle[s] - if bus[s] { BUS_LANE_M } else { 0.0 };
        let n = arrows.len() as f64;
        if hi - lo < 1.5 * n {
            continue;
        }
        for back in ARROWS_BACK_M {
            let Some(at) = before(line, dir > 0, back).filter(|a| inside(a.at)) else {
                continue;
            };
            for (k, bits) in arrows.iter().enumerate() {
                let right = lo + (k as f64 + 0.5) * ((hi - lo) / n);
                let [dx, dy] = at.dir;
                let middle = [at.at[0] + dy * right, at.at[1] - dx * right];
                p.arrow(Spot { at: middle, ..at }, *bits);
            }
        }
    }
}

fn inside(p: P) -> bool {
    geo::len(p) <= MARKS_M + 20.0
}

/// The markings map's zebras, shark's teeth and stop lines, each on the road it is nearest to. Returns where teeth are.
fn mapped(p: &mut Paint, maps: &Maps, m: &Match, net: &Net, order: &[(f64, usize)]) -> Vec<P> {
    let mut teeth = vec![];
    let points = maps.markings.as_ref();
    for mark in points.map_or(vec![], |x| x.near(m.lat, m.lon, MARKS_M)) {
        if p.full() {
            break;
        }
        let here = net.frame.e6(mark.at);
        let mut best = None;
        let mut best_off = SNAP_M;
        for &(d, w) in order {
            if d > geo::len(here) + SNAP_M {
                continue;
            }
            for (i, &[a, b]) in net.lines[w].array_windows().enumerate() {
                let (t, off) = geo::nearest(a, b, here);
                if off < best_off {
                    best_off = off;
                    best = Some((w, i, t));
                }
            }
        }
        let Some((wi, i, t)) = best else { continue };
        let (w, line) = (&net.ways[wi], &net.lines[wi]);
        let half = half_width(w);
        let (a, b) = (line[i], line[i + 1]);
        let l = geo::dist(b, a).max(1e-6);
        let mut spot = Spot {
            at: geo::lerp(a, b, t),
            dir: geo::sub(b, a).map(|x| x / l),
        };
        if mark.kind == ZEBRA {
            p.zebra(spot, half * 2.0);
            continue;
        }
        // For the traffic the map says, else the way the road allows, else towards its nearer end.
        let length = |l: &[P]| {
            l.array_windows()
                .map(|&[a, b]| geo::dist(b, a))
                .sum::<f64>()
        };
        let gone = length(&line[..=i]) + l * t;
        let all = length(line);
        let forward = match mark.facing {
            Some(f) => geo::angle_diff(f, bearing(spot.dir)) <= 90.0,
            None if !w.allows(-1) => true,
            None if !w.allows(1) => false,
            None => all - gone <= gone,
        };
        if !forward {
            spot.dir = spot.dir.map(|x| -x);
        }
        // Mapped on the junction's own point: back, clear of the other road.
        let to_end = if forward { all - gone } else { gone };
        if to_end < 2.0 {
            let end = if forward { w.last() as usize } else { 0 };
            let others = net.at(w.points[end]).iter().filter(|r| r.way != wi);
            let widest = others
                .map(|r| half_width(&net.ways[r.way]))
                .reduce(f64::max);
            let back = widest.and_then(|h| before(line, forward, h + CLEAR_M + to_end));
            spot = back.unwrap_or(spot);
        }
        let from = if w.is_oneway() { -half } else { 0.0 };
        if mark.kind == GIVE_WAY {
            p.teeth(spot, from, half);
            teeth.push(spot.at);
        } else {
            let line = [[-STOP_W, from], [-STOP_W, half], [0.0, half], [0.0, from]];
            p.white(spot, &line);
        }
    }
    teeth
}

/// Shark's teeth on every road onto a roundabout (the rule here), unless the map has them.
fn roundabouts(p: &mut Paint, net: &Net, order: &[(f64, usize)], teeth: &[P]) {
    let mut done = HashSet::new();
    for &(_, ring) in order.iter().filter(|o| net.ways[o.1].roundabout) {
        if p.full() {
            break;
        }
        let clear = half_width(&net.ways[ring]) + CLEAR_M;
        for r in net.ways[ring].points.iter().flat_map(|k| net.at(*k)) {
            let w = &net.ways[r.way];
            let forward = r.vertex == w.last() && w.allows(1);
            let backward = !forward && r.vertex == 0 && w.allows(-1);
            if w.roundabout || !(forward || backward) || !done.insert((r.way, r.vertex)) {
                continue;
            }
            let Some(at) = before(&net.lines[r.way], forward, clear).filter(|a| inside(a.at))
            else {
                continue;
            };
            if teeth.iter().any(|t| geo::dist(*t, at.at) < DUPLICATE_M) {
                continue;
            }
            let half = half_width(w);
            p.teeth(at, if w.is_oneway() { -half } else { 0.0 }, half);
        }
    }
}
