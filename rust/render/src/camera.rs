//! The view: the camera the car's pictures were rendered with, turned round the car, and the car's place on the screen.

use crate::motion::Rigid;

/// The car's pictures: 72, 5 degrees apart.
pub const FRAMES: f32 = 72.0;
/// Metres in one unit of the car's model (the car is 4.30 m long, 1.09 units).
pub const METRES_PER_UNIT: f32 = 4.30 / 1.09;

/// Where the car's picture goes in the view (px).
#[derive(Clone, Copy, Debug, PartialEq, Default)]
pub struct Place {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

/// The view's size (px).
#[derive(Clone, Copy, Debug, Default)]
pub struct View {
    pub w: f32,
    pub h: f32,
}

/// Depth: 1 at the car, less towards the camera. What stands up is cut off nearer than this (it would fill the view) ...
pub const MIN_W: f32 = 0.45;
/// ... and further than this (about 700 m).
const MAX_W: f32 = 60.0;
/// The horizon in the car's pictures, however they are turned: this many times their height below their top (so, above it).
pub const HORIZON: f32 = -0.551;

/// `first`: the first picture's camera (3 x 4, row by row; [x, y, z, 1] in units -> u w, v w, w; u and v 0..1 of the
/// picture). Out: the matrix for the shader (column by column): metres round the car -> clip space, for the camera
/// turned `turn` pictures round and the picture at `place` in `view`.
pub fn matrix(first: &[f32; 12], turn: f32, place: Place, view: &View) -> [f32; 16] {
    let (s, c) = (-turn * std::f32::consts::TAU / FRAMES).sin_cos();
    let row = |r: usize| {
        let [x, y, z, w] = [
            first[4 * r],
            first[4 * r + 1],
            first[4 * r + 2],
            first[4 * r + 3],
        ];
        let m = 1.0 / METRES_PER_UNIT;
        [(x * c + y * s) * m, (-x * s + y * c) * m, z * m, w]
    };
    let (u, v, w) = (row(0), row(1), row(2));
    let mut out = [0.0; 16];
    for i in 0..4 {
        // Pixels -> -1..1, times w.
        out[4 * i] = 2.0 * (place.x * w[i] + place.w * u[i]) / view.w - w[i];
        out[4 * i + 1] = w[i] - 2.0 * (place.y * w[i] + place.h * v[i]) / view.h;
        out[4 * i + 2] = w[i] * (MAX_W + MIN_W) / (MAX_W - MIN_W);
        out[4 * i + 3] = w[i];
    }
    out[14] -= 2.0 * MAX_W * MIN_W / (MAX_W - MIN_W);
    out
}

/// `m`, for things that lie at `at` under the car.
pub fn moved(m: &[f32; 16], at: Rigid) -> [f32; 16] {
    let (s, c) = at.a.sin_cos();
    let mut out = *m;
    for r in 0..4 {
        let (x, y, w) = (m[r], m[4 + r], m[12 + r]);
        out[r] = x * c + y * s;
        out[4 + r] = -x * s + y * c;
        out[12 + r] = x * at.x + y * at.y + w;
    }
    out
}

/// A point of the view (x, y -1..1, 1) -> which way it looks, in the metres of `m` (column by column).
pub fn looks(m: &[f32; 16]) -> [f32; 9] {
    // The inverse of the three rows a direction goes through.
    let row = |r: usize| [m[r], m[4 + r], m[8 + r]];
    let cross = |a: [f32; 3], b: [f32; 3]| {
        [
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        ]
    };
    let (x, y, w) = (row(0), row(1), row(3));
    let c = [cross(y, w), cross(w, x), cross(x, y)];
    let size: f32 = (0..3).map(|i| x[i] * c[0][i]).sum();
    std::array::from_fn(|i| c[i / 3][i % 3] / size)
}

/// Turned to and moved to where the app asks for, smoothly at every frame: the app's own steps come when its main
/// thread gets to them.
#[derive(Default)]
pub struct Eye {
    /// The turn (pictures) and the car's place (x, y, w, h).
    is: [f32; 5],
    to: [f32; 5],
    held: bool,
    at: f64,
}

impl Eye {
    pub fn to(&mut self, turn: f32, place: Place, held: bool) {
        let to = [turn, place.x, place.y, place.w, place.h];
        if to.iter().all(|x| x.is_finite()) && place.w >= 1.0 && place.h >= 1.0 {
            if self.is[3] == 0.0 {
                self.is = to;
            }
            (self.to, self.held) = (to, held);
        }
    }

    /// At once where it was asked to be: another size of view.
    pub fn jump(&mut self) {
        self.is[3] = 0.0;
    }

    /// (turn, the car's place) at `now`.
    pub fn at(&mut self, now: f64) -> (f32, Place) {
        let dt = (now - self.at).clamp(0.0, 0.1) as f32;
        self.at = now;
        // Under a finger it follows closely.
        let share = 1.0 - (-dt / if self.held { 0.03 } else { 0.1 }).exp();
        for (is, to) in self.is.iter_mut().zip(self.to) {
            *is += (to - *is) * share;
        }
        let [turn, x, y, w, h] = self.is;
        (turn, Place { x, y, w, h })
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    // anchors.json, pictures 0 and 36 (chase view).
    pub(crate) const FIRST: [f32; 12] = [
        0.5813176, 0.1749989, -0.0472497, 0.5, 0.0, -0.1929336, -1.2307149, 0.5903649, 0.0,
        0.3499977, -0.0944994, 1.0,
    ];

    pub(crate) const VIEW: View = View {
        w: 1000.0,
        h: 800.0,
    };
    pub(crate) const fn place(zoom: f32) -> Place {
        Place {
            x: 500.0 - 500.0 * zoom,
            y: 672.0 - 470.0 * zoom,
            w: 1000.0 * zoom,
            h: 470.0 * zoom,
        }
    }
    pub(crate) const CHASE_VIEW: ([f32; 12], View, Place) = (FIRST, VIEW, place(0.62));

    fn px(m: &[f32; 16], p: [f32; 3]) -> (f32, f32) {
        let c = |r: usize| m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r];
        ((c(0) / c(3) + 1.0) * 500.0, (1.0 - c(1) / c(3)) * 400.0)
    }

    #[test]
    fn the_way_a_point_looks_is_where_far_things_show() {
        let m = matrix(&FIRST, 36.0, place(0.62), &VIEW);
        let l = looks(&m);
        for d in [[0.1f32, -1.0, 0.05], [-0.3, -1.0, 0.2]] {
            let c = |r: usize| m[r] * d[0] + m[4 + r] * d[1] + m[8 + r] * d[2];
            let p = [c(0) / c(3), c(1) / c(3), 1.0];
            let back: [f32; 3] = std::array::from_fn(|i| (0..3).map(|k| l[3 * k + i] * p[k]).sum());
            for i in 0..3 {
                assert!((back[i] * c(3) - d[i]).abs() < 1e-3, "{back:?} {d:?}");
            }
        }
    }

    #[test]
    fn the_car_stands_where_its_picture_does() {
        let p = place(1.0);
        let (x, y) = px(&matrix(&FIRST, 0.0, p, &VIEW), [0.0, 0.0, 0.0]);
        assert!(
            (x - 500.0).abs() < 0.1 && (y - (p.y + 0.5903649 * p.h)).abs() < 0.1,
            "{x} {y}"
        );
    }

    #[test]
    fn from_behind_the_road_ahead_is_up_and_left_is_left() {
        let m = matrix(&FIRST, 36.0, place(0.62), &VIEW);
        let (near, far, left) = (
            px(&m, [0.0, -10.0, 0.0]),
            px(&m, [0.0, -60.0, 0.0]),
            px(&m, [5.0, -10.0, 0.0]),
        );
        assert!(far.1 < near.1, "{far:?} above {near:?}");
        assert!(left.0 < near.0 - 20.0, "{left:?}");
        // The ground runs out at the horizon, wherever the camera stands.
        let p = place(0.62);
        for turn in [0.0, 18.0, 36.0] {
            let m = matrix(&FIRST, turn, p, &VIEW);
            let a = (turn + 36.0) / FRAMES * std::f32::consts::TAU;
            let gone = px(&m, [1e6 * a.sin(), 1e6 * a.cos(), 0.0]);
            assert!((gone.1 - (p.y + HORIZON * p.h)).abs() < 1.0, "{gone:?}");
        }
    }

    #[test]
    fn moved_is_the_same_as_moving_the_points() {
        let m = matrix(&FIRST, 30.0, place(0.7), &VIEW);
        let at = Rigid {
            a: 0.3,
            x: 1.0,
            y: 4.0,
        };
        let (x, y) = at.apply(-2.0, -30.0);
        let (a, b) = (px(&moved(&m, at), [-2.0, -30.0, 0.0]), px(&m, [x, y, 0.0]));
        assert!(
            (a.0 - b.0).abs() < 0.05 && (a.1 - b.1).abs() < 0.05,
            "{a:?} {b:?}"
        );
    }

    #[test]
    fn what_is_further_off_lies_behind() {
        let m = matrix(&FIRST, 36.0, place(0.62), &VIEW);
        let depth = |y: f32| (m[6] * y + m[14]) / (m[7] * y + m[15]);
        assert!(depth(0.0) > -1.0 && depth(0.0) < depth(-30.0) && depth(-30.0) < depth(-150.0));
        assert!(depth(-400.0) < 1.0);
    }

    #[test]
    fn the_swing_is_smooth_when_asked_in_steps() {
        let mut e = Eye::default();
        e.to(0.0, place(1.0), false);
        let (mut before, mut most) = (0.0, 0.0f32);
        for f in 0..180 {
            if f % 6 == 0 {
                e.to((f as f32 / 108.0).min(1.0) * 36.0, place(0.62), false);
            }
            let (t, _) = e.at(1.0 + f as f64 / 60.0);
            most = most.max(t - before);
            before = t;
        }
        assert!((before - 36.0).abs() < 0.2 && most < 0.6, "{before} {most}");
    }
}
