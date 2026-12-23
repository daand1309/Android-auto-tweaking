//! A garage's live answer (`GarageFeed.parse`) and which garage is shown (`GarageNear.pick`). The answer is read as
//! leniently as Android's `org.json` reads it.

use super::number;

/// Fetched longer ago than this: not shown.
const STALE_MS: i64 = 10 * 60_000;
/// The garage's own update older than this: its feed is stuck.
const OLD_DATA_S: i64 = 3600;
/// Deeper than this is no garage's answer (and Kotlin's reader runs out of stack on such a thing).
const DEPTH: u32 = 500;

pub struct Live {
    pub open: bool,
    pub full: bool,
    pub capacity: i32,
    pub free: i32,
    pub updated_s: i64,
}

/// None if it isn't a garage's status.
pub fn parse(text: &str) -> Option<Live> {
    let mut json = Json {
        text: text.strip_prefix('\u{feff}').unwrap_or(text),
        at: 0,
    };
    let top = json.value(0)?;
    let s = top
        .get("parkingFacilityDynamicInformation")?
        .get("facilityActualStatus")?;
    let capacity = s
        .get("parkingCapacity")
        .and_then(Value::int)
        .unwrap_or(0)
        .max(0);
    let most = if capacity > 0 { capacity } else { i32::MAX };
    let free = s.get("vacantSpaces")?.int()?.clamp(0, most);
    let yes = |name: &str, or: bool| s.get(name).and_then(Value::yes).unwrap_or(or);
    Some(Live {
        open: yes("open", true),
        full: yes("full", false) || (capacity > 0 && free == 0),
        capacity,
        free,
        updated_s: s.get("lastUpdated")?.long()?,
    })
}

/// Of the garages near (nearest first; when each was fetched and last updated, None if never), the first still known.
pub fn pick(near: &[Option<(i64, i64)>], now_ms: i64, now_s: i64) -> Option<usize> {
    // (Java's subtraction wraps.)
    near.iter().position(|g| {
        g.is_some_and(|(at, updated)| {
            now_ms.wrapping_sub(at) <= STALE_MS && now_s.wrapping_sub(updated) <= OLD_DATA_S
        })
    })
}

enum Value {
    Null,
    Bool(bool),
    Whole(i64),
    Real(f64),
    Text(String),
    Object(Vec<(String, Value)>),
    Array,
}

impl Value {
    /// The last one of that name wins.
    fn get(&self, name: &str) -> Option<&Value> {
        match self {
            Value::Object(fields) => fields.iter().rev().find(|f| f.0 == name).map(|f| &f.1),
            _ => None,
        }
    }
    fn yes(&self) -> Option<bool> {
        match self {
            Value::Bool(v) => Some(*v),
            Value::Text(t) if t.eq_ignore_ascii_case("true") => Some(true),
            Value::Text(t) if t.eq_ignore_ascii_case("false") => Some(false),
            _ => None,
        }
    }
    fn int(&self) -> Option<i32> {
        match self {
            Value::Whole(v) => Some(*v as i32),
            Value::Real(v) => Some(*v as i32),
            Value::Text(t) => number(t).map(|v| v as i32),
            _ => None,
        }
    }
    fn long(&self) -> Option<i64> {
        match self {
            Value::Whole(v) => Some(*v),
            Value::Real(v) => Some(*v as i64),
            Value::Text(t) => number(t).map(|v| v as i64),
            _ => None,
        }
    }
}

/// `org.json.JSONTokener`; None where it throws.
struct Json<'a> {
    text: &'a str,
    at: usize,
}

impl Json<'_> {
    fn byte(&mut self) -> Option<u8> {
        let b = self.text.as_bytes().get(self.at).copied();
        self.at += usize::from(b.is_some());
        b
    }

    fn char(&mut self) -> Option<char> {
        let c = self.text[self.at..].chars().next()?;
        self.at += c.len_utf8();
        Some(c)
    }

    fn line_end(&mut self) {
        while let Some(b) = self.byte() {
            if matches!(b, b'\r' | b'\n') {
                break;
            }
        }
    }

    /// The next byte that is not space or comment; Some(None) at the end, None for a comment without one.
    fn clean(&mut self) -> Option<Option<u8>> {
        while let Some(b) = self.byte() {
            match b {
                b'\t' | b' ' | b'\n' | b'\r' => {}
                b'#' => self.line_end(),
                b'/' => match self.text.as_bytes().get(self.at) {
                    Some(b'*') => {
                        self.at += 1;
                        self.at += self.text[self.at..].find("*/")? + 2;
                    }
                    Some(b'/') => {
                        self.at += 1;
                        self.line_end();
                    }
                    _ => return Some(Some(b)),
                },
                _ => return Some(Some(b)),
            }
        }
        Some(None)
    }

    fn value(&mut self, depth: u32) -> Option<Value> {
        if depth > DEPTH {
            return None;
        }
        match self.clean()?? {
            b'{' => self.object(depth + 1),
            b'[' => self.array(depth + 1),
            quote @ (b'"' | b'\'') => self.string(quote).map(Value::Text),
            _ => {
                self.at -= 1;
                self.literal()
            }
        }
    }

    fn string(&mut self, quote: u8) -> Option<String> {
        let mut out = String::new();
        loop {
            match self.char()? {
                c if c == char::from(quote) => return Some(out),
                '\\' => out.push(match self.char()? {
                    'u' => {
                        let from = self.at;
                        for _ in 0..4 {
                            self.char()?;
                        }
                        let code = i32::from_str_radix(&self.text[from..self.at], 16).ok()?;
                        char::from_u32(u32::from(code as u16)).unwrap_or('\u{fffd}')
                    }
                    't' => '\t',
                    'b' => '\u{8}',
                    'n' => '\n',
                    'r' => '\r',
                    'f' => '\u{c}',
                    c => c,
                }),
                c => out.push(c),
            }
        }
    }

    /// A word without quotes: null, true, false, a number, or else a string.
    fn literal(&mut self) -> Option<Value> {
        let rest = &self.text[self.at..];
        let end = rest.find(|c| "\r\n{}[]/\\:,=;# \t\u{c}".contains(c));
        let word = &rest[..end.unwrap_or(rest.len())];
        self.at += word.len();
        let is = |w: &str| word.eq_ignore_ascii_case(w);
        if word.is_empty() {
            return None;
        } else if is("null") {
            return Some(Value::Null);
        } else if is("true") || is("false") {
            return Some(Value::Bool(is("true")));
        }
        if !word.contains('.') {
            let hex = word.strip_prefix("0x").or_else(|| word.strip_prefix("0X"));
            let (digits, base) = match hex {
                Some(digits) => (digits, 16),
                None if word.len() > 1 && word.starts_with('0') => (&word[1..], 8),
                None => (word, 10),
            };
            if let Ok(v) = i64::from_str_radix(digits, base) {
                return Some(Value::Whole(v));
            }
        }
        Some(number(word).map_or_else(|| Value::Text(word.into()), Value::Real))
    }

    fn object(&mut self, depth: u32) -> Option<Value> {
        let mut fields = Vec::new();
        match self.clean()? {
            Some(b'}') => return Some(Value::Object(fields)),
            Some(_) => self.at -= 1,
            None => {}
        }
        loop {
            let Value::Text(name) = self.value(depth)? else {
                return None;
            };
            if !matches!(self.clean()?, Some(b':' | b'=')) {
                return None;
            }
            if self.text.as_bytes().get(self.at) == Some(&b'>') {
                self.at += 1;
            }
            let value = self.value(depth)?;
            // (Its objects refuse a number that isn't one.)
            if matches!(value, Value::Real(v) if !v.is_finite()) {
                return None;
            }
            fields.push((name, value));
            match self.clean()?? {
                b'}' => return Some(Value::Object(fields)),
                b';' | b',' => {}
                _ => return None,
            }
        }
    }

    /// Only checked: nothing asked for is inside one.
    fn array(&mut self, depth: u32) -> Option<Value> {
        loop {
            match self.clean()?? {
                b']' => return Some(Value::Array),
                b',' | b';' => continue,
                _ => self.at -= 1,
            }
            self.value(depth)?;
            match self.clean()?? {
                b']' => return Some(Value::Array),
                b',' | b';' => {}
                _ => return None,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn answer(status: &str) -> Option<Live> {
        parse(&format!(
            "{{'parkingFacilityDynamicInformation':{{facilityActualStatus:{status}}}}}"
        ))
    }

    #[test]
    fn an_answer_is_read() {
        let l = answer("{vacantSpaces:'7.9',lastUpdated:012, full=>\"TRUE\" /* x */}").unwrap();
        assert_eq!(
            (7, 10, true, true, 0),
            (l.free, l.updated_s, l.full, l.open, l.capacity)
        );
        assert!(answer("{vacantSpaces:1}").is_none());
        assert!(answer("{vacantSpaces:1,lastUpdated:NaN}").is_none());
    }

    #[test]
    fn hostile_answers_end() {
        assert!(parse(&"[".repeat(1 << 20)).is_none());
        assert!(parse(&"{a:".repeat(1 << 20)).is_none());
        assert!(parse(&",".repeat(1 << 20)).is_none());
    }

    #[test]
    fn the_first_known_garage() {
        let near = [None, Some((0, 0)), Some((1_000_000, 5000))];
        assert_eq!(Some(2), pick(&near, 1_000_000, 5000));
        assert_eq!(Some(1), pick(&near, 0, 0));
        assert_eq!(None, pick(&near, i64::MAX, 0));
    }
}
