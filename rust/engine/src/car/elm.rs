//! The ELM327 language of OBD adapters like the Vgate iCar Pro 2S: "010C" gives "410C1AF8". Kotlin's `Elm327`, and what
//! `Explorer` and `OnBoardTests` read out of an answer.

/// Reset and set a compact, predictable output format.
pub const INIT: [&str; 7] = [
    "ATZ",   // reset
    "ATE0",  // no echo of our commands
    "ATL0",  // no extra line feeds
    "ATS0",  // no spaces between bytes
    "ATH0",  // no CAN headers
    "ATAT1", // adaptive timing (faster answers)
    "ATSP0", // pick the car's protocol automatically (the ASX uses CAN)
];

const NOISE: [&str; 3] = ["SEARCHING", "BUS INIT", "OK"];
const ERRORS: [&str; 14] = [
    "NO DATA",
    "UNABLE TO CONNECT",
    "STOPPED",
    "CAN ERROR",
    "BUS ERROR",
    "BUS BUSY",
    "FB ERROR",
    "DATA ERROR",
    "BUFFER FULL",
    "ERROR",
    "?",
    "ACT ALERT",
    "LV RESET",
    "LP ALERT",
];

/// Kotlin's `trim`: Unicode's white space and also the control characters 1C..1F.
fn trim(s: &str) -> &str {
    s.trim_matches(|c: char| {
        c.is_whitespace() && c != '\u{85}' || ('\u{1c}'..='\u{1f}').contains(&c)
    })
}

/// Raw adapter output: the meaningful lines (no prompt, no "SEARCHING...", no blank lines).
pub fn lines(raw: &str) -> Vec<String> {
    raw.split(['\r', '\n'])
        .map(|l| trim(&l.replace('>', "")).to_string())
        .filter(|l| !l.is_empty() && !NOISE.iter().any(|n| l.starts_with(n)))
        .collect()
}

/// The adapter said it couldn't answer (car off, value unsupported, ...).
pub fn is_error(lines: &[String]) -> bool {
    lines
        .iter()
        .all(|l| ERRORS.iter().any(|e| l.starts_with(e)))
}

/// The frame number of a line of a long CAN answer ("0:4306013301").
fn frame(line: &str) -> Option<char> {
    let mut c = line.chars();
    c.next()
        .filter(char::is_ascii_hexdigit)
        .filter(|_| c.next() == Some(':'))
}

/// Hex bytes of one line: "41 0C 1A F8", "410C1AF8", "0:4306013301" (without the number). Anything else: none.
pub fn bytes(line: &str) -> Vec<u8> {
    let l = line.replace(' ', "");
    let l = if frame(&l).is_some() { &l[2..] } else { &l[..] };
    if !l.len().is_multiple_of(2) || !l.bytes().all(|c| c.is_ascii_hexdigit()) {
        return vec![];
    }
    (0..l.len())
        .step_by(2)
        .filter_map(|i| u8::from_str_radix(&l[i..i + 2], 16).ok())
        .collect()
}

/// Data of a mode-01 answer for `pid` (after "41 <pid>"), from the first computer that answered.
pub fn pid_data(lines: &[String], pid: u8) -> Option<Vec<u8>> {
    lines
        .iter()
        .map(|l| bytes(l))
        .find(|b| b.len() >= 3 && b[0] == 0x41 && b[1] == pid)
        .map(|b| b[2..].to_vec())
}

/// A combined answer ("010C0D05" gives "410C1AF80D32057B", possibly over CAN frames) as the data of each value, in the
/// order they came. `length` says how many bytes each has. Of several computers, the first answer per value counts.
pub fn multi_pid(lines: &[String], length: impl Fn(u8) -> Option<usize>) -> Vec<(u8, Vec<u8>)> {
    let mut messages: Vec<Vec<u8>> = vec![];
    for line in lines {
        let b = bytes(line);
        if b.is_empty() {
            continue; // e.g. the CAN length header "00C"
        }
        match messages.last_mut() {
            Some(m) if frame(line.trim_start()).is_some_and(|f| f != '0') => m.extend(b),
            _ => messages.push(b),
        }
    }
    let mut out: Vec<(u8, Vec<u8>)> = vec![];
    for m in messages.iter().filter(|m| m[0] == 0x41) {
        let mut rest = &m[1..];
        while let Some((&pid, data)) = rest.split_first() {
            let Some((value, after)) = length(pid).and_then(|n| data.split_at_checked(n)) else {
                break;
            };
            if out.iter().all(|(p, _)| *p != pid) {
                out.push((pid, value.to_vec()));
            }
            rest = after;
        }
    }
    out
}

/// "Supported values" bits (4 bytes) for the block starting at `base`: the values it lists.
pub fn supported(d: &[u8], base: u8) -> Vec<u8> {
    let bits = |(i, byte): (usize, &u8)| {
        let byte = *byte;
        (0..8u8)
            .filter(move |bit| byte & (0x80 >> bit) != 0)
            .map(move |bit| base + i as u8 * 8 + bit + 1)
    };
    d.iter().take(4).enumerate().flat_map(bits).collect()
}

/// Value 01: is the check-engine light on, and how many codes are stored.
pub fn status(d: &[u8]) -> Option<(bool, i32)> {
    d.first().map(|b| (b & 0x80 != 0, (b & 0x7F).into()))
}

/// The emissions self-tests from value 01, bytes B-D: how many are complete, of how many this car has.
pub fn readiness(d: &[u8]) -> Option<(i32, i32)> {
    let &[_, b, c, open, ..] = d else { return None };
    let has = (b & 7).count_ones() + c.count_ones(); // misfire, fuel, components; catalyst, evap, O2...
    let undone = (b & 7 & (b >> 4)).count_ones() + (c & open).count_ones();
    Some(((has - undone) as i32, has as i32))
}

/// Vehicle identification number (mode 09 / 02, 17 characters).
pub fn vin(lines: &[String]) -> Option<String> {
    let all: Vec<u8> = lines.iter().flat_map(|l| bytes(l)).collect();
    let start = all.windows(2).position(|w| w == [0x49, 0x02])?;
    let text: Vec<char> = all[start + 2..]
        .iter()
        .map(|b| *b as char)
        .filter(|c| matches!(c, '0'..='9' | 'A'..='Z'))
        .collect();
    let last = &text[text.len().checked_sub(17)?..];
    (!last.iter().any(|c| "IOQ".contains(*c))).then(|| last.iter().collect())
}

/// "ATRV" answer like "12.4V": the adapter measures this itself; works on every car.
pub fn atrv_volts(lines: &[String]) -> Option<f64> {
    lines
        .iter()
        .find_map(|l| volts_in(l))
        .filter(|v| (5.0..=20.0).contains(v))
}

/// The first "12.4 V" in a line: one or two digits, perhaps a point and one or two more, then a V.
fn volts_in(line: &str) -> Option<f64> {
    let c: Vec<char> = line.chars().collect();
    let digits = |from: usize| {
        c[from..]
            .iter()
            .take(2)
            .take_while(|d| d.is_ascii_digit())
            .count()
    };
    (0..c.len()).find_map(|from| {
        (1..=digits(from)).rev().find_map(|n| {
            let after = from + n;
            let decimals = if c.get(after) == Some(&'.') {
                digits(after + 1)
            } else {
                0
            };
            let ends = (1..=decimals).rev().map(|d| after + 1 + d).chain([after]);
            ends.into_iter().find_map(|end| {
                let unit = c[end..]
                    .iter()
                    .find(|s| !matches!(s, ' ' | '\t' | '\n' | '\r' | '\u{b}' | '\u{c}'));
                (unit == Some(&'V'))
                    .then(|| c[from..end].iter().collect::<String>().parse().ok())?
            })
        })
    })
}

/// Two bytes as "P0420" (the first two bits pick P/C/B/U).
pub fn code(a: u8, b: u8) -> String {
    format!(
        "{}{}{:X}{b:02X}",
        ["P", "C", "B", "U"][usize::from(a >> 6)],
        a >> 4 & 3,
        a & 0xF
    )
}

/// The fault codes of an answer to 03, 07 or 0A, whose lines start with `answer` (43, 47, 4A). CAN cars send a count first
/// ("43 02 0133 0420"), older protocols don't ("43 0133 0420 0000"); several computers may answer, over several frames.
pub fn codes(lines: &[String], answer: u8) -> Vec<String> {
    // Each line stays together with its bytes, so "0:"/"1:" lines stay recognisable. (A line of stored codes counts
    // whatever was asked, as it always has.)
    let frames: Vec<(bool, Vec<u8>)> = lines
        .iter()
        .map(|l| {
            let mut b = bytes(l);
            if b.first() == Some(&answer) {
                b[0] = 0x43;
            }
            (l.contains(':'), b)
        })
        .filter(|(_, b)| !b.is_empty())
        .collect();
    let mut payload: Vec<u8> = vec![];
    let mut i = 0;
    while let Some((_, f)) = frames.get(i) {
        i += 1;
        if f[0] != 0x43 {
            continue;
        }
        let mut data = f[1..].to_vec();
        let first = i;
        while let Some((_, more)) = frames
            .get(i)
            .filter(|(numbered, b)| *numbered && b[0] != 0x43)
        {
            data.extend(more);
            i += 1;
        }
        if i > first || data.len() % 2 == 1 {
            // CAN: the first byte is the number of codes; the rest may be padding, so the count decides, not the length.
            let count = data.first().map_or(0, |n| usize::from(*n));
            data = data.into_iter().skip(1).take(count * 2).collect();
        }
        payload.extend(data);
    }
    let mut out = vec![];
    for (&a, &b) in payload
        .as_chunks::<2>()
        .0
        .iter()
        .map(|[a, b]| (a, b))
        .filter(|c| *c != (&0, &0))
    {
        let c = code(a, b);
        if !out.contains(&c) {
            out.push(c);
        }
    }
    out
}

/// Mode 02 data for `pid` from freeze frame 0 (after "42 <pid> 00").
pub fn freeze_data(lines: &[String], pid: u8) -> Option<Vec<u8>> {
    lines
        .iter()
        .map(|l| bytes(l))
        .find(|b| b.len() >= 4 && b[..3] == [0x42, pid, 0])
        .map(|b| b[3..].to_vec())
}

/// The fault code that stored the freeze frame, if there is one.
pub fn freeze_code(lines: &[String]) -> Option<String> {
    freeze_data(lines, 0x02)
        .filter(|d| d.len() >= 2 && d[..2] != [0, 0])
        .map(|d| code(d[0], d[1]))
}

/// The payload each computer sent, from lines with headers on ("7E8 06 62 F1 87 41 42"), long ones put together (single
/// frame 0N, first frame 1N + length, next ones 2N).
pub fn payloads(lines: &[String]) -> Vec<(u16, Vec<u8>)> {
    let mut frames: Vec<(u16, Vec<Vec<u8>>)> = vec![];
    for raw in lines {
        let l = raw.replace(' ', "").to_uppercase();
        if l.len() < 5
            || l.len().is_multiple_of(2)
            || !l.bytes().all(|c| matches!(c, b'0'..=b'9' | b'A'..=b'F'))
        {
            continue;
        }
        let Ok(id) = u16::from_str_radix(&l[..3], 16) else {
            continue;
        };
        let b = bytes(&l[3..]);
        match frames.iter_mut().find(|f| f.0 == id) {
            Some(f) => f.1.push(b),
            None => frames.push((id, vec![b])),
        }
    }
    frames
        .into_iter()
        .filter_map(|(id, f)| Some((id, put_together(&f)?)))
        .collect()
}

fn put_together(frames: &[Vec<u8>]) -> Option<Vec<u8>> {
    let first = frames.first()?;
    match first.first()? >> 4 {
        0 => Some(
            first[1..]
                .iter()
                .copied()
                .take((first[0] & 0xF).into())
                .collect(),
        ),
        1 => {
            let len = usize::from(first[0] & 0xF) << 8 | usize::from(*first.get(1)?);
            let next = frames[1..]
                .iter()
                .filter(|f| f.first().is_some_and(|b| b >> 4 == 2))
                .flat_map(|f| &f[1..]);
            Some(first[2..].iter().chain(next).copied().take(len).collect())
        }
        _ => None,
    }
}

/// What computer `reply` said to "21 <block>": the block's bytes, if it has it.
pub fn block(lines: &[String], reply: u16, block: u8) -> Option<Vec<u8>> {
    let (_, p) = payloads(lines).into_iter().find(|p| p.0 == reply)?;
    p.strip_prefix(&[0x61, block]).map(<[u8]>::to_vec)
}

/// The catalytic converter's own self-test (mode 06, tests 21 and 22): how close it is to its limit (above 1: failing) and
/// whether it passes. None: not there, or not completed since the car's memory was cleared (0 without a lower limit).
pub fn catalyst(lines: &[String]) -> Option<(f64, bool)> {
    let all: Vec<u8> = lines.iter().flat_map(|l| bytes(l)).collect();
    let start = all.iter().position(|b| *b == 0x46)?;
    let mut worst: Option<f64> = None;
    let mut passes = true;
    for r in all[start + 1..].as_chunks::<9>().0 {
        let [value, min, max] = [3, 5, 7].map(|i| i32::from(r[i]) << 8 | i32::from(r[i + 1]));
        if !matches!(r[0], 0x21 | 0x22) || (value == 0 && min == 0) {
            continue;
        }
        passes &= (min..=max).contains(&value);
        let close = match (value, min, max) {
            (v, _, 1..0xFFFF) => f64::from(v) / f64::from(max),
            (0, 1.., _) => 2.0,
            (v, 1.., _) => f64::from(min) / f64::from(v),
            _ => continue,
        };
        worst = Some(worst.map_or(close, |w| w.max(close)));
    }
    worst.map(|w| (w, passes))
}
