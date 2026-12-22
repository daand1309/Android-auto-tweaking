//! The roads round the car as a network, and the way the car will likely go through it (`RoadAhead.Net` in Kotlin).

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;

use crate::geo::{self, Frame, P, angle_diff, bearing, norm360, signed};
use crate::memory::Memory;
use crate::pack::{SERVICE, Way};

const MAX_TURN_DEG: f64 = 100.0;
const MAX_HOPS: i32 = 40;
/// How far a way out of a junction is looked along for its direction.
const LOOK_M: f64 = 12.0;
// What a way on costs at a junction: degrees of turn, and these.
const STAY_BONUS: f64 = 8.0;
/// Per class down: drivers keep to the bigger road.
const CLASS_STEP_PENALTY: f64 = 6.0;
const SERVICE_PENALTY: f64 = 30.0;
const LINK_PENALTY: f64 = 25.0;
/// The indicator wins, at the first junction with a road off to that side in this range (m).
const HINT_BONUS: f64 = 800.0;
const HINT_M: std::ops::RangeInclusive<f64> = 3.0..=70.0;
/// A turn already starting, next only to the indicator.
const TURN_BONUS: f64 = 600.0;
const TURN_WITHIN_M: f64 = 20.0;
/// Times the share of the owner's own passes that went this way.
const LEARN_BONUS: f64 = 300.0;
const SLOW_BONUS: f64 = 35.0;
const SLOW_WITHIN_M: f64 = 50.0;
/// A roundabout's exits are looked for up to one lap of this length.
const RING_MAX_M: f64 = 400.0;

/// A way's vertex. (Vertices are signed: the one before the first is asked about too.)
#[derive(Clone, Copy, PartialEq)]
pub struct Ref {
    pub way: usize,
    pub vertex: i32,
}

/// Onto a way at a vertex, and which way along it (1 or -1).
#[derive(Clone, Copy)]
pub struct Choice {
    at: Ref,
    dir: i32,
}

/// Where a roundabout is left, and onto what.
#[derive(Clone, Copy)]
pub struct Exit {
    key: [i32; 2],
    onto: Choice,
}

/// The stretch between a way's vertex and the next.
pub type Edge = (usize, i32);

pub fn edge(at: Ref, dir: i32) -> Edge {
    (at.way, at.vertex.min(at.vertex + dir))
}

/// What is known about where the car is going.
#[derive(Default)]
pub struct Plan<'a> {
    /// The indicator: -1 left, 1 right.
    pub hint: i32,
    /// On a roundabout: the heading the car drove onto it with.
    pub entry: Option<f64>,
    /// Turning already: -1 left, 1 right.
    pub turning: i32,
    pub memory: Option<&'a Memory>,
    pub slowing: bool,
    // Along the way, starting empty:
    pub hint_used: bool,
    pub slow_used: bool,
    pub ring: Option<Exit>,
    /// The ways it runs along, in order.
    pub visited: Vec<usize>,
}

impl Plan<'_> {
    /// The direction to leave a roundabout in: straight on, or a quarter turn to the indicated left.
    fn ring_target(&self, came: f64) -> f64 {
        if self.hint == -1 && !self.hint_used {
            came - 90.0
        } else {
            came
        }
    }
    fn share(&self, at: [i32; 2], from: f64, to: f64) -> Option<f64> {
        self.memory?.share(at, from, to)
    }
}

/// A walk through the network, from the car on.
#[derive(Default)]
pub struct Walk {
    pub line: Vec<P>,
    /// The map's points on it and how far along (only of the road ahead).
    pub junctions: Vec<([i32; 2], f64)>,
    /// The ways it runs along and from how far.
    pub ways: Vec<(f64, usize)>,
}

pub struct Net {
    pub frame: Frame,
    pub ways: Vec<Arc<Way>>,
    /// Their middle lines in metres.
    pub lines: Vec<Vec<P>>,
    vertices: HashMap<[i32; 2], Vec<Ref>>,
}

impl Net {
    pub fn new(ways: Vec<Arc<Way>>, frame: Frame) -> Net {
        let mut net = Net {
            frame,
            ways: vec![],
            lines: vec![],
            vertices: HashMap::new(),
        };
        for w in ways {
            net.add(w);
        }
        net
    }

    pub fn add(&mut self, way: Arc<Way>) -> usize {
        let i = self.ways.len();
        self.lines
            .push(way.points.iter().map(|p| self.frame.e6(*p)).collect());
        for (v, p) in way.points.iter().enumerate() {
            let at = Ref {
                way: i,
                vertex: v as i32,
            };
            self.vertices.entry(*p).or_default().push(at);
        }
        self.ways.push(way);
        i
    }

    /// The ways' vertices at a point of the map.
    pub fn at(&self, key: [i32; 2]) -> &[Ref] {
        self.vertices.get(&key).map_or(&[], |v| v)
    }

    /// How many ways out of a point there are.
    pub fn ways_out(&self, key: [i32; 2]) -> i32 {
        let ends =
            |r: &Ref| i32::from(r.vertex > 0) + i32::from(r.vertex < self.ways[r.way].last());
        self.at(key).iter().map(ends).sum()
    }

    fn key(&self, r: Ref) -> [i32; 2] {
        self.ways[r.way].points[r.vertex as usize]
    }

    fn point(&self, r: Ref) -> P {
        self.lines[r.way][r.vertex as usize]
    }

    pub fn has(&self, way: usize, vertex: i32) -> bool {
        (0..=self.ways[way].last()).contains(&vertex)
    }

    /// The first `length` metres of a way from a vertex on.
    pub fn piece(&self, from: Ref, dir: i32, length: f64) -> Vec<P> {
        let mut at = self.point(from);
        let mut out = vec![at];
        let mut left = length;
        let mut v = from.vertex + dir;
        while self.has(from.way, v) && left > 1e-6 {
            let to = self.lines[from.way][v as usize];
            let len = geo::dist(to, at);
            if len >= left && len > 0.0 {
                out.push(geo::lerp(at, to, left / len));
                break;
            }
            if len > 0.01 {
                out.push(to);
            }
            left -= len;
            at = to;
            v += dir;
        }
        out
    }

    /// The direction a way sets off in from a vertex; none at its end.
    pub fn sets_off(&self, from: Ref, dir: i32) -> Option<f64> {
        let p = self.piece(from, dir, LOOK_M);
        (p.len() > 1).then(|| bearing(geo::sub(p[p.len() - 1], p[0])))
    }

    /// `limit` metres from the matched point (0, 0) on. `forward`: along the drawing direction. With a plan it is the
    /// road ahead: the car's likely way at every junction; without one the road behind, which only goes on at a way's end.
    pub fn walk(
        &self,
        start: usize,
        segment: i32,
        forward: bool,
        limit: f64,
        used: &mut HashSet<Edge>,
        mut plan: Option<&mut Plan>,
    ) -> Walk {
        let mut out = Walk {
            line: vec![[0.0; 2]],
            junctions: vec![],
            ways: vec![(0.0, start)],
        };
        let mut way = start;
        let mut dir = if forward { 1 } else { -1 };
        let mut next = segment + i32::from(forward);
        let mut left = limit;
        let mut at = [0.0; 2];
        let mut gone = 0.0;
        let mut hops = 0;
        if let Some(plan) = plan.as_deref_mut() {
            plan.visited.push(way);
            // On a roundabout already: its exit, from the heading the car came with (else most along the way it goes now).
            let back = Ref {
                way,
                vertex: next - dir,
            };
            if self.ways[way].roundabout && self.has(way, next) && self.has(way, back.vertex) {
                let now = bearing(geo::sub(self.lines[way][next as usize], self.point(back)));
                let target = plan.ring_target(plan.entry.unwrap_or(now));
                // Driving on, the ring starts a quarter turn right of the way in and turns left from there.
                let driven = plan.entry.map(|e| norm360(e + 90.0 - now + 30.0) - 30.0);
                let first = plan.hint > 0 || plan.turning > 0;
                plan.ring = self.plan_ring(back, dir, target, first, plan, driven);
            }
        }
        while left > 1e-6 {
            if !self.has(way, next) {
                // The end of this way: the likeliest one that goes on.
                let end = Ref {
                    way,
                    vertex: next - dir,
                };
                hops += 1;
                if hops > MAX_HOPS {
                    break;
                }
                let Some(heading) = recent(&out.line).or_else(|| self.arrives(end, dir)) else {
                    break;
                };
                let on = match plan.as_deref_mut() {
                    Some(plan) => self.decide(end, dir, heading, gone, plan, true, used),
                    None => self.straightest(end, heading),
                };
                let Some(c) = on else { break };
                self.onto(c, gone, &mut out, used, plan.as_deref_mut());
                (way, dir, next) = (c.at.way, c.dir, c.at.vertex + c.dir);
                continue;
            }
            let here = Ref { way, vertex: next };
            let to = self.point(here);
            let len = geo::dist(to, at);
            if len >= left && len > 0.0 {
                out.line.push(geo::lerp(at, to, left / len));
                break;
            }
            if len > 0.01 {
                out.line.push(to);
            }
            gone += len;
            left -= len;
            at = to;
            let after = next + dir;
            if let Some(plan) = plan.as_deref_mut() {
                let key = self.key(here);
                out.junctions.push((key, gone));
                // A junction on the way: which way will the car go?
                if self.has(way, after)
                    && self.at(key).len() > 1
                    && let Some(heading) = recent(&out.line).or_else(|| self.arrives(here, dir))
                    && let Some(c) = self.decide(here, dir, heading, gone, plan, false, used)
                {
                    hops += 1;
                    if hops <= MAX_HOPS {
                        self.onto(c, gone, &mut out, used, Some(plan));
                        (way, dir, next) = (c.at.way, c.dir, c.at.vertex + c.dir);
                        continue;
                    }
                }
            }
            if self.has(way, after) {
                used.insert(edge(here, dir));
            }
            next = after;
        }
        out
    }

    fn onto(
        &self,
        c: Choice,
        gone: f64,
        out: &mut Walk,
        used: &mut HashSet<Edge>,
        plan: Option<&mut Plan>,
    ) {
        if let Some(plan) = plan {
            plan.visited.push(c.at.way);
        }
        out.ways.push((gone, c.at.way));
        used.insert(edge(c.at, c.dir));
    }

    /// At a vertex, arrived along `dir` heading `heading`: how the car will likely go on; none: along this way (`at_end`:
    /// nothing goes on). On a roundabout to its planned exit; else the indicator, a turn already starting, what the owner
    /// usually does, and the most natural way on: straight, on the bigger road.
    #[allow(clippy::too_many_arguments)]
    fn decide(
        &self,
        here: Ref,
        dir: i32,
        heading: f64,
        gone: f64,
        plan: &mut Plan,
        at_end: bool,
        used: &HashSet<Edge>,
    ) -> Option<Choice> {
        let now = &self.ways[here.way];
        let key = self.key(here);
        if now.roundabout
            && let Some(exit) = plan.ring.filter(|r| r.key == key)
        {
            plan.ring = None;
            return Some(exit.onto);
        }
        let hint = plan.hint != 0 && !plan.hint_used && HINT_M.contains(&gone);
        let turning = plan.turning != 0 && gone <= TURN_WITHIN_M;
        let slow = plan.slowing && !plan.slow_used && gone <= SLOW_WITHIN_M;
        let mut best: Option<(f64, Choice, bool)> = None;
        for &at in self.at(key) {
            let w = &self.ways[at.way];
            for d in [1, -1] {
                if !self.has(at.way, at.vertex + d)
                    || at == here && d == -dir // back where it came from
                    || used.contains(&edge(at, d)) // round a block onto itself
                    || !w.allows(d)
                {
                    continue;
                }
                let Some(brg) = self.sets_off(at, d) else {
                    continue;
                };
                let turn = signed(brg - heading);
                let sharp = turn.abs();
                if sharp > MAX_TURN_DEG && at != here {
                    continue;
                }
                let quarter = (sharp - 90.0).abs() * 0.3;
                let mut score = sharp;
                if now.roundabout {
                    // No exit planned here: round the ring.
                    if !w.roundabout {
                        score += 1e6;
                    }
                } else {
                    if at == here {
                        score -= STAY_BONUS;
                    }
                    score += f64::from(w.class.saturating_sub(now.class)) * CLASS_STEP_PENALTY;
                    if w.class == SERVICE && now.class != SERVICE {
                        score += SERVICE_PENALTY;
                    }
                    if w.link && !now.link {
                        score += LINK_PENALTY;
                    }
                    if let Some(share) = plan.share(key, heading, brg) {
                        score -= LEARN_BONUS * share;
                    }
                    if slow && !w.roundabout && (45.0..=135.0).contains(&sharp) {
                        score -= SLOW_BONUS;
                    }
                    if turning
                        && !w.roundabout
                        && turn * f64::from(plan.turning) > 0.0
                        && (35.0..=160.0).contains(&sharp)
                    {
                        score = score.min(-TURN_BONUS + quarter);
                    }
                }
                let hinted = !now.roundabout
                    && hint
                    && !w.roundabout
                    && turn * f64::from(plan.hint) > 0.0
                    && (20.0..=160.0).contains(&sharp);
                if hinted {
                    score = -HINT_BONUS + quarter;
                }
                if best.is_none_or(|b| score < b.0) {
                    best = Some((score, Choice { at, dir: d }, hinted));
                }
            }
        }
        let (_, on, hinted) = best?;
        if !at_end && on.at == here && on.dir == dir {
            return None;
        }
        plan.hint_used |= hinted;
        plan.slow_used |= !now.roundabout;
        if self.ways[on.at.way].roundabout && !now.roundabout {
            let first = plan.hint > 0 && !plan.hint_used;
            plan.ring = self.plan_ring(on.at, on.dir, plan.ring_target(heading), first, plan, None);
        }
        Some(on)
    }

    /// Round a roundabout from a vertex on: where to leave it. The first exit when `first` (indicating right), else the
    /// one the owner usually takes, else the one closest to `target`. `driven`: on it already, this far round (degrees):
    /// an exit that was passed is not gone round for again.
    fn plan_ring(
        &self,
        start: Ref,
        start_dir: i32,
        target: f64,
        first: bool,
        plan: &Plan,
        driven: Option<f64>,
    ) -> Option<Exit> {
        let (mut at, mut dir) = (start, start_dir);
        let start_key = self.key(start);
        let mut gone = 0.0;
        let mut best: Option<(f64, f64, Exit)> = None; // how far off the target, how far round, what
        let mut next = None;
        for _ in 0..400 {
            if gone >= RING_MAX_M {
                break;
            }
            let to = Ref {
                way: at.way,
                vertex: at.vertex + dir,
            };
            if !self.has(to.way, to.vertex) {
                // Rings are often split: the piece that goes on.
                let on = self.at(self.key(at)).iter().find_map(|&r| {
                    let w = &self.ways[r.way];
                    if !w.roundabout || r == at {
                        return None;
                    }
                    let d = [1, -1]
                        .into_iter()
                        .find(|d| self.has(r.way, r.vertex + d) && w.allows(*d))?;
                    Some((r, d))
                });
                let Some(on) = on else {
                    return best.map(|b| b.2);
                };
                (at, dir) = on;
                continue;
            }
            let v = geo::sub(self.point(to), self.point(at));
            gone += geo::len(v);
            let heading = bearing(v);
            at = to;
            let key = self.key(at);
            if key == start_key {
                break;
            }
            let usual = |to| plan.share(key, heading, to).is_some_and(|s| s >= 0.5);
            // The owner usually goes on round here: no exit.
            let stay = usual(self.sets_off(at, dir).unwrap_or(heading));
            for &r in self.at(key) {
                let w = &self.ways[r.way];
                if w.roundabout {
                    continue;
                }
                for d in [1, -1] {
                    if !self.has(r.way, r.vertex + d) || !w.allows(d) {
                        continue;
                    }
                    let Some(brg) = self.sets_off(r, d) else {
                        continue;
                    };
                    let onto = Choice { at: r, dir: d };
                    let exit = Exit { key, onto };
                    if first || !stay && usual(brg) {
                        return Some(exit);
                    }
                    if !stay {
                        next.get_or_insert(exit);
                    }
                    let off = angle_diff(brg, target);
                    if best.is_none_or(|b| off < b.0) {
                        best = Some((off, gone, exit));
                    }
                }
            }
        }
        let (_, at, best) = best?;
        let passed = driven.is_some_and(|d| d + 360.0 * at / gone > 360.0);
        Some(next.filter(|_| passed).unwrap_or(best))
    }

    /// Every roundabout way connected to one of `seed`.
    pub fn rings(&self, seed: &[usize]) -> Vec<usize> {
        let mut out = vec![];
        let ring = |w: &usize| self.ways[*w].roundabout;
        let mut todo: VecDeque<usize> = seed.iter().copied().filter(ring).collect();
        while let Some(i) = todo.pop_front() {
            if out.contains(&i) {
                continue;
            }
            out.push(i);
            let p = &self.ways[i].points;
            for key in [p[0], p[p.len() - 1]] {
                todo.extend(self.at(key).iter().map(|r| r.way).filter(ring));
            }
        }
        out.sort_unstable();
        out
    }

    /// The direction a way arrives at a vertex in, travelling along `dir`.
    fn arrives(&self, at: Ref, dir: i32) -> Option<f64> {
        let to = self.point(at);
        let mut v = at.vertex - dir;
        while self.has(at.way, v) {
            let from = self.lines[at.way][v as usize];
            if geo::dist(to, from) >= 0.5 {
                return Some(bearing(geo::sub(to, from)));
            }
            v -= dir;
        }
        None
    }

    /// Behind the car: of the ways that end here, the one it most likely came along. (It drove them the other way round.)
    fn straightest(&self, here: Ref, heading: f64) -> Option<Choice> {
        let mut best = None;
        let mut best_off = MAX_TURN_DEG;
        for &at in self.at(self.key(here)) {
            for d in [1, -1] {
                if at == here || !self.has(at.way, at.vertex + d) || !self.ways[at.way].allows(-d) {
                    continue;
                }
                if let Some(brg) = self.sets_off(at, d)
                    && angle_diff(heading, brg) < best_off
                {
                    best_off = angle_diff(heading, brg);
                    best = Some(Choice { at, dir: d });
                }
            }
        }
        best
    }
}

/// The direction of the last 15 m or so of a line.
fn recent(line: &[P]) -> Option<f64> {
    let (end, rest) = line.split_last()?;
    let from = rest
        .iter()
        .rposition(|p| geo::dist(*end, *p) >= 15.0)
        .unwrap_or(0);
    let v = geo::sub(*end, *rest.get(from)?);
    (geo::len(v) >= 0.05).then(|| bearing(v))
}
