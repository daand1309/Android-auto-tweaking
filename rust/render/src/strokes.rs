//! Roads and lines as triangles. Everything flat on the ground is a stroke: a line with a left and a right edge.
//! The width is given to the shader with each point, so a thin line far away fades instead of flickering.

/// One corner of the mesh, as the shader reads it.
#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Vertex {
    /// On the stroke's own middle line (m).
    pub at: [f32; 2],
    /// Across (towards the left edge; longer than 1 in a bend, so the width stays right).
    pub across: [f32; 2],
    /// Along, away from the stroke, at a round end; else 0.
    pub out: [f32; 2],
    /// Which side (-1, 1) and half the width (m).
    pub side: f32,
    pub half: f32,
    /// Metres along the stroke, and the dashes: painted / whole period (0 = solid).
    pub along: f32,
    pub dash: f32,
    pub period: f32,
    /// Which of the palette's colours; + [`MOVES`]: the dashes' phase goes by what the car has driven.
    pub colour: f32,
}

/// Added to a colour: see [`Vertex::colour`]. Such a stroke counts its metres along from the car.
pub const MOVES: f32 = 64.0;
/// In a bend an outer corner is at most this much longer than the width.
const MITRE: f32 = 1.6;

/// The map draws a bend with a few points: its corners rounded, over at most this much road either side (m).
const ROUND_M: f32 = 8.0;

fn rounded(p: &[[f32; 3]]) -> Vec<[f32; 3]> {
    let mut out = Vec::with_capacity(p.len() * 3);
    for (i, &b) in p.iter().enumerate() {
        if i == 0 || i == p.len() - 1 {
            out.push(b);
        } else {
            corner(p[i - 1], b, p[i + 1], f32::MAX, &mut out);
        }
    }
    out
}

/// The corner at `b`, coming from `a` and going on to `c`, rounded unless it is sharper than `most` (radians).
pub(crate) fn corner(a: [f32; 3], b: [f32; 3], c: [f32; 3], most: f32, out: &mut Vec<[f32; 3]>) {
    let (x0, y0, x1, y1) = (b[0] - a[0], b[1] - a[1], c[0] - b[0], c[1] - b[1]);
    let turn = (x0 * y1 - y0 * x1).atan2(x0 * x1 + y0 * y1).abs();
    let steps = (turn / 0.12).ceil().min(12.0);
    if steps < 2.0 || turn > most {
        out.push(b);
        return;
    }
    let towards = |q: [f32; 3]| {
        let k = (ROUND_M / (q[0] - b[0]).hypot(q[1] - b[1])).min(0.48);
        [0, 1, 2].map(|j| b[j] + (q[j] - b[j]) * k)
    };
    let (from, to) = (towards(a), towards(c));
    for s in 0..=steps as usize {
        let t = s as f32 / steps;
        let (u, v, w) = ((1.0 - t) * (1.0 - t), 2.0 * t * (1.0 - t), t * t);
        out.push([0, 1, 2].map(|j| from[j] * u + b[j] * v + to[j] * w));
    }
}

/// Adds one: its eight numbers (see [`crate::picture::Picture::read`]) and its points.
pub(crate) fn stroke(h: &[f32], pts: &[f32], v: &mut Vec<Vertex>, idx: &mut Vec<u32>) {
    let half = (h[1] - h[2]) / 2.0;
    let mid = (h[1] + h[2]) / 2.0;
    if half <= 0.0 {
        return;
    }
    // x, y, metres along.
    let mut p: Vec<[f32; 3]> = Vec::with_capacity(pts.len() / 2);
    for c in pts.chunks_exact(2) {
        let on = p.last().map(|l| ((l[0] - c[0]).hypot(l[1] - c[1]), l[2]));
        match on {
            None => p.push([c[0], c[1], h[6]]),
            Some((d, along)) if d > 0.01 => p.push([c[0], c[1], along + d]),
            _ => {}
        }
    }
    let p = rounded(&p);
    if p.len() < 2 {
        return;
    }
    let dir = |i: usize| {
        let (a, b) = (p[i], p[i + 1]);
        let l = (b[0] - a[0]).hypot(b[1] - a[1]);
        [(b[0] - a[0]) / l, (b[1] - a[1]) / l]
    };
    // The left of a direction: ahead is -y and left is +x, so left of (dx, dy) = (-dy, dx).
    let left = |d: [f32; 2]| [-d[1], d[0]];
    let last = p.len() - 1;
    let (dash, period) = if h[3] > 0.0 {
        (h[3], h[3] + h[4].max(0.0))
    } else {
        (0.0, 0.0)
    };
    let mut push = |at: [f32; 2], across: [f32; 2], out: [f32; 2], along: f32| {
        for side in [-1.0, 1.0] {
            v.push(Vertex {
                at,
                across,
                out,
                side,
                half,
                along,
                dash,
                period,
                colour: h[0],
            });
        }
        v.len() as u32 - 2
    };
    let mut before: Option<u32> = None;
    let mut join = |b: u32| {
        if let Some(a) = before {
            idx.extend_from_slice(&[a, a + 1, b, b, a + 1, b + 1]);
        }
        before = Some(b);
    };
    for (i, &[x, y, along]) in p.iter().enumerate() {
        let (d0, d1) = (dir(i.saturating_sub(1)), dir(i.min(last - 1)));
        let (n0, n1) = (left(d0), left(d1));
        let sum = [n0[0] + n1[0], n0[1] + n1[1]];
        let l = sum[0].hypot(sum[1]);
        // Turned right back on itself: no mitre to speak of.
        let across = if l < 0.2 {
            n1
        } else {
            let k = (2.0 / l).min(MITRE) / l;
            [sum[0] * k, sum[1] * k]
        };
        let at = [x + across[0] * mid, y + across[1] * mid];
        let round = h[5] > 0.0;
        if i == 0 && round {
            join(push(at, across, [-d1[0], -d1[1]], along));
        }
        join(push(at, across, [0.0, 0.0], along));
        if i == last && round {
            join(push(at, across, d0, along));
        }
    }
}

#[cfg(test)]
mod tests {
    use crate::picture::Picture;

    fn mesh(data: &[f32]) -> (Vec<super::Vertex>, Vec<u32>) {
        let p = Picture::read(data, 0.0, None);
        (p.ground, p.order)
    }

    fn one(left: f32, right: f32, round: f32, pts: &[f32]) -> Vec<f32> {
        let mut s = vec![
            1.0,
            left,
            right,
            0.0,
            0.0,
            round,
            0.0,
            (pts.len() / 2) as f32,
        ];
        s.extend_from_slice(pts);
        s
    }

    #[test]
    fn a_straight_road_has_its_width_on_both_sides() {
        // Driving ahead (-y): the left edge is on +x.
        let (v, idx) = mesh(&one(5.0, -2.0, 0.0, &[0.0, 0.0, 0.0, -10.0]));
        assert_eq!((v.len(), idx.len()), (4, 6));
        let x = |k: usize| v[k].at[0] + v[k].across[0] * v[k].side * v[k].half;
        assert_eq!((x(0), x(1)), (-2.0, 5.0));
        assert_eq!(v[2].along, 10.0);
    }

    #[test]
    fn a_corner_is_rounded_at_its_full_width_and_the_metres_stay_the_maps() {
        let (v, _) = mesh(&one(1.0, -1.0, 1.0, &[0.0, 0.0, 0.0, -30.0, 30.0, -30.0]));
        assert_eq!(v[0].out, [0.0, 1.0], "the first end points back");
        let mut before: Option<[f32; 2]> = None;
        for c in v.chunks_exact(2) {
            assert!(
                c[0].across[0].hypot(c[0].across[1]) < 1.01,
                "no mitre left to see"
            );
            if let Some(b) = before {
                let turned = (b[0] * c[0].across[1] - b[1] * c[0].across[0]).abs().asin();
                assert!(turned < 0.2, "turns {turned} at once");
            }
            before = Some(c[0].across);
        }
        let past = v
            .iter()
            .map(|c| c.at[0].hypot(c.at[1] + 30.0))
            .fold(f32::MAX, f32::min);
        assert!(
            past < 3.0,
            "a square corner is passed at {past} m: no further off the map than that"
        );
        assert_eq!(
            v.last().unwrap().along,
            60.0,
            "dashes don't move when a bend goes by"
        );
    }

    #[test]
    fn damaged_input_is_left_out() {
        let good = one(1.0, -1.0, 0.0, &[0.0, 0.0, 0.0, -10.0]);
        let mut cut = good.clone();
        cut.extend_from_slice(&[1.0, 1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 500.0, 1.0]);
        assert_eq!(mesh(&cut).0.len(), 4);
        assert!(
            mesh(&one(1.0, -1.0, 0.0, &[0.0, f32::NAN, 0.0, -10.0]))
                .0
                .is_empty()
        );
        assert!(
            mesh(&one(1.0, -1.0, 0.0, &[3.0, 3.0, 3.0, 3.0]))
                .0
                .is_empty(),
            "no length"
        );
        assert!(mesh(&[1.0; 5]).0.is_empty());
    }
}
