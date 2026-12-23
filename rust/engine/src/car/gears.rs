//! Which gear, and when to lift off. Kotlin's `GearAdvisor` (which says why, and puts it into words) and the learning half
//! of `GearCoach`.

use std::collections::VecDeque;

use super::reading::Reading;
use crate::events::{self, Slow};

/// How the advice coaches, per engine load (light, medium, heavy).
struct Style {
    up_at: [i32; 3],
    cruise_up: i32,
    floor: [i32; 3],
    /// How hard the car slows with the foot off (m/s²); none: no "lift off".
    coast: Option<f64>,
    lights: bool,
}

const ECO: usize = 0;
const PERFORMANCE: usize = 2;
/// In Kotlin's order.
const STYLES: [Style; 3] = [
    Style {
        up_at: [2300, 2500, 3000],
        cruise_up: 2300,
        floor: [1400, 1400, 1700],
        coast: Some(0.55),
        lights: true,
    },
    Style {
        up_at: [2700, 3000, 4000],
        cruise_up: 2800,
        floor: [1500, 1500, 1800],
        coast: Some(0.8),
        lights: false,
    },
    Style {
        up_at: [6000; 3],
        cruise_up: 4200,
        floor: [2200, 2600, 3000],
        coast: None,
        lights: false,
    },
];

/// km/h per 1000 rpm of the ASX 1.6's gears, until the car's own are learned.
const ASX_GEARS: [f64; 5] = [8.0, 14.9, 21.0, 28.1, 35.3];
const MATCH: f64 = 0.08;
const SETTLE_MS: i64 = 1200;
const SETTLE_DOWN_MS: i64 = 2000;
const IDLE_RPM: i32 = 1100;
const FIRST_GEAR_MAX_KMH: i32 = 15;
const SHOW_MIN_MS: i64 = 2500;
const REACT_S: f64 = 2.0;
const FUEL_CUT_RPM: i32 = 1300;

/// In Kotlin's order.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    None,
    Up,
    Down,
    LiftOff,
    Hold,
    ShiftNow,
}

/// What for, for the small line under the advice.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Why {
    Nothing,
    /// This is coming; `stay`: the fuel is cut in this gear.
    Coming {
        what: i32,
        kmh: i32,
        ahead: f32,
        stay: bool,
    },
    SlowingSoon,
    /// A higher limit is coming.
    Faster(i32),
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Advice {
    pub kind: Kind,
    pub gear: Option<i32>,
    pub to: Option<i32>,
    pub why: Why,
}

impl Advice {
    fn nothing(gear: Option<i32>) -> Advice {
        Advice {
            kind: Kind::None,
            gear,
            to: None,
            why: Why::Nothing,
        }
    }
    /// The same advice, whatever its numbers say now.
    fn same(&self, b: &Advice) -> bool {
        (self.kind, self.gear, self.to) == (b.kind, b.gear, b.to)
    }
}

/// What the car does now, and what is coming on the road.
pub struct Now<'a> {
    pub at: i64,
    pub kmh: i32,
    pub rpm: i32,
    pub load: Option<f64>,
    pub warm: bool,
    pub brake: bool,
    pub slow: &'a [Slow],
    pub faster: Option<Slow>,
}

pub struct Advisor {
    gears: [f64; 5],
    speeds: VecDeque<(i64, i32)>,
    candidate: Option<(Advice, i64)>,
    shown: Option<(Advice, i64)>,
    /// "Stay in gear" was the last word (it doesn't come and go while the revs hover at the edge of it).
    stay: bool,
}

impl Default for Advisor {
    fn default() -> Self {
        Advisor {
            gears: ASX_GEARS,
            speeds: VecDeque::new(),
            candidate: None,
            shown: None,
            stay: false,
        }
    }
}

impl Advisor {
    /// The car's own gears as learned: used when all five are clear.
    pub fn learned(&mut self, gears: &[f64]) {
        self.gears = gears.try_into().unwrap_or(ASX_GEARS);
    }

    fn gear_of(&self, kmh: i32, rpm: i32) -> Option<i32> {
        if rpm < IDLE_RPM || kmh < 3 {
            return None;
        }
        let ratio = f64::from(kmh) / (f64::from(rpm) / 1000.0);
        let off = |g: &f64| (ratio / g - 1.0).abs();
        let (i, g) = self
            .gears
            .iter()
            .enumerate()
            .min_by(|a, b| off(a.1).total_cmp(&off(b.1)))?;
        (off(g) <= MATCH).then_some(i as i32 + 1)
    }

    fn rpm_in(&self, gear: i32, kmh: i32) -> i32 {
        (f64::from(kmh) / self.gears[gear as usize - 1] * 1000.0) as i32
    }

    /// Speeding up (m/s²) over the last ~1.5 s.
    fn accel(&self) -> f64 {
        let (Some((t0, v0)), Some((t1, v1))) = (self.speeds.front(), self.speeds.back()) else {
            return 0.0;
        };
        let dt = (t1 - t0) as f64 / 1000.0;
        if dt < 0.5 {
            0.0
        } else {
            f64::from(v1 - v0) / 3.6 / dt
        }
    }

    /// What to show now. Feed every reading, in order.
    pub fn advise(&mut self, r: &Now, style: usize) -> Advice {
        self.speeds.push_back((r.at, r.kmh));
        while self.speeds.len() > 2 && r.at - self.speeds[0].0 > 1500 {
            self.speeds.pop_front();
        }
        let now = self.raw(r, style);
        // A new advice must hold a moment; the same one with fresh numbers is shown at once and restarts nothing.
        let since = self
            .candidate
            .filter(|c| c.0.same(&now))
            .map_or(r.at, |c| c.1);
        self.candidate = Some((now, since));
        let settle = if now.kind == Kind::Down {
            SETTLE_DOWN_MS
        } else {
            SETTLE_MS
        };
        let settled = r.at - since >= settle || now.kind == Kind::ShiftNow;
        self.shown = match self.shown {
            Some((cur, at)) if cur.same(&now) => Some((now, at)),
            // In another gear by now: the old advice is done with at once.
            Some((cur, _))
                if cur.kind != Kind::None && now.gear.is_some() && now.gear != cur.gear =>
            {
                Some((Advice::nothing(now.gear), r.at))
            }
            Some((cur, at))
                if cur.kind != Kind::None
                    && r.at - at < SHOW_MIN_MS
                    && now.kind != Kind::ShiftNow =>
            {
                Some((cur, at))
            }
            _ if settled => Some((now, r.at)),
            shown => shown,
        };
        self.shown.map_or(Advice::nothing(None), |s| s.0)
    }

    /// The advice for this reading alone.
    fn raw(&mut self, r: &Now, style: usize) -> Advice {
        let gear = self.gear_of(r.kmh, r.rpm);
        let Some(g) = gear.filter(|_| r.kmh >= 8) else {
            return Advice::nothing(gear);
        };
        let s = &STYLES[style.min(PERFORMANCE)];
        let v = f64::from(r.kmh) / 3.6;
        let a = self.accel();
        let load = r.load.unwrap_or(30.0);
        let foot_off = load < 22.0;
        let level = if load >= 80.0 {
            2
        } else {
            usize::from(load >= 55.0)
        };
        let floor = s.floor[level];

        // 1. Labouring: pressing on with too few revs. Down to the gear that pulls.
        if g > 1 && level >= 1 && r.rpm < floor {
            let lowest = if r.kmh > FIRST_GEAR_MAX_KMH { 2 } else { 1 };
            let to = (lowest..g).rev().find(|t| self.rpm_in(*t, r.kmh) >= floor);
            if let Some(to) = to.filter(|t| self.rpm_in(*t, r.kmh) < s.up_at[level] + 300) {
                return Advice {
                    kind: Kind::Down,
                    gear,
                    to: Some(to),
                    why: Why::Nothing,
                };
            }
        }

        // 2. Something slower coming: lift off now, in gear, rather than brake later. (Foot down and gathering speed: a bend
        // is no reason to, the driver is choosing.)
        let pressing_on = level == 2 && a > 0.3;
        let mut coming = r.slow.iter().filter(|c| {
            !(pressing_on && c.kind == events::BEND)
                && c.ahead > 0.0
                && c.kmh < r.kmh - 8
                && (s.lights || c.kind != events::LIGHTS)
        });
        let mut soon = false;
        if let Some(coast) = s.coast {
            let mut best: Option<(&Slow, f64)> = None;
            for c in coming {
                let vt = f64::from(c.kmh) / 3.6;
                let need = (v * v - vt * vt) / (2.0 * coast) + v * REACT_S;
                let ahead = f64::from(c.ahead);
                soon |= ahead <= need * 1.6;
                // From a little before the point it takes to roll down to it, until it's braking distance only.
                if ahead <= need * 1.15
                    && ahead >= need * 0.45
                    && best.is_none_or(|b| ahead - need < b.1)
                {
                    best = Some((c, ahead - need));
                }
            }
            if let Some((c, _)) = best.filter(|_| !foot_off && !r.brake && a > -0.6) {
                self.stay = r.rpm > FUEL_CUT_RPM + if self.stay { 50 } else { 200 };
                let why = Why::Coming {
                    what: c.kind,
                    kmh: c.kmh,
                    ahead: c.ahead,
                    stay: self.stay,
                };
                return Advice {
                    kind: Kind::LiftOff,
                    gear,
                    to: None,
                    why,
                };
            }
        } else {
            soon = coming.any(|c| f64::from(c.ahead) < v * 6.0);
        }

        // 3. Performance: the shift light near the top.
        let top = self.gears.len() as i32;
        if style == PERFORMANCE && g < top && r.rpm >= s.up_at[level] && !foot_off {
            return Advice {
                kind: Kind::ShiftNow,
                gear,
                to: Some(g + 1),
                why: Why::Nothing,
            };
        }

        // 4. Up: speeding up past the shift point, or cruising high, when the next gear still pulls - and not just before
        // slowing down anyway, or just before the road opens up.
        let up = (a > 0.25 && r.rpm >= s.up_at[level]) || (a.abs() <= 0.25 && r.rpm >= s.cruise_up);
        if g < top && r.warm && !foot_off && up {
            let after = if level >= 1 || a > 0.25 {
                level.max(1)
            } else {
                0
            };
            let skip = if style == ECO && (0.0..=0.8).contains(&a) {
                2
            } else {
                1
            };
            let to = (g + 1..=top.min(g + skip))
                .rev()
                .find(|t| self.rpm_in(*t, r.kmh) >= s.floor[after] + 100);
            let opens = r
                .faster
                .filter(|f| (0.0..=(v * 6.0) as f32).contains(&f.ahead) && r.kmh < f.kmh - 10);
            if to.is_some() {
                let hold = if soon {
                    Some(Why::SlowingSoon)
                } else {
                    opens.map(|f| Why::Faster(f.kmh))
                };
                if let Some(why) = hold.filter(|_| style != PERFORMANCE) {
                    return Advice {
                        kind: Kind::Hold,
                        gear,
                        to: gear,
                        why,
                    };
                }
                return Advice {
                    kind: Kind::Up,
                    gear,
                    to,
                    why: Why::Nothing,
                };
            }
        }
        Advice::nothing(gear)
    }
}

/// The car's own gears, learned from steady driving: km/h per 1000 rpm is fixed per gear, so steady readings pile up in
/// peaks. Bins of 0.5, up to 50.
#[derive(Clone)]
pub struct Learned {
    bins: [i32; 100],
    last: Option<(i64, i32, f64)>,
}

impl Learned {
    pub fn from(saved: &str) -> Self {
        let mut bins = [0; 100];
        for (bin, n) in saved.split(',').filter_map(|e| e.split_once(':')) {
            if let (Ok(bin), Ok(n)) = (bin.parse::<usize>(), n.parse())
                && let Some(b) = bins.get_mut(bin)
                && n > 0
            {
                *b = n;
            }
        }
        Learned { bins, last: None }
    }

    pub fn save(&self) -> String {
        let used = self.bins.iter().enumerate().filter(|b| *b.1 > 0);
        used.map(|(i, n)| format!("{i}:{n}"))
            .collect::<Vec<_>>()
            .join(",")
    }

    pub fn add(&mut self, s: &Reading) {
        let (Some(speed), Some(rpm)) = (s.speed, s.rpm) else {
            return;
        };
        let ratio = if rpm > 0 {
            f64::from(speed) / (f64::from(rpm) / 1000.0)
        } else {
            0.0
        };
        let steady = self
            .last
            .replace((s.at, speed, ratio))
            .is_some_and(|(at, v, r)| {
                (1000..=10_000).contains(&(s.at - at))
                    && (speed - v).abs() <= 2
                    && r > 0.0
                    && (ratio / r - 1.0).abs() < 0.03
            });
        if steady
            && speed >= 15
            && (1100..=5500).contains(&rpm)
            && let Some(b) = self.bins.get_mut((ratio / 0.5) as usize)
        {
            *b += 1;
        }
    }

    /// Each gear's km/h per 1000 rpm, lowest first, from the clear peaks.
    pub fn gears(&self) -> Vec<f64> {
        let total: i32 = self.bins.iter().sum();
        let at = |i: usize| self.bins.get(i).copied().unwrap_or(0);
        let mut peaks: Vec<usize> = vec![];
        for i in 1..self.bins.len() - 1 {
            let n = at(i) + at(i - 1) + at(i + 1);
            let left = at(i.wrapping_sub(2)) + at(i - 1) + at(i);
            let right = at(i) + at(i + 1) + at(i + 2);
            if n >= 25
                && n * 20 >= total
                && n >= left
                && n >= right
                && peaks.iter().all(|p| i - p >= 6)
            {
                peaks.push(i);
            }
        }
        peaks.iter().map(|i| (*i as f64 + 0.5) * 0.5).collect()
    }
}
