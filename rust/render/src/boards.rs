//! What stands upright and always faces you: road signs and traffic lights on their poles, and the names of places.

use std::collections::HashMap;

use crate::camera::{MIN_W, View};
use crate::motion::Rigid;

/// A name's nearest and furthest, in fades: none on top of the car, and gone just before it is level with one.
const WORDS_FROM_M: f32 = 7.0;
const MOST_WORDS: usize = 12;
/// Coming and going takes this long (s).
const FADE_S: f32 = 0.25;

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Board {
    /// Its foot on the ground and its middle's height (m).
    pub at: [f32; 2],
    pub middle: f32,
    /// Half its width and height (m).
    pub half: [f32; 2],
    /// Which drawing.
    pub key: u32,
    /// Shown up to here (m).
    pub reach: f32,
    /// Pixels a metre, at least and at most.
    pub scale: [f32; 2],
    /// A name (never behind a house, never over another) rather than a thing on a pole.
    pub words: bool,
    pub pole: bool,
    shown: f32,
}

/// A board as this frame has it (px).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Seen {
    pub key: u32,
    pub middle: [f32; 2],
    pub half: [f32; 2],
    pub foot: [f32; 2],
    /// Pixels a metre there.
    pub scale: f32,
    pub depth: f32,
    pub alpha: f32,
    /// Metres from the car.
    pub away: f32,
    pub words: bool,
    pub pole: bool,
}

#[derive(Default)]
pub struct Boards {
    all: Vec<Board>,
    /// The drawings there are.
    pub drawings: HashMap<u32, glow::Texture>,
}

impl Board {
    /// A record's numbers: `on_pole`, `middle` and `words` from its head, the rest as pairs.
    pub fn read(on_pole: f32, middle: f32, words: f32, p: &[f32]) -> Option<Board> {
        let &[x, y, w, h, key, reach, least, most] = p else {
            return None;
        };
        (middle > 0.0).then_some(Board {
            at: [x, y],
            middle,
            half: [w, h],
            key: key as u32,
            reach,
            scale: [least, most.max(least)],
            words: words > 0.5,
            pole: on_pole > 0.5,
            shown: 0.0,
        })
    }
}

impl Boards {
    /// Another picture's boards, which lies at `new` where the last one lay at `old`: one that stood there already carries
    /// on as it was.
    pub fn replace(&mut self, mut all: Vec<Board>, old: Rigid, new: Rigid) {
        for b in &mut all {
            let here = new.apply(b.at[0], b.at[1]);
            b.shown = self
                .all
                .iter()
                .filter(|a| a.key == b.key && a.middle == b.middle)
                .map(|a| (away(old.apply(a.at[0], a.at[1]), here), a.shown))
                .filter(|a| a.0 < 6.0)
                .min_by(|a, b| a.0.total_cmp(&b.0))
                .map_or(0.0, |a| a.1);
        }
        self.all = all;
    }

    /// `dt` s on: what shows, in drawing order. `camera`: metres round the car -> clip space; `at`: the picture under it.
    pub fn step(&mut self, camera: &[f32; 16], at: Rigid, view: &View, dt: f32) -> Vec<Seen> {
        let to = |x: f32, y: f32, z: f32| {
            let r =
                |i: usize| camera[i] * x + camera[4 + i] * y + camera[8 + i] * z + camera[12 + i];
            let w = r(3);
            let px = (r(0) / w + 1.0) * 0.5 * view.w;
            let py = (1.0 - r(1) / w) * 0.5 * view.h;
            (w, [px, py], r(2) / w)
        };
        let mut found: Vec<(usize, Seen)> = Vec::new();
        for (i, b) in self.all.iter().enumerate() {
            let (x, y) = at.apply(b.at[0], b.at[1]);
            let (w, foot, depth) = to(x, y, 0.0);
            let (w2, middle, _) = to(x, y, b.middle);
            let nearest = w.min(w2);
            if nearest <= MIN_W {
                continue;
            }
            let real = (foot[1] - middle[1]) / b.middle;
            let scale = if b.scale[1] > 0.0 {
                real.clamp(b.scale[0], b.scale[1])
            } else {
                real
            };
            let far = x.hypot(y);
            let near = if b.words {
                (far - WORDS_FROM_M) / 5.0
            } else {
                (nearest - MIN_W) / 0.2
            };
            let half = b.half.map(|m| m * scale);
            let inside = middle[0] + half[0] > 0.0
                && middle[0] - half[0] < view.w
                && middle[1] + half[1] > 0.0
                && middle[1] - half[1] < view.h;
            let alpha = near.min((b.reach - far) / 35.0).clamp(0.0, 1.0);
            if inside && alpha > 0.0 && self.drawings.contains_key(&b.key) {
                found.push((
                    i,
                    Seen {
                        key: b.key,
                        middle,
                        half,
                        foot,
                        scale: real,
                        depth,
                        alpha,
                        away: far,
                        words: b.words,
                        pole: b.pole,
                    },
                ));
            }
        }
        // Names that show already come first, then the nearest: a new one waits for a place that is free.
        found.sort_by(|(i, a), (j, b)| {
            let showing = |k: usize| self.all[k].shown > 0.5;
            (showing(*j).cmp(&showing(*i))).then(a.away.total_cmp(&b.away))
        });
        let mut taken: Vec<Seen> = Vec::new();
        let mut wanted = vec![false; self.all.len()];
        for &(i, s) in &found {
            let free = taken.len() < MOST_WORDS && taken.iter().all(|t| !over(t, &s));
            wanted[i] = !s.words || free;
            if s.words && free {
                taken.push(s);
            }
        }
        for (b, on) in self.all.iter_mut().zip(wanted) {
            let step = dt / FADE_S;
            b.shown = (b.shown + if on { step } else { -step }).clamp(0.0, 1.0);
        }
        let mut out: Vec<Seen> = found
            .into_iter()
            .map(|(i, s)| Seen {
                alpha: s.alpha * self.all[i].shown,
                ..s
            })
            .filter(|s| s.alpha > 0.01)
            .collect();
        out.sort_by(|a, b| a.words.cmp(&b.words).then(b.away.total_cmp(&a.away)));
        out
    }
}

fn away(a: (f32, f32), b: (f32, f32)) -> f32 {
    (a.0 - b.0).hypot(a.1 - b.1)
}

fn over(a: &Seen, b: &Seen) -> bool {
    (0..2).all(|k| (a.middle[k] - b.middle[k]).abs() < a.half[k] + b.half[k])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::camera::{matrix, tests::*};

    fn board(key: f32, y: f32, words: f32) -> Board {
        Board::read(
            1.0 - words,
            1.0,
            words,
            &[-1.0, y, 2.0, 0.4, key, 90.0, 0.0, 0.0],
        )
        .unwrap()
    }

    fn boards(all: Vec<Board>) -> Boards {
        let mut b = Boards::default();
        for key in [1, 2] {
            b.drawings
                .insert(key, glow::NativeTexture(1.try_into().unwrap()));
        }
        b.replace(all, Rigid::default(), Rigid::default());
        b
    }

    fn camera() -> [f32; 16] {
        matrix(&FIRST, 36.0, place(1.0), &VIEW)
    }

    #[test]
    fn a_name_that_shows_keeps_its_place_from_a_nearer_one() {
        let mut b = boards(vec![board(1.0, -40.0, 1.0)]);
        let c = camera();
        for _ in 0..10 {
            b.step(&c, Rigid::default(), &VIEW, 0.05);
        }
        // The next picture: 10 m on, and with another one right in front of it.
        let on = Rigid {
            y: 10.0,
            ..Rigid::default()
        };
        b.replace(
            vec![board(2.0, -29.0, 1.0), board(1.0, -30.0, 1.0)],
            on,
            Rigid::default(),
        );
        let seen = b.step(&c, Rigid::default(), &VIEW, 0.05);
        assert_eq!(seen.len(), 1);
        assert_eq!((seen[0].key, seen[0].alpha), (1, 1.0));
    }

    #[test]
    fn a_sign_comes_slowly_and_goes_before_it_reaches_the_camera() {
        let mut b = boards(vec![board(1.0, -60.0, 0.0)]);
        let c = camera();
        let mut last = 0.0;
        for i in 0..400 {
            let at = Rigid {
                y: i as f32 * 0.2,
                ..Rigid::default()
            };
            let seen = b.step(&c, at, &VIEW, 0.02);
            let a = seen.first().map_or(0.0, |s| s.alpha);
            assert!((a - last).abs() < 0.12, "{i}: {last} -> {a}");
            last = a;
        }
        assert_eq!(last, 0.0);
    }

    #[test]
    fn without_its_drawing_there_is_nothing() {
        let mut b = boards(vec![board(1.0, -20.0, 0.0)]);
        b.drawings.clear();
        assert!(b.step(&camera(), Rigid::default(), &VIEW, 1.0).is_empty());
        assert_eq!(Board::read(1.0, 2.4, 0.0, &[1.0; 6]), None);
    }
}
