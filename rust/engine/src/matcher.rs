//! Which road the car is on, from one GPS fix after the other (`MapMatcher.kt` says why each number is what it is).
//! Every road near is scored in metres, lower is better: how far off it is, whether it runs the car's way, whether the
//! car was on it. The road it was on is only left for one that is clearly better, except at its end or off a roundabout.

use std::sync::Arc;

use crate::geo::{self, Frame, angle_diff, bearing, norm360};
use crate::pack::{LIVING_STREET, RoadPack, SERVICE, Way};

const MIN_RADIUS_M: f64 = 20.0;
const MIN_SPEED_FOR_HEADING: f64 = 2.0;
const STANDING_SPEED: f64 = 1.0;
const HEADING_WEIGHT: f64 = 25.0;
const WRONG_WAY_EXTRA: f64 = 15.0;
const SAME_WAY_BONUS: f64 = 8.0;
const CONNECTED_BONUS: f64 = 3.0;
const SWITCH_MARGIN: f64 = 8.0;
const SWITCH_MARGIN_STANDING: f64 = 20.0;

pub struct Fix {
    pub lat: f64,
    pub lon: f64,
    /// Degrees clockwise from north.
    pub heading: Option<f64>,
    pub speed: f64,
    pub accuracy: f64,
    /// The heading is the car's own (the gyroscope's), good at any speed; a GPS bearing means nothing standing still.
    pub heading_trusted: bool,
}

#[derive(Clone)]
pub struct Match {
    pub way: Arc<Way>,
    /// Between this vertex and the next.
    pub segment: i32,
    /// 0..1 along that stretch.
    t: f64,
    pub lat: f64,
    pub lon: f64,
    /// Driving in the drawing direction.
    pub forward: bool,
    pub bearing: f64,
    cost: f64,
}

impl Match {
    /// At or past the end of the road it drove along: only beside its neighbours now.
    fn off_end(&self) -> bool {
        if self.forward {
            self.segment == self.way.last() - 1 && self.t >= 1.0
        } else {
            self.segment == 0 && self.t <= 0.0
        }
    }
}

#[derive(Default)]
pub struct Matcher(Option<Match>);

impl Matcher {
    /// The road the car is on; none near enough: the last one is forgotten too.
    pub fn update(&mut self, roads: &RoadPack, fix: &Fix) -> Option<Match> {
        let radius = MIN_RADIUS_M.max(2.0 * fix.accuracy);
        let heading = fix
            .heading
            .filter(|_| fix.heading_trusted || fix.speed >= MIN_SPEED_FOR_HEADING);
        let before = self.0.take();
        let near: Vec<Match> = roads
            .near(fix.lat, fix.lon, radius)
            .iter()
            .filter_map(|w| score(w, fix, heading, before.as_ref(), radius))
            .collect();
        // (The first of equals, as Rust's min_by gives it.)
        let mut best = near.iter().min_by(|a, b| a.cost.total_cmp(&b.cost))?;
        if let Some(prev) = &before
            && best.way.id != prev.way.id
            && let Some(old) = near.iter().find(|m| m.way.id == prev.way.id)
        {
            let margin = if fix.speed < STANDING_SPEED {
                SWITCH_MARGIN_STANDING
            } else if prev.way.roundabout || old.off_end() {
                0.0
            } else {
                SWITCH_MARGIN
            };
            if best.cost + margin >= old.cost {
                best = old;
            }
        }
        self.0 = Some(best.clone());
        self.0.clone()
    }
}

fn score(
    way: &Arc<Way>,
    fix: &Fix,
    heading: Option<f64>,
    prev: Option<&Match>,
    radius: f64,
) -> Option<Match> {
    let frame = Frame::new(fix.lat, fix.lon);
    let mut best: Option<Match> = None;
    for (i, &[a, b]) in way.points.array_windows().enumerate() {
        let (a, b) = (frame.e6(a), frame.e6(b));
        let (t, d) = geo::nearest(a, b, [0.0; 2]);
        if a == b || d > radius {
            continue;
        }
        let along = bearing(geo::sub(b, a));
        let (forward, mut cost) = if let Some(h) = heading {
            let turned = |dir, way_bearing| {
                if way.allows(dir) {
                    heading_penalty(angle_diff(h, way_bearing))
                } else {
                    f64::MAX
                }
            };
            let (f, b) = (turned(1, along), turned(-1, along + 180.0));
            (f <= b, d + f.min(b))
        } else {
            // One-way roads say it themselves; otherwise it goes on the way it went.
            let forward = !way.allows(-1)
                || way.allows(1) && prev.is_none_or(|p| p.way.id != way.id || p.forward);
            (forward, d)
        };
        cost += match way.class {
            SERVICE => 5.0,
            LIVING_STREET => 3.0,
            _ => 0.0,
        };
        let at = frame.degrees(geo::lerp(a, b, t));
        let mut m = Match {
            way: way.clone(),
            segment: i as i32,
            t,
            lat: at.0,
            lon: at.1,
            forward,
            bearing: norm360(if forward { along } else { along + 180.0 }),
            cost,
        };
        if let Some(p) = prev {
            if p.way.id == way.id {
                m.cost -= if m.off_end() {
                    CONNECTED_BONUS
                } else {
                    SAME_WAY_BONUS
                };
            } else if touches(&p.way, way) || touches(way, &p.way) {
                m.cost -= CONNECTED_BONUS;
            }
        }
        if best.as_ref().is_none_or(|b| m.cost < b.cost) {
            best = Some(m);
        }
    }
    best
}

fn heading_penalty(diff: f64) -> f64 {
    if diff <= 90.0 {
        HEADING_WEIGHT * diff / 90.0
    } else {
        HEADING_WEIGHT + WRONG_WAY_EXTRA + 40.0 * (diff - 90.0) / 90.0
    }
}

/// An end of `a` is a point of `b`.
fn touches(a: &Way, b: &Way) -> bool {
    let ends = [a.points.first(), a.points.last()];
    b.points.iter().any(|p| ends.contains(&Some(p)))
}
