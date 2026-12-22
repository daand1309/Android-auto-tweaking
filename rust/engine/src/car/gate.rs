//! The only things this app ever says to the adapter: questions. A `ReadOnlyCommand` can be made here only, and whatever
//! sends takes nothing else. (Kotlin's own gate, `ReadOnly` in `ObdLink.kt`, stays the last check before the socket.)
//!
//! 01 live values, 02 freeze frame (value + frame), 03/07/0A fault codes, 06 on-board test results, 09 00/02/04/0A vehicle
//! info; read questions to the car's other computers: 21 xx (Mitsubishi read-by-local-id), 22 xxxx (UDS read-by-identifier),
//! 1A xx (KWP read-identification), 19 02 FF and 18 02 FF 00 (read fault codes: they stay in the computer); and the adapter's
//! own settings to address them. Never 04 (clear codes), 08 (control), 10 (sessions), 11 (reset), 14 (clear), 27 (security
//! access), 2E/3B (write), 2F (actuators), 31 (routines), 34-37 (download), or anything else that writes or controls.

/// A question that passed the gate.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct ReadOnlyCommand(String);

impl ReadOnlyCommand {
    /// The command, if it is one that only reads.
    pub fn new(cmd: &str) -> Option<Self> {
        allowed(cmd).then(|| ReadOnlyCommand(cmd.into()))
    }
    pub fn text(&self) -> &str {
        &self.0
    }
}

fn allowed(cmd: &str) -> bool {
    if let Some(setting) = cmd.strip_prefix("AT") {
        return match setting {
            "Z" | "E0" | "L0" | "S0" | "H0" | "H1" | "AT1" | "SP0" | "DP" | "I" | "RV" | "AR" => {
                true
            }
            _ => {
                let digits = |prefix, n| setting.strip_prefix(prefix).is_some_and(|d| hex(d, n));
                // (No setting starts with another one's name and still has that one's length.)
                digits("SH", 3)
                    || digits("CRA", 3)
                    || digits("CF", 3)
                    || digits("CM", 3)
                    || digits("ST", 2)
            }
        };
    }
    // (Bytes, not characters: a character of two bytes is no hex digit.)
    let Some((service, data)) = cmd.split_at_checked(2) else {
        return false;
    };
    match service {
        "01" => (1..=6).any(|n| hex(data, 2 * n)),
        "02" => data.strip_suffix("00").is_some_and(|d| hex(d, 2)),
        "03" | "07" | "0A" => data.is_empty(),
        "06" | "1A" | "21" => hex(data, 2),
        "09" => matches!(data, "00" | "02" | "04" | "0A"),
        "18" => data == "02FF00",
        "19" => data == "02FF",
        "22" => hex(data, 4),
        _ => false,
    }
}

fn hex(s: &str, digits: usize) -> bool {
    s.len() == digits && s.bytes().all(|c| matches!(c, b'0'..=b'9' | b'A'..=b'F'))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_service_from_00_to_ff() {
        let reads = [
            "01", "02", "03", "06", "07", "09", "0A", "18", "19", "1A", "21", "22",
        ];
        for service in 0..=0xFFu8 {
            let s = format!("{service:02X}");
            let passed: Vec<_> = [
                "",
                "0",
                "00",
                "01",
                "02",
                "0000",
                "02FF",
                "F187",
                "000000",
                "02FF00",
                "010203040506",
                "01020304050607",
            ]
            .iter()
            .map(|data| format!("{s}{data}"))
            .filter(|c| ReadOnlyCommand::new(c).is_some())
            .collect();
            assert_eq!(
                !passed.is_empty(),
                reads.contains(&s.as_str()),
                "{s}: {passed:?}"
            );
        }
    }

    #[test]
    fn nothing_hides_in_a_question() {
        for no in [
            "",
            "0",
            "04",
            "14FF00",
            "2701",
            "1092",
            "3E00",
            "3B01",
            "2E0101",
            "2F0101",
            "3101",
            "1101",
            "010c",
            "01 0C",
            " 010C",
            "010C\r04",
            "0621\r04",
            "010C\n",
            "04\r010C",
            "AT",
            "ATMA",
            "ATSH7E",
            "ATSH7E0\r04",
            "ATCRA50",
            "ATPP",
            "ATWS",
            "ATST321",
            "é00",
            "01é",
        ] {
            assert_eq!(ReadOnlyCommand::new(no), None, "{no:?}");
        }
        assert_eq!(ReadOnlyCommand::new("2101").unwrap().text(), "2101");
    }
}
