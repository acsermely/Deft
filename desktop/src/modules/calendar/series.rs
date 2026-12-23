//! Calendar instances: when each event happens inside a time range. A repeating event is expanded from its RRULE,
//! RDATE and EXDATE lines; RECURRENCE-ID components change or cancel one repeat.
use super::super::eds::ical::{self, Prop};
use super::zone::{self, Zone, DAY};
use std::collections::{BTreeMap, HashMap, HashSet};

/// Periods (days, weeks, months or years) walked from the start of a rule. A rule that runs past this is cut short.
const MAX_PERIODS: i64 = 60_000;
/// Instances kept for one series in one call: the first this many in time order, so a busy rule cannot flood a reply.
const MAX_KEYS: usize = 20_000;
/// Day checks that one `expand` call may spend on all rules together. A rule that never matches (the 30th of February,
/// say) walks every period up to MAX_PERIODS; this bounds that work so a page with many such series stays quick.
pub const WORK_BUDGET: u64 = 2_000_000;
/// Largest INTERVAL accepted. Bigger values cannot repeat inside any real range, and this keeps period arithmetic far
/// from overflow.
const MAX_INTERVAL: i64 = 1_000_000;

/// One instance to show: UTC seconds. An all-day instance starts and ends at UTC midnights.
#[derive(Clone, Debug, PartialEq)]
pub struct Row {
    pub uid: String,
    pub start: i64,
    pub end: i64,
    pub all_day: bool,
    pub title: String,
    pub description: String,
    pub recurring: bool,
}

/// A date or date-time as a property gives it. `wall` is the clock time as if it were UTC (for an all-day date, its
/// midnight).
#[derive(Clone, Debug)]
struct When {
    all_day: bool,
    zone: Zone,
    wall: i64,
}

impl When {
    /// UTC seconds of this moment.
    fn key(&self) -> i64 {
        if self.all_day { self.wall } else { self.zone.to_utc(self.wall) }
    }
}

/// The instance key of a date or time, read in the same kind as the series' DTSTART: a date becomes the start's
/// clock time on that day, and a time becomes its date.
fn key_like(when: &When, start: &When) -> i64 {
    match (when.all_day, start.all_day) {
        (true, false) => {
            let day = when.wall.div_euclid(DAY) * DAY;
            start.zone.to_utc(day + start.wall.rem_euclid(DAY))
        }
        (false, true) => when.zone.to_utc(when.wall).div_euclid(DAY) * DAY,
        _ => when.key(),
    }
}

fn digits(s: &str) -> Option<i64> {
    (!s.is_empty() && s.bytes().all(|b| b.is_ascii_digit())).then(|| s.parse().ok()).flatten()
}

/// A DATE or DATE-TIME value (`20260517` or `20260517T090000[Z]`), in its TZID zone.
fn parse_when(prop: &Prop) -> Option<When> {
    let v = prop.value.trim();
    let date_only = prop.param("VALUE") == Some("DATE") || (v.len() == 8 && !v.contains('T'));
    let (y, m, d) = (digits(v.get(0..4)?)?, digits(v.get(4..6)?)?, digits(v.get(6..8)?)?);
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return None;
    }
    let days = zone::days_from_civil(y, m, d);
    if date_only {
        return Some(When { all_day: true, zone: Zone::utc(), wall: days * DAY });
    }
    if v.as_bytes().get(8) != Some(&b'T') {
        return None;
    }
    let (h, mi, s) = (digits(v.get(9..11)?)?, digits(v.get(11..13)?)?, digits(v.get(13..15)?)?);
    if h > 23 || mi > 59 || s > 60 {
        return None;
    }
    let zone = if v.ends_with('Z') {
        Zone::utc()
    } else {
        prop.param("TZID").and_then(zone::named).unwrap_or_else(zone::local)
    };
    Some(When { all_day: false, zone, wall: days * DAY + h * 3600 + mi * 60 + s })
}

/// An ISO 8601 duration (`PT1H30M`, `-P1W`, `P2DT3H`) in seconds.
pub fn parse_duration(s: &str) -> Option<i64> {
    let (negative, s) = match s.strip_prefix('-') {
        Some(rest) => (true, rest),
        None => (false, s.strip_prefix('+').unwrap_or(s)),
    };
    let body = s.strip_prefix('P')?;
    let mut total: i64 = 0;
    let mut number = String::new();
    let mut in_time = false;
    let mut any = false;
    for c in body.chars() {
        match c {
            'T' => in_time = true,
            '0'..='9' => number.push(c),
            unit => {
                let n: i64 = number.parse().ok()?;
                number.clear();
                any = true;
                let size = match (unit, in_time) {
                    ('W', false) => 7 * DAY,
                    ('D', false) => DAY,
                    ('H', true) => 3600,
                    ('M', true) => 60,
                    ('S', true) => 1,
                    _ => return None,
                };
                total = total.saturating_add(n.saturating_mul(size));
            }
        }
    }
    if !number.is_empty() || !any {
        return None;
    }
    Some(if negative { -total } else { total })
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Freq {
    Daily,
    Weekly,
    Monthly,
    Yearly,
}

/// The parts of an RRULE this module expands. Anything else makes the rule unsupported.
#[derive(Debug, PartialEq)]
struct Rule {
    freq: Freq,
    interval: i64,
    count: Option<i64>,
    /// UTC seconds; a date-only UNTIL includes its whole day.
    until: Option<i64>,
    /// (ordinal, weekday 0 = Monday). Ordinal 0 means every such weekday.
    byday: Vec<(i64, i64)>,
    bymonthday: Vec<i64>,
    bymonth: Vec<i64>,
    wkst: i64,
}

const WEEKDAYS: [&str; 7] = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"];

/// Reads an RRULE value. None means it has a part this module cannot expand.
fn parse_rule(value: &str, start: &When) -> Option<Rule> {
    let mut freq = None;
    let mut rule = Rule {
        freq: Freq::Daily,
        interval: 1,
        count: None,
        until: None,
        byday: Vec::new(),
        bymonthday: Vec::new(),
        bymonth: Vec::new(),
        wkst: 0,
    };
    for part in value.split(';') {
        let (key, v) = part.split_once('=')?;
        match key.to_ascii_uppercase().as_str() {
            "FREQ" => {
                freq = Some(match v {
                    "DAILY" => Freq::Daily,
                    "WEEKLY" => Freq::Weekly,
                    "MONTHLY" => Freq::Monthly,
                    "YEARLY" => Freq::Yearly,
                    _ => return None,
                })
            }
            "INTERVAL" => rule.interval = v.parse().ok().filter(|n| (1..=MAX_INTERVAL).contains(n))?,
            "COUNT" => rule.count = Some(v.parse().ok().filter(|n| *n >= 1)?),
            "UNTIL" => {
                let when = parse_when(&Prop { params: Vec::new(), value: v.to_string() })?;
                rule.until = Some(if when.all_day { when.wall + DAY - 1 } else { when.key() });
            }
            "BYDAY" => {
                for item in v.split(',') {
                    // Outside text: the cut may fall inside a multi-byte character, which is a bad item, not a panic.
                    let cut = item.len().checked_sub(2)?;
                    let (ord_text, day) = (item.get(..cut)?, item.get(cut..)?);
                    let wd = WEEKDAYS.iter().position(|d| *d == day)? as i64;
                    let ord = if ord_text.is_empty() || ord_text == "+" { 0 } else { ord_text.parse().ok()? };
                    if ord != 0 && !(-53..=53).contains(&ord) {
                        return None;
                    }
                    rule.byday.push((ord, wd));
                }
            }
            "BYMONTHDAY" => {
                for item in v.split(',') {
                    let n: i64 = item.parse().ok()?;
                    // Checked as a range, not with abs(), which overflows for i64::MIN.
                    if n == 0 || !(-31..=31).contains(&n) {
                        return None;
                    }
                    rule.bymonthday.push(n);
                }
            }
            "BYMONTH" => {
                for item in v.split(',') {
                    let n: i64 = item.parse().ok()?;
                    if !(1..=12).contains(&n) {
                        return None;
                    }
                    rule.bymonth.push(n);
                }
            }
            "WKST" => rule.wkst = WEEKDAYS.iter().position(|d| *d == v)? as i64,
            // Parts that select within a period are not expanded.
            "BYSETPOS" | "BYWEEKNO" | "BYYEARDAY" | "BYHOUR" | "BYMINUTE" | "BYSECOND" => return None,
            _ => {}
        }
    }
    rule.freq = freq?;
    let d0 = start.wall.div_euclid(DAY);
    let (_, m0, day0) = zone::civil_from_days(d0);
    let wd0 = zone::weekday(d0);
    // The defaults of RFC 5545 for what a rule leaves out, taken from DTSTART.
    match rule.freq {
        Freq::Weekly if rule.byday.is_empty() => rule.byday.push((0, wd0)),
        Freq::Monthly if rule.byday.is_empty() && rule.bymonthday.is_empty() => rule.bymonthday.push(day0),
        Freq::Yearly if rule.bymonth.is_empty() && rule.byday.is_empty() && rule.bymonthday.is_empty() => {
            rule.bymonth.push(m0);
            rule.bymonthday.push(day0);
        }
        _ => {}
    }
    // An ordinal such as "2TU" needs a month to count in.
    let ordinal_needs_month = rule.freq == Freq::Yearly && rule.bymonth.is_empty();
    if ordinal_needs_month && rule.byday.iter().any(|(ord, _)| *ord != 0) {
        return None;
    }
    Some(rule)
}

/// Whether the day (days since 1970) passes every part of the rule.
fn matches(rule: &Rule, d: i64) -> bool {
    let (y, m, day) = zone::civil_from_days(d);
    let month_length = zone::days_in_month(y, m);
    (rule.bymonth.is_empty() || rule.bymonth.contains(&m))
        && (rule.bymonthday.is_empty()
            || rule.bymonthday.iter().any(|n| if *n > 0 { *n == day } else { month_length + n + 1 == day }))
        && (rule.byday.is_empty()
            || rule.byday.iter().any(|(ord, wd)| {
                *wd == zone::weekday(d)
                    && (*ord == 0
                        || if *ord > 0 {
                            (day - 1) / 7 + 1 == *ord
                        } else {
                            (month_length - day) / 7 + 1 == -ord
                        })
            }))
}

/// The days a period covers, in order: a day, a week from WKST, a month or a year, `interval` periods after the start.
fn period_days(rule: &Rule, d0: i64, p: i64) -> Vec<i64> {
    let step = rule.interval * p;
    match rule.freq {
        Freq::Daily => vec![d0 + step],
        Freq::Weekly => {
            let week = d0 - (zone::weekday(d0) - rule.wkst).rem_euclid(7);
            let first = week + 7 * step;
            (first..first + 7).collect()
        }
        Freq::Monthly => {
            let (y, m, _) = zone::civil_from_days(d0);
            let total = y * 12 + (m - 1) + step;
            let (y, m) = (total.div_euclid(12), total.rem_euclid(12) + 1);
            (1..=zone::days_in_month(y, m)).map(|dd| zone::days_from_civil(y, m, dd)).collect()
        }
        Freq::Yearly => {
            let (y, _, _) = zone::civil_from_days(d0);
            let y = y + step;
            (zone::days_from_civil(y, 1, 1)..zone::days_from_civil(y + 1, 1, 1)).collect()
        }
    }
}

/// The instance keys of a rule, in time order, from its first repeat up to `to`, that `keep` accepts; at most `limit`.
/// Repeats before the window are not stored: with COUNT they are still counted, without it whole periods are skipped.
/// `work` is the day-check budget left for the call; the walk stops when it runs out. The first repeat is DTSTART
/// itself, which counts even when the rule would not pick it.
fn rule_keys(
    rule: &Rule,
    start: &When,
    duration: i64,
    window: (i64, i64),
    limit: usize,
    work: &mut u64,
    keep: &dyn Fn(i64) -> bool,
) -> Vec<i64> {
    let (from, to) = window;
    let d0 = start.wall.div_euclid(DAY);
    let time = if start.all_day { 0 } else { start.wall.rem_euclid(DAY) };
    let key = |d: i64| if start.all_day { d * DAY } else { start.zone.to_utc(d * DAY + time) };
    let mut out = Vec::new();
    let mut count: i64 = 0;
    for p in 0..MAX_PERIODS {
        if *work == 0 || out.len() >= limit.min(MAX_KEYS) {
            break;
        }
        *work = work.saturating_sub(1);
        let days = period_days(rule, d0, p);
        let (Some(first), Some(last)) = (days.first(), days.last()) else { continue };
        if key(*first) > to {
            break;
        }
        // Without COUNT, a period that ends before the window changes nothing that is shown, so it is not checked.
        if rule.count.is_none() && key(*last).saturating_add(duration) < from {
            continue;
        }
        *work = work.saturating_sub(days.len() as u64);
        let mut picks: Vec<i64> = days.iter().copied().filter(|d| *d >= d0 && matches(rule, *d)).collect();
        if p == 0 && !picks.contains(&d0) {
            picks.insert(0, d0);
        }
        for d in picks {
            let k = key(d);
            if rule.until.is_some_and(|until| k > until) || rule.count.is_some_and(|max| count >= max) || k > to {
                return out;
            }
            count += 1;
            if k.saturating_add(duration) >= from && keep(k) {
                out.push(k);
                if out.len() >= limit.min(MAX_KEYS) {
                    return out;
                }
            }
        }
    }
    out
}

/// Whether an instance from `start` to `end` shows in the range `[from, to)`. A zero-length one shows at its start.
fn overlaps(start: i64, end: i64, from: i64, to: i64) -> bool {
    start < to && (end > from || (end == start && start >= from))
}

/// The dates of an RDATE or EXDATE property (all of them, with commas and several lines), as instance keys.
fn date_keys(lines: &[String], name: &str, start: &When) -> HashSet<i64> {
    let mut keys = HashSet::new();
    for prop in ical::find_all(lines, name) {
        for piece in prop.value.split(',') {
            let piece = piece.split('/').next().unwrap_or("").trim();
            let value = Prop { params: prop.params.clone(), value: piece.to_string() };
            if let Some(when) = parse_when(&value) {
                keys.insert(key_like(&when, start));
            }
        }
    }
    keys
}

/// The instance keys of one event component's own times and length.
struct Timing {
    start: When,
    duration: i64,
}

fn timing(lines: &[String]) -> Option<Timing> {
    let start = parse_when(&ical::find(lines, "DTSTART")?)?;
    let duration = if let Some(end) = ical::find(lines, "DTEND").and_then(|p| parse_when(&p)) {
        (key_like(&end, &start) - start.key()).max(0)
    } else if let Some(d) = ical::find(lines, "DURATION").and_then(|p| parse_duration(&p.value)) {
        d.max(0)
    } else if start.all_day {
        DAY
    } else {
        0
    };
    Some(Timing { start, duration })
}

/// The start and end (UTC seconds) and whether it is all day, of an event component. For editing.
pub fn times(lines: &[String]) -> Option<(i64, i64, bool)> {
    let t = timing(lines)?;
    let start = t.start.key();
    Some((start, start + t.duration, t.start.all_day))
}

/// Every instance of the event components in `components` (inner lines of each VEVENT) that overlaps `[from, to)`,
/// ordered by start, at most `limit`. Components sharing a UID are one series.
pub fn expand(components: &[Vec<String>], from: i64, to: i64, limit: usize) -> Vec<Row> {
    let mut work = WORK_BUDGET;
    expand_within(components, from, to, limit, &mut work)
}

/// As `expand`, spending from `work` (day checks left for the whole call). A caller that expands several calendars
/// passes one budget through all of them.
pub fn expand_within(components: &[Vec<String>], from: i64, to: i64, limit: usize, work: &mut u64) -> Vec<Row> {
    let mut masters: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut overrides: HashMap<String, Vec<Vec<String>>> = HashMap::new();
    for lines in components {
        let Some(uid) = ical::find(lines, "UID").map(|p| ical::unescape(&p.value)) else { continue };
        if uid.is_empty() {
            continue;
        }
        if ical::find(lines, "RECURRENCE-ID").is_some() {
            overrides.entry(uid).or_default().push(lines.clone());
        } else {
            masters.entry(uid).or_insert_with(|| lines.clone());
        }
    }
    let mut rows = Vec::new();
    for (uid, master) in &masters {
        let overrides = overrides.get(uid).map(Vec::as_slice).unwrap_or(&[]);
        rows.extend(series_rows(uid, master, overrides, (from, to), limit, work));
    }
    rows.sort_by(|a, b| a.start.cmp(&b.start).then_with(|| a.uid.cmp(&b.uid)));
    rows.truncate(limit);
    rows
}

/// A repeat that an override changes or cancels. Its own text is kept as written; `None` means the master's.
struct Moved {
    start: i64,
    end: i64,
    title: Option<String>,
    description: Option<String>,
    cancelled: bool,
}

/// The rows of one series in the window, at most `limit`, in time order. Text is copied only into rows returned.
fn series_rows(
    uid: &str,
    master: &[String],
    overrides: &[Vec<String>],
    window: (i64, i64),
    limit: usize,
    work: &mut u64,
) -> Vec<Row> {
    let (from, to) = window;
    let Some(t) = timing(master) else { return Vec::new() };
    let start = &t.start;
    let exdates = date_keys(master, "EXDATE", start);
    let recurring = ical::find(master, "RRULE").is_some() || !ical::find_all(master, "RDATE").is_empty();

    let mut moved: HashMap<i64, Moved> = HashMap::new();
    for lines in overrides {
        let (Some(rid), Some(own)) = (ical::find(lines, "RECURRENCE-ID").and_then(|p| parse_when(&p)), timing(lines))
        else {
            continue;
        };
        let duration = if ical::find(lines, "DTEND").is_some() || ical::find(lines, "DURATION").is_some() {
            own.duration
        } else {
            t.duration
        };
        let own_start = own.start.key();
        moved.insert(
            key_like(&rid, start),
            Moved {
                start: own_start,
                end: own_start.saturating_add(duration),
                title: ical::find(lines, "SUMMARY").map(|p| ical::unescape(&p.value)),
                description: ical::find(lines, "DESCRIPTION").map(|p| ical::unescape(&p.value)),
                cancelled: ical::find(lines, "STATUS").is_some_and(|p| p.value.eq_ignore_ascii_case("CANCELLED")),
            },
        );
    }

    // Whether the repeat at key `k` shows in the window: not excluded, not cancelled, and overlapping where it now is.
    let shows = |k: i64| -> bool {
        if exdates.contains(&k) {
            return false;
        }
        match moved.get(&k) {
            Some(m) => !m.cancelled && overlaps(m.start, m.end, from, to),
            None => overlaps(k, k.saturating_add(t.duration), from, to),
        }
    };

    // A rule this module cannot expand shows only its first repeat: a guessed series would put repeats at wrong times.
    let mut stored: Vec<i64> = match ical::find(master, "RRULE").and_then(|p| parse_rule(&p.value, start)) {
        Some(rule) => rule_keys(&rule, start, t.duration, (from, to), limit, work, &shows),
        None if shows(start.key()) => vec![start.key()],
        None => Vec::new(),
    };
    stored.extend(date_keys(master, "RDATE", start).into_iter().filter(|k| shows(*k)));
    stored.sort_unstable();
    stored.dedup();

    let (master_title, master_description) = (title_of(master), description_of(master));
    let row = |s: i64, e: i64, m: Option<&Moved>| Row {
        uid: uid.to_string(),
        start: s,
        end: e,
        all_day: start.all_day,
        title: m.and_then(|m| m.title.clone()).unwrap_or_else(|| master_title.clone()),
        description: m.and_then(|m| m.description.clone()).unwrap_or_else(|| master_description.clone()),
        recurring,
    };
    let mut rows = Vec::new();
    for k in &stored {
        match moved.get(k) {
            Some(m) => rows.push(row(m.start, m.end, Some(m))),
            None => rows.push(row(*k, k.saturating_add(t.duration), None)),
        }
    }
    // A moved repeat whose original time is not in the rule still shows where it was moved to.
    for (rid, m) in &moved {
        if stored.binary_search(rid).is_ok() || exdates.contains(rid) || m.cancelled || !overlaps(m.start, m.end, from, to)
        {
            continue;
        }
        rows.push(row(m.start, m.end, Some(m)));
    }
    rows.sort_by_key(|r| r.start);
    rows.truncate(limit);
    rows
}

fn title_of(master: &[String]) -> String {
    ical::find(master, "SUMMARY").map(|p| ical::unescape(&p.value)).unwrap_or_default()
}

fn description_of(master: &[String]) -> String {
    ical::find(master, "DESCRIPTION").map(|p| ical::unescape(&p.value)).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lines(text: &str) -> Vec<String> {
        ical::unfold(text)
    }

    fn event(extra: &str) -> Vec<String> {
        lines(&format!("BEGIN:VEVENT\nUID:e1\nSUMMARY:Standup\n{extra}END:VEVENT\n"))
            .into_iter()
            .filter(|l| !l.starts_with("BEGIN") && !l.starts_with("END"))
            .collect()
    }

    fn day(y: i64, m: i64, d: i64) -> i64 {
        zone::days_from_civil(y, m, d) * DAY
    }

    fn starts(rows: &[Row]) -> Vec<String> {
        rows.iter().map(|r| zone::stamp(r.start)).collect()
    }

    #[test]
    fn durations_parse() {
        assert_eq!(parse_duration("PT1H30M"), Some(5400));
        assert_eq!(parse_duration("-P1W"), Some(-7 * DAY));
        assert_eq!(parse_duration("P2DT3H"), Some(2 * DAY + 3 * 3600));
        assert_eq!(parse_duration("1H"), None);
        assert_eq!(parse_duration("PT"), None);
        assert_eq!(parse_duration("PT5X"), None);
    }

    #[test]
    fn a_timed_event_in_a_zone_shows_at_its_utc_time() {
        let ev = event("DTSTART;TZID=Europe/Budapest:20260517T090000\nDTEND;TZID=Europe/Budapest:20260517T093000\n");
        let rows = expand(&[ev], day(2026, 5, 17), day(2026, 5, 18), 100);
        assert_eq!(rows.len(), 1);
        assert_eq!(zone::stamp(rows[0].start), "20260517T070000Z");
        assert_eq!(rows[0].end - rows[0].start, 1800);
        assert!(!rows[0].recurring);
    }

    #[test]
    fn a_weekly_rule_keeps_the_wall_clock_time_across_the_summer_change() {
        let ev = event(
            "DTSTART;TZID=Europe/Budapest:20260316T090000\nDTEND;TZID=Europe/Budapest:20260316T100000\nRRULE:FREQ=WEEKLY;COUNT=6\n",
        );
        let rows = expand(&[ev], day(2026, 3, 1), day(2026, 5, 1), 100);
        let got = starts(&rows);
        // Mondays at 09:00 Budapest: 08:00 UTC before 29 March, 07:00 UTC after it.
        assert_eq!(got[0], "20260316T080000Z");
        assert_eq!(got[1], "20260323T080000Z");
        assert_eq!(got[2], "20260330T070000Z");
        assert_eq!(got[5], "20260420T070000Z");
        assert_eq!(got.len(), 6); // COUNT=6 ends the series on 20 April
    }

    #[test]
    fn count_and_until_bound_a_series() {
        let by_count = event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY;COUNT=3\n");
        assert_eq!(expand(&[by_count], day(2026, 1, 1), day(2027, 1, 1), 100).len(), 3);
        let by_until = event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY;UNTIL=20260103T100000Z\n");
        assert_eq!(expand(&[by_until], day(2026, 1, 1), day(2027, 1, 1), 100).len(), 3);
    }

    #[test]
    fn interval_and_byday_pick_the_right_days() {
        // Every second week on Monday and Wednesday, starting Monday 5 January 2026.
        let ev = event("DTSTART:20260105T100000Z\nDTEND:20260105T110000Z\nRRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE\n");
        let rows = expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 100);
        assert_eq!(
            starts(&rows),
            vec!["20260105T100000Z", "20260107T100000Z", "20260119T100000Z", "20260121T100000Z"]
        );
    }

    #[test]
    fn monthly_by_monthday_and_ordinal_weekday() {
        let monthday = event("DTSTART:20260115T100000Z\nDTEND:20260115T110000Z\nRRULE:FREQ=MONTHLY;BYMONTHDAY=-1,15\n");
        let rows = expand(&[monthday], day(2026, 1, 1), day(2026, 3, 1), 100);
        assert_eq!(starts(&rows), vec!["20260115T100000Z", "20260131T100000Z", "20260215T100000Z", "20260228T100000Z"]);
        // The last Friday of each month (-1FR); 2026-01-30 is a Friday.
        let last_friday = event("DTSTART:20260130T100000Z\nDTEND:20260130T110000Z\nRRULE:FREQ=MONTHLY;BYDAY=-1FR;COUNT=2\n");
        let rows = expand(&[last_friday], day(2026, 1, 1), day(2026, 12, 31), 100);
        assert_eq!(starts(&rows), vec!["20260130T100000Z", "20260227T100000Z"]);
    }

    #[test]
    fn yearly_rule_repeats_on_the_same_date() {
        let ev = event("DTSTART;VALUE=DATE:20200229\nDTEND;VALUE=DATE:20200230\nRRULE:FREQ=YEARLY\n");
        let rows = expand(&[ev], day(2026, 1, 1), day(2029, 1, 1), 100);
        // 29 February exists in 2028 only in this window.
        let got: Vec<String> = rows.iter().map(|r| zone::date_stamp(r.start)).collect();
        assert_eq!(got, vec!["20280229"]);
        assert!(rows.iter().all(|r| r.all_day));
    }

    #[test]
    fn exdate_removes_and_rdate_adds_instances() {
        let ev = event(
            "DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY;COUNT=3\nEXDATE:20260102T100000Z\nRDATE:20260110T100000Z\n",
        );
        let rows = expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 100);
        assert_eq!(starts(&rows), vec!["20260101T100000Z", "20260103T100000Z", "20260110T100000Z"]);
        assert!(rows.iter().all(|r| r.recurring));
    }

    #[test]
    fn overrides_move_and_cancel_single_repeats() {
        let moved = lines(
            "BEGIN:VEVENT\nUID:e1\nRECURRENCE-ID:20260102T100000Z\nDTSTART:20260102T150000Z\nDTEND:20260102T160000Z\nSUMMARY:Moved\nEND:VEVENT\n",
        );
        let cancelled = lines(
            "BEGIN:VEVENT\nUID:e1\nRECURRENCE-ID:20260103T100000Z\nDTSTART:20260103T100000Z\nSTATUS:CANCELLED\nEND:VEVENT\n",
        );
        let parts = vec![
            event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY;COUNT=3\n"),
            ical::blocks(&moved, "VEVENT").remove(0),
            ical::blocks(&cancelled, "VEVENT").remove(0),
        ];
        let rows = expand(&parts, day(2026, 1, 1), day(2026, 2, 1), 100);
        assert_eq!(starts(&rows), vec!["20260101T100000Z", "20260102T150000Z"]);
        assert_eq!(rows[1].title, "Moved");
    }

    #[test]
    fn a_rule_it_cannot_expand_shows_only_its_first_repeat() {
        let ev = event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=HOURLY;COUNT=5\n");
        let rows = expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 100);
        assert_eq!(starts(&rows), vec!["20260101T100000Z"]);
        let ev = event("DTSTART:20260101T100000Z\nRRULE:FREQ=MONTHLY;BYSETPOS=2;BYDAY=TU\n");
        assert_eq!(expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 100).len(), 1);
    }

    #[test]
    fn all_day_events_use_utc_midnights_and_exclusive_ends() {
        let ev = event("DTSTART;VALUE=DATE:20260517\nDTEND;VALUE=DATE:20260519\n");
        let rows = expand(&[ev], day(2026, 5, 1), day(2026, 6, 1), 100);
        assert_eq!(rows[0].start, day(2026, 5, 17));
        assert_eq!(rows[0].end, day(2026, 5, 19));
        assert!(rows[0].all_day);
    }

    #[test]
    fn an_event_with_a_duration_and_no_end() {
        let ev = event("DTSTART:20260517T100000Z\nDURATION:PT2H\n");
        let rows = expand(&[ev], day(2026, 5, 17), day(2026, 5, 18), 100);
        assert_eq!(rows[0].end - rows[0].start, 7200);
    }

    #[test]
    fn the_range_and_the_limit_apply() {
        let ev = event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY\n");
        assert_eq!(expand(std::slice::from_ref(&ev), day(2026, 1, 10), day(2026, 1, 13), 100).len(), 3);
        assert_eq!(expand(&[ev], day(2026, 1, 10), day(2026, 1, 13), 2).len(), 2);
    }

    #[test]
    fn a_zero_length_event_shows_at_its_start() {
        let ev = event("DTSTART:20260517T100000Z\n");
        let s = day(2026, 5, 17) + 10 * 3600;
        assert_eq!(expand(std::slice::from_ref(&ev), s, s + 1, 10).len(), 1);
        assert_eq!(expand(&[ev], s + 1, s + 2, 10).len(), 0);
    }

    #[test]
    fn count_still_counts_repeats_before_the_window() {
        let ev = event("DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY;COUNT=5\n");
        let rows = expand(&[ev], day(2026, 1, 4), day(2026, 2, 1), 100);
        assert_eq!(starts(&rows), vec!["20260104T100000Z", "20260105T100000Z"]);
    }

    #[test]
    fn excluded_repeats_do_not_use_up_the_limit() {
        let ev = event(
            "DTSTART:20260101T100000Z\nDTEND:20260101T110000Z\nRRULE:FREQ=DAILY\nEXDATE:20260101T100000Z,20260102T100000Z\n",
        );
        let rows = expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 2);
        assert_eq!(starts(&rows), vec!["20260103T100000Z", "20260104T100000Z"]);
    }

    #[test]
    fn a_rule_that_never_matches_costs_bounded_work() {
        // The 30th of February never comes, so every year is walked; the call still ends and shows only DTSTART.
        let ev = event("DTSTART;VALUE=DATE:20260101\nRRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30\n");
        let far = expand(std::slice::from_ref(&ev), day(2030, 1, 1), day(2031, 1, 1), 100);
        assert!(far.is_empty());
        let first = expand(&[ev], day(2026, 1, 1), day(2026, 2, 1), 100);
        assert_eq!(first.len(), 1);
    }

    /// The next value of a small deterministic generator (a linear congruential step).
    fn next(seed: &mut u64) -> u64 {
        *seed = seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
        *seed >> 33
    }

    #[test]
    fn mangled_text_never_panics() {
        // Pieces of rules and dates, including multi-byte characters where a cut could split one.
        let pieces = [
            "FREQ=WEEKLY", "FREQ=MONTHLY", "FREQ=YEARLY", "BYDAY=", "MO", "TU", "é", "ü€", "\u{1F600}", "-", "+", "1",
            "99999999999999999999", "9223372036854775807", "-9223372036854775808", "INTERVAL=", "COUNT=", "UNTIL=",
            "BYMONTHDAY=", "BYMONTH=", "T", "Z", ";", ",", "=", "/", "PT", "P", "W", "H", "M3.5.0", "<", ">", "0",
        ];
        let mut seed = 1;
        for _ in 0..3000 {
            let mut text = String::new();
            for _ in 0..1 + next(&mut seed) % 12 {
                text.push_str(pieces[(next(&mut seed) % pieces.len() as u64) as usize]);
            }
            let _ = parse_duration(&text);
            let _ = parse_when(&Prop { params: Vec::new(), value: text.clone() });
            let _ = zone::Zone::from_posix(&text);
            let start = parse_when(&Prop { params: Vec::new(), value: "20260101T100000".into() }).unwrap();
            let _ = parse_rule(&text, &start);
            let rule = format!("FREQ=MONTHLY;{text}");
            let ev = event(&format!("DTSTART:20260101T100000Z\nDURATION:{text}\nRRULE:{rule}\n"));
            let _ = expand(&[ev], day(2026, 1, 1), day(2026, 1, 3), 10);
        }
    }
}
