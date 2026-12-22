//! What is coming on the road ahead, for the gear advice (`RoadEvents.kt`): slower limits, bends and turns (from the
//! road's own shape), a roundabout, traffic lights; and the first higher limit.

use std::f64::consts::PI;

use crate::geo::{self, P};

pub const LIMIT: i32 = 0;
pub const BEND: i32 = 1;
pub const TURN: i32 = 2;
pub const ROUNDABOUT: i32 = 3;
pub const LIGHTS: i32 = 4;

/// A place where the car will want to do `kmh` or less, and why.
#[derive(Clone, Copy)]
pub struct Slow {
    pub ahead: f32,
    pub kmh: i32,
    pub kind: i32,
}

#[derive(Default)]
pub struct Coming {
    /// Nearest first.
    pub slow: Vec<Slow>,
    pub faster: Option<Slow>,
}

/// Sideways grip in normal, unhurried driving (m/s²).
const COMFORT_LATERAL: f64 = 2.0;
const WINDOW_M: f64 = 30.0;
const STEP_M: f64 = 5.0;
/// A road of 250 m is 50 steps, also when it adds up to a hair less.
const ROUNDING: f64 = 1e-6;
const SPAN: usize = (WINDOW_M / STEP_M) as usize;
/// A bend is worth a mention when it asks this much less than the limit.
const BEND_BELOW_LIMIT: i32 = 10;
/// How far the map's line may lie off the real curve: a corner stands for at most 8 x this / its turn of curve.
const MAP_OFF_M: f64 = 2.0;
/// Turning this much within the window: a turn, not a bend.
const TURN_DEG: f64 = 60.0;
const GROUP_M: f32 = 40.0;
/// Curves this close before and after where the road runs onto a roundabout belong to it.
const RING_BEFORE_M: f64 = 25.0;
const RING_AFTER_M: f64 = 70.0;
const ROUNDABOUT_KMH: i32 = 30;
const LIGHTS_KMH: i32 = 30;

/// `limits`: from where on (m), km/h (0 = not known), the first at 0.
pub fn find(road: &[P], limits: &[(f64, i32)], roundabout: Option<f64>, lights: &[f64]) -> Coming {
    let slow = |at: f64, kmh, kind| Slow {
        ahead: at as f32,
        kmh,
        kind,
    };
    let mut out = vec![];
    let mut faster = None;
    let mut prev = limits.first().map_or(0, |l| l.1);
    for &(d, k) in limits.iter().skip(1).filter(|l| l.1 > 0) {
        if prev > 0 && k < prev {
            out.push(slow(d, k, LIMIT));
        } else if prev > 0 && k > prev && faster.is_none() {
            faster = Some(slow(d, k, LIMIT));
        }
        prev = k;
    }
    let limit_at = |m: f64| {
        let so_far = limits.iter().take_while(|l| l.0 <= m);
        so_far.filter(|l| l.1 > 0).last().map_or(130, |l| l.1)
    };
    for (at, kmh, turn) in bends(road) {
        let of_ring =
            roundabout.is_some_and(|r| (r - RING_BEFORE_M..=r + RING_AFTER_M).contains(&at));
        if !of_ring && kmh <= limit_at(at) - BEND_BELOW_LIMIT {
            out.push(slow(at, kmh, if turn { TURN } else { BEND }));
        }
    }
    out.extend(roundabout.map(|at| slow(at, ROUNDABOUT_KMH, ROUNDABOUT)));
    out.extend(lights.iter().map(|&at| slow(at, LIGHTS_KMH, LIGHTS)));
    out.sort_by(|a, b| a.ahead.total_cmp(&b.ahead));
    // Bends close together: the slowest stands for them all, where the first one is.
    let mut merged: Vec<Slow> = vec![];
    let is_bend = |s: &Slow| s.kind == BEND || s.kind == TURN;
    for s in out {
        match merged.last_mut() {
            Some(l) if is_bend(&s) && is_bend(l) && s.ahead - l.ahead < GROUP_M => {
                if s.kmh < l.kmh {
                    l.kmh = s.kmh;
                    l.kind = l.kind.max(s.kind);
                }
            }
            _ => merged.push(s),
        }
    }
    Coming {
        slow: merged,
        faster,
    }
}

/// Where the road bends, the speed that asks for and whether it is a turn. The map draws a curve as straight pieces with a
/// corner between them: each corner's turn is spread along the pieces beside it, as the curve it stands for.
fn bends(road: &[P]) -> Vec<(f64, i32, bool)> {
    let mut from = vec![];
    let mut dir = vec![];
    let mut total = 0.0;
    for &[a, b] in road.array_windows() {
        let len = geo::dist(b, a);
        if len < 1e-6 {
            continue;
        }
        from.push(total);
        dir.push((b[1] - a[1]).atan2(b[0] - a[0]));
        total += len;
    }
    let mut heading = vec![0.0; (total / STEP_M + ROUNDING) as usize];
    for k in 1..dir.len() {
        let turn = wrap(dir[k] - dir[k - 1]);
        if turn == 0.0 {
            continue;
        }
        let reach = 8.0 * MAP_OFF_M / turn.abs();
        // The first and last piece run on past what is known here.
        let before = if k == 1 {
            reach
        } else {
            reach.min(from[k] - from[k - 1])
        } / 2.0;
        let after = from.get(k + 1).map_or(reach, |f| reach.min(f - from[k])) / 2.0;
        for (j, h) in heading.iter_mut().enumerate() {
            let along = (j as f64 + 0.5) * STEP_M - (from[k] - before);
            *h += turn * (along / (before + after)).clamp(0.0, 1.0);
        }
    }
    let mut out = vec![];
    for (i, w) in heading.windows(SPAN).enumerate() {
        let a = (w[SPAN - 1] - w[0]).abs();
        if a > 0.15 {
            let kmh = ((COMFORT_LATERAL * WINDOW_M / a).sqrt() * 3.6 / 5.0) as i32 * 5;
            let middle = i as f64 * STEP_M + WINDOW_M / 2.0;
            out.push((middle, kmh.max(10), a.to_degrees() >= TURN_DEG));
        }
    }
    out
}

fn wrap(mut a: f64) -> f64 {
    while a > PI {
        a -= 2.0 * PI;
    }
    while a < -PI {
        a += 2.0 * PI;
    }
    a
}
