//! Which way the owner usually goes at the junctions they drive through (`RouteMemory.kt`, which keeps the file and is told what was learned): per
//! junction and direction of arrival, counts of the ways out that fade with every new pass. No times, trips or order.

use std::cell::Cell;
use std::collections::HashMap;

const IN_STEP: f64 = 30.0;
const IN_BUCKETS: i32 = 12;
const OUT_STEP: f64 = 10.0;
const OUT_BUCKETS: usize = 36;
/// Each new pass keeps this much of the old counts.
const DECAY: f32 = 0.8;
/// Driven through about twice before it says anything.
const MIN_SEEN: f32 = 1.7;
const MAX_JUNCTIONS: usize = 20_000;
const HEADER: &str = "DMRM 1";

/// A junction's point on the map and the step of the direction it is driven onto with.
type Key = ([i32; 2], i32);

struct Out {
    counts: [f32; OUT_BUCKETS],
    asked: Cell<u64>,
}

#[derive(Default)]
pub struct Memory {
    junctions: HashMap<Key, Out>,
    asked: Cell<u64>,
}

fn norm(deg: f64) -> f64 {
    (deg % 360.0 + 360.0) % 360.0
}

fn in_bucket(deg: f64) -> i32 {
    ((norm(deg) / IN_STEP) as i32).clamp(0, IN_BUCKETS - 1)
}

fn out_bucket(deg: f64) -> usize {
    (norm(deg) / OUT_STEP + 0.5) as usize % OUT_BUCKETS
}

impl Memory {
    /// The file's text; what can't be read of it is left out.
    pub fn read(text: &str) -> Memory {
        let mut m = Memory::default();
        let mut lines = text.lines();
        if lines.next() == Some(HEADER) {
            for line in lines {
                if m.line(line).is_none() {
                    break; // as Kotlin does: what came before the damage is kept
                }
            }
        }
        m
    }

    fn line(&mut self, line: &str) -> Option<()> {
        let p: Vec<&str> = line.split(' ').collect();
        let [lat, lon, from, outs @ ..] = &p[..] else {
            return Some(());
        };
        if outs.is_empty() {
            return Some(());
        }
        let from: i32 = from.parse().ok()?;
        let key = (
            [lat.parse().ok()?, lon.parse().ok()?],
            from.clamp(0, IN_BUCKETS - 1),
        );
        let mut counts = [0.0; OUT_BUCKETS];
        for x in outs {
            let (i, v) = x.split_once(':')?;
            let i: i32 = i.parse().ok()?;
            let v: i32 = v.parse().ok()?;
            counts[i.clamp(0, OUT_BUCKETS as i32 - 1) as usize] = v as f32 / 100.0;
        }
        let asked = Cell::new(self.tick());
        self.junctions.insert(key, Out { counts, asked });
        self.trim();
        Some(())
    }

    fn tick(&self) -> u64 {
        self.asked.set(self.asked.get() + 1);
        self.asked.get()
    }

    fn trim(&mut self) {
        if self.junctions.len() > MAX_JUNCTIONS
            && let Some(k) = self.junctions.iter().min_by_key(|(_, o)| o.asked.get())
        {
            let k = *k.0;
            self.junctions.remove(&k);
        }
    }

    fn get(&self, key: Key) -> Option<&[f32; OUT_BUCKETS]> {
        let o = self.junctions.get(&key)?;
        o.asked.set(self.tick());
        Some(&o.counts)
    }

    /// The car came to the junction heading `from` and left it heading `to` (degrees).
    pub fn record(&mut self, at: [i32; 2], from: f64, to: f64) {
        let asked = self.tick();
        let o = self
            .junctions
            .entry((at, in_bucket(from)))
            .or_insert_with(|| Out {
                counts: [0.0; OUT_BUCKETS],
                asked: Cell::default(),
            });
        o.asked.set(asked);
        for w in &mut o.counts {
            *w *= DECAY;
        }
        o.counts[out_bucket(to)] += 1.0;
        self.trim();
    }

    /// How often (0..1) the owner left it within about 10 degrees of `to`; none when it is not driven often enough.
    pub fn share(&self, at: [i32; 2], from: f64, to: f64) -> Option<f64> {
        // The arrival's own step and the one it is nearer to, so its edge makes no difference.
        let f = norm(from) / IN_STEP;
        let own = in_bucket(from);
        let near = if f.fract() < 0.5 { -1 } else { 1 };
        let near = (f.floor() as i32 + near).rem_euclid(IN_BUCKETS);
        let seen = [Some(own), Some(near).filter(|n| *n != own)];
        let (mut total, mut hit) = (0f32, 0f32);
        let o = out_bucket(to);
        for w in seen.into_iter().flatten().filter_map(|b| self.get((at, b))) {
            total += w.iter().sum::<f32>();
            hit += w[o] + w[(o + 1) % OUT_BUCKETS] + w[(o + OUT_BUCKETS - 1) % OUT_BUCKETS];
        }
        (total >= MIN_SEEN).then(|| f64::from((hit / total).clamp(0.0, 1.0)))
    }
}
