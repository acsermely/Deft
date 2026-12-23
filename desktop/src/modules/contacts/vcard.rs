//! vCard 3.0 cards for contacts: the fields the bridge shows and changes. Everything else in a card is kept as it is,
//! so an update from here does not drop photos, addresses or notes that another app wrote.
use super::super::eds::ical::{self, unescape};

/// The fields of a card that the bridge reads.
#[derive(Debug, PartialEq)]
pub struct Card {
    pub uid: String,
    pub name: String,
    pub phones: Vec<String>,
    pub emails: Vec<String>,
    pub org: String,
}

/// The first card in `text`, or None when there is none.
pub fn parse(text: &str) -> Option<Card> {
    let lines = ical::unfold(text);
    let card = ical::blocks(&lines, "VCARD").into_iter().next()?;
    let value = |name: &str| ical::find(&card, name).map(|p| unescape(&p.value));
    let name = value("FN")
        .filter(|n| !n.trim().is_empty())
        .or_else(|| {
            // N is family;given;...: the name is shown given first.
            let n = ical::find(&card, "N")?.value;
            let mut parts = n.split(';');
            let family = unescape(parts.next().unwrap_or(""));
            let given = unescape(parts.next().unwrap_or(""));
            Some(format!("{given} {family}").trim().to_string())
        })
        .unwrap_or_default();
    Some(Card {
        uid: value("UID").unwrap_or_default(),
        name,
        phones: ical::find_all(&card, "TEL").into_iter().map(|p| unescape(&p.value)).collect(),
        emails: ical::find_all(&card, "EMAIL").into_iter().map(|p| unescape(&p.value)).collect(),
        org: value("ORG").map(|o| o.split(';').next().unwrap_or("").to_string()).unwrap_or_default(),
    })
}

/// The lines of a new card with the given fields. A field that is empty is left out.
pub fn create(uid: &str, name: &str, phone: &str, email: &str, org: &str) -> Vec<String> {
    let mut lines = vec![
        "BEGIN:VCARD".to_string(),
        "VERSION:3.0".to_string(),
        format!("UID:{}", ical::escape(uid)),
        format!("FN:{}", ical::escape(name)),
        format!("N:;{};;;", ical::escape(name)),
    ];
    if !phone.is_empty() {
        lines.push(format!("TEL;TYPE=CELL:{}", ical::escape(phone)));
    }
    if !email.is_empty() {
        lines.push(format!("EMAIL;TYPE=INTERNET:{}", ical::escape(email)));
    }
    if !org.is_empty() {
        lines.push(format!("ORG:{}", ical::escape(org)));
    }
    lines.push("END:VCARD".to_string());
    lines
}

/// Changes the given fields of the card in `lines` (unfolded). None leaves a field alone. An empty value removes the
/// field: for a phone or an e-mail that is the first one, as the macOS code does. A missing field is added.
pub fn update(lines: &mut Vec<String>, name: Option<&str>, phone: Option<&str>, email: Option<&str>, org: Option<&str>) {
    if let Some(name) = name {
        replace(lines, "FN", Some(ical::escape(name)), "FN");
        replace(lines, "N", Some(format!(";{};;;", ical::escape(name))), "N");
    }
    replace(lines, "TEL", phone.map(ical::escape), "TEL;TYPE=CELL");
    replace(lines, "EMAIL", email.map(ical::escape), "EMAIL;TYPE=INTERNET");
    replace(lines, "ORG", org.map(ical::escape), "ORG");
}

/// Sets the value of the first property called `name`, keeping its parameters. `value` is already escaped; Some("")
/// removes the property. `default` is the start of the line to add when there is none.
fn replace(lines: &mut Vec<String>, name: &str, value: Option<String>, default: &str) {
    let Some(value) = value else { return };
    let index = lines.iter().position(|l| ical::split(l).is_some_and(|(n, _)| n == name));
    match (index, value.is_empty()) {
        (Some(i), true) => {
            lines.remove(i);
        }
        (Some(i), false) => {
            let prefix = lines[i].split_once(':').map_or(name, |(prefix, _)| prefix).to_string();
            lines[i] = format!("{prefix}:{value}");
        }
        (None, false) => {
            let end = lines.iter().rposition(|l| l.eq_ignore_ascii_case("END:VCARD")).unwrap_or(lines.len());
            lines.insert(end, format!("{default}:{value}"));
        }
        (None, true) => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn card(text: &str) -> Vec<String> {
        ical::unfold(text)
    }

    #[test]
    fn a_card_reads_its_fields() {
        let c = parse("BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u1\r\nFN:Ada Lovelace\r\nTEL;TYPE=CELL:+36 1\r\nTEL:+36 2\r\nEMAIL:ada@example.com\r\nORG:Analytical Engines;Research\r\nEND:VCARD\r\n")
            .unwrap();
        assert_eq!(c.uid, "u1");
        assert_eq!(c.name, "Ada Lovelace");
        assert_eq!(c.phones, vec!["+36 1", "+36 2"]);
        assert_eq!(c.emails, vec!["ada@example.com"]);
        assert_eq!(c.org, "Analytical Engines");
    }

    #[test]
    fn a_missing_full_name_comes_from_n_given_first() {
        let c = parse("BEGIN:VCARD\nUID:u\nN:Lovelace;Ada;;;\nEND:VCARD\n").unwrap();
        assert_eq!(c.name, "Ada Lovelace");
        assert!(parse("no card here").is_none());
    }

    #[test]
    fn folded_and_escaped_values_are_decoded() {
        let c = parse("BEGIN:VCARD\nUID:u\nFN:Smith\\, John\\; Jr\nNOTE:one\n  two\nEND:VCARD\n").unwrap();
        assert_eq!(c.name, "Smith, John; Jr");
    }

    #[test]
    fn a_new_card_is_escaped_and_has_no_stray_lines() {
        let lines = create("u2", "Evil\r\nEND:VCARD\r\nBEGIN:VCARD", "+36\nADR:x", "a;b@example.com", "");
        let text = ical::write(&lines);
        let back = parse(&text).unwrap();
        assert_eq!(back.name, "Evil\nEND:VCARD\nBEGIN:VCARD");
        assert_eq!(back.phones, vec!["+36\nADR:x"]);
        assert!(ical::find(&ical::unfold(&text), "ADR").is_none());
        assert!(back.org.is_empty());
    }

    #[test]
    fn an_update_keeps_unknown_properties() {
        let mut lines = card("BEGIN:VCARD\nVERSION:3.0\nUID:u\nFN:Old\nPHOTO;ENCODING=b:AAAA\nTEL;TYPE=HOME:111\nTEL:222\nX-CUSTOM:keep me\nEND:VCARD\n");
        update(&mut lines, Some("New Name"), Some("333"), None, Some("Acme"));
        assert!(lines.contains(&"PHOTO;ENCODING=b:AAAA".to_string()));
        assert!(lines.contains(&"X-CUSTOM:keep me".to_string()));
        assert!(lines.contains(&"FN:New Name".to_string()));
        assert!(lines.contains(&"TEL;TYPE=HOME:333".to_string()), "{lines:?}");
        assert!(lines.contains(&"TEL:222".to_string()));
        assert!(lines.contains(&"ORG:Acme".to_string()));
    }

    #[test]
    fn an_empty_value_removes_the_first_phone_and_a_missing_one_is_added() {
        let mut lines = card("BEGIN:VCARD\nUID:u\nTEL:111\nTEL:222\nEND:VCARD\n");
        update(&mut lines, None, Some(""), None, None);
        assert_eq!(lines, card("BEGIN:VCARD\nUID:u\nTEL:222\nEND:VCARD\n"));
        let mut bare = card("BEGIN:VCARD\nUID:u\nEND:VCARD\n");
        update(&mut bare, None, None, Some("a@example.com"), None);
        assert_eq!(bare[2], "EMAIL;TYPE=INTERNET:a@example.com");
    }
}
