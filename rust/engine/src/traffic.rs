//! Live traffic jams (`TrafficJams.kt`): NDW's "current situation" file read into queues, and the one on the car's road.
//! The file is from the internet and scanned just as Kotlin's patterns do, in one pass.

pub mod garage;

use crate::car::round;
use crate::geo::{Frame, M_PER_DEG};

const ON_ROAD_M: f64 = 25.0;
const SAME_WAY_DEG: f64 = 40.0;
const AHEAD_MAX_M: f64 = 10_000.0;
const CONE: f64 = 0.15;
const CONE_MIN_M: f64 = 40.0;
const END_SLACK_M: f64 = 3.0;
const SAMPLE_M: f32 = 5.0;

pub const STOPPED: i32 = 0;
pub const QUEUING: i32 = 1;
pub const SLOW: i32 = 2;

/// A queue, tail to head (the direction of traffic), 1e-6 degrees (latitude, longitude).
pub struct Jam {
    pub points: Vec<[i32; 2]>,
    pub kind: i32,
    pub delay_s: i32,
    pub length_m: i32,
    min: [i32; 2],
    max: [i32; 2],
}

// ---- Reading the file ----

/// `\w`.
fn word(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}

/// `\s` (unlike Rust's, with the vertical tab).
fn space(c: char) -> bool {
    matches!(c, ' ' | '\t'..='\r')
}

/// What Kotlin's `trim` takes off.
fn blank(c: char) -> bool {
    c != '\u{85}' && (c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c))
}

/// Java's `Double.parseDouble`, None where it throws. shortcut: no hexadecimal floats (NDW and the RDW write none).
fn number(text: &str) -> Option<f64> {
    let text = text.trim_matches(|c| c <= ' ');
    let plain = text.strip_prefix(['+', '-']).unwrap_or(text);
    if plain == "NaN" {
        return Some(f64::NAN);
    }
    if plain == "Infinity" {
        return Some(if text.starts_with('-') {
            f64::NEG_INFINITY
        } else {
            f64::INFINITY
        });
    }
    let text = text.strip_suffix(['f', 'F', 'd', 'D']).unwrap_or(text);
    // (Rust also reads "inf" and "nan", in any case.)
    let digits = |c: char| c.is_ascii_digit() || matches!(c, '.' | 'e' | 'E' | '+' | '-');
    text.chars().all(digits).then(|| text.parse().ok())?
}

/// Where `<name` or `<prefix:name` stands (`open` is "<" or "</"): the place of the `<` and the one after the name.
fn tags<'a>(
    text: &'a str,
    open: &'a str,
    name: &'a str,
) -> impl Iterator<Item = (usize, usize)> + 'a {
    text.match_indices(open).flat_map(move |(at, _)| {
        let from = at + open.len();
        let rest = &text[from..];
        let prefix = rest.len() - rest.trim_start_matches(word).len();
        let prefixed = (prefix > 0 && rest[prefix..].starts_with(':')).then(|| from + prefix + 1);
        [prefixed, Some(from)]
            .into_iter()
            .flatten()
            .filter(move |&n| text[n..].starts_with(name))
            .map(move |n| (at, n + name.len()))
    })
}

/// Whether a start tag says `type="...AbnormalTraffic"`.
fn abnormal(tag: &str) -> bool {
    tag.match_indices("type=\"").any(|(at, m)| {
        let value = &tag[at + m.len()..];
        let rest = value.trim_start_matches(word);
        let unprefixed = match rest.strip_prefix(':') {
            Some(after) if rest.len() < value.len() => after,
            _ => value,
        };
        unprefixed.starts_with("AbnormalTraffic\"")
    })
}

/// What is between the start and end of each queue's record.
fn records(xml: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let mut resume = 0;
    for (_, after) in tags(xml, "<", "situationRecord") {
        if after < resume || xml[after..].starts_with(word) {
            continue;
        }
        let Some(end) = xml[after..].find('>') else {
            break;
        };
        if !abnormal(&xml[after..after + end]) {
            // Nothing that starts before this '>' can say it either.
            resume = after + end;
            continue;
        }
        let body = &xml[after + end + 1..];
        let Some((close, name_end)) =
            tags(body, "</", "situationRecord").find(|t| body[t.1..].starts_with('>'))
        else {
            break;
        };
        out.push(&body[..close]);
        resume = after + end + 1 + name_end + 1;
    }
    out
}

/// The first `<name>  value  <`, the value made of `of`.
fn value<'a>(body: &'a str, name: &str, of: fn(char) -> bool) -> Option<&'a str> {
    tags(body, "<", name).find_map(|(_, after)| {
        let text = body[after..].strip_prefix('>')?.trim_start_matches(space);
        let rest = text.trim_start_matches(of);
        let found = &text[..text.len() - rest.len()];
        (!found.is_empty() && rest.trim_start_matches(space).starts_with('<')).then_some(found)
    })
}

/// The first `<posList ...>text<`.
fn pos_list(body: &str) -> Option<&str> {
    let (_, after) = tags(body, "<", "posList").next()?;
    let text = &body[after + body[after..].find('>')? + 1..];
    Some(&text[..text.find('<')?])
}

/// `java.time.Instant.parse(text).toEpochMilli()`, None where either throws.
fn instant_ms(text: &str) -> Option<i64> {
    let b = text.as_bytes();
    let mut at = 0;
    let digits = |at: &mut usize, min: usize, max: usize| -> Option<i64> {
        let n = b[*at..]
            .iter()
            .take(max)
            .take_while(|c| c.is_ascii_digit())
            .count();
        (n >= min).then_some(())?;
        let v = b[*at..*at + n]
            .iter()
            .fold(0, |v, c| v * 10 + i64::from(c - b'0'));
        *at += n;
        Some(v)
    };
    let is = |at: &mut usize, c: u8| -> Option<()> {
        b.get(*at)?.eq_ignore_ascii_case(&c).then(|| *at += 1)
    };
    let sign = b.first().copied().filter(|c| matches!(c, b'+' | b'-'));
    at += usize::from(sign.is_some());
    let from = at;
    let year = digits(&mut at, 4, 10)?;
    // A year of more than four figures says so with its sign, and a plus says nothing else.
    let long = at - from > 4;
    // (Java refuses "-0000".)
    let odd = (sign == Some(b'+') && !long) || (sign.is_none() && long);
    if odd || (sign == Some(b'-') && year == 0) {
        return None;
    }
    let year = if sign == Some(b'-') { -year } else { year };
    let mut field = |c: u8| {
        is(&mut at, c)?;
        digits(&mut at, 2, 2)
    };
    let (month, day, hour) = (field(b'-')?, field(b'-')?, field(b'T')?);
    let (minute, second) = (field(b':')?, field(b':')?);
    let mut nanos = 0;
    if is(&mut at, b'.').is_some() {
        let from = at;
        let fraction = digits(&mut at, 0, 9)?;
        nanos = fraction * 10_i64.pow(9 - (at - from) as u32);
    }
    let offset = if is(&mut at, b'Z').is_some() {
        0
    } else {
        let east = if is(&mut at, b'+').is_some() {
            1
        } else {
            is(&mut at, b'-')?;
            -1
        };
        let hours = digits(&mut at, 2, 2)?;
        is(&mut at, b':')?;
        let minutes = digits(&mut at, 2, 2)?;
        let seconds = match is(&mut at, b':') {
            Some(()) => digits(&mut at, 2, 2)?,
            None => 0,
        };
        let all = hours * 3600 + minutes * 60 + seconds;
        (minutes < 60 && seconds < 60 && all <= 18 * 3600).then_some(east * all)?
    };
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days_in = match month {
        2 => 28 + i64::from(leap),
        4 | 6 | 9 | 11 => 30,
        _ => 31,
    };
    // Midnight as 24:00, and a leap second.
    let midnight = hour == 24 && minute == 0 && second == 0 && nanos == 0;
    let leap_second = hour == 23 && minute == 59 && second == 60;
    if at != b.len()
        || !(1..=12).contains(&month)
        || !(1..=days_in).contains(&day)
        || (hour > 23 && !midnight)
        || minute > 59
        || (second > 59 && !leap_second)
    {
        return None;
    }
    // Days since 1970 (the year taken to start in March, so the leap day comes last).
    let y = year - i64::from(month <= 2);
    let (era, of_era) = (y.div_euclid(400), y.rem_euclid(400));
    let of_year = (153 * ((month + 9) % 12) + 2) / 5 + day - 1;
    let days = era * 146_097 + of_era * 365 + of_era / 4 - of_era / 100 + of_year - 719_468;
    let seconds = days * 86_400 + hour * 3600 + minute * 60 + second.min(59) - offset;
    seconds.checked_mul(1000)?.checked_add(nanos / 1_000_000)
}

/// The queues in a DATEX II situation publication; ones that ended before `now_ms` are left out.
pub fn parse(xml: &str, now_ms: i64) -> Vec<Jam> {
    records(xml)
        .into_iter()
        .filter_map(|body| jam(body, now_ms))
        .collect()
}

fn jam(body: &str, now_ms: i64) -> Option<Jam> {
    let end = value(body, "overallEndTime", |c| c != '<' && !space(c)).and_then(instant_ms);
    if end.is_some_and(|end| end < now_ms) {
        return None;
    }
    let nums: Vec<f64> = pos_list(body)?
        .trim_matches(blank)
        .split(space)
        .filter_map(number)
        .collect();
    if nums.len() < 4 || !nums.len().is_multiple_of(2) {
        return None;
    }
    // (Java's Math.round to a long, then its low half.)
    let e6 = |v: f64| round(v * 1e6) as i32;
    let points: Vec<[i32; 2]> = nums.chunks(2).map(|p| [e6(p[0]), e6(p[1])]).collect();
    let in_nl = |p: &[i32; 2]| {
        (50_000_000..=54_500_000).contains(&p[0]) && (2_500_000..=8_000_000).contains(&p[1])
    };
    if !points.iter().all(in_nl) {
        return None;
    }
    let kind = match value(body, "abnormalTrafficType", word) {
        Some("stationaryTraffic") => STOPPED,
        Some("queuingTraffic") => QUEUING,
        _ => SLOW,
    };
    let amount = |name: &str| {
        value(body, name, |c| c.is_ascii_digit() || c == '.')
            .and_then(number)
            .map(|v| v as i32)
    };
    let length_m = amount("queueLength").unwrap_or_else(|| line_length(&points) as i32);
    let each = |i: usize| points.iter().map(move |p| p[i]);
    Some(Jam {
        min: [each(0).min()?, each(1).min()?],
        max: [each(0).max()?, each(1).max()?],
        kind,
        delay_s: amount("delayTimeValue").unwrap_or(0),
        length_m,
        points,
    })
}

fn line_length(points: &[[i32; 2]]) -> f64 {
    let f = Frame::new(f64::from(points[0][0]) / 1e6, f64::from(points[0][1]) / 1e6);
    points.windows(2).fold(0.0, |s, w| {
        let (a, b) = (f.e6(w[0]), f.e6(w[1]));
        s + (b[0] - a[0]).hypot(b[1] - a[1])
    })
}

// ---- On the car's road ----

/// The road map's picture of the road round the car (`RoadAhead.Result`), as far as jams need it.
pub struct View<'a> {
    pub centre: &'a [[f32; 2]],
    pub car: i32,
    pub road_class: i32,
    pub link: bool,
    pub offset: f32,
    pub heading: f64,
    pub lat: f64,
    pub lon: f64,
}

pub struct Ahead {
    pub ahead_m: f32,
    pub length_m: i32,
    pub delay_s: i32,
    pub kind: i32,
    pub from_m: f32,
    pub to_m: f32,
}

/// The nearest jam on the road ahead of the car, or none.
pub fn ahead(jams: &[Jam], r: &View) -> Option<Ahead> {
    if jams.is_empty() || r.lat.is_nan() || r.centre.is_empty() {
        return None;
    }
    let f = Frame::new(r.lat, r.lon);
    let th = r.heading.to_radians();
    let (sn, cs) = (th.sin(), th.cos());
    let shift = f64::from(r.offset);
    let d_lat = (AHEAD_MAX_M + 2000.0) / M_PER_DEG * 1e6;
    let d_lon = d_lat / r.lat.to_radians().cos();
    let (la, lo) = (r.lat * 1e6, r.lon * 1e6);

    // The drawn road ahead: from the car outwards, with the distance along it.
    let path = &r.centre[(r.car.max(0) as usize).min(r.centre.len() - 1)..];
    let mut along = vec![0.0_f32];
    for w in path.windows(2) {
        let (dx, dy) = (w[1][0] - w[0][0], w[1][1] - w[0][1]);
        along.push(along[along.len() - 1] + f64::from(dx).hypot(f64::from(dy)) as f32);
    }
    let path_end = along[along.len() - 1];
    let big_road = r.road_class <= 3 || r.link; // motorway .. secondary: what NDW reports on

    let mut best: Option<Ahead> = None;
    for j in jams {
        if f64::from(j.max[0]) < la - d_lat
            || f64::from(j.min[0]) > la + d_lat
            || f64::from(j.max[1]) < lo - d_lon
            || f64::from(j.min[1]) > lo + d_lon
        {
            continue;
        }
        // The car's frame as the road is drawn: x = the car's left, y negative = ahead.
        let line: Vec<(f64, f64)> = j
            .points
            .iter()
            .map(|p| {
                let [e, n] = f.e6(*p);
                (-e * cs + n * sn + shift, -(e * sn + n * cs))
            })
            .collect();
        let found = on_road(j, &line, path, &along).or_else(|| {
            // Further on, along a main road: the tail about straight ahead, the queue running the car's way.
            if !big_road {
                return None;
            }
            let (tx, ty) = line[0];
            let dist = -ty;
            if !(dist > f64::from(path_end)
                && dist <= AHEAD_MAX_M
                && tx.abs() <= CONE_MIN_M.max(CONE * dist))
            {
                return None;
            }
            let (kx, ky) = line[1.min(line.len() - 1)];
            let (dx, dy) = (kx - tx, ky - ty);
            let l = dx.hypot(dy);
            (l > 0.0 && -dy / l >= 45.0_f64.to_radians().cos()).then(|| Ahead {
                ahead_m: tx.hypot(ty) as f32,
                length_m: j.length_m,
                delay_s: j.delay_s,
                kind: j.kind,
                from_m: f32::NAN,
                to_m: f32::NAN,
            })
        });
        if let Some(found) = found
            && best.as_ref().is_none_or(|b| found.ahead_m < b.ahead_m)
        {
            best = Some(found);
        }
    }
    best
}

/// The stretch of the drawn road the queue runs along.
fn on_road(j: &Jam, line: &[(f64, f64)], path: &[[f32; 2]], along: &[f32]) -> Option<Ahead> {
    if path.len() < 2 {
        return None;
    }
    let path_end = along[along.len() - 1];
    let (mut from, mut to) = (f32::NAN, f32::NAN);
    // Every few metres along it (a straight road has points only at its ends).
    let mut seg = 1;
    let mut at = 0.0_f32;
    while at <= path_end {
        while seg < path.len() - 1 && along[seg] < at {
            seg += 1;
        }
        let dx = f64::from(path[seg][0] - path[seg - 1][0]);
        let dy = f64::from(path[seg][1] - path[seg - 1][1]);
        if near(line, point_at(path, along, at), (dx, dy)) {
            if from.is_nan() {
                from = at;
            }
            to = at;
        } else if !from.is_nan() {
            break;
        }
        at += SAMPLE_M;
    }
    if from.is_nan() {
        return None;
    }
    // How much is left of it from where it starts on the road (the car's spot when it is in it).
    let at = if from <= 1.0 { 0.0 } else { from };
    let p = if at == 0.0 {
        (f64::from(path[0][0]), f64::from(path[0][1]))
    } else {
        point_at(path, along, at)
    };
    let left = (line_len(line) - along_line(line, p)).max(1.0);
    Some(Ahead {
        ahead_m: at,
        length_m: left as i32,
        delay_s: j.delay_s,
        kind: j.kind,
        from_m: from,
        to_m: to.min(path_end),
    })
}

/// Whether a stretch of the line running the way (dx, dy) is near (x, y).
fn near(line: &[(f64, f64)], (x, y): (f64, f64), (dx, dy): (f64, f64)) -> bool {
    let dl = dx.hypot(dy);
    if dl < 1e-6 {
        return false;
    }
    let min_cos = SAME_WAY_DEG.to_radians().cos();
    (1..line.len()).any(|i| {
        let (ax, ay) = line[i - 1];
        let (vx, vy) = (line[i].0 - ax, line[i].1 - ay);
        let l2 = vx * vx + vy * vy;
        if l2 < 1e-6 || (vx * dx + vy * dy) / (l2.sqrt() * dl) < min_cos {
            return false;
        }
        let raw = ((x - ax) * vx + (y - ay) * vy) / l2;
        // Not before the queue's tail or past its head (the sideways tolerance is not a lengthways one).
        let slack = END_SLACK_M / l2.sqrt();
        if (i == 1 && raw < -slack) || (i == line.len() - 1 && raw > 1.0 + slack) {
            return false;
        }
        let t = raw.clamp(0.0, 1.0);
        (x - ax - vx * t).hypot(y - ay - vy * t) <= ON_ROAD_M
    })
}

/// How far along the line (from its tail) the point nearest (x, y) is.
fn along_line(line: &[(f64, f64)], (x, y): (f64, f64)) -> f64 {
    let (mut best, mut at, mut s) = (f64::MAX, 0.0, 0.0);
    for w in line.windows(2) {
        let ((ax, ay), (bx, by)) = (w[0], w[1]);
        let (vx, vy) = (bx - ax, by - ay);
        let l2 = vx * vx + vy * vy;
        let t = if l2 < 1e-9 {
            0.0
        } else {
            (((x - ax) * vx + (y - ay) * vy) / l2).clamp(0.0, 1.0)
        };
        let d = (x - ax - vx * t).hypot(y - ay - vy * t);
        if d < best {
            best = d;
            at = s + l2.sqrt() * t;
        }
        s += l2.sqrt();
    }
    at
}

fn line_len(line: &[(f64, f64)]) -> f64 {
    line.windows(2)
        .fold(0.0, |s, w| s + (w[1].0 - w[0].0).hypot(w[1].1 - w[0].1))
}

fn point_at(path: &[[f32; 2]], along: &[f32], s: f32) -> (f64, f64) {
    for i in 1..path.len() {
        if along[i] >= s {
            let seg = along[i] - along[i - 1];
            let t = if seg <= 0.0 {
                0.0
            } else {
                (s - along[i - 1]) / seg
            };
            let (a, b) = (path[i - 1], path[i]);
            return (
                f64::from(a[0] + (b[0] - a[0]) * t),
                f64::from(a[1] + (b[1] - a[1]) * t),
            );
        }
    }
    let last = path[path.len() - 1];
    (f64::from(last[0]), f64::from(last[1]))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    fn record(body: &str) -> String {
        format!("<a:situationRecord xsi:type=\"a:AbnormalTraffic\">{body}</a:situationRecord>")
    }

    #[test]
    fn a_queue_is_read() {
        let xml = record(
            "<c:overallEndTime>2026-12-08T16:00:00.5+01:00</c:overallEndTime><posList> 52.0 5.0 52.001 5.0 </posList><x:queueLength>7.9</x:queueLength>",
        );
        let jams = parse(&xml, 0);
        assert_eq!(1, jams.len());
        assert_eq!(
            (SLOW, 0, 7),
            (jams[0].kind, jams[0].delay_s, jams[0].length_m)
        );
        assert!(parse(&xml, 1_796_742_000_501).is_empty());
    }

    #[test]
    fn times_and_numbers_as_java_reads_them() {
        assert_eq!(Some(0), instant_ms("1970-01-01t00:00:00z"));
        assert_eq!(Some(86_400_000), instant_ms("1970-01-01T24:00:00Z"));
        assert_eq!(Some(951_782_400_000), instant_ms("2000-02-29T00:00:00Z"));
        for no in [
            "1970-01-01T00:00Z",
            "1900-02-29T00:00:00Z",
            "1970-01-01T00:00:00",
            "+1970-01-01T00:00:00Z",
            "",
        ] {
            assert_eq!(None, instant_ms(no), "{no}");
        }
        assert_eq!(Some(1.5), number(" 1.5d"));
        assert!(number("nan").is_none() && number("inf").is_none() && number("1.2.3").is_none());
    }

    /// Junk that would take a pattern forever, or the stack.
    #[test]
    fn hostile_files_are_quick() {
        let open = "<situationRecord ".repeat(200_000);
        let t = Instant::now();
        for xml in [
            open.clone(),
            format!("{open}>"),
            format!("{open}type=\"AbnormalTraffic\">"),
            record(&"<posList ".repeat(200_000)),
            record(&"<overallEndTime>".repeat(200_000)),
            "<".repeat(3_000_000),
            format!("<{}", "a".repeat(3_000_000)),
        ] {
            assert!(parse(&xml, 0).is_empty());
        }
        assert!(t.elapsed().as_secs() < 5, "{:?}", t.elapsed());
    }
}
