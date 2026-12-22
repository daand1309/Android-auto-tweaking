//! Which lane of a multi-lane road the car is in: its own move between two fixes (gyroscope and speed), measured across
//! the road (`LaneTracker.kt`). The gyroscope's small steady error is learned while the car runs straight, and taken off.

use crate::geo::{P, signed};

/// A gap longer than this between fixes: the move isn't trusted for a lane.
const MAX_GAP_MS: i64 = 3_000;
/// Slower than this across the road (m/s): running straight in the lane. A lane change is about 1.
const STEADY: f32 = 0.3;
const BIAS_S: f32 = 20.0;
const FAST_BIAS_S: f32 = 3.0;
/// The first this long on a multi-lane road the error is learned, the car taken to be in the rightmost lane.
const LEARN_MS: i64 = 12_000;
/// A move across that never ends is an error too.
const DRIFT_AFTER_MS: i64 = 9_000;
const SETTLE_S: f32 = 8.0;
const SIGNAL_MS: i64 = 8_000;
/// This much of a lane across is a lane over: with the indicator that way, and without.
const SIGNALLED: f32 = 0.45;
const UNSIGNALLED: f32 = 0.65;

#[derive(Default)]
pub struct Lanes {
    /// 0 = the rightmost.
    lane: i32,
    /// How far left of its lane's middle, metres.
    off: f32,
    /// Lane changes followed (a count, never where).
    pub changes: i32,
    bias: f32,
    bearing: Option<f64>,
    learning: i64,
    sideways: i64,
    /// When the indicator was last on, left and right.
    signal: [Option<i64>; 2],
}

/// The car's own move since the last fix (metres east, north) and how long that took.
pub struct Moved {
    pub by: Option<P>,
    pub ms: i64,
}

impl Lanes {
    /// Returns how far left of the rightmost lane's middle the car is, metres.
    pub fn on_fix(
        &mut self,
        road: f64,
        lanes: i32,
        width: f32,
        moved: &Moved,
        indicator: i32,
        now: i64,
    ) -> f32 {
        if indicator != 0 {
            self.signal[usize::from(indicator > 0)] = Some(now);
        }
        let before = self.bearing.replace(road);
        if lanes < 2 {
            self.reset();
            return 0.0;
        }
        // Counted from the right: the car keeps its lane while it still exists.
        if self.lane > lanes - 1 {
            self.lane = lanes - 1;
            self.off = 0.0;
        }
        let Some(by) = moved.by.filter(|_| (1..=MAX_GAP_MS).contains(&moved.ms)) else {
            return self.left(width);
        };
        let dt = moved.ms as f32 / 1000.0;
        // In a bend the car moved along the chord: the road's direction halfway.
        let turned = before.map_or(0.0, |b| signed(road - b));
        let mid = road
            - if turned.abs() < 20.0 {
                turned / 2.0
            } else {
                0.0
            };
        let (sn, cs) = mid.to_radians().sin_cos();
        let v = (-by[0] * cs + by[1] * sn) as f32 / dt;
        let mut across = v - self.bias;
        self.learning += moved.ms;
        self.sideways = if across.abs() >= STEADY {
            self.sideways + moved.ms
        } else {
            0
        };
        let learning = self.learning <= LEARN_MS;
        let fast = learning || self.sideways > DRIFT_AFTER_MS;
        if fast || across.abs() < STEADY {
            let fade = |s: f32| f64::from(-dt / s).exp() as f32;
            self.bias += (v - self.bias) * (1.0 - fade(if fast { FAST_BIAS_S } else { BIAS_S }));
            across = v - self.bias;
            self.off *= fade(if fast { FAST_BIAS_S } else { SETTLE_S });
        }
        if !learning {
            self.off += across * dt;
        }
        let over = |signal: Option<i64>| {
            let on = signal.is_some_and(|at| now - at <= SIGNAL_MS);
            width * if on { SIGNALLED } else { UNSIGNALLED }
        };
        if self.off > over(self.signal[0]) && self.lane < lanes - 1 {
            self.lane += 1;
            self.off -= width;
            self.changes += 1;
        } else if self.off < -over(self.signal[1]) && self.lane > 0 {
            self.lane -= 1;
            self.off += width;
            self.changes += 1;
        }
        // Never off the road: at most half a lane past the outer lanes' middles.
        let room = |outer: bool| if outer { width / 2.0 } else { width };
        self.off = self
            .off
            .clamp(-room(self.lane == 0), room(self.lane == lanes - 1));
        self.left(width)
    }

    fn left(&self, width: f32) -> f32 {
        self.lane as f32 * width + self.off
    }

    /// Off the map, or on a road of one lane: the rightmost lane again (what was learned is kept).
    pub fn reset(&mut self) {
        self.lane = 0;
        self.off = 0.0;
        self.learning = 0;
        self.sideways = 0;
    }
}
