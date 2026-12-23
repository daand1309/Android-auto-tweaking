//! One conversation with the adapter: set it up, learn what this car has, then read. Kotlin's `ObdSession`, without the
//! tools for a parked car (the explorer, teaching, the diagnostics), which stay there.

use std::collections::{BTreeMap, BTreeSet};

use super::elm;
use super::gate::ReadOnlyCommand;
use super::reading::Reading;
use super::values::{self, ALL};

/// The way to the adapter, and what else a conversation needs from outside.
pub trait Link {
    /// Asks; the raw answer.
    fn send(&mut self, cmd: &ReadOnlyCommand, timeout_ms: i64) -> Result<String, Gone>;
    /// A clock for how long something takes.
    fn now(&mut self) -> i64;
    /// The car itself (not just the adapter) answered.
    fn heard(&mut self);
    fn log(&mut self, line: &str);
    /// Blocks of another computer, as they come in during a `burst`.
    fn got(&mut self, from: Got, blocks: &[(u8, Vec<u8>)]);
    /// Whether there is time for another round of `ms`.
    fn more(&mut self, ms: i64) -> bool;
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Got {
    Body,
    Steering,
    Cluster,
}

/// No answer came. `stop`: because the drive is ending.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Gone {
    pub stop: bool,
}

/// What the car saved when a fault code was stored.
#[derive(Debug, Clone, PartialEq)]
pub struct FreezeFrame {
    pub code: String,
    pub values: Vec<(u8, f64)>,
}

pub type Answers = BTreeMap<u8, Vec<u8>>;

#[derive(Default)]
pub struct Session {
    engine_litres: f64,
    pub supported: BTreeSet<u8>,
    pub protocol: String,
    pub adapter: String,
    pub vin: Option<String>,
    /// 01-51, the fuel the car says it runs on, as the car says it.
    pub fuel: Option<u8>,
    pub catalyst: Option<(f64, bool)>,
    pub freeze: Option<FreezeFrame>,
    freeze_tried: bool,
    freeze_due: bool,
    /// Up to 6 values per question (CAN cars like the ASX); off if the car can't.
    pub batching: bool,
    batch_failures: i32,
    pub questions: i32,
    pub unanswered: i32,
    /// Of those, since the car last answered anything: the tail after the ignition went off.
    pub unanswered_since: i32,
    garbled_told: BTreeSet<u8>,
}

/// Asks and gives the lines of the answer. (Every command here is a question; one that isn't never leaves.)
fn ask(link: &mut impl Link, cmd: &str, timeout_ms: i64) -> Result<Vec<String>, Gone> {
    let cmd = ReadOnlyCommand::new(cmd).ok_or(Gone { stop: false })?;
    link.send(&cmd, timeout_ms).map(|a| elm::lines(&a))
}

fn set_up(
    link: &mut impl Link,
    mut each: impl FnMut(Result<Vec<String>, Gone>) -> Result<(), Gone>,
) -> Result<(), Gone> {
    elm::INIT
        .iter()
        .try_for_each(|cmd| each(ask(link, cmd, if *cmd == "ATZ" { 3000 } else { 1500 })))
}

fn start_of(text: &str, n: usize) -> String {
    text.chars().take(n).collect()
}

impl Session {
    pub fn new(engine_litres: f64) -> Self {
        Session {
            engine_litres,
            ..Default::default()
        }
    }

    /// Whether the car answers. The essentials only: see `extras`.
    pub fn start(&mut self, link: &mut impl Link) -> Result<bool, Gone> {
        set_up(link, |a| a.map(drop))?;
        // The first real question: the adapter now searches for the car's protocol (can take seconds).
        let first = ask(link, "0100", 10_000)?;
        if elm::is_error(&first) {
            return Ok(false);
        }
        let listed = |lines: &[String], base| {
            elm::pid_data(lines, base).map_or(vec![], |d| elm::supported(&d, base))
        };
        self.supported = listed(&first, 0x00).into_iter().collect();
        for base in [0x20, 0x40, 0x60, 0x80, 0xA0] {
            if !self.supported.contains(&base) {
                break;
            }
            let answer = ask(link, &format!("01{base:02X}"), 2000)?;
            self.supported.extend(listed(&answer, base));
        }
        let protocol = ask(link, "ATDP", 1500)?;
        self.protocol = protocol.first().map_or(String::new(), |p| {
            start_of(p.strip_prefix("AUTO, ").unwrap_or(p), 40)
        });
        self.adapter = ask(link, "ATI", 1500)
            .ok()
            .and_then(|l| Some(start_of(l.first()?, 40)))
            .unwrap_or_default();
        self.vin = ask(link, "0902", 3000).ok().and_then(|l| elm::vin(&l));
        // Combined questions work on CAN (ISO 15765), which the ASX uses.
        self.batching = !self.supported.is_empty()
            && (self.protocol.contains("15765") || self.protocol.contains("CAN"));
        link.log(&format!(
            "OBD: connected - adapter '{}', protocol '{}', car supports {} values{}",
            self.adapter,
            self.protocol,
            self.supported.len(),
            if self.batching {
                ", combined questions on"
            } else {
                ""
            }
        ));
        Ok(true)
    }

    /// The questions of a connection nobody waits for: values the app doesn't know (for the log), the fuel and the
    /// catalyst's self-test.
    pub fn extras(&mut self, link: &mut impl Link) {
        let unknown: Vec<u8> = self
            .supported
            .iter()
            .copied()
            .filter(|p| !values::known(*p))
            .collect();
        if !unknown.is_empty() {
            let raw: Vec<String> = unknown
                .iter()
                .take(20)
                .map(|pid| {
                    let answer = ask(link, &format!("01{pid:02X}"), 1500).unwrap_or_default();
                    format!(
                        "{pid:02X}={}",
                        answer.first().map_or("?".into(), |l| start_of(l, 24))
                    )
                })
                .collect();
            link.log(&format!(
                "OBD: car also shares {} values not shown yet (raw): {}",
                unknown.len(),
                raw.join(", ")
            ));
        }
        if self.supported.contains(&0x51) {
            self.fuel = ask(link, "0151", 1500)
                .ok()
                .and_then(|l| elm::pid_data(&l, 0x51)?.first().copied());
        }
        let answer = ask(link, "0621", 3000).unwrap_or_default();
        self.catalyst = elm::catalyst(&answer);
        if self.catalyst.is_none() {
            let raw = start_of(&answer.join(" "), 80);
            link.log(&format!(
                "OBD: catalytic converter self-test - not completed yet, or not shared (raw: {raw})"
            ));
        }
    }

    /// Asks for the catalyst's self-test again: the ASX resets it at every start and runs it on a steady, warm cruise.
    pub fn recheck_catalyst(&mut self, link: &mut impl Link) {
        if self.catalyst.is_none() {
            self.catalyst = ask(link, "0621", 3000).ok().and_then(|l| elm::catalyst(&l));
        }
    }

    /// Speed and revs only: the big numbers between full readings.
    pub fn quick(&mut self, link: &mut impl Link) -> Result<Answers, Gone> {
        self.fetch(link, &[values::RPM, values::SPEED])
    }

    /// Once per connection, after a stored code was found and told: what the car saved then. None: nothing (new) read.
    pub fn freeze_if_due(&mut self, link: &mut impl Link) -> Result<bool, Gone> {
        if !std::mem::take(&mut self.freeze_due) {
            return Ok(false);
        }
        if let Some(f) = read_freeze(link)? {
            self.freeze = Some(f);
        }
        Ok(self.freeze.is_some())
    }

    fn raw(&mut self, link: &mut impl Link, pid: u8) -> Result<Option<Vec<u8>>, Gone> {
        if !self.supported.is_empty() && !self.supported.contains(&pid) {
            return Ok(None);
        }
        self.questions += 1;
        let lines = ask(link, &format!("01{pid:02X}"), 1500)?;
        let data = if elm::is_error(&lines) {
            None
        } else {
            elm::pid_data(&lines, pid)
        };
        if data.is_some() {
            self.answered(link);
        } else {
            self.unanswered += 1;
            self.unanswered_since += 1;
        }
        Ok(data)
    }

    fn answered(&mut self, link: &mut impl Link) {
        link.heard();
        self.unanswered_since = 0;
    }

    /// Several values at once: 6 per question when the car allows it, else one by one.
    fn fetch(&mut self, link: &mut impl Link, pids: &[u8]) -> Result<Answers, Gone> {
        let mut out = Answers::new();
        let asked: Vec<u8> = pids
            .iter()
            .copied()
            .filter(|p| self.supported.is_empty() || self.supported.contains(p))
            .collect();
        if !self.batching {
            for p in asked {
                if let Some(d) = self.raw(link, p)? {
                    out.insert(p, d);
                }
            }
            return Ok(out);
        }
        for chunk in asked.chunks(6) {
            self.questions += 1;
            let cmd: String = std::iter::once("01".into())
                .chain(chunk.iter().map(|p| format!("{p:02X}")))
                .collect();
            let lines = ask(link, &cmd, 2000)?;
            let mut got = if elm::is_error(&lines) {
                vec![]
            } else {
                elm::multi_pid(&lines, values::length)
            };
            got.retain(|(p, _)| chunk.contains(p));
            let none = got.is_empty();
            out.extend(got);
            if !none {
                self.answered(link);
            }
            // Anything the combined answer left out: on its own.
            let mut singles = 0;
            for &p in chunk {
                if !out.contains_key(&p)
                    && let Some(d) = self.raw(link, p)?
                {
                    out.insert(p, d);
                    singles += 1;
                }
            }
            // Combined questions only "don't work" if the car answers the same things one by one; when nothing answers at
            // all it simply went quiet.
            if none && chunk.len() > 1 && singles > 0 {
                self.batch_failures += 1;
                if self.batch_failures >= 2 && self.batching {
                    self.batching = false;
                    link.log("OBD: this car/adapter doesn't answer combined questions - asking one at a time");
                }
            }
        }
        Ok(out)
    }

    /// The adapter stopped answering in the middle of a drive: resets it and sets it up again. Whether the car answers again.
    pub fn reset(&mut self, link: &mut impl Link) -> bool {
        let _ = set_up(link, |_| Ok(()));
        let back = ask(link, "0100", 10_000).is_ok_and(|l| !elm::is_error(&l));
        if back {
            self.answered(link);
        }
        back
    }

    /// None: the question failed (keep what we knew); empty: really no codes.
    fn codes(
        &self,
        link: &mut impl Link,
        mode: &str,
        answer: u8,
    ) -> Result<Option<Vec<String>>, Gone> {
        let lines = ask(link, mode, 4000)?;
        Ok((!elm::is_error(&lines)).then(|| elm::codes(&lines, answer)))
    }

    /// A reading at `at` (ms). The fast values every time; `full`: everything else the car has; `read_codes`: its codes too.
    pub fn read(
        &mut self,
        link: &mut impl Link,
        previous: Option<&Reading>,
        full: bool,
        read_codes: bool,
        at: i64,
    ) -> Result<Reading, Gone> {
        let mut r = previous.cloned().unwrap_or_default();
        r.at = at;
        let wanted: Vec<_> = const { &ALL }.iter().filter(|v| v.fast || full).collect();
        // Seconds since the start: interesting in the first minutes (the "ready to drive" countdown).
        let want_runtime = !full && r.runtime.unwrap_or(0) < 300;
        let mut asked: Vec<u8> = wanted.iter().map(|v| v.pid).collect();
        if want_runtime {
            asked.push(values::RUNTIME);
        }
        let answers = self.fetch(link, &asked)?;
        // A value that doesn't answer (or answers garbage) this time is dropped, not kept from before: a stale air flow
        // would keep "using fuel" after the engine stopped.
        for v in wanted {
            let data = answers.get(&v.pid);
            match data.and_then(|d| v.read(d)) {
                Some(x) => drop(r.extra.insert(v.pid, x)),
                None => drop(r.extra.remove(&v.pid)),
            }
            if let Some(d) = data
                && !r.extra.contains_key(&v.pid)
                && self.garbled_told.insert(v.pid)
            {
                link.log(&format!(
                    "OBD: ignored an implausible value (PID {:02X}): raw {d:02X?} -> {:?}",
                    v.pid,
                    (v.decode)(d)
                ));
            }
        }
        if want_runtime {
            match answers
                .get(&values::RUNTIME)
                .and_then(|d| (values::value(values::RUNTIME)?.decode)(d))
            {
                Some(s) => drop(r.extra.insert(values::RUNTIME, s)),
                None => drop(r.extra.remove(&values::RUNTIME)),
            }
        }
        let get = |pid| r.extra.get(&pid).copied();
        let whole = |pid| get(pid).map(|v| v as i32);
        if let Some(v) = get(values::VOLTAGE) {
            r.volts = Some(v);
        }
        r.coolant = whole(values::COOLANT);
        r.rpm = whole(values::RPM);
        r.speed = whole(values::SPEED);
        r.ambient = whole(values::AMBIENT);
        r.runtime = whole(values::RUNTIME);
        r.fuel = get(values::FUEL_LEVEL).map(|v| super::round(v) as i32);
        r.litres_per_hour = match get(values::RPM) {
            Some(rpm) if rpm > 400.0 => values::litres_per_hour(&r.extra, self.engine_litres),
            rpm => rpm.map(|_| 0.0),
        };
        if full {
            self.read_slow(link, &mut r, read_codes)?;
        }
        Ok(r)
    }

    /// The voltage when the car doesn't give it, the engine light and the fault codes.
    fn read_slow(
        &mut self,
        link: &mut impl Link,
        r: &mut Reading,
        read_codes: bool,
    ) -> Result<(), Gone> {
        if !r.extra.contains_key(&values::VOLTAGE) || !self.supported.contains(&values::VOLTAGE) {
            r.volts = elm::atrv_volts(&ask(link, "ATRV", 1500)?).or(r.volts);
        }
        if let Some(d) = self.raw(link, 0x01)?
            && let Some((light, count)) = elm::status(&d)
        {
            r.check_engine = Some(light);
            let another = r.code_count.replace(count) != Some(count);
            r.readiness = elm::readiness(&d);
            if read_codes || (count > 0 && (r.codes.is_empty() || another)) {
                if let Some(codes) = self.codes(link, "03", 0x43)? {
                    r.codes = codes;
                    r.stored_read_at = Some(r.at);
                }
                // A stored code: once per connection, ask what the car saved at that moment.
                if !r.codes.is_empty() && !self.freeze_tried {
                    self.freeze_tried = true;
                    self.freeze_due = true;
                }
            }
            if !light && count == 0 {
                r.codes.clear();
            }
        }
        if read_codes {
            if let Some(codes) = self.codes(link, "07", 0x47)? {
                r.pending = codes;
                r.codes_read_at = Some(r.at);
            }
            if let Some(codes) = self.codes(link, "0A", 0x4A)? {
                r.permanent = codes;
            }
        }
        Ok(())
    }
}

/// The whole frame has one budget: it stands in the way of the live values, so a silent adapter is cut short.
fn read_freeze(link: &mut impl Link) -> Result<Option<FreezeFrame>, Gone> {
    const TOTAL_MS: i64 = 6000;
    /// How much longer than its timeout a link may take.
    const GRACE_MS: i64 = 2000;
    const VALUES: [u8; 10] = [0x0D, 0x0C, 0x05, 0x04, 0x11, 0x0B, 0x0F, 0x06, 0x07, 0x03];
    let started = link.now();
    // (A failed question is fine, there is just no freeze frame; a stop is not.)
    let within = |link: &mut _, cmd: &str, most: i64| {
        let left = TOTAL_MS - (Link::now(link) - started).max(0) - GRACE_MS;
        match (left > 0).then(|| ask(link, cmd, most.min(left))) {
            Some(Err(gone)) if gone.stop => Err(gone),
            answer => Ok(answer.and_then(Result::ok)),
        }
    };
    let Some(code) = within(link, "020200", 1200)?.and_then(|l| elm::freeze_code(&l)) else {
        return Ok(None);
    };
    let mut read = vec![];
    for pid in VALUES {
        let data =
            within(link, &format!("02{pid:02X}00"), 800)?.and_then(|l| elm::freeze_data(&l, pid));
        if let Some(v) = data.and_then(|d| values::value(pid)?.read(&d)) {
            read.push((pid, v));
        }
    }
    if read.len() < VALUES.len() {
        let took = link.now() - started;
        link.log(&format!(
            "OBD: freeze frame {code} - {} of {} values in {took} ms (the rest did not fit the {TOTAL_MS} ms budget)",
            read.len(),
            VALUES.len()
        ));
    }
    Ok(Some(FreezeFrame { code, values: read }))
}

/// What to read of the car's other computers between two rounds; empty: not that one.
pub struct Plan {
    /// Doors, lamps and pedals.
    pub body: Vec<u8>,
    pub steering: Option<u8>,
    /// The handbrake, on the cluster: only along with the body.
    pub cluster: Vec<u8>,
}

/// One of the car's other computers: who to ask, who answers.
type Computer = (u16, u16);
const BODY: Computer = (0x620, 0x504);
const STEERING: Computer = (0x622, 0x484);
const CLUSTER: Computer = (0x6A0, 0x514);

/// The `plan` over and over, as long as there is time for more; each answer goes out at once. Whatever happens, the
/// adapter then listens to the engine computer again.
pub fn burst(link: &mut impl Link, plan: &Plan) -> Result<(), Gone> {
    let done = rounds(link, plan);
    for cmd in ["ATAR", "ATSH7DF", "ATH0"] {
        let _ = ask(link, cmd, 1000);
    }
    done
}

fn rounds(link: &mut impl Link, plan: &Plan) -> Result<(), Gone> {
    // Setting the adapter to another computer costs two questions: steering is read a few times in a row.
    let (steering_reads, round_ms) = if plan.body.is_empty() {
        (1, 120)
    } else {
        (3, 450)
    };
    let mut aimed = None;
    let mut read = |link: &mut _,
                    from: Computer,
                    blocks: &[u8],
                    timeout_ms|
     -> Result<Vec<(u8, Vec<u8>)>, Gone> {
        if aimed != Some(from) {
            ask(link, &format!("ATSH{:03X}", from.0), 1000)?;
            ask(link, &format!("ATCRA{:03X}", from.1), 1000)?;
            aimed = Some(from);
        }
        let mut one = |b: &u8| {
            Some((
                *b,
                elm::block(
                    &ask(link, &format!("21{b:02X}"), timeout_ms).ok()?,
                    from.1,
                    *b,
                )?,
            ))
        };
        Ok(blocks.iter().filter_map(&mut one).collect())
    };
    ask(link, "ATH1", 1000)?;
    loop {
        let mut answered = false;
        if !plan.body.is_empty() {
            let got = read(link, BODY, &plan.body, 400)?;
            answered |= !got.is_empty();
            link.got(Got::Body, &got);
        }
        for _ in 0..if plan.steering.is_some() {
            steering_reads
        } else {
            0
        } {
            let got = read(link, STEERING, plan.steering.as_slice(), 300)?;
            if !got.is_empty() {
                answered = true;
                link.got(Got::Steering, &got);
            }
        }
        if !plan.cluster.is_empty() && !plan.body.is_empty() {
            let got = read(link, CLUSTER, &plan.cluster, 300)?;
            if !got.is_empty() {
                answered = true;
                link.got(Got::Cluster, &got);
            }
        }
        // (A computer that doesn't answer isn't asked on and on.)
        if !answered || !link.more(round_ms) {
            return Ok(());
        }
    }
}

/// The battery voltage as the adapter itself measures it.
pub fn volts(link: &mut impl Link) -> Option<f64> {
    elm::atrv_volts(&ask(link, "ATRV", 600).ok()?)
}
