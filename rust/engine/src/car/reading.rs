//! One reading of the car; none = not known (yet), or this car doesn't have it. Kotlin's `CarSnapshot`.

use std::collections::BTreeMap;

#[derive(Clone, Default, PartialEq, Debug)]
pub struct Reading {
    pub at: i64,
    pub coolant: Option<i32>,
    pub rpm: Option<i32>,
    pub speed: Option<i32>,
    pub fuel: Option<i32>,
    pub volts: Option<f64>,
    pub ambient: Option<i32>,
    pub check_engine: Option<bool>,
    pub runtime: Option<i32>,
    pub litres_per_hour: Option<f64>,
    /// Emissions self-tests: complete, available.
    pub readiness: Option<(i32, i32)>,
    /// How many stored codes the car itself says it has.
    pub code_count: Option<i32>,
    /// When the pending codes and the stored ones were last really read (they are kept in between).
    pub codes_read_at: Option<i64>,
    pub stored_read_at: Option<i64>,
    pub codes: Vec<String>,
    pub pending: Vec<String>,
    pub permanent: Vec<String>,
    /// Every value the car reported, by its number.
    pub extra: BTreeMap<u8, f64>,
}

impl Reading {
    pub fn running(&self) -> bool {
        self.rpm.unwrap_or(0) > 400
    }
}
