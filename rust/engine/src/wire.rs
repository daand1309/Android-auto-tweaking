//! An answer as bytes for Kotlin (`RustRoads.kt` reads them back in the same order), little-endian.

use crate::ahead::{Around, Beside, Pt, Road};
use crate::events::Slow;
use crate::matcher::Fix;
use crate::tracker::{Answer, Car, Tracker};

#[derive(Default)]
pub(crate) struct Out(pub(crate) Vec<u8>);

impl Out {
    pub(crate) fn yes(&mut self, v: bool) {
        self.0.push(v.into());
    }
    pub(crate) fn int(&mut self, v: i32) {
        self.0.extend(v.to_le_bytes());
    }
    fn float(&mut self, v: f32) {
        self.0.extend(v.to_le_bytes());
    }
    pub(crate) fn double(&mut self, v: f64) {
        self.0.extend(v.to_le_bytes());
    }
    pub(crate) fn text(&mut self, v: &str) {
        self.int(v.len() as i32);
        self.0.extend(v.as_bytes());
    }
    fn point(&mut self, p: Pt) {
        self.float(p[0]);
        self.float(p[1]);
    }
    pub(crate) fn all<T>(&mut self, list: &[T], mut each: impl FnMut(&mut Out, &T)) {
        self.int(list.len() as i32);
        for x in list {
            each(self, x);
        }
    }
    fn line(&mut self, line: &[Pt]) {
        self.all(line, |o, p| o.point(*p));
    }
    fn beside(&mut self, b: &Beside) {
        self.point(b.at);
        self.point(b.dir);
        self.float(b.ahead);
    }
    fn road(&mut self, r: &Road) {
        self.line(&r.points);
        self.float(r.width);
        self.int(r.lanes);
        self.int(r.lanes_one_way);
        self.yes(r.oneway);
        self.int(r.class.into());
        self.yes(r.link);
        self.yes(r.roundabout);
        self.int(r.speed);
        self.float(r.along);
        self.int(r.level);
    }
    fn slow(&mut self, s: &Slow) {
        self.float(s.ahead);
        self.int(s.kmh);
        self.int(s.kind);
    }
}

/// A fix to a tracker, and its answer.
pub fn on_fix(roads: &mut Tracker, fix: &Fix, car: &Car) -> Vec<u8> {
    let mut picture = Out::default();
    match roads.on_fix(fix, car) {
        Answer::OffMap => picture.int(0),
        Answer::Same => picture.int(1),
        Answer::New(r) => {
            picture.int(2);
            around(&mut picture, r);
        }
    }
    let mut o = Out::default();
    o.int(roads.lanes.changes);
    o.all(&roads.learned, |o, l| {
        o.int(l.at[0]);
        o.int(l.at[1]);
        o.double(l.from);
        o.double(l.to);
    });
    o.0.append(&mut picture.0);
    o.0
}

fn around(o: &mut Out, r: &Around) {
    let (w, p) = (&r.way, &r.profile);
    o.line(&r.centre);
    o.int(r.car as i32);
    o.int(w.class.into());
    for flag in [w.link, w.roundabout, w.bridge, w.tunnel, w.is_oneway()] {
        o.yes(flag);
    }
    o.int(p.lanes);
    o.int(p.lanes_one_way);
    o.float(p.lane_width as f32);
    o.float(p.width as f32);
    o.float(r.offset);
    o.int(w.max_speed);
    o.double(r.heading);
    o.double(r.lat);
    o.double(r.lon);
    o.float(r.lane_left);
    o.text(w.name.as_deref().unwrap_or_default());
    o.all(&r.sides, |o, s| {
        o.int(s.class.into());
        o.float(s.width);
        o.yes(s.oneway);
        o.line(&s.points);
        o.float(s.ahead);
    });
    o.all(&r.buildings, |o, (points, height)| {
        o.line(points);
        o.float(*height);
    });
    o.all(&r.lights, |o, (b, kind)| {
        o.beside(b);
        o.int((*kind).into());
    });
    o.all(&r.rings, Out::road);
    o.all(r.junction.as_slice(), |o, j| {
        o.int(j.at[0]);
        o.int(j.at[1]);
        o.float(j.ahead);
        o.double(j.heading);
    });
    o.all(&r.coming.slow, Out::slow);
    o.all(r.coming.faster.as_slice(), Out::slow);
    o.all(&r.network, Out::road);
    o.all(&r.parking, |o, l| o.line(l));
    for lines in r.land.iter().chain(&r.marks) {
        o.all(lines, |o, l| o.line(l));
    }
    o.all(&r.signs, |o, s| {
        o.beside(&s.beside);
        o.int(s.code.into());
        o.int(s.value);
        o.text(s.text.as_deref().unwrap_or_default());
    });
    o.line(&r.trees);
    o.all(&r.places, |o, (at, category, name)| {
        o.point(*at);
        o.int((*category).into());
        o.text(name);
    });
}
