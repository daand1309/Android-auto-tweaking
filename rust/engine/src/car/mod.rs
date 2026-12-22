//! Reading the car: `gate` lets only questions through, `elm` speaks the adapter's language, `values` and `body` know what
//! the bytes mean, `session` holds the conversation and `reading` is what comes out of it. From the readings: `trip` (and
//! its score), `health` (slow wear), `alerts` (what is worth saying) and `gears` (the advice).

pub mod alerts;
pub mod body;
pub mod elm;
pub mod gate;
pub mod gears;
pub mod health;
pub mod reading;
pub mod session;
pub mod trip;
pub mod values;
pub mod wire;

/// Kotlin's `Math.round`: halves go up, also below zero (Rust's own `round` goes away from zero).
pub fn round(x: f64) -> i64 {
    let whole = x.floor();
    whole as i64 + i64::from(x - whole >= 0.5)
}
