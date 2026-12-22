//! Roads and lines as triangles. Everything flat on the ground is a stroke: a line with a left and a right edge.
//! The width is given to the shader with each point, so a thin line far away fades instead of flickering.

/// One corner of the mesh, as the shader reads it.
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq)]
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
const HEADER: usize = 8;

/// The app's strokes, one after the other: colour, left edge, right edge (m, positive = left), dash, gap, round ends
/// (0/1), metres along at the first point, number of points, then the points as x, y. Drawn in this order. A damaged stroke ends the list; nothing panics.
pub fn mesh(data: &[f32]) -> (Vec<Vertex>, Vec<u32>) {
    let mut v = Vec::with_capacity(data.len());
    let mut idx = Vec::with_capacity(data.len() * 3);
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
        stroke(h, pts, &mut v, &mut idx);
    }
    (v, idx)
}

fn stroke(h: &[f32], pts: &[f32], v: &mut Vec<Vertex>, idx: &mut Vec<u32>) {
    let half = (h[1] - h[2]) / 2.0;
    let mid = (h[1] + h[2]) / 2.0;
    if half <= 0.0 || pts.iter().any(|x| !x.is_finite()) {
        return;
    }
    let mut p: Vec<[f32; 2]> = Vec::with_capacity(pts.len() / 2);
    for c in pts.chunks_exact(2) {
        if p.last()
            .is_none_or(|l| (l[0] - c[0]).hypot(l[1] - c[1]) > 0.01)
        {
            p.push([c[0], c[1]]);
        }
    }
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
    let mut along = h[6];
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
    for i in 0..=last {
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
        let at = [p[i][0] + across[0] * mid, p[i][1] + across[1] * mid];
        if i > 0 {
            along += (p[i][0] - p[i - 1][0]).hypot(p[i][1] - p[i - 1][1]);
        }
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
    use super::*;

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
    fn a_corner_keeps_the_width_and_round_ends_add_two_rows() {
        let (v, _) = mesh(&one(1.0, -1.0, 1.0, &[0.0, 0.0, 0.0, -10.0, 10.0, -10.0]));
        assert_eq!(v.len(), 2 * (3 + 2));
        let c = v[4].across;
        assert!((c[0].hypot(c[1]) - 2f32.sqrt()).abs() < 1e-3, "{c:?}");
        assert_eq!(v[0].out, [0.0, 1.0], "the first end points back");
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
