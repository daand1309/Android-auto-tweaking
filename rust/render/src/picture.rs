//! One map picture as the app sends it, made ready to draw: the flat ground as triangles, the houses and the trees.
//! Plain work without OpenGL, so a thread of its own can do it.

use crate::boards::Board;
use crate::houses::Houses;
use crate::strokes::{self, Vertex};
use engine::surface::Ground;

/// What a record is (its sixth number): a stroke with cut (0) or round (1) ends, or one of these.
const AREA: f32 = 2.0;
const HOUSE: f32 = 3.0;
const TREES: f32 = 4.0;
/// An area along a road (a cycle lane): its bends rounded as the road's are. Its left edge above 0: only where no real
/// cycle path is ([`Ground::is_cycle_path`]).
const LANE: f32 = 5.0;
/// Something upright ([`Board::read`]): on a pole or not, the middle's height, a name or not; its points: where it stands,
/// half its size, its drawing and how far it shows, pixels a metre at least and at most.
const BOARD: f32 = 6.0;
/// "This part (its first number) of the real surfaces goes here", in place of the next so many records (its second); its
/// third is the level the car is on, its points are the colours ([`Ground::records`]).
const SURFACES: f32 = 7.0;
const HEADER: usize = 8;

#[derive(Default)]
pub struct Picture {
    pub ground: Vec<Vertex>,
    pub order: Vec<u32>,
    pub houses: Houses,
    pub trees: Vec<[f32; 2]>,
    pub boards: Vec<Board>,
    /// Which way its "ahead" (-y) points: radians clockwise from north.
    pub heading: f32,
    /// The real surfaces it is made of, where a map has them.
    pub real: Option<Ground>,
}

impl Picture {
    /// The app's records, one after the other, in drawing order: colour, left edge, right edge (m, positive = left), dash,
    /// gap, kind, metres along at the first point, number of points, then the points as x, y (metres round the car: x to
    /// its left, y to the back). An area's points are its outline; so are a house's, whose left edge is its height; each
    /// point of a trees record is a tree. A damaged record ends the list; nothing panics.
    /// `real`: the real surfaces round the same place, where a map has them.
    pub fn read(data: &[f32], heading: f32, real: Option<Ground>) -> Picture {
        let mut p = Picture {
            heading,
            ..Picture::default()
        };
        p.add(data, real.as_ref());
        p.real = real;
        p
    }

    fn add(&mut self, data: &[f32], real: Option<&Ground>) {
        let p = self;
        let mut skip = 0.0;
        let mut rest = data;
        while rest.len() >= HEADER {
            let (h, tail) = rest.split_at(HEADER);
            let n = h[7];
            if !(h.iter().all(|x| x.is_finite()) && (0.0..100_000.0).contains(&n)) {
                break;
            }
            let n = n as usize;
            if tail.len() < 2 * n {
                break;
            }
            let (pts, next) = tail.split_at(2 * n);
            rest = next;
            if skip > 0.0 {
                skip -= 1.0;
                continue;
            }
            if pts.iter().any(|x| !x.is_finite()) {
                continue;
            }
            match h[5] {
                SURFACES => {
                    if let Some(real) = real {
                        p.add(&real.records(h[0], h[2], pts), None);
                        skip = h[1];
                    }
                }
                AREA => p.area(h[0], outline(pts)),
                LANE if h[1] > 0.0 && real.is_some_and(|r| r.is_cycle_path(pts)) => {}
                LANE => p.area(h[0], bends_rounded(&outline(pts))),
                HOUSE => p.houses.add(outline(pts), h[1]),
                BOARD => {
                    if let Some(mut b) = Board::read(h[0], h[1], h[2], pts) {
                        if let (true, Some(real)) = (b.pole, real) {
                            b.at = real.beside(b.at);
                        }
                        p.boards.push(b);
                    }
                }
                TREES => p.trees.extend(pts.chunks_exact(2).map(|c| [c[0], c[1]])),
                _ => strokes::stroke(h, pts, &mut p.ground, &mut p.order),
            }
        }
    }

    /// A filled outline: vertices that are far inside a very wide stroke, so the same shader paints it whole.
    fn area(&mut self, colour: f32, ring: Vec<[f32; 2]>) {
        let first = self.ground.len() as u32;
        self.order
            .extend(triangles(&ring).into_iter().map(|i| first + i));
        self.ground.extend(ring.iter().map(|&at| Vertex {
            at,
            half: 1000.0,
            colour,
            ..Vertex::default()
        }));
    }
}

/// Anticlockwise (seen from above), without points on top of each other.
fn outline(pts: &[f32]) -> Vec<[f32; 2]> {
    let mut p: Vec<[f32; 2]> = Vec::with_capacity(pts.len() / 2);
    let near = |a: [f32; 2], b: [f32; 2]| (a[0] - b[0]).hypot(a[1] - b[1]) < 0.01;
    for c in pts.chunks_exact(2) {
        if p.last().is_none_or(|&l| !near(l, [c[0], c[1]])) {
            p.push([c[0], c[1]]);
        }
    }
    while p.len() > 1 && near(p[0], p[p.len() - 1]) {
        p.pop();
    }
    let area: f32 = (0..p.len())
        .map(|i| {
            let (a, b) = (p[i], p[(i + 1) % p.len()]);
            a[0] * b[1] - b[0] * a[1]
        })
        .sum();
    if area < 0.0 {
        p.reverse();
    }
    p
}

/// The corners at its ends (square) stay.
fn bends_rounded(p: &[[f32; 2]]) -> Vec<[f32; 2]> {
    let n = p.len();
    let at = |i: usize| [p[i % n][0], p[i % n][1], 0.0];
    let mut out = Vec::with_capacity(3 * n);
    for i in 0..n {
        strokes::corner(at(i + n - 1), at(i), at(i + 1), 1.2, &mut out);
    }
    out.into_iter().map(|q| [q[0], q[1]]).collect()
}

/// Cuts an anticlockwise outline into triangles, ear by ear. One that crosses itself still gives something close.
pub(crate) fn triangles(p: &[[f32; 2]]) -> Vec<u32> {
    let n = p.len();
    if n < 3 {
        return Vec::new();
    }
    let cross = |a: usize, b: usize, c: usize| {
        (p[b][0] - p[a][0]) * (p[c][1] - p[a][1]) - (p[b][1] - p[a][1]) * (p[c][0] - p[a][0])
    };
    let mut before: Vec<usize> = (0..n).map(|i| (i + n - 1) % n).collect();
    let mut after: Vec<usize> = (0..n).map(|i| (i + 1) % n).collect();
    // Only a corner that points inwards can lie in another's ear.
    let mut inward: Vec<usize> = (0..n)
        .filter(|&i| cross(before[i], i, after[i]) <= 0.0)
        .collect();
    let mut out = Vec::with_capacity((n - 2) * 3);
    let (mut at, mut left, mut tried) = (0, n, 0);
    while left > 3 {
        let (a, c) = (before[at], after[at]);
        let ear = cross(a, at, c) > 0.0
            && !inward.iter().any(|&o| {
                o != a
                    && o != at
                    && o != c
                    && cross(a, at, o) >= 0.0
                    && cross(at, c, o) >= 0.0
                    && cross(c, a, o) >= 0.0
            });
        // Round once without finding one: the outline touches or crosses itself. Cut here anyway.
        if ear || tried > left {
            if cross(a, at, c) > 0.0 {
                out.extend([a as u32, at as u32, c as u32]);
            }
            (after[a], before[c]) = (c, a);
            left -= 1;
            tried = 0;
            inward.retain(|&o| {
                o != at && ((o != a && o != c) || cross(before[o], o, after[o]) <= 0.0)
            });
            at = c;
        } else {
            tried += 1;
            at = c;
        }
    }
    let (a, c) = (before[at], after[at]);
    if cross(a, at, c) > 0.0 {
        out.extend([a as u32, at as u32, c as u32]);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(kind: f32, left: f32, pts: &[f32]) -> Vec<f32> {
        let mut r = vec![5.0, left, 0.0, 0.0, 0.0, kind, 0.0, (pts.len() / 2) as f32];
        r.extend_from_slice(pts);
        r
    }

    fn covered(p: &[[f32; 2]], t: &[u32]) -> f32 {
        t.chunks_exact(3)
            .map(|t| {
                let [a, b, c] = [p[t[0] as usize], p[t[1] as usize], p[t[2] as usize]];
                let s = ((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])) / 2.0;
                assert!(s > 0.0, "every triangle the same way round");
                s
            })
            .sum()
    }

    // A comb: five teeth of 1 x 4 m on a back of 9 x 1 m = 29 m2, given clockwise.
    fn comb() -> Vec<f32> {
        let mut p = vec![0.0, 0.0];
        for k in 0..5 {
            let x = 2.0 * k as f32;
            p.extend([x, 5.0, x + 1.0, 5.0]);
            if k < 4 {
                p.extend([x + 1.0, 1.0, x + 2.0, 1.0]);
            }
        }
        p.extend([9.0, 0.0]);
        p
    }

    #[test]
    fn an_area_is_covered_exactly_once() {
        let ring = outline(&comb());
        let t = triangles(&ring);
        assert_eq!(t.len(), (ring.len() - 2) * 3);
        assert!((covered(&ring, &t) - 29.0).abs() < 1e-3);
    }

    #[test]
    fn a_big_lake_is_quick_and_whole() {
        let n = 3000;
        let ring: Vec<f32> = (0..n)
            .flat_map(|i| {
                let a = i as f32 / n as f32 * std::f32::consts::TAU;
                let r = 100.0 + 8.0 * (a * 90.0).sin();
                [r * a.cos(), r * a.sin()]
            })
            .collect();
        let ring = outline(&ring);
        let exact: f32 = (0..ring.len())
            .map(|i| {
                let (a, b) = (ring[i], ring[(i + 1) % ring.len()]);
                (a[0] * b[1] - b[0] * a[1]) / 2.0
            })
            .sum();
        let start = std::time::Instant::now();
        let t = triangles(&ring);
        assert!((covered(&ring, &t) / exact - 1.0).abs() < 1e-3);
        assert!(start.elapsed().as_millis() < 500, "{:?}", start.elapsed());
    }

    #[test]
    fn a_cycle_lane_follows_the_roads_rounded_bend() {
        // 2 m wide, 40 m ahead and then 40 m on, 45 degrees to the right.
        let (c, s) = (0.70710677, 0.70710677);
        let line = [[0.0, 0.0], [0.0, -40.0], [-40.0 * s, -40.0 - 40.0 * c]];
        let road: Vec<f32> = line.concat();
        let side = |x: f32| {
            [
                [x, 0.0],
                [x, -40.0 - x * 0.41421357],
                [line[2][0] + x * c, line[2][1] - x * s],
            ]
        };
        let mut lane = side(3.0).to_vec();
        lane.extend(side(1.0).iter().rev());
        let mut r = vec![5.0, 3.0, 1.0, 0.0, 0.0, 0.0, 0.0, 3.0];
        r.extend(road);
        let on_road = Picture::read(&r, 0.0, None);
        let lane = bends_rounded(&outline(&lane.concat()));
        assert!(lane.len() > 10);
        // Every point of it lies on an edge of the same strip of the road.
        let edges: Vec<[f32; 2]> = on_road
            .ground
            .iter()
            .map(|v| [0, 1].map(|k| v.at[k] + v.across[k] * v.side * v.half))
            .collect();
        let mut most = 0.0f32;
        for q in &lane {
            let off = (2..edges.len())
                .map(|i| {
                    let (a, b) = (edges[i - 2], edges[i]);
                    let (vx, vy) = (b[0] - a[0], b[1] - a[1]);
                    let t = (((q[0] - a[0]) * vx + (q[1] - a[1]) * vy)
                        / (vx * vx + vy * vy).max(1e-9))
                    .clamp(0.0, 1.0);
                    (a[0] + vx * t - q[0]).hypot(a[1] + vy * t - q[1])
                })
                .fold(f32::MAX, f32::min);
            most = most.max(off);
        }
        // The bend's own geometry gives 3 m * (1 / cos 22.5 - 1) = 0.25 m at its outer edge.
        assert!(most < 0.27, "{most} m off the road's own line");
    }

    #[test]
    fn an_outline_that_crosses_itself_ends() {
        let bow = outline(&[0.0, 0.0, 10.0, 10.0, 10.0, 0.0, 0.0, 10.0]);
        assert!(triangles(&bow).len() <= 6);
        assert!(triangles(&outline(&[1.0, 1.0, 1.0, 1.0, 1.0, 1.0])).is_empty());
    }

    #[test]
    fn every_kind_lands_where_it_belongs() {
        let mut all = record(2.0, 0.0, &comb());
        all.extend(record(
            3.0,
            7.5,
            &[0.0, 0.0, 10.0, 0.0, 10.0, 8.0, 0.0, 8.0],
        ));
        all.extend(record(4.0, 0.0, &[1.0, 2.0, 3.0, 4.0]));
        all.extend(record(4.0, 0.0, &[f32::NAN, 2.0]));
        let mut cut = all.clone();
        cut.extend([5.0, 1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 500.0, 1.0]);
        let p = Picture::read(&cut, 1.5, None);
        assert!(p.ground.iter().all(|v| v.colour == 5.0 && v.side == 0.0));
        assert_eq!((p.houses.all.len(), p.houses.all[0].height), (1, 7.5));
        assert_eq!(p.trees, [[1.0, 2.0], [3.0, 4.0]]);
        assert_eq!(p.heading, 1.5);
    }
}
