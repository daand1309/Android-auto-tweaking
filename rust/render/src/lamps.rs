//! The car's lamps: where they are in its pictures and how they glow there.

use crate::camera::{FRAMES, Place};

/// The lamps the app gives the places of, in this order (left and right as seen from the front: the car's own right first).
const HEAD: [usize; 2] = [0, 1];
const TAIL: [usize; 2] = [2, 3];
const HIGH_BRAKE: usize = 4;
pub const LAMPS: usize = 5;

/// A lamp in one of the pictures: where (0..1), whether the car hides it, and how much it points at you.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct Spot {
    x: f32,
    y: f32,
    seen: bool,
    facing: f32,
}

/// What the car is doing, every number 0..1 (eased by the app). In the order the app sends them.
#[derive(Clone, Copy, Debug, Default)]
pub struct Car {
    pub tail: f32,
    pub beam: f32,
    pub high: f32,
    pub brake: f32,
    pub reverse: f32,
    /// The indicators, lit at this moment.
    pub left: f32,
    pub right: f32,
    /// On the road, brighter as it gets darker: dipped, main beam, front fog lamps, reversing lamp.
    pub road: [f32; 4],
    /// The engine trembling (px).
    pub shake: f32,
    /// Is there a map picture under the car?
    pub map: f32,
    /// A glow under the car: red, green, blue, how strong.
    pub glow: [f32; 4],
    /// Rain on the road.
    pub wet: f32,
}

impl Car {
    pub const NUMBERS: usize = 18;

    pub fn read(n: &[f32; Car::NUMBERS]) -> Car {
        let n = n.map(|x| if x.is_finite() { x } else { 0.0 });
        Car {
            tail: n[0],
            beam: n[1],
            high: n[2],
            brake: n[3],
            reverse: n[4],
            left: n[5],
            right: n[6],
            road: [n[7], n[8], n[9], n[10]],
            shake: n[11],
            map: n[12],
            glow: [n[13], n[14], n[15], n[16]],
            wet: n[17],
        }
    }

    /// Two uneven waves, so it trembles rather than bobs.
    pub fn trembles(&self, now: f64) -> f32 {
        let wave = |hz: f64| (now * std::f64::consts::TAU * hz).sin() as f32;
        self.shake * (0.6 * wave(9.0) + 0.4 * wave(14.3))
    }
}

/// One lamp's glow: its middle and size (px), the colours of its core and round it, how bright.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Glow {
    pub x: f32,
    pub y: f32,
    pub radius: f32,
    pub core: [f32; 3],
    pub halo: [f32; 3],
    pub level: f32,
}

const RED: [[f32; 3]; 2] = [[1.0, 0.5, 0.44], [1.0, 0.165, 0.1]];
const WARM: [[f32; 3]; 2] = [[1.0, 0.965, 0.91], [1.0, 0.85, 0.63]];
const WHITE: [[f32; 3]; 2] = [[1.0, 1.0, 1.0], [0.91, 0.94, 1.0]];
const AMBER: [[f32; 3]; 2] = [[1.0, 0.88, 0.63], [1.0, 0.69, 0.13]];

/// Every lamp's place in every picture.
#[derive(Default)]
pub struct Spots(Vec<Spot>);

impl Spots {
    /// Lamp by lamp, picture by picture: x, y, seen (1 or 0), facing.
    pub fn read(n: &[f32]) -> Spots {
        let all: Vec<Spot> = n
            .chunks_exact(4)
            .map(|c| Spot {
                x: c[0],
                y: c[1],
                seen: c[2] > 0.5,
                facing: c[3],
            })
            .collect();
        Spots(if all.len() == LAMPS * FRAMES as usize {
            all
        } else {
            Vec::new()
        })
    }

    /// Between two pictures: blended, except where the car's body gets in the way.
    fn at(&self, lamp: usize, turn: f32) -> Option<Spot> {
        let n = FRAMES as usize;
        let (low, part) = (turn.floor(), turn - turn.floor());
        let i = low.rem_euclid(FRAMES) as usize % n;
        let one = |i: usize| self.0.get(lamp * n + i % n).copied();
        let (a, b) = (one(i)?, one(i + 1)?);
        if a.seen != b.seen || (a.x - b.x).abs() > 0.25 {
            return Some(if part < 0.5 { a } else { b });
        }
        let mix = |a: f32, b: f32| a + (b - a) * part;
        Some(Spot {
            x: mix(a.x, b.x),
            y: mix(a.y, b.y),
            seen: a.seen,
            facing: mix(a.facing, b.facing),
        })
    }

    pub fn glows(&self, car: &Car, turn: f32, place: Place) -> Vec<Glow> {
        let mut out = Vec::new();
        let mut lamp = |which: usize, level: f32, size: f32, [core, halo]: [[f32; 3]; 2]| {
            let Some(s) = self.at(which, turn).filter(|s| s.seen) else {
                return;
            };
            let level = (0.25 + 0.75 * s.facing).clamp(0.0, 1.0) * level.clamp(0.0, 1.0);
            if level >= 0.02 {
                out.push(Glow {
                    x: place.x + s.x * place.w,
                    y: place.y + s.y * place.h,
                    radius: place.w * size * (0.55 + 0.45 * s.facing),
                    core,
                    halo,
                    level,
                });
            }
        };
        for i in HEAD {
            let colour = if car.high > 0.5 { WHITE } else { WARM };
            lamp(i, car.beam, 0.09 * (1.0 + 0.4 * car.high), colour);
        }
        for i in TAIL {
            let level = (car.tail * 0.55).max(car.brake);
            lamp(i, level, 0.05 * (1.0 + 0.45 * car.brake), RED);
            lamp(i, 0.8 * car.reverse, 0.035, WHITE);
        }
        lamp(HIGH_BRAKE, car.brake, 0.04, RED);
        // The model faces you in the first picture: its own left is on the right there.
        for (side, on) in [(1, car.left), (0, car.right)] {
            lamp(HEAD[side], on, 0.055, AMBER);
            lamp(TAIL[side], on, 0.055, AMBER);
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const PLACE: Place = Place {
        x: 100.0,
        y: 50.0,
        w: 600.0,
        h: 300.0,
    };

    /// Every lamp seen in the first half of the pictures only, moving right by a hundredth a picture.
    fn spots() -> Spots {
        let n = FRAMES as usize;
        let all: Vec<f32> = (0..LAMPS * n)
            .flat_map(|i| {
                let k = i % n;
                [
                    0.2 + 0.01 * k as f32,
                    0.5,
                    if k < 36 { 1.0 } else { 0.0 },
                    1.0,
                ]
            })
            .collect();
        Spots::read(&all)
    }

    #[test]
    fn a_lamp_glides_along_while_the_car_turns_and_is_gone_behind_it() {
        let car = Car {
            beam: 1.0,
            ..Car::default()
        };
        let at = |turn: f32| spots().glows(&car, turn, PLACE);
        assert_eq!(at(10.0).len(), 2);
        assert!((at(10.5)[0].x - (100.0 + 0.305 * 600.0)).abs() < 1e-3);
        assert_eq!(at(10.0), at(82.0), "a whole turn further");
        assert_eq!(at(35.4).len(), 2);
        assert!(at(35.6).is_empty() && at(50.0).is_empty());
    }

    #[test]
    fn each_side_blinks_on_its_own() {
        let n = FRAMES as usize;
        // Lamp i sits at x = i / 10.
        let all: Vec<f32> = (0..LAMPS * n)
            .flat_map(|i| [(i / n) as f32 / 10.0, 0.5, 1.0, 1.0])
            .collect();
        let xs = |left: f32, right: f32| -> Vec<i32> {
            let car = Car {
                left,
                right,
                ..Car::default()
            };
            Spots::read(&all)
                .glows(&car, 0.0, PLACE)
                .iter()
                .map(|g| ((g.x - 100.0) / 60.0).round() as i32)
                .collect()
        };
        assert_eq!(xs(1.0, 0.0), [1, 3]);
        assert_eq!(xs(0.0, 1.0), [0, 2]);
        assert!(xs(0.0, 0.0).is_empty());
    }

    #[test]
    fn damaged_numbers_draw_nothing() {
        let car = Car::read(&[f32::NAN; Car::NUMBERS]);
        assert_eq!((car.beam, car.map), (0.0, 0.0));
        let all = Car {
            beam: 1.0,
            brake: 1.0,
            ..Car::default()
        };
        assert!(Spots::read(&[0.0; 40]).glows(&all, 3.0, PLACE).is_empty());
    }
}
