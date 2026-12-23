//! The ground round the car as it really is ([`SurfacePack`]), as the records the scene draws
//! (`render::picture::Picture::read`): what is paved, and the kerb or line along every road's edge.

use crate::ahead::Turn;
use crate::geo::{self, Frame};
use std::sync::Arc;

use crate::pack::{BRICK, CYCLE, ISLAND, ROAD, Surface, SurfacePack};

/// As far as roads show at all (m).
const RADIUS_M: f64 = 170.0;
/// Without a road this close the map has nothing here: abroad, or on somebody's own ground.
const HERE_M: f64 = 30.0;
/// A painted cycle lane has its near side about this close to the path it stands for (m).
const BESIDE_M: f64 = 1.2;
/// The car is moved sideways no further than this (m); all of it is within `CAR_M` of its middle then.
const ASIDE_M: f32 = 2.0;
const CAR_M: f32 = 6.0;
/// Giving way settles with this time constant (s); back it goes at this many m/s.
const GIVE_WAY_S: f32 = 0.4;
const BACK_MS: f32 = 0.1;
/// A pole is moved no further than this (m).
const POLE_M: f32 = 8.0;
/// Record kinds: a stroke with cut ends, an area.
const STROKE: f32 = 0.0;
const AREA: f32 = 2.0;
/// What lies beside the roads, in drawing order: pavement, driveways, parking, cycle paths, islands.
const BESIDE: [u8; 5] = [4, 6, 5, CYCLE, ISLAND];
/// How a road's edge looks, by its number in the map: its outside and inside (m into the road), dash and gap.
const EDGES: [[f32; 4]; 4] = [
    [-0.15, 0.0, 0.0, 0.0], // a kerb, outside it
    [0.2, 0.35, 0.0, 0.0],  // 90 km/h and more
    [0.2, 0.35, 3.0, 3.0],  // 70 and 80
    [0.2, 0.35, 1.0, 3.0],  // 60
];

/// The parts of [`Ground::records`], in drawing order.
pub const THE_OTHERS: f32 = 0.0;
pub const ROADS: f32 = 1.0;
pub const THE_REST: f32 = 2.0;

/// What is paved round one place, in a car's own frame (m: x to its left, y to the back).
pub struct Ground {
    all: Vec<(Arc<Surface>, Vec<[f32; 2]>)>,
}

impl Ground {
    /// Round a place, for a car heading `degrees` from north with the road's middle `shift` metres to its left. None
    /// where the map knows no road.
    pub fn new(
        map: &SurfacePack,
        [lat, lon]: [f64; 2],
        degrees: f64,
        shift: f64,
    ) -> Option<Ground> {
        let frame = Frame::new(lat, lon);
        let turn = Turn::new(degrees, shift);
        let near = map.near(lat, lon, RADIUS_M);
        near.iter()
            .any(|s| s.kind <= BRICK && close(s, &frame))
            .then(|| Ground {
                all: near
                    .into_iter()
                    .map(|s| {
                        let points = s.points.iter().map(|p| turn.pt(frame.e6(*p))).collect();
                        (s, points)
                    })
                    .collect(),
            })
    }

    /// One part of it as the scene's records: what goes over or under the car's road, whole, for that lies under it here;
    /// the roads of its own level ([`ROADS`]); and what lies beside those ([`THE_REST`]). `level`: which one the car is on (-1, 0, 1).
    /// `inks`: the colour of each kind (1..=7, at its own place; below 0 = not wanted), then of the kerb and the lines.
    pub fn records(&self, part: f32, level: f32, inks: &[f32]) -> Vec<f32> {
        let Some(inks) = inks.first_chunk::<10>() else {
            return vec![];
        };
        let mut out = Vec::with_capacity(16_384);
        let others = part == THE_OTHERS;
        for l in [-1, 0, 1] {
            if (f32::from(l) == level) == others {
                continue;
            }
            if others || part == ROADS {
                self.areas(l, &[ROAD, BRICK], inks, &mut out);
            }
            if others || part == THE_REST {
                self.areas(l, &BESIDE, inks, &mut out);
                self.edges(l, inks, &mut out);
            }
        }
        out
    }

    fn areas(&self, level: i8, kinds: &[u8], inks: &[f32; 10], out: &mut Vec<f32>) {
        for kind in kinds {
            let ink = inks[usize::from(*kind)];
            for (_, points) in self
                .all
                .iter()
                .filter(|(s, _)| ink >= 0.0 && s.level == level && s.kind == *kind)
            {
                put(out, ink, [0.0; 4], AREA, points);
            }
        }
    }

    /// The kerbs and lines along the roads.
    fn edges(&self, level: i8, inks: &[f32; 10], out: &mut Vec<f32>) {
        for (s, points) in self.all.iter().filter(|(s, _)| s.level == level) {
            let mut from = 0;
            for &(sides, edge) in &s.edges {
                let to = from + sides as usize;
                let look = usize::from(edge).checked_sub(1).and_then(|e| EDGES.get(e));
                if let Some(&look) = look {
                    let side: Vec<[f32; 2]> =
                        (from..=to).map(|i| points[i % points.len()]).collect();
                    put(
                        out,
                        if edge == 1 { inks[8] } else { inks[9] },
                        look,
                        STROKE,
                        &side,
                    );
                }
                from = to;
            }
        }
    }

    /// The car's next place sideways, m to the left of where the app has it: the maps the app matches it to can lie a metre
    /// beside the real road. As one drives: it stays where that is clear, gives way at `most` metres a frame, and is
    /// back only slowly. (Looking ahead was tried: hardly less off the road, half as much wandering again.) `at`: from the car's place to this ground's; `dt`: the frame (s).
    pub fn steer(&self, now: f32, most: f32, dt: f32, at: impl Fn(f32, f32) -> (f32, f32)) -> f32 {
        let home = now - now.clamp(-BACK_MS * dt, BACK_MS * dt);
        match self.aside(now, &at) {
            Some(d) if (d - now).abs() > 0.05 => {
                now + ((d - now) * (1.0 - (-dt / GIVE_WAY_S).exp())).clamp(-most, most)
            }
            Some(_) if most > 0.0 && self.aside(home, &at) == Some(home) => home,
            _ => now,
        }
    }

    /// The place nearest to `now` where the car stands on the road with all its wheels. None where that is further than
    /// [`ASIDE_M`] from where the app has it, or where one drives over something else (a cycle crossing, a raised exit).
    pub fn aside(&self, now: f32, at: impl Fn(f32, f32) -> (f32, f32)) -> Option<f32> {
        let (x, y) = at(0.0, 0.0);
        let roads = self.near([x, y], CAR_M, BRICK);
        let stands = |aside: f32, half: f32| {
            [-2.0, -0.7, 0.7, 2.0].iter().all(|&y| {
                [-half, 0.0, half].iter().all(|&x| {
                    let (x, y) = at(x + aside, y);
                    roads.iter().any(|r| inside(r, [x, y]))
                })
            })
        };
        // Clear of the kerb as one drives; between two close ones as well as it goes.
        let step = 0.1;
        [1.4, 1.0].iter().find_map(|&half| {
            (0..=(2.0 * ASIDE_M / step) as i32)
                .flat_map(|i| [i, -i])
                .map(|i| now + i as f32 * step)
                .find(|&d| d.abs() <= ASIDE_M && stands(d, half))
        })
    }

    /// Where a pole that would stand on a road or a cycle path stands instead: at the nearest spot beside it.
    pub fn beside(&self, pole: [f32; 2]) -> [f32; 2] {
        let roads = self.near(pole, POLE_M + 1.0, CYCLE);
        let clear = |p| !roads.iter().any(|r| inside(r, p));
        if clear(pole) {
            return pole;
        }
        let round = |r: f32| {
            (0..16).map(move |i| {
                let (s, c) = (i as f32 * std::f32::consts::PI / 8.0).sin_cos();
                [pole[0] + r * c, pole[1] + r * s]
            })
        };
        (1..=(POLE_M / 0.25) as i32)
            .flat_map(|i| {
                let r = i as f32 * 0.25;
                round(r).zip(round(r + 0.5))
            })
            .find(|&(edge, spot)| clear(edge) && clear(spot))
            .map_or(pole, |(_, spot)| spot)
    }

    /// The outlines of the kinds up to `last` that come within `r` metres.
    fn near(&self, [x, y]: [f32; 2], r: f32, last: u8) -> Vec<&[[f32; 2]]> {
        let within = |p: &[[f32; 2]], k: usize, c: f32| {
            p.iter().any(|q| q[k] > c - r) && p.iter().any(|q| q[k] < c + r)
        };
        self.all
            .iter()
            .filter(|(s, p)| s.kind <= last && within(p, 0, x) && within(p, 1, y))
            .map(|(_, p)| p.as_slice())
            .collect()
    }

    /// Does a real cycle path run along most of this strip (one side of it is near then)? Then the strip is that path, from another map.
    pub fn is_cycle_path(&self, strip: &[f32]) -> bool {
        let paths = || self.all.iter().filter(|(s, _)| s.kind == CYCLE);
        let points = strip.chunks_exact(2);
        let beside = points.clone().filter(|p| {
            let p = [f64::from(p[0]), f64::from(p[1])];
            paths().any(|(_, line)| {
                (0..line.len()).any(|i| {
                    let [a, b] = [line[i], line[(i + 1) % line.len()]].map(|q| q.map(f64::from));
                    geo::nearest(a, b, p).1 < BESIDE_M
                })
            })
        });
        5 * beside.count() > 2 * points.len()
    }
}

fn put(out: &mut Vec<f32>, ink: f32, edge: [f32; 4], kind: f32, points: &[[f32; 2]]) {
    let [right, left, dash, gap] = edge;
    out.extend([ink, left, right, dash, gap, kind, 0.0, points.len() as f32]);
    out.extend(points.iter().flatten());
}

/// Does it come within [`HERE_M`] of the frame's middle, or lie round it?
fn close(s: &Surface, frame: &Frame) -> bool {
    let p: Vec<_> = s.points.iter().map(|p| frame.e6(*p)).collect();
    (0..p.len()).any(|i| geo::nearest(p[i], p[(i + 1) % p.len()], [0.0, 0.0]).1 <= HERE_M)
        || inside(
            &p.iter().map(|q| q.map(|x| x as f32)).collect::<Vec<_>>(),
            [0.0; 2],
        )
}

fn inside(outline: &[[f32; 2]], [x, y]: [f32; 2]) -> bool {
    let mut last = outline[outline.len() - 1];
    let mut odd = false;
    for &p in outline {
        if (p[1] > y) != (last[1] > y)
            && x < p[0] + (y - p[1]) * (last[0] - p[0]) / (last[1] - p[1])
        {
            odd = !odd;
        }
        last = p;
    }
    odd
}

#[cfg(test)]
mod tests {
    use super::*;

    const TEST: &str = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../core/src/test/resources/surfaces-test.bin"
    );
    /// The invented scene of `tools/roads/test/make_surfaces_test.py`, seen from (x east, y north) of its middle, heading
    /// east: ahead (-y) is east, left (+x) is north.
    fn ground(x: f64, y: f64) -> Option<Ground> {
        let map = SurfacePack::open(TEST.as_ref()).unwrap();
        let (lat, lon) = Frame::new(52.0050, 5.0071).degrees([x, y]);
        Ground::new(&map, [lat, lon], 90.0, 0.0)
    }
    const INKS: [f32; 10] = [-1.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0];
    /// (ink, kind, points) of each record.
    fn read(data: &[f32]) -> Vec<(f32, f32, Vec<[f32; 2]>)> {
        let mut out = vec![];
        let mut rest = data;
        while !rest.is_empty() {
            let (head, tail) = rest.split_at(8);
            let (p, next) = tail.split_at(2 * head[7] as usize);
            out.push((
                head[0],
                head[5],
                p.chunks(2).map(|c| [c[0], c[1]]).collect(),
            ));
            rest = next;
        }
        out
    }

    #[test]
    fn roads_first_then_what_lies_beside_them_and_their_kerbs() {
        let g = ground(-200.0, 0.0).unwrap();
        let roads = read(&g.records(ROADS, 0.0, &INKS));
        // The whole width of it, half a metre to the south (right) of the old map's line.
        let all = || roads.iter().flat_map(|r| &r.2);
        assert!(roads.iter().all(|r| r.0 == 1.0 && r.1 == AREA));
        let [right, left] = [f32::min, f32::max].map(|f| all().map(|p| p[0]).fold(0.0, f));
        assert!(
            (right + 4.0).abs() < 0.2 && (left - 3.0).abs() < 0.2,
            "{right} {left}"
        );
        let rest = read(&g.records(THE_REST, 0.0, &INKS));
        for ink in [3.0, 4.0, 5.0, 7.0, 8.0] {
            assert!(rest.iter().any(|r| r.0 == ink), "nothing in colour {ink}");
        }
        // No kerb where the road goes on: into its next piece, the parking bay or the bridge (from x = -100).
        let across = |p: &[[f32; 2]]| {
            let mut sides = p.windows(2);
            sides.any(|s| (s[0][0] - s[1][0]).abs() > 2.5 && (-130.0..100.0).contains(&s[0][1]))
        };
        assert!(!rest.iter().any(|r| r.0 == 8.0 && across(&r.2)));
    }

    /// At x = -350 a road with a pavement goes over ours: seen from ours it lies under it, kerbs and all; from up there ours does.
    #[test]
    fn only_the_roads_on_the_cars_own_level_lie_on_top() {
        let g = ground(-350.0, 0.0).unwrap();
        // In drawing order: is this record (part of) the road over ours, or what lies along it?
        let across = |part: f32, level: f32| -> Vec<(f32, bool)> {
            let of = |p: &[[f32; 2]]| p.iter().any(|q| q[0].abs() > 12.0);
            read(&g.records(part, level, &INKS))
                .iter()
                .map(|r| (r.0, of(&r.2)))
                .collect()
        };
        let others = across(THE_OTHERS, 0.0);
        for ink in [1.0, 4.0, 8.0] {
            assert!(others.contains(&(ink, true)), "all of it is there: {ink}");
        }
        for part in [ROADS, THE_REST] {
            assert!(
                across(part, 0.0).iter().all(|r| !r.1),
                "and nothing of it over our road"
            );
            assert!(
                across(part, 1.0).iter().any(|r| r.1),
                "on the bridge it is ours"
            );
        }
    }

    #[test]
    fn what_is_switched_off_is_not_there() {
        let g = ground(-200.0, 0.0).unwrap();
        let mut inks = INKS;
        inks[4] = -1.0;
        assert!(
            read(&g.records(THE_REST, 0.0, &inks))
                .iter()
                .all(|r| r.0 != -1.0 && r.0 != 4.0)
        );
        assert!(g.records(THE_REST, 0.0, &[1.0]).is_empty());
    }

    #[test]
    fn no_ground_where_the_map_has_no_road() {
        assert!(ground(-200.0, 90.0).is_none());
        assert!(ground(5000.0, 0.0).is_none());
    }

    #[test]
    fn the_car_stands_beside_an_island_not_on_it() {
        // Level with the paved island (y -1..1), a metre and a half south of the line: half on it.
        let at = |aside: f32| move |x: f32, y: f32| (x + aside, y);
        let g = ground(-295.0, 0.0).unwrap();
        let d = g.aside(0.0, at(-1.5)).unwrap();
        assert!((d + 0.9).abs() < 0.15, "{d}");
        // In the middle of a free road: stay. Off the road altogether, too far: no answer.
        assert_eq!(ground(-200.0, 0.0).unwrap().aside(0.0, at(0.0)), Some(0.0));
        assert_eq!(g.aside(0.0, at(12.0)), None);
    }

    #[test]
    fn it_gives_way_calmly_and_stays_while_it_is_clear() {
        // Driving 75 m east along the line at 10 m/s, past the paved island, 60 frames a second.
        let g = ground(-330.0, 0.0).unwrap();
        let (mut d, mut turns, mut way) = (0.0, 0, 0.0);
        for frame in 0..450 {
            let y = -(frame as f32) / 6.0;
            let new = g.steer(d, 1.0 / 60.0, 1.0 / 60.0, |x, v| (x - 1.9, v + y));
            let step: f32 = new - d;
            assert!(step.abs() < 0.0168, "{step} at {y}");
            if step * way < 0.0 {
                turns += 1;
            }
            if step != 0.0 {
                way = step;
            }
            d = new;
            // Beside the island (30 to 40 m on), once it had the time.
            if (35.0..38.0).contains(&-y) {
                assert!((-0.6..-0.4).contains(&d), "{d} at {y}");
            }
        }
        assert_eq!(turns, 1, "aside and back");
        assert!(d > -0.2, "on its way back: {d}");
        assert_eq!(
            g.steer(-0.5, 0.0, 0.1, |x, y| (x, y)),
            -0.5,
            "standing still"
        );
    }

    #[test]
    fn a_pole_steps_off_the_road() {
        let g = ground(-200.0, 0.0).unwrap();
        // North of the middle it goes to the pavement, further north it stays.
        let [x, y] = g.beside([2.0, -30.0]);
        assert!((3.0..4.2).contains(&x) && (y + 30.0).abs() < 1.0, "{x} {y}");
        assert_eq!(g.beside([4.0, -30.0]), [4.0, -30.0]);
    }

    #[test]
    fn a_cycle_lane_beside_the_real_path_is_that_path() {
        let g = ground(-300.0, 0.0).unwrap();
        let strip = |x: f32| [x, 20.0, x, -20.0, x - 1.5, -20.0, x - 1.5, 20.0];
        assert!(g.is_cycle_path(&strip(-5.5)));
        assert!(!g.is_cycle_path(&strip(-1.0)));
    }

    #[test]
    fn a_damaged_map_is_no_map_and_never_a_crash() {
        let good = std::fs::read(TEST).unwrap();
        let file = std::env::temp_dir().join("surfaces-damaged.bin");
        for i in 0..good.len() {
            for new in [0, 0xFF, good[i] ^ 1] {
                let mut bad = good.clone();
                bad[i] = new;
                std::fs::write(&file, bad).unwrap();
                if let Some(map) = SurfacePack::open(&file) {
                    let g = Ground::new(&map, [52.0050, 5.0042], 90.0, 0.0);
                    if let Some(g) = g {
                        g.records(ROADS, 0.0, &INKS);
                        g.records(THE_REST, 0.0, &INKS);
                        g.aside(0.0, |x, y| (x, y));
                    }
                }
            }
        }
    }
}
