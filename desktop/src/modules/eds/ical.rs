//! iCalendar (RFC 5545) text: unfolding, escaping and folding, and reading property lines. Lines are kept whole, so an
//! update can write back every property it does not know.

/// The value and parameters of one content line. The value is still escaped, as it is in the text.
#[derive(Clone, Debug, PartialEq)]
pub struct Prop {
    /// Parameter names are upper case; values have their quotes removed.
    pub params: Vec<(String, String)>,
    pub value: String,
}

impl Prop {
    pub fn param(&self, key: &str) -> Option<&str> {
        self.params.iter().find(|(k, _)| k == key).map(|(_, v)| v.as_str())
    }
}

/// The unfolded content lines of `text`. A line that starts with a space or a tab continues the one before it.
pub fn unfold(text: &str) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    for raw in text.split('\n') {
        let raw = raw.strip_suffix('\r').unwrap_or(raw);
        match raw.strip_prefix([' ', '\t']) {
            Some(rest) => {
                if let Some(last) = lines.last_mut() {
                    last.push_str(rest);
                }
            }
            None if !raw.is_empty() => lines.push(raw.to_string()),
            None => {}
        }
    }
    lines
}

/// Splits a content line into its upper-case name and its property. None when it has no name or no colon.
pub fn split(line: &str) -> Option<(String, Prop)> {
    let name_end = line.find([';', ':'])?;
    let name = line[..name_end].to_ascii_uppercase();
    let mut rest = &line[name_end..];
    let mut params = Vec::new();
    while let Some(after) = rest.strip_prefix(';') {
        let eq = after.find('=')?;
        let key = &after[..eq];
        // A colon before the "=" means the "=" is in the value, not in a parameter.
        if key.contains(':') {
            return None;
        }
        let value_part = &after[eq + 1..];
        let (value, next) = match value_part.strip_prefix('"') {
            Some(quoted) => {
                let close = quoted.find('"')?;
                (&quoted[..close], &quoted[close + 1..])
            }
            None => {
                let end = value_part.find([';', ':']).unwrap_or(value_part.len());
                (&value_part[..end], &value_part[end..])
            }
        };
        params.push((key.to_ascii_uppercase(), value.to_string()));
        rest = next;
    }
    let value = rest.strip_prefix(':')?;
    Some((name, Prop { params, value: value.to_string() }))
}

/// The first property called `name` (upper case).
pub fn find(lines: &[String], name: &str) -> Option<Prop> {
    find_all(lines, name).into_iter().next()
}

pub fn find_all(lines: &[String], name: &str) -> Vec<Prop> {
    lines
        .iter()
        .filter_map(|line| split(line))
        .filter(|(n, _)| n == name)
        .map(|(_, prop)| prop)
        .collect()
}

/// The text of a property value: `\n`, `\,`, `\;` and `\\` are decoded.
pub fn unescape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    let mut chars = value.chars();
    while let Some(c) = chars.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        match chars.next() {
            Some('n' | 'N') => out.push('\n'),
            Some(other) => out.push(other),
            None => {}
        }
    }
    out
}

/// A text value ready to go in a property. Line breaks and other control characters can never end a line early
/// (which would let page text write properties of its own): they become `\n` or a space.
pub fn escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for c in value.chars() {
        match c {
            '\\' => out.push_str("\\\\"),
            ',' => out.push_str("\\,"),
            ';' => out.push_str("\\;"),
            '\n' => out.push_str("\\n"),
            '\r' => {}
            c if c.is_control() => out.push(' '),
            c => out.push(c),
        }
    }
    out
}

/// One line folded to at most 75 octets per physical line, ending in CRLF. A fold never splits a character.
pub fn fold(line: &str) -> String {
    let mut out = String::with_capacity(line.len() + 8);
    let mut width = 0;
    let mut limit = 75;
    for c in line.chars() {
        let size = c.len_utf8();
        if width + size > limit {
            out.push_str("\r\n ");
            // The space that starts a continuation line counts toward its 75 octets.
            width = 1;
            limit = 75;
        }
        out.push(c);
        width += size;
    }
    out.push_str("\r\n");
    out
}

/// The lines as iCalendar text.
pub fn write(lines: &[String]) -> String {
    lines.iter().map(|line| fold(line)).collect()
}

/// The unfolded lines between each `BEGIN:kind` and its `END:kind`, the markers left out. Lines of nested components
/// stay in, so a component can be written back whole.
pub fn blocks(lines: &[String], kind: &str) -> Vec<Vec<String>> {
    let begin = format!("BEGIN:{kind}");
    let end = format!("END:{kind}");
    let mut out = Vec::new();
    let mut current: Option<Vec<String>> = None;
    for line in lines {
        if current.is_none() {
            if line.eq_ignore_ascii_case(&begin) {
                current = Some(Vec::new());
            }
        } else if line.eq_ignore_ascii_case(&end) {
            out.push(current.take().unwrap_or_default());
        } else if let Some(inner) = current.as_mut() {
            inner.push(line.clone());
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folded_lines_come_back_whole_even_inside_utf8() {
        let line = format!("DESCRIPTION:{}", "árvíztűrő tükörfúrógép ".repeat(12));
        let folded = fold(&line);
        for physical in folded.split("\r\n").filter(|p| !p.is_empty()) {
            assert!(physical.len() <= 75, "{} octets", physical.len());
        }
        assert_eq!(unfold(&folded), vec![line]);
    }

    #[test]
    fn unfolding_joins_continuations_and_skips_blank_lines() {
        let text = "BEGIN:VEVENT\r\nSUMMARY:one\r\n two\r\n\r\n\tthree\r\nEND:VEVENT\n";
        assert_eq!(unfold(text), vec!["BEGIN:VEVENT", "SUMMARY:onetwothree", "END:VEVENT"]);
    }

    #[test]
    fn escaping_round_trips_and_keeps_breaks_out_of_the_line() {
        let raw = "a, b; c\\d\nEND:VEVENT\r\nBEGIN:VALARM";
        let escaped = escape(raw);
        assert!(!escaped.contains('\n') && !escaped.contains('\r'));
        assert_eq!(unescape(&escaped), "a, b; c\\d\nEND:VEVENT\nBEGIN:VALARM");
    }

    #[test]
    fn injected_property_lines_stay_inside_their_value() {
        let title = escape("Meet\r\nATTENDEE:mailto:someone@example.com");
        let line = format!("SUMMARY:{title}");
        let lines = unfold(&write(&[line]));
        assert_eq!(lines.len(), 1);
        assert!(find(&lines, "ATTENDEE").is_none());
    }

    #[test]
    fn property_parameters_and_quoted_values_are_read() {
        let (name, prop) = split("DTSTART;TZID=\"Europe/Budapest\";VALUE=DATE-TIME:20260517T090000").unwrap();
        assert_eq!(name, "DTSTART");
        assert_eq!(prop.param("TZID"), Some("Europe/Budapest"));
        assert_eq!(prop.value, "20260517T090000");
        let (_, quoted) = split("X-NOTE;LABEL=\"a: b; c\":value:with:colons").unwrap();
        assert_eq!(quoted.value, "value:with:colons");
        assert!(split("no colon here").is_none());
    }

    #[test]
    fn blocks_keep_nested_lines_and_unknown_properties() {
        let lines = unfold("BEGIN:VCALENDAR\nX-WR-NAME:home\nBEGIN:VEVENT\nUID:a\nBEGIN:VALARM\nTRIGGER:-PT5M\nEND:VALARM\nX-KEEP:yes\nEND:VEVENT\nEND:VCALENDAR\n");
        let events = blocks(&lines, "VEVENT");
        assert_eq!(events.len(), 1);
        assert_eq!(events[0], vec!["UID:a", "BEGIN:VALARM", "TRIGGER:-PT5M", "END:VALARM", "X-KEEP:yes"]);
    }
}
