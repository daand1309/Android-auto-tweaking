//! A drive's numbers from its readings: distance, fuel, idling, averages and the driving score. Kotlin's `Trip`, which says
//! why each limit is what it is and puts the numbers into words.

use std::collections::VecDeque;

use super::alerts::MAX_PLAUSIBLE_C;
use super::health::Health;
use super::reading::Reading;

const MAX_SPEEDS: usize = 360;
const HIGH_REV_RPM: i32 = 4700;
const BRISK_ACCEL: f64 = 2.5;
const HARD_ACCEL: f64 = 3.1;
const FIRM_BRAKE: f64 = 2.4;
const HARD_BRAKE: f64 = 3.4;
const EPISODE_START: f64 = 0.6;
const EPISODE_END: f64 = 0.3;
const CALM_ACCEL: f64 = 1.3;
const CALM_BRAKE: f64 = 1.5;
const SMOOTH_POINTS: f64 = 20.0;
const BRISK_POINTS: f64 = 30.0;
const HARD_POINTS: f64 = 50.0;
const IMPOSSIBLE: f64 = 10.0;
const WINDOW_MS: i64 = 3000;
const IDLE_FREE_S: f64 = 90.0;

/// Pull-aways, or stops: each graded at its end by its strongest moment.
#[derive(Clone, Default)]
pub struct Episodes {
    pub all: i32,
    /// Brisk pull-aways, firm stops.
    pub quick: i32,
    pub hard: i32,
    /// Each one's distance from calm, 0 to 1 (nearly brisk or firm), added up.
    cost: f64,
    peak: f64,
}

impl Episodes {
    /// `rate`: m/s² this way, now.
    fn at(&mut self, rate: f64, calm: f64, quick: f64, hard: f64) {
        if rate >= EPISODE_START {
            self.peak = self.peak.max(rate);
        } else if rate < EPISODE_END {
            self.end(calm, quick, hard);
        }
    }
    fn end(&mut self, calm: f64, quick: f64, hard: f64) {
        if self.peak <= 0.0 {
            return;
        }
        self.all += 1;
        if self.peak >= hard {
            self.hard += 1;
        } else if self.peak >= quick {
            self.quick += 1;
        } else {
            self.cost += ((self.peak - calm) / (quick - calm)).clamp(0.0, 1.0);
        }
        self.peak = 0.0;
    }
    /// Points lost for the brisk and the hard ones among them. (+1: one firm stop on a short trip isn't 100%.)
    fn share(&self, n: i32) -> f64 {
        f64::from(n) / f64::from(self.all + 1)
    }
}

#[derive(Clone, Default)]
pub struct Trip {
    pub km: f64,
    pub litres: f64,
    pub idle_s: f64,
    pub driving_s: f64,
    pub max_speed: i32,
    pub max_coolant: Option<i32>,
    pub high_rev_s: f64,
    /// Idling beyond the first 90 s of each stop: waiting with the engine running.
    pub long_idle_s: f64,
    pub starts: Episodes,
    pub stops: Episodes,
    pub health: Health,
    /// The speed all through the drive, evenly spaced: the line on the Trips page.
    pub speeds: Vec<i32>,
    /// How many times the line was halved to keep it short.
    speeds_halved: u32,
    speed_due: i64,
    last: Option<Reading>,
    /// The last three speeds: each is judged with its neighbours.
    recent: VecDeque<(i64, i32)>,
    /// Smoothed speeds of the last 15 s.
    history: VecDeque<(i64, f64)>,
    accelerating: bool,
    idle_stint: f64,
}

impl Trip {
    fn keep_speed(&mut self, at: i64, kmh: i32) {
        if at < self.speed_due {
            return;
        }
        self.speeds.push(kmh);
        // A long drive: every other one goes, and from here on half as often.
        if self.speeds.len() >= MAX_SPEEDS {
            self.speeds = self.speeds.iter().copied().step_by(2).collect();
            self.speeds_halved += 1;
        }
        self.speed_due = at + (5000 << self.speeds_halved);
    }

    pub fn add(&mut self, s: &Reading) {
        if let Some(v) = s.speed {
            self.max_speed = self.max_speed.max(v);
            self.keep_speed(s.at, v);
        }
        if let Some(c) = s.coolant.filter(|c| *c <= MAX_PLAUSIBLE_C) {
            self.max_coolant = Some(self.max_coolant.map_or(c, |m| m.max(c)));
        }
        let Some(prev) = self.last.replace(s.clone()) else {
            self.health.add(s, 0.0);
            return self.smooth(s);
        };
        // Gaps (the adapter reconnecting) aren't counted as driving.
        let dt = (s.at - prev.at) as f64 / 1000.0;
        self.health.add(s, dt);
        if dt <= 0.0 || dt > 15.0 {
            return;
        }
        let (was, is) = (prev.speed.unwrap_or(0), s.speed.unwrap_or(0));
        let speed = f64::from(was + is) / 2.0;
        self.km += speed * dt / 3600.0;
        if let Some(lph) = prev.litres_per_hour {
            self.litres += lph * dt / 3600.0;
        }
        if s.running() {
            if speed < 1.0 {
                self.idle_s += dt;
                self.idle_stint += dt;
                if self.idle_stint > IDLE_FREE_S {
                    self.long_idle_s += dt.min(self.idle_stint - IDLE_FREE_S);
                }
            } else {
                self.driving_s += dt;
                self.idle_stint = 0.0;
            }
        }
        // High revs only count while speeding up. (The smoothed speed lags a reading; the plain rise doesn't.)
        let rising = f64::from(is - was) / 3.6 / dt >= 0.5;
        if s.rpm.unwrap_or(0) >= HIGH_REV_RPM && (self.accelerating || rising) {
            self.high_rev_s += dt;
        }
        self.smooth(s);
    }

    /// Pulling away and braking from the smoothed speed over windows of at least 3 s, whatever the rhythm of the readings.
    fn smooth(&mut self, s: &Reading) {
        let Some(kmh) = s.speed else { return };
        self.recent.push_back((s.at, kmh));
        if self.recent.len() > 3 {
            self.recent.pop_front();
        }
        let &[(_, before), (at, raw), (_, after)] = &*self.recent.make_contiguous() else {
            return;
        };
        // A lone spike, far off while the ones either side agree, is a garbled answer.
        let middle = f64::from(before + after) / 2.0;
        let spike = (before - after).abs() <= 10 && (f64::from(raw) - middle).abs() >= 25.0;
        let v = if spike { middle } else { f64::from(raw) };
        self.history.push_back((at, v));
        while self.history.front().is_some_and(|h| at - h.0 > 15_000) {
            self.history.pop_front();
        }
        let Some(&(ref_at, ref_v)) = self.history.iter().rfind(|h| at - h.0 >= WINDOW_MS) else {
            return;
        };
        let accel = (v - ref_v) / 3.6 / ((at - ref_at) as f64 / 1000.0);
        if accel.abs() > IMPOSSIBLE {
            return;
        }
        self.accelerating = accel > 0.3;
        self.starts.at(accel, CALM_ACCEL, BRISK_ACCEL, HARD_ACCEL);
        self.stops.at(-accel, CALM_BRAKE, FIRM_BRAKE, HARD_BRAKE);
    }

    /// The trip as if a pull-away or stop still going on had ended now: what the score and its reasons are about.
    pub fn ended(&self) -> Trip {
        let mut t = self.clone();
        t.starts.end(CALM_ACCEL, BRISK_ACCEL, HARD_ACCEL);
        t.stops.end(CALM_BRAKE, FIRM_BRAKE, HARD_BRAKE);
        t
    }

    /// 0-100 for a trip that has `ended`; none for a very short one. Only what the driver chooses costs points.
    pub fn score(&self) -> Option<i32> {
        let total = self.driving_s + self.idle_s;
        if total < 120.0 || self.km < 0.5 {
            return None;
        }
        let (a, b) = (&self.starts, &self.stops);
        let manner = BRISK_POINTS * (a.share(a.quick) + b.share(b.quick))
            + HARD_POINTS * (a.share(a.hard) + b.share(b.hard));
        let episodes = a.all + b.all;
        let smooth = if episodes == 0 {
            0.0
        } else {
            SMOOTH_POINTS * (a.cost + b.cost) / f64::from(episodes)
        };
        let penalty = manner
            + smooth
            + self.high_rev_s / total * 100.0 * 1.5
            + self.long_idle_s / total * 100.0 * 0.6;
        Some(((100.0 - penalty) as i32).clamp(0, 100))
    }
}
