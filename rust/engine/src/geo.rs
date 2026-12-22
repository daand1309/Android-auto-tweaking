//! Flat-earth maths round a point: good to centimetres over the few hundred metres the app looks at.

/// A place in metres (east, north) of a [`Frame`]'s middle.
pub type P = [f64; 2];

pub const M_PER_DEG: f64 = 111_195.0;

#[derive(Clone, Copy)]
pub struct Frame {
    lat: f64,
    lon: f64,
    kx: f64,
}

impl Frame {
    pub fn new(lat: f64, lon: f64) -> Frame {
        let kx = M_PER_DEG * lat.to_radians().cos();
        Frame { lat, lon, kx }
    }
    /// Metres (east, north) of a place in degrees.
    pub fn at(&self, lat: f64, lon: f64) -> P {
        [(lon - self.lon) * self.kx, (lat - self.lat) * M_PER_DEG]
    }
    /// The same of a map's point (latitude, longitude in 1e-6 degrees).
    pub fn e6(&self, p: [i32; 2]) -> P {
        self.at(p[0] as f64 / 1e6, p[1] as f64 / 1e6)
    }
    /// Back to degrees (latitude, longitude).
    pub fn degrees(&self, p: P) -> (f64, f64) {
        (self.lat + p[1] / M_PER_DEG, self.lon + p[0] / self.kx)
    }
}

pub fn norm360(a: f64) -> f64 {
    let r = a % 360.0;
    if r < 0.0 { r + 360.0 } else { r }
}

/// Degrees clockwise from north of a vector (east, north).
pub fn bearing(v: P) -> f64 {
    norm360(v[0].atan2(v[1]).to_degrees())
}

/// The smallest angle between two bearings, 0..180.
pub fn angle_diff(a: f64, b: f64) -> f64 {
    let d = (norm360(a) - norm360(b)).abs();
    if d > 180.0 { 360.0 - d } else { d }
}

/// -180..180, positive = to the right.
pub fn signed(deg: f64) -> f64 {
    let a = deg % 360.0;
    if a > 180.0 {
        a - 360.0
    } else if a <= -180.0 {
        a + 360.0
    } else {
        a
    }
}

pub fn sub(a: P, b: P) -> P {
    [a[0] - b[0], a[1] - b[1]]
}

pub fn len(v: P) -> f64 {
    v[0].hypot(v[1])
}

pub fn dist(a: P, b: P) -> f64 {
    len(sub(a, b))
}

/// The point a part `t` of the way from `a` to `b`.
pub fn lerp(a: P, b: P, t: f64) -> P {
    [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]
}

/// How far along the stretch a-b (0..1) comes nearest to `p`, and how near that is.
pub fn nearest(a: P, b: P, p: P) -> (f64, f64) {
    let v = sub(b, a);
    let l2 = v[0] * v[0] + v[1] * v[1];
    let t = if l2 < 1e-9 {
        0.0
    } else {
        (((p[0] - a[0]) * v[0] + (p[1] - a[1]) * v[1]) / l2).clamp(0.0, 1.0)
    };
    (t, dist(lerp(a, b, t), p))
}
