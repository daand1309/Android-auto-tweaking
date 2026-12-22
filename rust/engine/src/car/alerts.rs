//! When to say something about the car: once a drive per subject, so it never nags. Kotlin's `CarAlerts`, which says why
//! each limit is what it is and puts an alert into words.

use std::collections::{BTreeMap, BTreeSet};

use super::reading::Reading;
use super::values::INTAKE_AIR;

/// Above this a temperature is a garbled answer.
pub const MAX_PLAUSIBLE_C: i32 = 150;
pub const MOVING_KMH: i32 = 10;
pub const POST_START_CHARGING_MS: i64 = 3 * 60_000;
pub const COLD_POST_START_CHARGING_MS: i64 = 5 * 60_000;
const CHARGING_HOLD_MS: i64 = 90_000;
const MAX_PLAUSIBLE_CODES: i32 = 8;
const WARM_RESTART_C: i32 = 60;
const OVERHEAT_C: i32 = 110;
const WARM_C: i32 = 75;
const LOW_BATTERY_V: f64 = 11.4;
const WEAK_CHARGE_V: f64 = 12.8;
const WEAK_CHARGE_MIN_RPM: i32 = 1200;
const LOW_FUEL_PCT: i32 = 12;
const ICY_C: f64 = 3.0;
const THERMOSTAT_C: i32 = 70;
/// "Light on, but no code read" among the codes told.
const MIL: &str = "MIL";

/// In Kotlin's order.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    ReadyToDrive,
    Overheat,
    CheckEngine,
    EarlyCode,
    IcyRoad,
    LowBattery,
    WeakCharging,
    Thermostat,
    EngineWarm,
    LowFuel,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Alert {
    pub kind: Kind,
    pub urgent: bool,
    pub value: Option<f64>,
    pub codes: Vec<String>,
    /// Only useful right now.
    pub timely: bool,
}

impl Alert {
    fn of(kind: Kind, value: f64) -> Alert {
        Alert {
            kind,
            urgent: false,
            value: Some(value),
            codes: vec![],
            timely: false,
        }
    }
    fn codes(kind: Kind, urgent: bool, codes: Vec<String>) -> Alert {
        Alert {
            kind,
            urgent,
            value: None,
            codes,
            timely: false,
        }
    }
}

/// True once something has held for a while. Time is added per reading and at most 15 s at a time, so neither one bad
/// reading nor a jump of the clock makes it hold.
#[derive(Default)]
struct Held {
    ms: Option<i64>,
    last_at: i64,
}

impl Held {
    fn held(&mut self, holds: bool, at: i64, long_enough: i64) -> bool {
        self.ms = holds.then(|| {
            self.ms
                .map_or(0, |ms| ms + (at - self.last_at).clamp(0, 15_000))
        });
        if holds {
            self.last_at = at;
        }
        self.ms.is_some_and(|ms| ms >= long_enough)
    }
}

#[derive(Default)]
pub struct Alerts {
    ready_s: i32,
    /// Codes told, from earlier drives too (a pending one as "pending:P0420").
    pub told: BTreeSet<String>,
    pub stored: Tracker,
    pub pending: Tracker,
    fuel_low: Held,
    icy_cold: Held,
    thermostat_low: Held,
    cold_at_start: Option<bool>,
    warm_done: bool,
    fuel_done: bool,
    battery_done: bool,
    charging_done: bool,
    icy_done: bool,
    thermostat_done: bool,
    ready_done: bool,
    last_overheat_at: i64,
    engine_ever_ran: bool,
    low_battery_since: Option<i64>,
    hot_readings: i32,
    warm_driving_s: f64,
    last_at: Option<i64>,
    first_coolant: Option<i32>,
    low_charge_since: Option<i64>,
    engine_start_at: Option<i64>,
    last_check_engine: bool,
    engine_seen_at: Option<i64>,
}

impl Alerts {
    /// `ready_s`: how long the engine should idle after a cold start. `told`: the codes told lately.
    pub fn new(ready_s: i32, told: BTreeSet<String>, stored: Tracker, pending: Tracker) -> Self {
        Alerts {
            ready_s,
            told,
            stored,
            pending,
            ..Default::default()
        }
    }

    /// Still counting down to "ready to drive".
    pub fn counting_down(&self) -> bool {
        self.engine_seen_at.is_some() && !self.ready_done
    }

    pub fn check(&mut self, s: &Reading) -> Vec<Alert> {
        let mut out: Vec<Alert> = self.ready_to_drive(s).into_iter().collect();
        self.engine_ever_ran |= s.running();
        self.coolant(s, &mut out);
        self.codes(s, &mut out);
        if let Some(v) = s.volts {
            self.volts(s, v, &mut out);
        }
        self.thermostat(s, &mut out);
        // Icy roads: the outside sensor, else the intake's air right after a cold start.
        self.first_coolant = self.first_coolant.or(s.coolant);
        if !self.icy_done
            && let Some(t) = self.outside(s)
            && self.icy_cold.held(t <= ICY_C, s.at, 40_000)
        {
            self.icy_done = true;
            out.push(Alert::of(Kind::IcyRoad, t));
        }
        if let Some(f) = s.fuel
            && !self.fuel_done
            && self
                .fuel_low
                .held((1..LOW_FUEL_PCT).contains(&f), s.at, 40_000)
        {
            self.fuel_done = true;
            out.push(Alert::of(Kind::LowFuel, f.into()));
        }
        out
    }

    fn coolant(&mut self, s: &Reading, out: &mut Vec<Alert>) {
        let Some(c) = s.coolant.filter(|c| (-40..=MAX_PLAUSIBLE_C).contains(c)) else {
            return;
        };
        let cold = *self.cold_at_start.get_or_insert(c < 50);
        self.hot_readings = if c >= OVERHEAT_C {
            self.hot_readings + 1
        } else {
            0
        };
        if self.hot_readings >= 2 && s.at - self.last_overheat_at > 5 * 60_000 {
            self.last_overheat_at = s.at;
            out.push(Alert {
                urgent: true,
                ..Alert::of(Kind::Overheat, c.into())
            });
        }
        if !self.warm_done && cold && c >= WARM_C {
            self.warm_done = true;
            out.push(Alert::of(Kind::EngineWarm, c.into()));
        }
    }

    fn codes(&mut self, s: &Reading, out: &mut Vec<Alert>) {
        // A stored code is trusted at once when the list agrees with the car's own (believable) count; else it must keep
        // showing up, like a pending one, which nothing else confirms.
        self.stored.update(s.stored_read_at, &s.codes);
        let agrees = s
            .code_count
            .is_some_and(|n| n <= MAX_PLAUSIBLE_CODES && s.codes.len() as i32 <= n);
        let new: Vec<String> = s
            .codes
            .iter()
            .filter(|c| !self.told.contains(*c) && (agrees || self.stored.confirmed(c)))
            .cloned()
            .collect();
        let just_came_on = s.check_engine == Some(true) && !self.last_check_engine;
        if !new.is_empty() {
            self.told.extend(new.iter().cloned());
            out.push(Alert::codes(Kind::CheckEngine, true, new));
        } else if just_came_on && s.codes.is_empty() && self.told.insert(MIL.into()) {
            out.push(Alert::codes(Kind::CheckEngine, true, vec![]));
        }
        self.pending.update(s.codes_read_at, &s.pending);
        let key = |c: &String| format!("pending:{c}");
        let early = |c: &&String| {
            !s.codes.contains(c) && !self.told.contains(&key(c)) && self.pending.confirmed(c)
        };
        let new: Vec<String> = s.pending.iter().filter(early).cloned().collect();
        if !new.is_empty() {
            self.told.extend(new.iter().map(key));
            out.push(Alert::codes(Kind::EarlyCode, false, new));
        }
        self.last_check_engine = s.check_engine.unwrap_or(self.last_check_engine);
    }

    fn volts(&mut self, s: &Reading, v: f64, out: &mut Vec<Alert>) {
        // Before the engine has run: two low readings 5+ s apart.
        if !s.running() && !self.engine_ever_ran && !self.battery_done && v < LOW_BATTERY_V {
            if s.at - *self.low_battery_since.get_or_insert(s.at) >= 5000 {
                self.battery_done = true;
                out.push(Alert::of(Kind::LowBattery, v));
            }
        } else if v >= LOW_BATTERY_V {
            self.low_battery_since = None;
        }
        if !s.running() {
            self.low_charge_since = None;
            return;
        }
        // Charging: only while moving (standing still 12.3 V is normal for this car), some minutes after the start, and
        // only when it holds.
        let started = *self.engine_start_at.get_or_insert(s.at);
        let counts = s
            .speed
            .map_or(s.rpm.unwrap_or(0) >= WEAK_CHARGE_MIN_RPM, |v| {
                v >= MOVING_KMH
            });
        if !counts || v >= WEAK_CHARGE_V {
            self.low_charge_since = None;
            return;
        }
        let grace = if self.cold_at_start == Some(true) {
            COLD_POST_START_CHARGING_MS
        } else {
            POST_START_CHARGING_MS
        };
        if s.at - started >= grace {
            let since = *self.low_charge_since.get_or_insert(s.at);
            if !self.charging_done && s.at - since >= CHARGING_HOLD_MS {
                self.charging_done = true;
                out.push(Alert::of(Kind::WeakCharging, v));
            }
        }
    }

    /// Stuck open: after 15 minutes of real driving the engine still isn't near normal, and it isn't freezing hard.
    fn thermostat(&mut self, s: &Reading, out: &mut Vec<Alert>) {
        if let Some(prev) = self.last_at.replace(s.at) {
            let dt = (s.at - prev) as f64 / 1000.0;
            if (0.0..=15.0).contains(&dt) && s.running() && s.speed.unwrap_or(0) > 30 {
                self.warm_driving_s += dt;
            }
        }
        if self.thermostat_done || self.warm_driving_s < 900.0 {
            return;
        }
        let Some(c) = s.coolant.filter(|c| (-40..=MAX_PLAUSIBLE_C).contains(c)) else {
            return;
        };
        if c >= THERMOSTAT_C || s.ambient.unwrap_or(10) <= -10 {
            self.thermostat_done = true;
        } else if self.thermostat_low.held(true, s.at, 10_000) {
            self.thermostat_done = true;
            out.push(Alert::of(Kind::Thermostat, c.into()));
        }
    }

    /// The engine has idled long enough after a cold start, by the car's own clock when it has one.
    fn ready_to_drive(&mut self, s: &Reading) -> Option<Alert> {
        if self.ready_done || !s.running() {
            return None;
        }
        let first = self.engine_seen_at.is_none();
        let seen_at = *self.engine_seen_at.get_or_insert(s.at);
        // A short stop, already well past the wait, or already driving: nothing to say.
        let warm =
            first && (s.coolant.unwrap_or(0) >= WARM_RESTART_C || s.runtime.unwrap_or(0) > 180);
        if warm || s.speed.unwrap_or(0) > 5 {
            self.ready_done = true;
            return None;
        }
        let coldest = s.coolant.into_iter().chain(s.ambient).min();
        let need = match coldest {
            Some(..-5) => self.ready_s.max(60),
            Some(-5..3) => self.ready_s.max(45),
            _ => self.ready_s,
        };
        if s.runtime.unwrap_or(((s.at - seen_at) / 1000) as i32) < need {
            return None;
        }
        self.ready_done = true;
        Some(Alert {
            timely: true,
            ..Alert::of(Kind::ReadyToDrive, need.into())
        })
    }

    fn outside(&self, s: &Reading) -> Option<f64> {
        if let Some(t) = s.ambient {
            return Some(t.into());
        }
        let intake = *s.extra.get(&INTAKE_AIR)?;
        (self.first_coolant? < 40 && s.runtime? < 90).then_some(intake)
    }
}

/// How often each code showed up in real reads, across drives (30 days): a real one keeps coming back, garbage doesn't.
#[derive(Default, Clone, Debug, PartialEq)]
pub struct Tracker {
    reads: i32,
    codes: BTreeMap<String, Seen>,
    last_read_at: Option<i64>,
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct Seen {
    first: i32,
    hits: i32,
    last_at: i64,
}

impl Tracker {
    /// From what `save` gave; anything else starts afresh.
    pub fn from(saved: &str) -> Self {
        let read = || {
            let (reads, codes) = saved.split_once('|').filter(|(_, c)| !c.contains('|'))?;
            let mut t = Tracker {
                reads: reads.parse().ok()?,
                ..Default::default()
            };
            for f in codes.split(';').map(|e| e.split(':').collect::<Vec<_>>()) {
                if let [code, first, hits, last_at] = f[..]
                    && (4..=6).contains(&code.len())
                {
                    let seen = Seen {
                        first: first.parse().ok()?,
                        hits: hits.parse().ok()?,
                        last_at: last_at.parse().ok()?,
                    };
                    t.codes.insert(code.into(), seen);
                }
            }
            Some(t)
        };
        read().unwrap_or_default()
    }

    pub fn save(&self) -> String {
        let codes: Vec<String> = self
            .codes
            .iter()
            .map(|(c, s)| format!("{c}:{}:{}:{}", s.first, s.hits, s.last_at))
            .collect();
        format!("{}|{}", self.reads, codes.join(";"))
    }

    fn update(&mut self, read_at: Option<i64>, codes: &[String]) {
        const KEEP_MS: i64 = 30 * 86_400_000;
        const MOST: usize = 300;
        let Some(at) = read_at.filter(|_| read_at != self.last_read_at) else {
            return;
        };
        self.last_read_at = read_at;
        self.reads += 1;
        for c in codes.iter().collect::<BTreeSet<_>>() {
            let seen = self.codes.entry(c.clone()).or_insert(Seen {
                first: self.reads,
                hits: 0,
                last_at: at,
            });
            seen.hits += 1;
            seen.last_at = at;
        }
        self.codes.retain(|_, s| at - s.last_at <= KEEP_MS);
        if self.codes.len() > MOST {
            // A flood of garbage: keep the ones that came back most often (then the most recent).
            let mut by: Vec<_> = std::mem::take(&mut self.codes).into_iter().collect();
            by.sort_by_key(|(_, s)| std::cmp::Reverse((s.hits, s.last_at)));
            self.codes = by.into_iter().take(MOST).collect();
        }
    }

    /// Real: in at least 3 reads, and in at least half of them since it first showed up.
    fn confirmed(&self, code: &str) -> bool {
        self.codes
            .get(code)
            .is_some_and(|s| s.hits >= 3 && s.hits * 2 > self.reads - s.first)
    }
}
