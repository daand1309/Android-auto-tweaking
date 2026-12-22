//! The houses along the road: walls and a flat roof from their outline and height.

use crate::camera::{MIN_W, Place, View};
use crate::picture::triangles;
use std::ops::Range;

/// One corner, as the shader reads it.
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Corner {
    pub at: [f32; 3],
    /// Which way the wall faces, outwards; 0, 0 on the roof.
    pub face: [f32; 2],
    /// How many windows along its wall, the house's height, and a number of the wall's own.
    pub wall: [f32; 3],
}

pub struct House {
    base: Vec<[f32; 2]>,
    middle: [f32; 2],
    pub height: f32,
    /// Its share of [`Houses::order`].
    pub part: Range<u32>,
}

/// A wall has a window about every so many metres.
const WINDOW_M: f32 = 2.4;

#[derive(Default)]
pub struct Houses {
    pub all: Vec<House>,
    pub corners: Vec<Corner>,
    pub order: Vec<u32>,
}

impl Houses {
    /// `base`: anticlockwise seen from above.
    pub fn add(&mut self, base: Vec<[f32; 2]>, height: f32) {
        let n = base.len();
        if n < 3 || height <= 0.0 {
            return;
        }
        let start = self.order.len() as u32;
        let round: f32 = (0..n)
            .map(|i| (base[i], base[(i + 1) % n]))
            .map(|(a, b)| (b[0] - a[0]).hypot(b[1] - a[1]))
            .sum();
        // The same in the next picture, which has the house turned and moved: its windows stay lit or dark.
        let number = (round.round() * 31.0 + (height * 10.0).round() * 7.0 + n as f32) % 4096.0;
        for i in 0..n {
            let (a, b) = (base[i], base[(i + 1) % n]);
            let l = (b[0] - a[0]).hypot(b[1] - a[1]);
            let face = [(b[1] - a[1]) / l, (a[0] - b[0]) / l];
            let windows = (l / WINDOW_M).round();
            let k = self.corners.len() as u32;
            for (p, up, along) in [
                (a, 0.0, 0.0),
                (b, 0.0, windows),
                (b, 1.0, windows),
                (a, 1.0, 0.0),
            ] {
                self.corners.push(Corner {
                    at: [p[0], p[1], up * height],
                    face,
                    wall: [along, height, number + 4096.0 * i as f32],
                });
            }
            self.order.extend([k, k + 1, k + 2, k, k + 2, k + 3]);
        }
        let k = self.corners.len() as u32;
        self.order
            .extend(triangles(&base).into_iter().map(|i| k + i));
        self.corners.extend(base.iter().map(|p| Corner {
            at: [p[0], p[1], height],
            face: [0.0, 0.0],
            wall: [0.0, height, number],
        }));
        let sum = base
            .iter()
            .fold([0.0, 0.0], |s, p| [s[0] + p[0], s[1] + p[1]]);
        self.all.push(House {
            middle: [sum[0] / n as f32, sum[1] / n as f32],
            base,
            height,
            part: start..self.order.len() as u32,
        });
    }
}

/// The car's box (m): half its length and width, its height.
const CAR: [f32; 3] = [2.2, 0.95, 1.65];
/// One that stands before the car would be behind its picture: it fades from this far behind the car's far corner ...
const NEAR_FADE: f32 = 0.15;
/// ... and as it slides over the car's picture (a share of the picture's size).
const SIDE_FADE: f32 = 0.06;
/// Past this it is all haze (as far as [`crate::HOUSE_HAZE`]).
const GONE_W: f32 = 14.5;

/// Where the car's picture is, for what stands before it.
pub struct CarBox {
    /// Left, top, right, bottom in the view (-1..1, up is positive), and the farthest depth.
    sides: [f32; 4],
    far: f32,
    /// -1..1 of the view -> shares of the picture.
    scale: [f32; 2],
}

fn put(m: &[f32; 16], x: f32, y: f32, z: f32) -> [f32; 3] {
    let r = |i: usize| m[i] * x + m[4 + i] * y + m[8 + i] * z + m[12 + i];
    let w = r(3);
    [r(0) / w, r(1) / w, w]
}

fn grow(b: &mut [f32; 4], p: [f32; 3]) {
    *b = [
        b[0].min(p[0]),
        b[1].max(p[1]),
        b[2].max(p[0]),
        b[3].min(p[1]),
    ];
}
const NOTHING: [f32; 4] = [f32::MAX, f32::MIN, f32::MIN, f32::MAX];

impl CarBox {
    /// `camera`: metres round the car -> the view.
    pub fn new(camera: &[f32; 16], place: Place, view: &View) -> CarBox {
        let (mut sides, mut far) = (NOTHING, 0.0f32);
        for i in 0..8 {
            let s = |bit: i32| if i & bit == 0 { -1.0 } else { 1.0 };
            let p = put(
                camera,
                s(1) * CAR[1],
                s(2) * CAR[0],
                (s(4) + 1.0) / 2.0 * CAR[2],
            );
            grow(&mut sides, p);
            far = far.max(p[2]);
        }
        CarBox {
            sides,
            far,
            scale: [view.w / (2.0 * place.w), view.h / (2.0 * place.h)],
        }
    }
}

impl House {
    /// How much of it shows, 0..1. `m`: the picture's metres -> the view.
    pub fn shows(&self, m: &[f32; 16], car: &CarBox) -> f32 {
        let near = put(m, self.middle[0], self.middle[1], self.height)[2];
        if near > GONE_W + 5.0 {
            return 0.0;
        }
        let depths = |p: &[f32; 2]| put(m, p[0], p[1], self.height)[2];
        let (lo, hi) = self
            .base
            .iter()
            .map(depths)
            .fold((f32::MAX, f32::MIN), |(l, h), w| (l.min(w), h.max(w)));
        if hi < MIN_W || lo > GONE_W {
            return 0.0;
        }
        let behind = (lo.max(MIN_W) - car.far) / NEAR_FADE;
        if behind >= 1.0 {
            return 1.0;
        }
        let mut b = NOTHING;
        for p in &self.base {
            for z in [0.0, self.height] {
                let q = put(m, p[0], p[1], z);
                if q[2] >= MIN_W {
                    grow(&mut b, q);
                }
            }
        }
        let c = &car.sides;
        let across = (b[0] - c[2]).max(c[0] - b[2]) * car.scale[0];
        let above = (b[3] - c[1]).max(c[3] - b[1]) * car.scale[1];
        behind.max(across.max(above) / SIDE_FADE).clamp(0.0, 1.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::camera::{matrix, tests::CHASE_VIEW};

    fn block(x: f32, y: f32) -> Houses {
        let mut h = Houses::default();
        h.add(
            vec![[x, y], [x + 8.0, y], [x + 8.0, y + 10.0], [x, y + 10.0]],
            7.0,
        );
        h
    }

    #[test]
    fn walls_face_outwards_and_the_roof_lies_on_top() {
        let h = block(0.0, 0.0);
        assert_eq!(h.order.len(), 4 * 6 + 2 * 3);
        assert_eq!(h.all[0].part, 0..30);
        for wall in h.corners[..16].chunks_exact(4) {
            let out = [
                wall[0].at[0] + wall[1].at[0] - 8.0,
                wall[0].at[1] + wall[1].at[1] - 10.0,
            ];
            assert!(out[0] * wall[0].face[0] + out[1] * wall[0].face[1] > 0.0);
        }
        assert!(h.corners[16..].iter().all(|c| c.at[2] == 7.0));
        // Turned and moved, as the next picture has it: the same numbers, so the same windows.
        let turned = |p: [f32; 2]| {
            [
                p[0] * 0.6 - p[1] * 0.8 + 31.0,
                p[0] * 0.8 + p[1] * 0.6 - 7.0,
            ]
        };
        let mut next = Houses::default();
        next.add(h.all[0].base.iter().map(|&p| turned(p)).collect(), 7.0);
        for (a, b) in h.corners.iter().zip(&next.corners) {
            assert_eq!(a.wall, b.wall);
        }
        assert_eq!(h.corners[1].wall[0], 3.0);
        let mut none = Houses::default();
        none.add(vec![[0.0, 0.0], [1.0, 0.0]], 5.0);
        none.add(vec![[0.0, 0.0], [1.0, 0.0], [0.0, 1.0]], 0.0);
        assert!(none.all.is_empty());
    }

    #[test]
    fn only_what_stands_before_the_car_makes_way() {
        let (first, view, place) = CHASE_VIEW;
        let shows = |turn: f32, x: f32, y: f32| {
            let m = matrix(&first, turn, place, &view);
            block(x, y).all[0].shows(&m, &CarBox::new(&m, place, &view))
        };
        // From behind: beside the road ahead, and 400 m off.
        assert_eq!(shows(36.0, 6.0, -40.0), 1.0);
        assert_eq!(shows(36.0, 6.0, -400.0), 0.0);
        // Seen from the car's left, a house on that side stands before it; the same one from behind does not.
        assert_eq!(shows(18.0, 5.0, -5.0).min(shows(54.0, 5.0, -5.0)), 0.0);
        assert_eq!(shows(18.0, 5.0, -5.0).max(shows(54.0, 5.0, -5.0)), 1.0);
    }
}
