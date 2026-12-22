//! GPS fixes in, the road round the car out (`RoadTracker.kt`): one per drive, it remembers the road, the lane, the
//! roundabout and the junctions the owner is at, to learn the usual ways.

use std::path::Path;

use crate::ahead::{self, Around, Junction, Knows, Maps, profile};
use crate::geo::{self, Frame, angle_diff};
use crate::lanes::{Lanes, Moved};
use crate::matcher::{Fix, Match, Matcher};
use crate::memory::Memory;
use crate::net::Net;
use crate::pack::{BlockPack, PointPack, RoadPack, ShopPack, SignPack};

/// This far past a junction the way the car took is clear, metres.
const LEARN_FROM_M: f64 = 9.0;
const LEARN_UNTIL_M: f64 = 60.0;
const ON_BRANCH_M: f64 = 6.0;
/// A junction not settled within this many fixes is let go.
const MAX_FIXES: i32 = 30;
const MAX_WAITING: usize = 4;
/// Fixes (about a second each) a picture is kept over one whose road parts right at the car.
const MAX_HOLD: i32 = 2;
/// Fixes the exit's indicator is ignored for after a roundabout.
const EXIT_SIGNAL_FIXES: i32 = 4;

impl Maps {
    /// Opens the maps at `paths`, in this order: roads, buildings, traffic lights, car parks, markings, cycle paths,
    /// signs, land, trees, sidewalks, places. Without the first there is nothing; the others may be missing.
    pub fn open(paths: &[Option<&str>; 11], marks: bool) -> Option<Maps> {
        let p = paths.map(|p| p.map(Path::new));
        Some(Maps {
            roads: RoadPack::open(p[0]?, RoadPack::ROADS)?,
            buildings: p[1].and_then(BlockPack::open),
            lights: p[2].and_then(|p| PointPack::open(p, PointPack::LIGHTS)),
            parking: p[3].and_then(BlockPack::open),
            markings: p[4].and_then(|p| PointPack::open(p, PointPack::MARKINGS)),
            cycle_paths: p[5].and_then(|p| RoadPack::open(p, RoadPack::CYCLE_PATHS)),
            signs: p[6].and_then(SignPack::open),
            land: p[7].and_then(BlockPack::open),
            trees: p[8].and_then(|p| PointPack::open(p, PointPack::TREES)),
            sidewalks: p[9].and_then(|p| RoadPack::open(p, RoadPack::SIDEWALKS)),
            places: p[10].and_then(ShopPack::open),
            marks,
        })
    }
}

/// What the car knows at a fix, besides the fix.
pub struct Car {
    /// Where the screen should point; none: along the road.
    pub heading: Option<f64>,
    /// The indicator: -1 left, 1 right.
    pub hint: i32,
    /// The gyroscope: already turning, -1 left, 1 right.
    pub turning: i32,
    pub slowing: bool,
    pub moved: Moved,
    pub now_ms: i64,
}

/// Which way the car left a junction: its point on the map, the heading it came with and the one it left with.
pub struct Learned {
    pub at: [i32; 2],
    pub from: f64,
    pub to: f64,
}

pub enum Answer<'a> {
    /// No road near enough.
    OffMap,
    /// The last picture stays.
    Same,
    New(&'a Around),
}

pub struct Tracker {
    maps: Maps,
    /// None: not to learn, nor to use what was learned.
    pub memory: Option<Memory>,
    /// Learned at the last fix.
    pub learned: Vec<Learned>,
    pub lanes: Lanes,
    matcher: Matcher,
    shown: Option<Around>,
    shown_hint: i32,
    held: i32,
    on_ring: bool,
    exit_signal: i32,
    /// The car's heading before the roundabout it is on.
    before_ring: Option<f64>,
    watching: Option<Junction>,
    /// Junctions the car reached, and for how many fixes.
    waiting: Vec<(Junction, i32)>,
}

impl Tracker {
    pub fn new(maps: Maps, memory: Option<Memory>) -> Tracker {
        Tracker {
            maps,
            memory,
            learned: vec![],
            lanes: Lanes::default(),
            matcher: Matcher::default(),
            shown: None,
            shown_hint: 0,
            held: 0,
            on_ring: false,
            exit_signal: 0,
            before_ring: None,
            watching: None,
            waiting: vec![],
        }
    }

    pub fn on_fix(&mut self, fix: &Fix, car: &Car) -> Answer<'_> {
        self.learned.clear();
        let Some(m) = self.matcher.update(&self.maps.roads, fix) else {
            self.shown = None;
            self.held = 0;
            self.lanes.reset();
            return Answer::OffMap;
        };
        let p = profile(&m.way);
        let width = p.lane_width as f32;
        let lane_left = self.lanes.on_fix(
            m.bearing,
            p.lanes_one_way,
            width,
            &car.moved,
            car.hint,
            car.now_ms,
        );
        self.learn(&m);
        let ring = m.way.roundabout;
        // Off a roundabout the right indicator is still on for its exit: that is not "the next road right".
        let right = car.hint > 0;
        if ring {
            self.exit_signal = 0;
        } else {
            self.before_ring = Some(m.bearing);
            self.exit_signal = match self.exit_signal {
                _ if !right => 0,
                _ if self.on_ring => EXIT_SIGNAL_FIXES,
                n => (n - 1).max(0),
            };
        }
        self.on_ring = ring;
        let hint = if self.exit_signal > 0 { 0 } else { car.hint };
        let new = ahead::around(
            &self.maps,
            &m,
            &Knows {
                heading: car.heading,
                hint,
                turning: car.turning,
                slowing: car.slowing,
                entry: self.before_ring.filter(|_| ring),
                memory: self.memory.as_ref(),
                lane_left: lane_left.into(),
            },
        );
        if self.memory.is_some() {
            self.watch(new.junction);
        }
        // A fix on the junction itself makes the road ahead snap the other way for a second: the picture before stays (the
        // drawing moves it on with the car) until a fix past it settles things. An indicator that changed is news.
        if let Some(old) = &self.shown
            && hint == self.shown_hint
            && self.held < MAX_HOLD
            && ahead::parts_near_car(old, &new)
        {
            self.held += 1;
            return Answer::Same;
        }
        self.shown_hint = hint;
        self.held = 0;
        Answer::New(self.shown.insert(new))
    }

    /// The junction watched until now is no longer the next one: the car is at it, or past it.
    fn watch(&mut self, next: Option<Junction>) {
        if let Some(w) = self.watching
            && next.is_none_or(|n| n.at != w.at)
            && self.waiting.iter().all(|j| j.0.at != w.at)
        {
            self.waiting.push((w, 0));
            if self.waiting.len() > MAX_WAITING {
                self.waiting.remove(0);
            }
        }
        self.watching = next;
    }

    /// For each junction reached: a little past it, the way out the car is nearest to is the way it took.
    fn learn(&mut self, m: &Match) {
        let Some(memory) = &mut self.memory else {
            return;
        };
        let (roads, learned) = (&self.maps.roads, &mut self.learned);
        self.waiting.retain_mut(|(j, fixes)| {
            let (lat, lon) = (f64::from(j.at[0]) / 1e6, f64::from(j.at[1]) / 1e6);
            let car = Frame::new(lat, lon).at(m.lat, m.lon);
            let away = geo::len(car);
            if away > LEARN_UNTIL_M {
                return false;
            }
            *fixes += 1;
            if *fixes > MAX_FIXES {
                return false;
            }
            if away < LEARN_FROM_M {
                return true;
            }
            let net = Net::new(roads.near(lat, lon, 80.0), Frame::new(lat, lon));
            let mut best: Option<(f64, f64)> = None; // how far off it, its direction
            for r in net.at(j.at) {
                for d in [1, -1] {
                    let Some(to) = net.sets_off(*r, d) else {
                        continue;
                    };
                    let line = net.piece(*r, d, LEARN_UNTIL_M);
                    let each = line
                        .array_windows()
                        .map(|&[a, b]| geo::nearest(a, b, car).1);
                    let off = each.fold(f64::MAX, f64::min);
                    // (Both ways round a small loop: the first.)
                    if best.is_none_or(|b| off < b.0 - 1e-6) {
                        best = Some((off, to));
                    }
                }
            }
            let Some((off, to)) = best else {
                return false;
            };
            // Between the roads, or still on the way in: not yet.
            if off > ON_BRANCH_M || angle_diff(to, j.heading + 180.0) < 30.0 {
                return true;
            }
            memory.record(j.at, j.heading, to);
            learned.push(Learned {
                at: j.at,
                from: j.heading,
                to,
            });
            false
        });
    }
}
