//! The view: the camera the car's pictures were rendered with, turned round the car, and the car's place on the screen.

use crate::motion::Rigid;

/// The car's pictures: 72, 5 degrees apart.
pub const FRAMES: f32 = 72.0;
/// Metres in one unit of the car's model (the car is 4.30 m long, 1.09 units).
pub const METRES_PER_UNIT: f32 = 4.30 / 1.09;

/// Where the car's picture goes in the view (px): fitted, centred, standing on the bottom.
#[derive(Clone, Copy, Debug, PartialEq, Default)]
pub struct Place {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct View {
    pub w: f32,
    pub h: f32,
    /// Kept free above the car (px) and below it (a share of the height).
    pub top: f32,
    pub bottom: f32,
    /// The car's pictures' size (px).
    pub pic: [f32; 2],
}

impl View {
    pub fn place(&self, zoom: f32) -> Place {
        let floor = self.h * (1.0 - self.bottom);
        let scale = (self.w / self.pic[0]).min((floor - self.top) / self.pic[1]) * zoom;
        let (w, h) = (self.pic[0] * scale, self.pic[1] * scale);
        Place {
            x: (self.w - w) / 2.0,
            y: floor - h,
            w,
            h,
        }
    }
}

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
        out[4 * i + 3] = w[i];
    }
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

/// Turned to and zoomed to what the app asks for, smoothly at every frame: the app's own steps come when its main
/// thread gets to them.
#[derive(Default)]
pub struct Eye {
    turn: f32,
    zoom: f32,
    to: (f32, f32),
    held: bool,
    at: f64,
}

impl Eye {
    pub fn to(&mut self, turn: f32, zoom: f32, held: bool) {
        if turn.is_finite() && zoom.is_finite() {
            if self.zoom == 0.0 {
                (self.turn, self.zoom) = (turn, zoom);
            }
            (self.to, self.held) = ((turn, zoom.clamp(0.05, 4.0)), held);
        }
    }

    /// (turn, zoom) at `now`.
    pub fn at(&mut self, now: f64) -> (f32, f32) {
        let dt = (now - self.at).clamp(0.0, 0.1) as f32;
        self.at = now;
        // Under a finger it follows closely.
        let share = 1.0 - (-dt / if self.held { 0.03 } else { 0.1 }).exp();
        self.turn += (self.to.0 - self.turn) * share;
        self.zoom += (self.to.1 - self.zoom) * share;
        (self.turn, self.zoom)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // anchors.json, pictures 0 and 36 (chase view).
    const FIRST: [f32; 12] = [
        0.5813176, 0.1749989, -0.0472497, 0.5, 0.0, -0.1929336, -1.2307149, 0.5903649, 0.0,
        0.3499977, -0.0944994, 1.0,
    ];

    fn view() -> View {
        View {
            w: 1000.0,
            h: 800.0,
            top: 30.0,
            bottom: 0.16,
            pic: [600.0, 282.0],
        }
    }

    fn px(m: &[f32; 16], p: [f32; 3]) -> (f32, f32) {
        let c = |r: usize| m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r];
        ((c(0) / c(3) + 1.0) * 500.0, (1.0 - c(1) / c(3)) * 400.0)
    }

    #[test]
    fn the_car_stands_where_its_picture_does() {
        let v = view();
        let p = v.place(1.0);
        assert_eq!((p.x, p.w, p.y + p.h), (0.0, 1000.0, 672.0));
        let (x, y) = px(&matrix(&FIRST, 0.0, p, &v), [0.0, 0.0, 0.0]);
        assert!(
            (x - 500.0).abs() < 0.1 && (y - (p.y + 0.5903649 * p.h)).abs() < 0.1,
            "{x} {y}"
        );
    }

    #[test]
    fn from_behind_the_road_ahead_is_up_and_left_is_left() {
        let v = view();
        let m = matrix(&FIRST, 36.0, v.place(0.62), &v);
        let (near, far, left) = (
            px(&m, [0.0, -10.0, 0.0]),
            px(&m, [0.0, -60.0, 0.0]),
            px(&m, [5.0, -10.0, 0.0]),
        );
        assert!(far.1 < near.1, "{far:?} above {near:?}");
        assert!(left.0 < near.0 - 20.0, "{left:?}");
    }

    #[test]
    fn moved_is_the_same_as_moving_the_points() {
        let v = view();
        let m = matrix(&FIRST, 30.0, v.place(0.7), &v);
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
    fn the_swing_is_smooth_when_asked_in_steps() {
        let mut e = Eye::default();
        e.to(0.0, 1.0, false);
        let (mut before, mut most) = (0.0, 0.0f32);
        for f in 0..180 {
            if f % 6 == 0 {
                e.to((f as f32 / 108.0).min(1.0) * 36.0, 0.62, false);
            }
            let (t, _) = e.at(1.0 + f as f64 / 60.0);
            most = most.max(t - before);
            before = t;
        }
        assert!((before - 36.0).abs() < 0.2 && most < 0.6, "{before} {most}");
    }
}
