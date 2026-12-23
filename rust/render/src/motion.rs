//! Where the map lies under the car at the moment a frame is shown. The app says where it is a few to sixty times a
//! second, whenever its main thread gets to it; in between the road moves on by the car's own speed and turning, and a
//! correction is worked off over a moment instead of jumping. So the road stays smooth when the app is late.
//!
//! Car frame, metres: ahead = -y, the car's left = +x (as everywhere in the app).

/// Turn by `a`, then move by (`x`, `y`).
#[derive(Clone, Copy, Debug, PartialEq, Default)]
pub struct Rigid {
    pub a: f32,
    pub x: f32,
    pub y: f32,
}

impl Rigid {
    /// The app's `MapRoad.Pose`: p -> R(turn) (p - o).
    pub fn from_pose(ox: f32, oy: f32, turn: f32) -> Self {
        let (s, c) = turn.sin_cos();
        Rigid {
            a: turn,
            x: -(ox * c - oy * s),
            y: -(ox * s + oy * c),
        }
    }

    pub fn apply(self, px: f32, py: f32) -> (f32, f32) {
        let (s, c) = self.a.sin_cos();
        (px * c - py * s + self.x, px * s + py * c + self.y)
    }

    /// `self` after `first`.
    pub fn after(self, first: Rigid) -> Rigid {
        let (x, y) = self.apply(first.x, first.y);
        Rigid {
            a: self.a + first.a,
            x,
            y,
        }
    }

    pub fn inverse(self) -> Rigid {
        let (s, c) = self.a.sin_cos();
        Rigid {
            a: -self.a,
            x: -(self.x * c + self.y * s),
            y: -(-self.x * s + self.y * c),
        }
    }

    fn scaled(self, k: f32) -> Rigid {
        Rigid {
            a: self.a * k,
            x: self.x * k,
            y: self.y * k,
        }
    }
}

/// Work off a correction with this time constant (s).
const SETTLE_S: f32 = 0.18;
/// Never guess further ahead than this (s): the app has stopped talking.
const GUESS_S: f32 = 1.5;
/// Further off than this is another place (a restart, a new route), not a correction: go there at once.
const SNAP_M: f32 = 6.0;
const SNAP_RAD: f32 = 0.5;
const MAX_TURN_RATE: f32 = 1.2;

#[derive(Default)]
pub struct Motion {
    pose: Rigid,
    at: f64,
    speed: f32,
    turn_rate: f32,
    error: Rigid,
    error_at: f64,
    known: bool,
    /// Metres driven since the start: the dashes' phase.
    travelled: f64,
}

impl Motion {
    /// The app says: at `now` (s) the picture lies at `pose` and the car does `speed` m/s.
    pub fn pose(&mut self, pose: Rigid, now: f64, speed: f32) {
        self.take(pose, now, speed, true);
    }

    /// The same, for a new picture (a GPS fix): its poses can't be compared with the last one's.
    pub fn new_picture(&mut self, pose: Rigid, now: f64, speed: f32) {
        self.take(pose, now, speed, false);
    }

    fn take(&mut self, pose: Rigid, now: f64, speed: f32, same_picture: bool) {
        if !(pose.a.is_finite() && pose.x.is_finite() && pose.y.is_finite() && speed.is_finite()) {
            return;
        }
        let first = !self.known;
        let dt = (now - self.at) as f32;
        // What is on the screen now, seen from the new pose. A new picture's own pose already continues the last one's
        // (the app glides it in), so only the correction still being worked off is carried over.
        let error = match (first, same_picture) {
            (true, _) => Rigid::default(),
            (false, true) => self.shown(now).after(pose.inverse()),
            (false, false) => self.error_left(now),
        };
        if same_picture && !first && dt > 0.004 {
            let rate = ((pose.a - self.pose.a) / dt).clamp(-MAX_TURN_RATE, MAX_TURN_RATE);
            let share = (dt / 0.15).min(1.0);
            self.turn_rate += (rate - self.turn_rate) * share;
        }
        self.travelled = self.travelled(now);
        self.pose = pose;
        self.at = now;
        self.speed = speed.clamp(0.0, 80.0);
        self.known = true;
        let far = error.x.hypot(error.y) > SNAP_M || error.a.abs() > SNAP_RAD;
        self.error = if far { Rigid::default() } else { error };
        self.error_at = now;
    }

    fn since(&self, now: f64) -> f32 {
        ((now - self.at) as f32).clamp(0.0, GUESS_S)
    }

    fn error_left(&self, now: f64) -> Rigid {
        self.error
            .scaled((-((now - self.error_at).max(0.0) as f32) / SETTLE_S).exp())
    }

    /// Where the picture lies under the car at `now`.
    pub fn shown(&self, now: f64) -> Rigid {
        let dt = self.since(now);
        let turn = self.turn_rate * dt;
        // Halfway through the turn is the way the car went, near enough over a fraction of a second.
        let (s, c) = (turn / 2.0).sin_cos();
        let d = self.speed * dt;
        let step = Rigid {
            a: turn,
            x: -s * d,
            y: c * d,
        };
        self.error_left(now).after(step.after(self.pose))
    }

    pub fn travelled(&self, now: f64) -> f64 {
        self.travelled + (self.speed * self.since(now)) as f64
    }

    /// m/s
    pub fn speed(&self) -> f32 {
        self.speed
    }

    pub fn known(&self) -> bool {
        self.known
    }
}

/// Frame times as the screen shows them: evenly spaced. The moment a frame is started wobbles by milliseconds, and at
/// 100 km/h every one of them is 3 cm of road.
#[derive(Default)]
pub struct FrameClock {
    shown: f64,
    last: f64,
    period: f64,
}

impl FrameClock {
    pub fn tick(&mut self, now: f64) -> f64 {
        let gap = now - self.last;
        self.last = now;
        if !(0.0..0.1).contains(&gap) || self.shown == 0.0 {
            self.period = 1.0 / 60.0;
            self.shown = now;
            return now;
        }
        self.period += (gap - self.period) * 0.05;
        let even = self.shown + self.period;
        // A dropped frame is a real step; a wobble is averaged out.
        self.shown = if (now - even).abs() > 0.012 {
            now
        } else {
            even + (now - even) * 0.1
        };
        self.shown
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: (f32, f32), b: (f32, f32), by: f32) {
        assert!((a.0 - b.0).hypot(a.1 - b.1) < by, "{a:?} {b:?}");
    }

    /// The real drive: `speed` m/s, turning `rate` rad/s, as the pose of one picture at time t.
    fn drive(t: f64, speed: f32, rate: f32) -> Rigid {
        let mut p = Rigid::default();
        let n = 2000;
        let dt = t as f32 / n as f32;
        for _ in 0..n {
            p = Rigid {
                a: rate * dt,
                x: 0.0,
                y: speed * dt,
            }
            .after(p);
        }
        p
    }

    #[test]
    fn the_apps_pose_and_back() {
        let r = Rigid::from_pose(3.0, -7.0, 0.4);
        let (s, c) = 0.4f32.sin_cos();
        let (dx, dy) = (10.0 - 3.0, 5.0 + 7.0);
        close(r.apply(10.0, 5.0), (dx * c - dy * s, dx * s + dy * c), 1e-4);
        let q = r.apply(10.0, 5.0);
        close(r.inverse().apply(q.0, q.1), (10.0, 5.0), 1e-4);
    }

    /// The phone's log of 19 Dec 2026: the app got to it 11 times a second, with gaps up to 270 ms.
    #[test]
    fn smooth_at_sixty_frames_while_the_app_is_late() {
        let (speed, rate) = (13.9, 0.25);
        let mut m = Motion::default();
        let late = [0.05, 0.09, 0.12, 0.27, 0.08, 0.1, 0.06, 0.15];
        let (mut next, mut k) = (0.0, 0);
        let mut before: Option<(f32, f32)> = None;
        let mut worst: f32 = 0.0;
        for f in 0..180 {
            let t = f as f64 / 60.0;
            if t >= next {
                m.pose(drive(t, speed, rate), t, speed);
                next = t + late[k % late.len()];
                k += 1;
            }
            // A lamp post 30 m ahead of where the car is now: how far does it move this frame, against the real drive?
            let here = drive(t, speed, rate).inverse().apply(0.0, -30.0);
            let seen = m.shown(t).apply(here.0, here.1);
            if t > 0.6 {
                close(seen, (0.0, -30.0), 0.5);
                if let Some(b) = before {
                    worst = worst.max((seen.0 - b.0).hypot(seen.1 - b.1));
                }
            }
            before = Some(seen);
        }
        assert!(worst < 0.12, "jumps {worst} m in one frame");
    }

    #[test]
    fn a_correction_glides_and_a_new_place_does_not() {
        let mut m = Motion::default();
        m.pose(Rigid::default(), 0.0, 0.0);
        m.pose(
            Rigid {
                a: 0.0,
                x: 1.0,
                y: 0.0,
            },
            1.0,
            0.0,
        );
        assert!(m.shown(1.0).x.abs() < 0.01, "not at once");
        assert!((m.shown(2.0).x - 1.0).abs() < 0.01, "but soon");
        m.pose(
            Rigid {
                a: 0.0,
                x: 50.0,
                y: 0.0,
            },
            3.0,
            0.0,
        );
        assert!((m.shown(3.0).x - 50.0).abs() < 0.01);
    }

    #[test]
    fn a_new_picture_carries_on_where_the_last_one_was_drawn() {
        let mut m = Motion::default();
        m.pose(Rigid::default(), 0.0, 10.0);
        // At t = 1 the car is 10 m on; the next picture starts from there.
        m.new_picture(Rigid::default(), 1.0, 10.0);
        close(m.shown(1.0).apply(0.0, -20.0), (0.0, -20.0), 0.01);
        assert!(
            (m.travelled(1.5) - 15.0).abs() < 0.01,
            "the dashes carry on"
        );
    }

    #[test]
    fn it_stops_guessing_and_ignores_nonsense() {
        let mut m = Motion::default();
        m.pose(Rigid::default(), 0.0, 20.0);
        m.pose(
            Rigid {
                a: f32::NAN,
                x: 0.0,
                y: 0.0,
            },
            0.1,
            20.0,
        );
        assert!((m.shown(60.0).y - 20.0 * GUESS_S).abs() < 0.01);
    }

    #[test]
    fn frames_are_spaced_evenly() {
        let mut c = FrameClock::default();
        let mut before = 0.0;
        for f in 0..120 {
            let wobble = if f % 3 == 0 { 0.004 } else { -0.002 };
            let t = c.tick(10.0 + f as f64 / 60.0 + wobble);
            if f > 30 {
                assert!((t - before - 1.0 / 60.0).abs() < 0.0012, "{}", t - before);
            }
            before = t;
        }
        assert_eq!(c.tick(20.0), 20.0, "after a pause: the real time");
    }
}
