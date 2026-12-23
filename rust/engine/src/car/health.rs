//! Slow wear, measured only in comparable conditions so drives can be compared: fuel trim, charging, a steady idle, the
//! warm-up and the coolant on the road. Kotlin's `HealthStats`, which says why it is measured this way.

use super::alerts::{
    COLD_POST_START_CHARGING_MS, MAX_PLAUSIBLE_C, MOVING_KMH, POST_START_CHARGING_MS,
};
use super::reading::Reading;

const WARM_C: i32 = 80;
const COLD_START_C: i32 = 35;
const MIN_IDLE: usize = 8;
const IDLE_SETTLE_MS: i64 = 5000;
const MAX_IDLE_RPM: i32 = 1000;
const LTFT_GAP_MS: i64 = 20_000;

#[derive(Clone, Default)]
pub struct Health {
    ltft: Vec<f64>,
    last_ltft_at: Option<i64>,
    charge: Vec<f64>,
    idle_steps: Vec<f64>,
    idle_revs: Vec<f64>,
    /// When, and the revs.
    last_idle: Option<(i64, i32)>,
    idle_since: Option<i64>,
    /// Counted once the next one shows the car was not just moving off.
    newest_idle: Option<(i64, i32)>,
    cruise: Vec<f64>,
    ambient: Option<i32>,
    prev_coolant: Option<i32>,
    ran_s: f64,
    /// Coolant at the start, once two readings in a row agree.
    start_c: Option<i32>,
    start_decided: bool,
    warm_run_s: f64,
    warmup_min: Option<f64>,
    warmup_done: bool,
}

/// Kotlin's `HealthSample`.
#[derive(Clone, Default, PartialEq, Debug)]
pub struct Sample {
    pub ltft: Option<f64>,
    pub charge: Option<f64>,
    pub idle_rpm: Option<f64>,
    pub idle_spread: Option<f64>,
    pub warmup_min: Option<f64>,
    pub cruise_coolant: Option<f64>,
    pub ambient: Option<i32>,
    pub start_c: Option<i32>,
}

impl Health {
    pub fn add(&mut self, s: &Reading, dt: f64) {
        let c = s.coolant.filter(|c| (-40..=MAX_PLAUSIBLE_C).contains(c));
        let close_after = (0.0..=15.0).contains(&dt);
        let mut jump = false;
        if let (Some(c), Some(p)) = (c, self.prev_coolant) {
            if !self.start_decided {
                self.start_decided = true;
                if (c - p).abs() <= 5 {
                    self.start_c = Some(c.min(p));
                }
            }
            jump = (c - p).abs() > 15 && close_after;
        }
        self.prev_coolant = c.or(self.prev_coolant);
        self.ambient = self.ambient.or(s.ambient);
        if !s.running() {
            self.not_idling();
            return;
        }
        let rpm = s.rpm.unwrap_or(0);
        let warm = c.filter(|c| *c >= WARM_C && !jump);
        // The fuel trim means something in closed loop (mode 2); it is kept between full reads: each read counts once.
        let closed_loop = s.extra.get(&0x03).is_none_or(|m| *m == 2.0);
        if warm.is_some()
            && closed_loop
            && self.last_ltft_at.is_none_or(|t| s.at - t >= LTFT_GAP_MS)
            && let Some(t) = s.extra.get(&0x07).filter(|t| (-40.0..=40.0).contains(*t))
        {
            self.ltft.push(*t);
            self.last_ltft_at = Some(s.at);
        }
        if close_after {
            self.ran_s += dt;
        }
        let cold_start = self.start_c.is_some_and(|c| c <= COLD_START_C);
        let recovered = if cold_start {
            COLD_POST_START_CHARGING_MS
        } else {
            POST_START_CHARGING_MS
        };
        if self.ran_s * 1000.0 >= recovered as f64
            && (1200..=3500).contains(&rpm)
            && s.speed.unwrap_or(0) >= MOVING_KMH
            && let Some(v) = s.volts.filter(|v| (10.0..=16.0).contains(v))
        {
            self.charge.push(v);
        }
        if warm.is_some() && s.speed == Some(0) && (500..=MAX_IDLE_RPM).contains(&rpm) {
            if let Some((at, rpm)) = self.newest_idle {
                self.idle_revs.push(rpm.into());
                if let Some((_, before)) = self
                    .last_idle
                    .filter(|l| (1..=15_000).contains(&(at - l.0)))
                {
                    self.idle_steps.push((rpm - before).abs().into());
                }
                self.last_idle = Some((at, rpm));
            }
            let since = *self.idle_since.get_or_insert(s.at);
            self.newest_idle = (s.at - since >= IDLE_SETTLE_MS).then_some((s.at, rpm));
        } else {
            self.not_idling();
        }
        if let Some(c) = warm.filter(|_| s.speed.is_some_and(|v| v >= 60)) {
            self.cruise.push(c.into());
        }
        if !self.warmup_done && cold_start {
            if close_after {
                self.warm_run_s += dt;
            }
            if warm.is_some() {
                self.warmup_done = true;
                self.warmup_min = Some(self.warm_run_s / 60.0).filter(|m| (2.0..=60.0).contains(m));
            }
        }
    }

    fn not_idling(&mut self) {
        self.last_idle = None;
        self.idle_since = None;
        self.newest_idle = None;
    }

    pub fn sample(&self) -> Sample {
        let one = |v: f64| super::round(v * 10.0) as f64 / 10.0;
        let of = |l: &[f64], least| if l.len() >= least { median(l) } else { None };
        let steps = of(&self.idle_steps, MIN_IDLE);
        Sample {
            ltft: of(&self.ltft, 3).map(one),
            charge: of(&self.charge, 5).map(|v| super::round(v * 100.0) as f64 / 100.0),
            idle_rpm: steps.and_then(|_| median(&self.idle_revs)).map(one),
            idle_spread: steps.map(one),
            warmup_min: self.warmup_min.map(one),
            cruise_coolant: of(&self.cruise, 5).map(one),
            ambient: self.ambient,
            start_c: self.start_c.filter(|_| self.warmup_min.is_some()),
        }
    }
}

fn median(l: &[f64]) -> Option<f64> {
    let mut s = l.to_vec();
    s.sort_by(f64::total_cmp);
    let half = s.len() / 2;
    Some(if s.len() % 2 == 1 {
        s[half]
    } else {
        (s.get(half.checked_sub(1)?)? + s[half]) / 2.0
    })
}
