//! Every standard value the app reads (SAE J1979, mode 01), and the fuel worked out from them. Kotlin's `Pids` (which
//! keeps their names and units) and `FuelMath`.

use std::collections::BTreeMap;

pub const RUNTIME: u8 = 0x1F;
pub const RPM: u8 = 0x0C;
pub const SPEED: u8 = 0x0D;
pub const COOLANT: u8 = 0x05;
pub const FUEL_LEVEL: u8 = 0x2F;
pub const VOLTAGE: u8 = 0x42;
pub const AMBIENT: u8 = 0x46;
pub const INTAKE_AIR: u8 = 0x0F;

pub struct Value {
    pub pid: u8,
    /// Data bytes in the answer (needed to split a combined one).
    pub len: usize,
    /// Read every few seconds instead of every 30 s.
    pub fast: bool,
    /// Outside this it is a garbled answer (cheap adapters send them).
    plausible: (f64, f64),
    pub decode: fn(&[u8]) -> Option<f64>,
}

impl Value {
    /// Decoded and sane, or none.
    pub fn read(&self, d: &[u8]) -> Option<f64> {
        (self.decode)(d).filter(|v| (self.plausible.0..=self.plausible.1).contains(v))
    }
}

const ANY: (f64, f64) = (-1e9, 1e9);
const PERCENT: (f64, f64) = (0.0, 100.0);

fn a(d: &[u8]) -> Option<f64> {
    d.first().map(|b| f64::from(*b))
}
fn ab(d: &[u8]) -> Option<f64> {
    d.first_chunk().map(|b| f64::from(u16::from_be_bytes(*b)))
}
fn pct(d: &[u8]) -> Option<f64> {
    a(d).map(|v| v * 100.0 / 255.0)
}
fn trim(d: &[u8]) -> Option<f64> {
    a(d).map(|v| (v - 128.0) * 100.0 / 128.0)
}
fn celsius(d: &[u8]) -> Option<f64> {
    a(d).map(|v| v - 40.0)
}
fn lambda(d: &[u8]) -> Option<f64> {
    a(d).map(|v| v / 200.0)
}

const fn slow(
    pid: u8,
    len: usize,
    plausible: (f64, f64),
    decode: fn(&[u8]) -> Option<f64>,
) -> Value {
    Value {
        pid,
        len,
        fast: false,
        plausible,
        decode,
    }
}
const fn fast(
    pid: u8,
    len: usize,
    plausible: (f64, f64),
    decode: fn(&[u8]) -> Option<f64>,
) -> Value {
    Value {
        pid,
        len,
        fast: true,
        plausible,
        decode,
    }
}

/// In Kotlin's order: it decides which values share a question.
pub const ALL: [Value; 39] = [
    fast(0x04, 1, PERCENT, pct),                             // engine load
    fast(COOLANT, 1, (-40.0, 150.0), celsius),               //
    fast(RPM, 2, (0.0, 9000.0), |d| ab(d).map(|v| v / 4.0)), //
    fast(SPEED, 1, (0.0, 250.0), a),                         //
    slow(0x0E, 1, (-64.0, 64.0), |d| a(d).map(|v| v / 2.0 - 64.0)), // ignition timing
    fast(0x11, 1, PERCENT, pct),                             // throttle
    slow(RUNTIME, 2, ANY, ab),                               //
    slow(0x43, 2, (0.0, 400.0), |d| ab(d).map(|v| v * 100.0 / 255.0)), // absolute load
    slow(0x45, 1, PERCENT, pct),                             // relative throttle
    slow(0x49, 1, PERCENT, pct),                             // accelerator pedal
    slow(0x47, 1, PERCENT, pct),                             // throttle B
    slow(0x4C, 1, PERCENT, pct),                             // throttle commanded
    slow(0x4A, 1, PERCENT, pct),                             // pedal, 2nd sensor
    slow(0x5A, 1, PERCENT, pct),                             // relative pedal
    slow(0x5C, 1, (-40.0, 170.0), celsius),                  // oil
    slow(0x03, 2, (0.0, 16.0), a),                           // fuel system mode
    slow(0x06, 1, (-100.0, 100.0), trim),                    // short-term fuel trim
    slow(0x07, 1, (-100.0, 100.0), trim),                    // long-term fuel trim
    slow(0x0A, 1, ANY, |d| a(d).map(|v| v * 3.0)),           // fuel pressure
    fast(0x0B, 1, (10.0, 255.0), a),                         // intake pressure
    fast(INTAKE_AIR, 1, (-40.0, 120.0), celsius),            //
    fast(0x10, 2, (0.0, 400.0), |d| ab(d).map(|v| v / 100.0)), // air flow
    slow(0x14, 2, (0.0, 1.3), lambda),                       // O2 sensor, front
    slow(0x15, 2, (0.0, 1.3), lambda),                       // O2 sensor, rear
    slow(0x2C, 1, ANY, pct),                                 // EGR
    slow(0x2E, 1, ANY, pct),                                 // evap purge
    slow(FUEL_LEVEL, 1, PERCENT, pct),                       //
    slow(0x3C, 2, (-40.0, 1200.0), |d| ab(d).map(|v| v / 10.0 - 40.0)), // catalyst temperature
    slow(0x44, 2, (0.0, 2.0), |d| ab(d).map(|v| v / 32768.0)), // air-fuel ratio
    fast(0x5E, 2, (0.0, 60.0), |d| ab(d).map(|v| v / 20.0)), // fuel rate
    slow(VOLTAGE, 2, (5.0, 20.0), |d| ab(d).map(|v| v / 1000.0)), //
    slow(0x33, 1, (50.0, 110.0), a),                         // air pressure
    slow(AMBIENT, 1, (-40.0, 60.0), celsius),                //
    slow(0x21, 2, ANY, ab),                                  // km with the engine light on
    slow(0x31, 2, ANY, ab),                                  // km since codes cleared
    slow(0x30, 1, ANY, a),                                   // warm-ups since codes cleared
    slow(0x4D, 2, ANY, ab),                                  // minutes with the engine light on
    slow(0x4E, 2, ANY, ab),                                  // minutes since codes cleared
    slow(0xA6, 4, ANY, |d| {
        d.first_chunk()
            .map(|b| f64::from(u32::from_be_bytes(*b)) / 10.0)
    }), // odometer
];

pub fn value(pid: u8) -> Option<&'static Value> {
    const { &ALL }.iter().find(|v| v.pid == pid)
}

/// Answer length of anything we may ask for, the status (01) included.
pub fn length(pid: u8) -> Option<usize> {
    if pid == 0x01 {
        Some(4)
    } else {
        value(pid).map(|v| v.len)
    }
}

/// Values the app reads or leaves out on purpose; others the car has get logged for later.
pub fn known(pid: u8) -> bool {
    // (13: which O2 sensors exist, 1C: which OBD standard, 41: this drive's self-tests; and the "supported" blocks.)
    value(pid).is_some()
        || matches!(pid, 0x01 | 0x13 | 0x1C | 0x41)
        || (pid.is_multiple_of(0x20) && pid <= 0xC0)
}

/// Litres per hour right now, or none if the car doesn't give enough to work it out: its own fuel rate, else the air it
/// takes in (measured, or from the intake's pressure, temperature and the revs) at the mixture for E10.
pub fn litres_per_hour(extra: &BTreeMap<u8, f64>, engine_litres: f64) -> Option<f64> {
    const AIR_PER_FUEL: f64 = 14.1; // kg per kg (E10)
    const DENSITY: f64 = 750.0; // g per litre (E10)
    const VOLUMETRIC_EFFICIENCY: f64 = 0.85;
    let get = |pid| extra.get(&pid).copied();
    let raw = get(0x5E).or_else(|| {
        let air = get(0x10).or_else(|| {
            let (map, iat, rpm) = (get(0x0B)?, get(INTAKE_AIR)?, get(RPM)?);
            Some(
                rpm / 120.0 * (map * 1000.0 * engine_litres / 1000.0) / (287.05 * (iat + 273.15))
                    * VOLUMETRIC_EFFICIENCY
                    * 1000.0,
            )
        })?;
        Some(air * 3600.0 / (AIR_PER_FUEL * DENSITY))
    });
    // Even flat out an engine can't burn more than roughly 12 L/h per litre of its size: above that something was garbled.
    raw.filter(|v| (0.0..=15.0 * engine_litres.clamp(0.8, 6.0)).contains(v))
}
