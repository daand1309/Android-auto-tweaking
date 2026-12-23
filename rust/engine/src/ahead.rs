//! The road round a matched car, as Drive Mode draws it (`RoadAhead.kt`): metres, the car at (0, 0) pointing up, x to its
//! left, y to the back. The car is in its own lane, so the road's middle lies beside it.

use std::collections::HashSet;
use std::sync::Arc;

use crate::events::{self, Coming};
use crate::geo::{self, Frame, P, angle_diff, bearing, signed};
use crate::marks::{self, Marks};
use crate::matcher::Match;
use crate::memory::Memory;
use crate::net::{Edge, Net, Plan, Ref, edge};
use crate::pack::{Block, BlockPack, PointPack, RoadPack, ShopPack, SignPack, Way, nearness};

pub type Pt = [f32; 2];

const AHEAD_M: f64 = 150.0;
/// Followed this far for planning; only [`AHEAD_M`] of it is drawn.
const PLAN_AHEAD_M: f64 = 250.0;
const BACK_M: f64 = 50.0;
const LOAD_RADIUS_M: f64 = 320.0;
const SIDE_WITHIN_M: f64 = 60.0;
const SIDE_LENGTH_M: f64 = 30.0;
const MAX_SIDE_ROADS: usize = 8;
/// Every road this near is drawn, not only the likely route: at most this many points, nearest roads first.
const NETWORK_M: f64 = 300.0;
const MAX_NETWORK_PTS: usize = 6000;
/// "Turning" only counts when the car's heading is already this far off the road's own direction.
const TURN_LEAVE_DEG: f64 = 10.0;
const RING_DRAW_M: f32 = 200.0;

/// Level with a corner of the road, or with its end: a hair's breadth doesn't decide which piece a thing stands by.
const ROUNDING: f64 = 1e-6;
const SIGNS_OFF_M: f64 = 7.0;
const LIGHTS_OFF_M: f64 = 3.0;
/// Facing further off than this: for other traffic. (Most signs only have a compass quarter.)
const FACING_DEG: f64 = 60.0;
const SIGN_REPEAT_M: f64 = 20.0;
const MAX_SIGNS: usize = 8;
/// Lights this close together along the road are one junction.
const LIGHTS_GROUP_M: f64 = 25.0;
const MAX_LIGHTS: usize = 4;
/// A light this near a junction's point is mapped on the junction itself.
const ON_JUNCTION_M: f64 = 3.0;
const STOP_BEFORE_M: f64 = 2.0;

const BUILDINGS_M: f64 = 190.0;
const MAX_BUILDINGS: usize = 220;
const PARKING_M: f64 = 250.0;
const MAX_PARKING: usize = 80;
const LAND_M: f64 = 200.0;
const MAX_LAND: usize = 150;
const TREES_M: f64 = 80.0;
const MAX_TREES: usize = 100;
const TREE_CLEAR_M: f64 = 6.0;
const PLACES_M: f64 = 150.0;
const MAX_PLACES: usize = 40;
const PLACE_CLEAR_M: f64 = 7.0;

/// The maps there are; what is off or not downloaded is none.
pub struct Maps {
    pub roads: RoadPack,
    pub buildings: Option<BlockPack>,
    pub parking: Option<BlockPack>,
    pub land: Option<BlockPack>,
    pub lights: Option<PointPack>,
    pub markings: Option<PointPack>,
    pub trees: Option<PointPack>,
    pub cycle_paths: Option<RoadPack>,
    pub sidewalks: Option<RoadPack>,
    pub signs: Option<SignPack>,
    pub places: Option<ShopPack>,
    /// The lanes' paint wanted.
    pub marks: bool,
}

/// How a road is divided: from the map where it says so, else the Dutch usual for its class.
pub struct Profile {
    pub lanes: i32,
    /// In the car's direction.
    pub lanes_one_way: i32,
    pub lane_width: f64,
    /// The whole road (one-way: the carriageway).
    pub width: f64,
    /// The rightmost lane's middle, right of the road's.
    offset: f64,
}

pub fn profile(w: &Way) -> Profile {
    // Lanes each way, a lane's width and the whole width (0: lanes x width), per class.
    const USUAL: [(i32, f64, f64); 9] = [
        (2, 3.5, 0.0),
        (2, 3.5, 0.0),
        (1, 3.25, 0.0),
        (1, 3.0, 0.0),
        (1, 2.9, 0.0),
        (1, 2.5, 5.0),
        (1, 2.75, 5.5),
        (1, 2.25, 4.5),
        (1, 1.75, 3.5),
    ];
    const LINK_WIDTH_M: f64 = 4.0;
    // One lane of a road split by an island, kerb to kerb. Such a half often has the whole road's width.
    const HALF_WIDTH_M: f64 = 4.7;
    const LANE_FITS_DM: i32 = 25;
    let (each, lane, whole) = USUAL[usize::from(w.class.min(8))];
    let oneway = w.is_oneway();
    let slip = w.link && w.lanes == 0;
    let lanes = if w.lanes > 0 {
        w.lanes
    } else if slip {
        1
    } else if oneway {
        each
    } else {
        2 * each
    };
    let lanes_one_way = if oneway { lanes } else { (lanes / 2).max(1) };
    let half = oneway && lanes == 1 && (1..=5).contains(&w.class) && !w.link;
    // Measured where the road had fewer lanes than here (three in 3.4 m).
    let tight = lanes >= if oneway { 2 } else { 3 } && w.width_dm < lanes * LANE_FITS_DM;
    let width = if w.width_dm > 0 && !tight {
        (f64::from(w.width_dm) / 10.0).min(if half { HALF_WIDTH_M } else { f64::MAX })
    } else if slip {
        LINK_WIDTH_M
    } else if w.lanes == 0 && whole > 0.0 {
        whole / if oneway { 2.0 } else { 1.0 }
    } else {
        f64::from(lanes) * lane
    };
    let lane_width = (width / f64::from(lanes)).clamp(1.5, 4.2);
    // Two-way: lanes from the middle outwards; one-way: the carriageway lies centred on the line.
    let offset = if oneway {
        f64::from(lanes - 1) / 2.0 * lane_width
    } else {
        (f64::from(lanes_one_way) - 0.5) * lane_width
    };
    Profile {
        lanes,
        lanes_one_way,
        lane_width,
        width,
        offset,
    }
}

/// From metres east and north of the match to the car's own frame.
#[derive(Clone, Copy)]
pub struct Turn {
    sn: f64,
    cs: f64,
    /// The road's middle lies this far to the car's left.
    shift: f64,
}

impl Turn {
    /// A car heading `degrees` from north, the road's middle `shift` metres to its left.
    pub fn new(degrees: f64, shift: f64) -> Turn {
        let (sn, cs) = degrees.to_radians().sin_cos();
        Turn { sn, cs, shift }
    }
    pub fn pt(&self, p: P) -> Pt {
        let d = self.turned(p);
        [(d[0] + self.shift) as f32, d[1] as f32]
    }
    fn turned(&self, p: P) -> P {
        [
            -p[0] * self.cs + p[1] * self.sn,
            -(p[0] * self.sn + p[1] * self.cs),
        ]
    }
    fn dir(&self, d: P) -> Pt {
        self.turned(d).map(|x| x as f32)
    }
    fn pts(&self, line: &[P]) -> Vec<Pt> {
        line.iter().map(|p| self.pt(*p)).collect()
    }
}

/// A road round the car: a branch, a roundabout, or any other.
pub struct Road {
    pub points: Vec<Pt>,
    pub width: f32,
    pub lanes: i32,
    pub lanes_one_way: i32,
    pub oneway: bool,
    pub class: u8,
    pub link: bool,
    pub roundabout: bool,
    pub speed: i32,
    /// How far along its way it starts: its dashes stay put from one picture to the next.
    pub along: f32,
    /// 1 on a bridge, -1 in a tunnel.
    pub level: i32,
}

pub struct SideRoad {
    pub class: u8,
    pub width: f32,
    pub oneway: bool,
    /// From the junction on.
    pub points: Vec<Pt>,
    pub ahead: f32,
}

/// Something standing by the road ahead: the road's middle level with it, the road's direction there and how far on.
pub struct Beside {
    pub at: Pt,
    pub dir: Pt,
    pub ahead: f32,
}

pub struct Sign {
    pub beside: Beside,
    pub code: u8,
    pub value: i32,
    pub text: Option<Arc<str>>,
}

/// The first junction ahead: its point on the map, how far, and the heading the road arrives with.
#[derive(Clone, Copy)]
pub struct Junction {
    pub at: [i32; 2],
    pub ahead: f32,
    pub heading: f64,
}

pub struct Around {
    pub way: Arc<Way>,
    pub profile: Profile,
    /// The road's middle, rear to front; from `car` on it is ahead.
    pub centre: Vec<Pt>,
    pub car: usize,
    /// The road's middle lies this far to the car's left.
    pub offset: f32,
    /// How far left of the rightmost lane's middle the car is.
    pub lane_left: f32,
    /// The direction the picture points, degrees.
    pub heading: f64,
    /// Where it is, degrees.
    pub lat: f64,
    pub lon: f64,
    pub sides: Vec<SideRoad>,
    pub buildings: Vec<(Vec<Pt>, f32)>,
    pub lights: Vec<(Beside, u8)>,
    pub rings: Vec<Road>,
    pub junction: Option<Junction>,
    pub coming: Coming,
    pub network: Vec<Road>,
    pub parking: Vec<Vec<Pt>>,
    /// Water, green, wood.
    pub land: [Vec<Vec<Pt>>; 3],
    pub marks: Marks,
    pub signs: Vec<Sign>,
    /// Far to near.
    pub trees: Vec<Pt>,
    pub places: Vec<(Pt, u8, Arc<str>)>,
}

/// What else is known about the car.
#[derive(Default)]
pub struct Knows<'a> {
    pub heading: Option<f64>,
    /// The indicator: -1 left, 1 right.
    pub hint: i32,
    pub turning: i32,
    pub slowing: bool,
    /// The heading it drove onto the roundabout with, when it is on one.
    pub entry: Option<f64>,
    pub memory: Option<&'a Memory>,
    /// How far left of the rightmost lane it drives.
    pub lane_left: f64,
}

pub fn around(maps: &Maps, m: &Match, knows: &Knows) -> Around {
    let frame = Frame::new(m.lat, m.lon);
    let mut net = Net::new(maps.roads.near(m.lat, m.lon, LOAD_RADIUS_M), frame);
    let start = net.ways.iter().position(|w| w.id == m.way.id);
    let start = start.unwrap_or_else(|| net.add(m.way.clone()));

    // The picture points where the car does, if that agrees with the road.
    let agrees = |h: &f64| angle_diff(*h, m.bearing) <= 35.0;
    let heading = knows.heading.filter(agrees).unwrap_or(m.bearing);
    // A tight bend of the road itself turns the car just as much as leaving it does: that is no turn off it.
    let leaving = knows
        .heading
        .is_none_or(|h| signed(h - m.bearing) * f64::from(knows.turning) >= TURN_LEAVE_DEG);
    let mut plan = Plan {
        hint: knows.hint,
        entry: knows.entry,
        turning: if leaving { knows.turning } else { 0 },
        memory: knows.memory,
        slowing: knows.slowing,
        ..Plan::default()
    };
    let mut used = HashSet::from([(start, m.segment)]);
    let planned = net.walk(
        start,
        m.segment,
        m.forward,
        PLAN_AHEAD_M,
        &mut used,
        Some(&mut plan),
    );
    let ahead = clip(&planned.line, AHEAD_M);
    let behind = net.walk(start, m.segment, !m.forward, BACK_M, &mut used, None);

    let p = profile(&m.way);
    // Never off its own lanes.
    let lane_left = knows.lane_left.clamp(
        -p.lane_width / 2.0,
        (f64::from(p.lanes_one_way) - 0.5) * p.lane_width,
    );
    let (sn, cs) = heading.to_radians().sin_cos();
    let shift = p.offset - lane_left;
    let car = Turn { sn, cs, shift };

    let mut centre: Vec<Pt> = behind.line[1..].iter().rev().map(|p| car.pt(*p)).collect();
    let car_at = centre.len();
    centre.extend(ahead.iter().map(|p| car.pt(*p)));

    let lights = maps.lights.as_ref().map_or(vec![], |lights| {
        let stops = stops(&net, &planned.junctions);
        let near = lights.near(m.lat, m.lon, AHEAD_M + 30.0);
        let mut hits: Vec<(Hit, u8)> = near
            .iter()
            .filter_map(|l| {
                let hit = beside(&ahead, frame.e6(l.at), false)
                    .filter(|h| h.fits(p.width / 2.0 + LIGHTS_OFF_M, l.facing))?;
                // Mapped on the junction itself (common): the stop line stands before it.
                let stop = stops
                    .iter()
                    .find(|s| (s.0 - hit.along).abs() <= ON_JUNCTION_M);
                let hit = match stop {
                    Some(s) => {
                        let along = (hit.along - s.1).max(-5.0);
                        let (at, dir) = point_at(&ahead, along);
                        Hit {
                            along,
                            at,
                            dir,
                            ..hit
                        }
                    }
                    None => hit,
                };
                Some((hit, l.kind))
            })
            .collect();
        hits.sort_by(|a, b| a.0.along.total_cmp(&b.0.along));
        let mut last = f64::NEG_INFINITY;
        hits.retain(|h| {
            let keep = h.0.along - last >= LIGHTS_GROUP_M;
            if keep {
                last = h.0.along;
            }
            keep
        });
        hits.truncate(MAX_LIGHTS);
        hits.iter()
            .map(|(h, kind)| (h.beside(&car), *kind))
            .collect()
    });

    let limits: Vec<_> = planned
        .ways
        .iter()
        .map(|&(at, w)| (at, net.ways[w].max_speed))
        .collect();
    let ring = planned
        .ways
        .iter()
        .find(|&&(at, w)| at > 0.5 && net.ways[w].roundabout)
        .filter(|_| !m.way.roundabout)
        .map(|w| w.0);
    let lights_at: Vec<_> = lights
        .iter()
        .map(|l: &(Beside, u8)| l.0.ahead.into())
        .collect();

    Around {
        centre,
        car: car_at,
        offset: shift as f32,
        lane_left: lane_left as f32,
        heading,
        lat: m.lat,
        lon: m.lon,
        sides: side_roads(&net, &planned.junctions, &mut used, &car),
        buildings: buildings(maps.buildings.as_ref(), m, &frame, &car),
        coming: events::find(&planned.line, &limits, ring, &lights_at),
        lights,
        rings: rings(&net, &plan.visited, &car),
        junction: planned
            .junctions
            .iter()
            .find(|j| j.1 > 0.5 && net.ways_out(j.0) >= 3)
            .map(|&(at, d)| Junction {
                at,
                ahead: d as f32,
                heading: bearing(point_at(&ahead, d - 0.5).1),
            }),
        network: network(&net, &car),
        parking: blocks(maps.parking.as_ref(), m, PARKING_M)
            .take(MAX_PARKING)
            .map(|b| outline(&b, &frame, &car))
            .collect(),
        land: land(maps.land.as_ref(), m, &frame, &car),
        marks: marks::around(maps, m, &net, &car),
        signs: signs(maps.signs.as_ref(), m, &frame, &ahead, p.width, &car),
        trees: trees(maps.trees.as_ref(), m, &frame, &car),
        places: places(maps.places.as_ref(), m, &frame, &car),
        profile: p,
        way: m.way.clone(),
    }
}

/// At every point of the road just ahead, the other roads that touch it.
fn side_roads(
    net: &Net,
    junctions: &[([i32; 2], f64)],
    used: &mut HashSet<Edge>,
    car: &Turn,
) -> Vec<SideRoad> {
    let mut out = vec![];
    for &(key, ahead) in junctions {
        if ahead > SIDE_WITHIN_M || out.len() >= MAX_SIDE_ROADS {
            continue;
        }
        for &at in net.at(key) {
            for d in [1, -1] {
                if !net.has(at.way, at.vertex + d) || used.contains(&edge(at, d)) {
                    continue;
                }
                let line = net.piece(at, d, SIDE_LENGTH_M);
                if line.len() < 2 {
                    continue;
                }
                let w = &net.ways[at.way];
                out.push(SideRoad {
                    class: w.class,
                    width: profile(w).width as f32,
                    oneway: w.is_oneway(),
                    points: car.pts(&line),
                    ahead: ahead as f32,
                });
                used.insert(edge(at, d)); // the other end of a loop is the same road
                if out.len() >= MAX_SIDE_ROADS {
                    break;
                }
            }
        }
    }
    out
}

fn rings(net: &Net, visited: &[usize], car: &Turn) -> Vec<Road> {
    net.rings(visited)
        .into_iter()
        .map(|w| Road {
            points: car.pts(&net.lines[w]),
            width: profile(&net.ways[w]).width as f32,
            lanes: 0,
            lanes_one_way: 0,
            oneway: false,
            class: 6,
            link: false,
            roundabout: false,
            speed: 0,
            along: 0.0,
            level: 0,
        })
        .filter(|r| r.points.iter().any(|p| p[0].hypot(p[1]) < RING_DRAW_M))
        .collect()
}

/// Every road round the car, in pieces inside the circle, the nearest first.
fn network(net: &Net, car: &Turn) -> Vec<Road> {
    let mut order: Vec<(f64, usize)> = net
        .lines
        .iter()
        .map(|l| l.iter().map(|p| geo::len(*p)).fold(f64::MAX, f64::min))
        .enumerate()
        .map(|(w, d)| (d, w))
        .filter(|(d, _)| *d <= NETWORK_M + 50.0)
        .collect();
    order.sort_by_key(|(d, w)| nearness(*d, &net.ways[*w]));
    let mut out = vec![];
    let mut points = 0;
    for (_, w) in order {
        if points >= MAX_NETWORK_PTS {
            break;
        }
        let way = &net.ways[w];
        let p = profile(way);
        let line = &net.lines[w];
        let inside = |v: usize| geo::len(line[v]).min(geo::len(line[v + 1])) <= NETWORK_M;
        for (from, to) in runs(line.len(), inside) {
            points += to - from + 1;
            out.push(Road {
                points: car.pts(&line[from..=to]),
                width: p.width as f32,
                lanes: p.lanes,
                lanes_one_way: p.lanes_one_way,
                oneway: way.is_oneway(),
                class: way.class,
                link: way.link,
                roundabout: way.roundabout,
                speed: way.max_speed,
                along: line[..=from]
                    .windows(2)
                    .map(|s| (s[1][0] - s[0][0]).hypot(s[1][1] - s[0][1]))
                    .sum::<f64>() as f32,
                level: i32::from(way.bridge && !way.tunnel) - i32::from(way.tunnel),
            });
        }
    }
    out
}

/// A line's stretches (from each vertex to the next) that are in, joined: the first and last vertex of each run.
pub fn runs(vertices: usize, is_in: impl Fn(usize) -> bool) -> Vec<(usize, usize)> {
    let mut out: Vec<(usize, usize)> = vec![];
    for v in (0..vertices - 1).filter(|v| is_in(*v)) {
        match out.last_mut() {
            Some(r) if r.1 == v => r.1 = v + 1,
            _ => out.push((v, v + 1)),
        }
    }
    out
}

fn blocks(map: Option<&BlockPack>, m: &Match, radius: f64) -> impl Iterator<Item = Arc<Block>> {
    map.map_or(vec![], |b| b.near(m.lat, m.lon, radius))
        .into_iter()
}

fn outline(b: &Block, frame: &Frame, car: &Turn) -> Vec<Pt> {
    b.points.iter().map(|p| car.pt(frame.e6(*p))).collect()
}

fn buildings(map: Option<&BlockPack>, m: &Match, frame: &Frame, car: &Turn) -> Vec<(Vec<Pt>, f32)> {
    blocks(map, m, BUILDINGS_M)
        .filter(|b| {
            // Not those well behind, or far off to the side.
            let [x, y] = car.pt(frame.e6(b.centre));
            y <= 70.0 && x.abs() <= 150.0
        })
        .take(MAX_BUILDINGS)
        .map(|b| (outline(&b, frame, car), f32::from(b.height) / 2.0))
        .collect()
}

fn land(map: Option<&BlockPack>, m: &Match, frame: &Frame, car: &Turn) -> [Vec<Vec<Pt>>; 3] {
    let mut out: [Vec<Vec<Pt>>; 3] = Default::default();
    for b in blocks(map, m, LAND_M)
        .filter(|b| (1..=3).contains(&b.height))
        .take(MAX_LAND)
    {
        out[usize::from(b.height) - 1].push(outline(&b, frame, car));
    }
    out
}

fn trees(map: Option<&PointPack>, m: &Match, frame: &Frame, car: &Turn) -> Vec<Pt> {
    let near = map.map_or(vec![], |t| t.near(m.lat, m.lon, TREES_M));
    let mut all: Vec<(f32, Pt)> = near
        .iter()
        .map(|t| car.pt(frame.e6(t.at)))
        .map(|p| (from_car(p), p))
        .filter(|(d, _)| (TREE_CLEAR_M..=TREES_M).contains(d))
        .map(|(d, p)| (d as f32, p))
        .collect();
    all.sort_by(|a, b| a.0.total_cmp(&b.0));
    all.truncate(MAX_TREES);
    all.iter().rev().map(|t| t.1).collect()
}

fn from_car(p: Pt) -> f64 {
    f64::from(p[0]).hypot(f64::from(p[1]))
}

fn places(map: Option<&ShopPack>, m: &Match, frame: &Frame, car: &Turn) -> Vec<(Pt, u8, Arc<str>)> {
    let near = map.map_or(vec![], |p| p.near(m.lat, m.lon, PLACES_M));
    let mut all: Vec<_> = near
        .into_iter()
        .map(|s| (car.pt(frame.e6(s.at)), s.category, s.name))
        .filter(|s| (PLACE_CLEAR_M..=PLACES_M).contains(&from_car(s.0)))
        .collect();
    all.sort_by(|a, b| from_car(a.0).total_cmp(&from_car(b.0)));
    all.truncate(MAX_PLACES);
    all
}

/// Where a thing stands along the road ahead.
struct Hit {
    along: f64,
    off: f64,
    at: P,
    dir: P,
}

impl Hit {
    fn fits(&self, off: f64, facing: Option<f64>) -> bool {
        self.off <= off
            && (-5.0..=AHEAD_M + ROUNDING).contains(&self.along)
            && facing.is_none_or(|f| angle_diff(f, bearing(self.dir)) <= FACING_DEG)
    }
    fn beside(&self, car: &Turn) -> Beside {
        Beside {
            at: car.pt(self.at),
            dir: car.dir(self.dir),
            ahead: self.along as f32,
        }
    }
}

/// The point of the road nearest to `p`, from 5 m behind the car (just passed) on. `ends`: not what lies past its end.
fn beside(road: &[P], p: P, ends: bool) -> Option<Hit> {
    let mut best: Option<Hit> = None;
    let mut gone = 0.0;
    for (i, &[a, b]) in road.array_windows().enumerate() {
        let len = geo::dist(b, a);
        if len < 1e-6 {
            continue;
        }
        let u = geo::sub(b, a).map(|x| x / len);
        let raw = (p[0] - a[0]) * u[0] + (p[1] - a[1]) * u[1];
        let behind = i == 0 && raw < -5.0;
        let past = ends && i == road.len() - 2 && raw > len + 2.0;
        if !behind && !past {
            let t = raw.clamp(if i == 0 { -5.0 } else { 0.0 }, len);
            let at = [a[0] + u[0] * t, a[1] + u[1] * t];
            let off = geo::dist(p, at);
            if best.as_ref().is_none_or(|b| off < b.off - ROUNDING) {
                best = Some(Hit {
                    along: gone + t,
                    off,
                    at,
                    dir: u,
                });
            }
        }
        gone += len;
    }
    best
}

/// The junctions ahead (three or more ways out) and how far before each a stop line stands, clear of the widest road.
fn stops(net: &Net, junctions: &[([i32; 2], f64)]) -> Vec<(f64, f64)> {
    let widest = |key| {
        let half = |r: &Ref| profile(&net.ways[r.way]).width / 2.0;
        net.at(key).iter().map(half).fold(0.0, f64::max)
    };
    junctions
        .iter()
        .filter(|j| net.ways_out(j.0) >= 3)
        .map(|j| (j.1, (widest(j.0) + STOP_BEFORE_M).clamp(4.0, 12.0)))
        .collect()
}

fn signs(
    map: Option<&SignPack>,
    m: &Match,
    frame: &Frame,
    road: &[P],
    width: f64,
    car: &Turn,
) -> Vec<Sign> {
    let near = map.map_or(vec![], |s| s.near(m.lat, m.lon, AHEAD_M + 30.0));
    let mut hits: Vec<_> = near
        .into_iter()
        .filter_map(|s| {
            let hit = beside(road, frame.e6(s.at), true)?;
            hit.fits(width / 2.0 + SIGNS_OFF_M, Some(s.facing))
                .then_some((hit, s))
        })
        .collect();
    hits.sort_by(|a, b| a.0.along.total_cmp(&b.0.along));
    let mut out: Vec<Sign> = vec![];
    for (hit, s) in hits {
        // The same sign close by (both sides of a wide road) is one.
        let again = |o: &Sign| {
            (o.code, o.value, &o.text) == (s.code, s.value, &s.text)
                && hit.along - f64::from(o.beside.ahead) < SIGN_REPEAT_M
        };
        if out.len() < MAX_SIGNS && !out.iter().any(again) {
            out.push(Sign {
                beside: hit.beside(car),
                code: s.code,
                value: s.value,
                text: s.text,
            });
        }
    }
    out
}

/// The first `m` metres of a line.
fn clip(line: &[P], m: f64) -> Vec<P> {
    let mut out = vec![line[0]];
    let mut left = m;
    for &[a, b] in line.array_windows() {
        let len = geo::dist(b, a);
        if len >= left {
            if left > 1e-6 && len > 0.0 {
                out.push(geo::lerp(a, b, left / len));
            }
            return out;
        }
        out.push(b);
        left -= len;
    }
    out
}

/// The point `s` metres along a line (before its start: straight back) and the line's direction there.
fn point_at(line: &[P], s: f64) -> (P, P) {
    let mut left = s;
    let last = line.len().saturating_sub(2);
    for (i, &[a, b]) in line.array_windows().enumerate() {
        let len = geo::dist(b, a);
        if len < 1e-6 {
            continue;
        }
        let u = geo::sub(b, a).map(|x| x / len);
        if left <= len || i == last {
            let t = left.min(len);
            return ([a[0] + u[0] * t, a[1] + u[1] * t], u);
        }
        left -= len;
    }
    (line[0], [0.0, 1.0])
}

const SPLIT_NEAR_M: f64 = 15.0;
const SPLIT_OFF_M: f64 = 4.0;
const ON_OLD_ROUTE_M: f64 = 6.0;

/// Does the new route part from the old one right where the car is, while it is still on the old one? That is a fix that
/// landed on the junction itself: the route snaps the other way and back a second later. The tracker keeps the old one.
pub fn parts_near_car(old: &Around, new: &Around) -> bool {
    let frame = Frame::new(old.lat, old.lon);
    let moved = frame.at(new.lat, new.lon);
    let world = |r: &Around, from: usize| -> Vec<P> {
        let (sn, cs) = r.heading.to_radians().sin_cos();
        let back = |p: &Pt| {
            let (x, y) = (f64::from(p[0] - r.offset), f64::from(p[1]));
            [-cs * x - sn * y, sn * x - cs * y]
        };
        r.centre[from..].iter().map(back).collect()
    };
    let o = world(old, old.car.saturating_sub(1));
    let n: Vec<P> = world(new, new.car)
        .iter()
        .map(|p| [p[0] + moved[0], p[1] + moved[1]])
        .collect();
    if o.len() < 2 || n.len() < 2 {
        return false;
    }
    let off = |p: P| {
        let each = o.array_windows().map(|&[a, b]| geo::nearest(a, b, p).1);
        each.fold(f64::MAX, f64::min)
    };
    if off(n[0]) > ON_OLD_ROUTE_M {
        return false; // the car is somewhere else
    }
    let near = SPLIT_NEAR_M + SPLIT_OFF_M * 2.0;
    let mut along = 0.0;
    for &[a, b] in n.array_windows() {
        along += geo::dist(b, a);
        if along > near {
            return false;
        }
        if off(b) > SPLIT_OFF_M {
            return true;
        }
    }
    false
}
