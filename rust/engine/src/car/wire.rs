//! Questions from Kotlin and the answers to them, as bytes (`RustCar.kt` has the other end), little-endian.

use std::collections::BTreeSet;

use super::alerts::{Alerts, Tracker};
use super::gears::{Advisor, Learned, Now, Why};
use super::reading::Reading;
use super::session::{self, Gone, Link, Plan, Session};
use super::trip::Trip;
use crate::events::Slow;
use crate::wire::Out;

pub(crate) struct In<'a>(pub(crate) &'a [u8]);

impl In<'_> {
    /// (Kotlin wrote it: too short is a mistake in this app, which the panic takes there.)
    pub(crate) fn bytes<const N: usize>(&mut self) -> [u8; N] {
        let (now, rest) = self.0.split_first_chunk().expect("a question cut short");
        self.0 = rest;
        *now
    }
    pub(crate) fn yes(&mut self) -> bool {
        self.bytes::<1>()[0] != 0
    }
    pub(crate) fn int(&mut self) -> i32 {
        i32::from_le_bytes(self.bytes())
    }
    pub(crate) fn long(&mut self) -> i64 {
        i64::from_le_bytes(self.bytes())
    }
    pub(crate) fn double(&mut self) -> f64 {
        f64::from_le_bytes(self.bytes())
    }
    pub(crate) fn known(&mut self) -> Option<f64> {
        Some(self.double()).filter(|v| !v.is_nan())
    }
    pub(crate) fn text(&mut self) -> String {
        let bytes = self.all(|q| q.bytes::<1>()[0]);
        String::from_utf8_lossy(&bytes).into_owned()
    }
    pub(crate) fn all<T>(&mut self, mut each: impl FnMut(&mut Self) -> T) -> Vec<T> {
        (0..self.int()).map(|_| each(self)).collect()
    }
    pub(crate) fn list(&mut self) -> Vec<String> {
        self.all(Self::text)
    }
    pub(crate) fn reading(&mut self) -> Reading {
        let mut n = [None; 14];
        let at = self.long();
        n.fill_with(|| self.known());
        let [
            coolant,
            rpm,
            speed,
            fuel,
            volts,
            ambient,
            light,
            runtime,
            litres_per_hour,
            done,
            tests,
            count,
            codes_at,
            stored_at,
        ] = n;
        let whole = |v: Option<f64>| v.map(|v| v as i32);
        Reading {
            at,
            coolant: whole(coolant),
            rpm: whole(rpm),
            speed: whole(speed),
            fuel: whole(fuel),
            volts,
            ambient: whole(ambient),
            check_engine: light.map(|v| v != 0.0),
            runtime: whole(runtime),
            litres_per_hour,
            readiness: whole(done).zip(whole(tests)),
            code_count: whole(count),
            codes_read_at: codes_at.map(|v| v as i64),
            stored_read_at: stored_at.map(|v| v as i64),
            codes: self.list(),
            pending: self.list(),
            permanent: self.list(),
            extra: self
                .all(|q| (q.int() as u8, q.double()))
                .into_iter()
                .collect(),
        }
    }
}

impl Out {
    fn known(&mut self, v: Option<f64>) {
        self.double(v.unwrap_or(f64::NAN));
    }
    fn whole(&mut self, v: Option<i32>) {
        self.known(v.map(f64::from));
    }
    fn list(&mut self, list: &[String]) {
        self.all(list, |o, t| o.text(t));
    }
    fn blocks<'a>(&mut self, blocks: impl ExactSizeIterator<Item = (&'a u8, &'a Vec<u8>)>) {
        self.int(blocks.len() as i32);
        for (id, bytes) in blocks {
            self.int((*id).into());
            self.int(bytes.len() as i32);
            self.0.extend(bytes);
        }
    }
    fn reading(&mut self, r: &Reading) {
        self.0.extend(r.at.to_le_bytes());
        for v in [r.coolant, r.rpm, r.speed, r.fuel] {
            self.whole(v);
        }
        self.known(r.volts);
        self.whole(r.ambient);
        self.whole(r.check_engine.map(i32::from));
        self.whole(r.runtime);
        self.known(r.litres_per_hour);
        self.whole(r.readiness.map(|t| t.0));
        self.whole(r.readiness.map(|t| t.1));
        self.whole(r.code_count);
        // (Milliseconds since 1970 are whole in a double.)
        self.known(r.codes_read_at.map(|v| v as f64));
        self.known(r.stored_read_at.map(|v| v as f64));
        self.list(&r.codes);
        self.list(&r.pending);
        self.list(&r.permanent);
        self.int(r.extra.len() as i32);
        for (pid, v) in &r.extra {
            self.int((*pid).into());
            self.double(*v);
        }
    }
    fn session(&mut self, s: &Session) {
        self.all(&s.supported.iter().collect::<Vec<_>>(), |o, p| {
            o.int((**p).into())
        });
        self.text(&s.protocol);
        self.text(&s.adapter);
        self.text(s.vin.as_deref().unwrap_or(""));
        self.int(s.fuel.map_or(-1, i32::from));
        self.known(s.catalyst.map(|c| c.0));
        self.yes(s.catalyst.is_some_and(|c| c.1));
        self.text(s.freeze.as_ref().map_or("", |f| &f.code));
        self.all(
            s.freeze.as_ref().map_or(&[], |f| &f.values[..]),
            |o, (pid, v)| {
                o.int((*pid).into());
                o.double(*v);
            },
        );
        self.yes(s.batching);
        self.int(s.questions);
        self.int(s.unanswered);
        self.int(s.unanswered_since);
    }
}

/// Blocks for Kotlin's `got`.
pub fn blocks(blocks: &[(u8, Vec<u8>)]) -> Vec<u8> {
    let mut out = Out::default();
    out.blocks(blocks.iter().map(|b| (&b.0, &b.1)));
    out.0
}

/// `what` to do (`RustCar.Ask`'s order), and what it takes. The answer, then how the conversation stands.
pub fn ask(
    s: &mut Session,
    link: &mut impl Link,
    what: i32,
    question: &[u8],
) -> Result<Vec<u8>, Gone> {
    let mut q = In(question);
    let mut out = Out::default();
    match what {
        0 => out.yes(s.start(link)?),
        1 => s.extras(link),
        2 => {
            let (full, codes, at) = (q.yes(), q.yes(), q.long());
            let previous = q.yes().then(|| q.reading());
            out.reading(&s.read(link, previous.as_ref(), full, codes, at)?);
        }
        3 => out.blocks(s.quick(link)?.iter()),
        4 => out.yes(s.freeze_if_due(link)?),
        5 => s.recheck_catalyst(link),
        6 => out.yes(s.reset(link)),
        7 => out.known(session::volts(link)),
        _ => {
            let block = |q: &mut In| q.int() as u8;
            let plan = Plan {
                body: q.all(block),
                steering: q.all(block).pop(),
                cluster: q.all(block),
            };
            session::burst(link, &plan)?;
        }
    }
    out.session(s);
    Ok(out.0)
}

/// What a drive keeps from its readings.
pub struct Drive {
    trip: Trip,
    alerts: Alerts,
    gears: Learned,
}

impl Drive {
    /// The seconds of idling after a cold start, the codes told lately, how often each showed up (stored, pending) and
    /// the gears learned so far.
    pub fn new(question: &[u8]) -> Self {
        let mut q = In(question);
        let (ready_s, told) = (q.int(), q.list().into_iter().collect::<BTreeSet<_>>());
        let (stored, pending) = (Tracker::from(&q.text()), Tracker::from(&q.text()));
        Drive {
            trip: Trip::default(),
            alerts: Alerts::new(ready_s, told, stored, pending),
            gears: Learned::from(&q.text()),
        }
    }

    /// One more reading: what is worth saying, and how the drive stands.
    pub fn add(&mut self, reading: &[u8]) -> Vec<u8> {
        let r = In(reading).reading();
        self.trip.add(&r);
        self.gears.add(&r);
        let mut out = Out::default();
        out.all(&self.alerts.check(&r), |o, a| {
            o.int(a.kind as i32);
            o.yes(a.urgent);
            o.known(a.value);
            o.list(&a.codes);
            o.yes(a.timely);
        });
        out.yes(self.alerts.counting_down());
        let t = &self.trip;
        for v in [
            t.km,
            t.litres,
            t.idle_s,
            t.driving_s,
            t.high_rev_s,
            t.long_idle_s,
            t.max_speed.into(),
        ] {
            out.double(v);
        }
        out.whole(t.max_coolant);
        for v in [
            t.starts.all,
            t.starts.quick,
            t.starts.hard,
            t.stops.all,
            t.stops.quick,
            t.stops.hard,
        ] {
            out.int(v);
        }
        out.whole(t.ended().score());
        out.all(&t.speeds, |o, v| o.int(*v));
        let h = t.health.sample();
        for v in [
            h.ltft,
            h.charge,
            h.idle_rpm,
            h.idle_spread,
            h.warmup_min,
            h.cruise_coolant,
        ] {
            out.known(v);
        }
        out.whole(h.ambient);
        out.whole(h.start_c);
        out.list(&self.alerts.told.iter().cloned().collect::<Vec<_>>());
        out.text(&self.alerts.stored.save());
        out.text(&self.alerts.pending.save());
        out.text(&self.gears.save());
        out.all(&self.gears.gears(), |o, g| o.double(*g));
        out.0
    }
}

/// The gear advice for a reading: the gears learned, the reading and what is coming; then what to show.
pub fn advise(advisor: &mut Advisor, question: &[u8]) -> Vec<u8> {
    let mut q = In(question);
    advisor.learned(&q.all(In::double));
    let style = q.int() as usize;
    let (at, kmh, rpm, load, warm, brake) =
        (q.long(), q.int(), q.int(), q.known(), q.yes(), q.yes());
    let place = |q: &mut In| Slow {
        ahead: q.double() as f32,
        kmh: q.int(),
        kind: q.int(),
    };
    let (slow, faster) = (q.all(place), q.all(place).pop());
    let a = advisor.advise(
        &Now {
            at,
            kmh,
            rpm,
            load,
            warm,
            brake,
            slow: &slow,
            faster,
        },
        style,
    );
    let mut out = Out::default();
    out.int(a.kind as i32);
    out.int(a.gear.unwrap_or(0));
    out.int(a.to.unwrap_or(0));
    let (why, what, kmh, ahead, stay) = match a.why {
        Why::Nothing => (0, 0, 0, 0.0, false),
        Why::Coming {
            what,
            kmh,
            ahead,
            stay,
        } => (1, what, kmh, ahead, stay),
        Why::SlowingSoon => (2, 0, 0, 0.0, false),
        Why::Faster(kmh) => (3, 0, kmh, 0.0, false),
    };
    out.int(why);
    out.int(what);
    out.int(kmh);
    out.double(ahead.into());
    out.yes(stay);
    out.0
}

/// The doors, lamps and pedals from the body computer's blocks: 1 yes, 0 no, -1 not known; nothing when none answered.
pub fn body(question: &[u8]) -> Vec<u8> {
    let blocks = In(question).all(|q| (q.int() as u8, q.all(|q| q.bytes::<1>()[0])));
    let bits = super::body::decode(&blocks);
    bits.iter()
        .flatten()
        .map(|b| b.map_or(255, u8::from))
        .collect()
}
