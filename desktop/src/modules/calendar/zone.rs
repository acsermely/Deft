//! Calendar time: civil dates, and time zones read from the system's zoneinfo (TZif files, with the POSIX rule that
//! their footer gives for years past the last listed change). Times are seconds since 1970 UTC. A "wall" time is the
//! clock time of a zone written as if it were UTC.
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

pub const DAY: i64 = 86_400;
const ZONEINFO: &str = "/usr/share/zoneinfo";

/// Days since 1970-01-01 of a proleptic Gregorian date (Howard Hinnant's algorithm).
pub fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// The (year, month, day) of a day count since 1970-01-01.
pub fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// 0 = Monday ... 6 = Sunday. 1970-01-01 was a Thursday.
pub fn weekday(days: i64) -> i64 {
    (days + 3).rem_euclid(7)
}

pub fn days_in_month(y: i64, m: i64) -> i64 {
    let next = if m == 12 { days_from_civil(y + 1, 1, 1) } else { days_from_civil(y, m + 1, 1) };
    next - days_from_civil(y, m, 1)
}

/// `YYYYMMDDTHHMMSSZ` for seconds since 1970 UTC: numbers only, so it is safe inside an EDS query.
pub fn stamp(utc: i64) -> String {
    let (y, m, d) = civil_from_days(utc.div_euclid(DAY));
    let s = utc.rem_euclid(DAY);
    format!("{y:04}{m:02}{d:02}T{:02}{:02}{:02}Z", s / 3600, s % 3600 / 60, s % 60)
}

/// `YYYYMMDD` of the UTC date of `utc`.
pub fn date_stamp(utc: i64) -> String {
    let (y, m, d) = civil_from_days(utc.div_euclid(DAY));
    format!("{y:04}{m:02}{d:02}")
}

/// The clock change of a POSIX rule: month, week (5 = last), weekday (0 = Sunday), seconds into the day.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Switch {
    month: i64,
    week: i64,
    weekday: i64,
    time: i64,
}

#[derive(Clone, Debug, PartialEq)]
struct Rule {
    std: i64,
    /// The summer offset and the switches into and out of it.
    dst: Option<(i64, Switch, Switch)>,
}

impl Rule {
    fn offset_at(&self, t: i64) -> i64 {
        let Some((dst, start, end)) = self.dst else { return self.std };
        let (y, _, _) = civil_from_days((t + self.std).div_euclid(DAY));
        // Each switch is written in the clock time in force just before it.
        let start_utc = switch_wall(y, start) - self.std;
        let end_utc = switch_wall(y, end) - dst;
        let in_dst = if start_utc < end_utc {
            start_utc <= t && t < end_utc
        } else {
            !(end_utc <= t && t < start_utc)
        };
        if in_dst { dst } else { self.std }
    }
}

/// The wall-clock time of a switch in year `y`, as seconds since 1970 read as UTC.
fn switch_wall(y: i64, s: Switch) -> i64 {
    let first = days_from_civil(y, s.month, 1);
    let first_weekday = (first + 4).rem_euclid(7); // 0 = Sunday
    let mut day = first + (s.weekday - first_weekday).rem_euclid(7) + (s.week - 1) * 7;
    let next = if s.month == 12 { days_from_civil(y + 1, 1, 1) } else { days_from_civil(y, s.month + 1, 1) };
    while day >= next {
        day -= 7;
    }
    day * DAY + s.time
}

/// A time zone: the offsets from the zoneinfo file, and the rule for the years after its last listed change.
#[derive(Clone, Debug, PartialEq)]
pub struct Zone {
    /// (UTC seconds, index into `types`) pairs, in order.
    transitions: Vec<(i64, usize)>,
    /// (UTC offset in seconds, is summer time).
    types: Vec<(i64, bool)>,
    rule: Option<Rule>,
}

impl Zone {
    pub fn utc() -> Zone {
        Zone { transitions: Vec::new(), types: vec![(0, false)], rule: None }
    }

    /// The UTC offset in force at `t` (UTC seconds).
    pub fn offset_at(&self, t: i64) -> i64 {
        if let Some(rule) = &self.rule {
            let after_last = self.transitions.last().is_none_or(|(at, _)| t >= *at);
            if after_last {
                return rule.offset_at(t);
            }
        }
        let idx = self.transitions.partition_point(|(at, _)| *at <= t);
        let type_index = match idx {
            0 => self.types.iter().position(|(_, dst)| !dst).unwrap_or(0),
            _ => self.transitions[idx - 1].1,
        };
        self.types.get(type_index).map_or(0, |(offset, _)| *offset)
    }

    /// UTC seconds of a wall-clock time. In a gap the time is read with the offset from before it; where the clock
    /// goes back and the time happens twice, the first one is used.
    pub fn to_utc(&self, wall: i64) -> i64 {
        let mut candidates: Vec<i64> = [wall - DAY, wall + DAY]
            .iter()
            .map(|probe| self.offset_at(*probe))
            .map(|offset| wall - offset)
            .filter(|utc| self.offset_at(*utc) == wall - utc)
            .collect();
        candidates.sort_unstable();
        candidates.first().copied().unwrap_or_else(|| wall - self.offset_at(wall - DAY))
    }

    /// A zone from a POSIX TZ string such as `CET-1CEST,M3.5.0,M10.5.0/3`. Only the `Mm.w.d` form is read.
    pub fn from_posix(text: &str) -> Option<Zone> {
        Some(Zone { transitions: Vec::new(), types: vec![(0, false)], rule: Some(parse_posix(text)?) })
    }
}

/// The zone of the machine, from /etc/localtime; UTC when it cannot be read.
pub fn local() -> Zone {
    static LOCAL: OnceLock<Zone> = OnceLock::new();
    LOCAL.get_or_init(|| std::fs::read("/etc/localtime").ok().and_then(|b| parse_tzif(&b)).unwrap_or_else(Zone::utc)).clone()
}

/// Most zone names kept parsed. A page can name many zones, so the cache is cleared rather than grown without end.
const NAMED_CACHE_MAX: usize = 64;

/// A zone by its IANA name, such as `Europe/Budapest`. Names that could leave the zoneinfo folder are refused. Each
/// file is read and parsed once per process (a name that failed is remembered as failed).
pub fn named(name: &str) -> Option<Zone> {
    static CACHE: Mutex<Option<HashMap<String, Option<Zone>>>> = Mutex::new(None);
    let valid = !name.is_empty()
        && name.len() <= 64
        && !name.starts_with('/')
        && !name.contains("..")
        && name.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'/' | b'_' | b'-' | b'+'));
    if !valid {
        return None;
    }
    // A poisoned lock only means another thread panicked while caching; reading the file directly is still right.
    if let Ok(guard) = CACHE.lock() {
        if let Some(hit) = guard.as_ref().and_then(|map| map.get(name)) {
            return hit.clone();
        }
    }
    let parsed = std::fs::read(format!("{ZONEINFO}/{name}")).ok().and_then(|bytes| parse_tzif(&bytes));
    if let Ok(mut guard) = CACHE.lock() {
        let map = guard.get_or_insert_with(HashMap::new);
        if map.len() >= NAMED_CACHE_MAX {
            map.clear();
        }
        map.insert(name.to_string(), parsed.clone());
    }
    parsed
}

fn be_u32(b: &[u8]) -> Option<usize> {
    Some(u32::from_be_bytes(b.try_into().ok()?) as usize)
}

/// The counts of a TZif header, in the order isutcnt, isstdcnt, leapcnt, timecnt, typecnt, charcnt.
fn header_counts(b: &[u8], at: usize) -> Option<[usize; 6]> {
    let h = b.get(at..at + 44)?;
    if &h[0..4] != b"TZif" {
        return None;
    }
    let mut counts = [0usize; 6];
    for (i, c) in counts.iter_mut().enumerate() {
        *c = be_u32(&h[20 + 4 * i..24 + 4 * i])?;
    }
    Some(counts)
}

/// Reads a TZif file (RFC 8536). Version 2 and later carry 64-bit times and a footer rule.
pub fn parse_tzif(b: &[u8]) -> Option<Zone> {
    let first = header_counts(b, 0)?;
    let v1_size = |[isut, isstd, leap, time, typ, chr]: [usize; 6], width: usize| {
        time * width + time + typ * 6 + chr + leap * (width + 4) + isstd + isut
    };
    let (base, width, [isut, isstd, leap, time, typ, chr]) = if b[4] >= b'2' {
        let second = 44 + v1_size(first, 4);
        (second + 44, 8, header_counts(b, second)?)
    } else {
        (44, 4, first)
    };
    let mut p = base;
    let mut times = Vec::with_capacity(time);
    for _ in 0..time {
        let v = b.get(p..p + width)?;
        times.push(if width == 8 {
            i64::from_be_bytes(v.try_into().ok()?)
        } else {
            i32::from_be_bytes(v.try_into().ok()?) as i64
        });
        p += width;
    }
    let indexes = b.get(p..p + time)?.to_vec();
    p += time;
    let mut types = Vec::with_capacity(typ);
    for _ in 0..typ {
        let v = b.get(p..p + 6)?;
        types.push((i32::from_be_bytes(v[0..4].try_into().ok()?) as i64, v[4] != 0));
        p += 6;
    }
    if types.is_empty() {
        return None;
    }
    let transitions: Vec<(i64, usize)> = times
        .into_iter()
        .zip(indexes)
        .filter(|(_, i)| (*i as usize) < types.len())
        .map(|(at, i)| (at, i as usize))
        .collect();
    let rule = if width == 8 {
        // Leap seconds, standard/wall and UT indicators come before the footer; none of them are used here.
        p += chr + leap * (width + 4) + isstd + isut;
        let footer = b.get(p..).and_then(|rest| std::str::from_utf8(rest).ok()).unwrap_or("");
        footer.strip_prefix('\n').and_then(|f| f.split('\n').next()).and_then(parse_posix)
    } else {
        None
    };
    Some(Zone { transitions, types, rule })
}

/// A name in a POSIX TZ string: `<...>` or at least three letters. Returns the rest.
fn take_name(s: &str) -> Option<&str> {
    if let Some(r) = s.strip_prefix('<') {
        return r.split_once('>').map(|(_, rest)| rest);
    }
    let n = s.find(|c: char| !c.is_ascii_alphabetic()).unwrap_or(s.len());
    (n >= 3).then(|| &s[n..])
}

/// The largest POSIX offset or switch time read, in seconds (POSIX allows 167 hours; this keeps sums far from overflow).
const MAX_POSIX_SECS: i64 = 200 * 3600;

/// A POSIX offset `[+-]hh[:mm[:ss]]` in seconds, with the sign as written, and the rest.
fn take_offset(s: &str) -> Option<(i64, &str)> {
    let (sign, body) = match s.as_bytes().first()? {
        b'-' => (-1, &s[1..]),
        b'+' => (1, &s[1..]),
        _ => (1, s),
    };
    let end = body.find(|c: char| !(c.is_ascii_digit() || c == ':')).unwrap_or(body.len());
    let mut secs: i64 = 0;
    let mut unit = 3600;
    for part in body[..end].split(':') {
        // Checked: TZ text is file content, and a huge hour count must not overflow.
        secs = secs.checked_add(part.parse::<i64>().ok()?.checked_mul(unit)?)?;
        unit /= 60;
    }
    // No real zone is more than a day and a half from UTC; a bigger offset is a bad rule.
    if secs > MAX_POSIX_SECS {
        return None;
    }
    Some((sign * secs, &body[end..]))
}

/// `Mm.w.d[/time]`, the only form of switch rule that modern zones use.
fn parse_switch(s: &str) -> Option<Switch> {
    let (date, time) = match s.split_once('/') {
        Some((date, time)) => (date, take_offset(time).filter(|(_, rest)| rest.is_empty())?.0),
        None => (s, 7200),
    };
    let mut parts = date.strip_prefix('M')?.split('.');
    let month = parts.next()?.parse().ok()?;
    let week = parts.next()?.parse().ok()?;
    let weekday = parts.next()?.parse().ok()?;
    if parts.next().is_some() || !(1..=12).contains(&month) || !(1..=5).contains(&week) || !(0..=6).contains(&weekday) {
        return None;
    }
    Some(Switch { month, week, weekday, time })
}

fn parse_posix(text: &str) -> Option<Rule> {
    let (head, tail) = match text.split_once(',') {
        Some((head, tail)) => (head, Some(tail)),
        None => (text, None),
    };
    let after_name = take_name(head)?;
    let (offset, after_offset) = take_offset(after_name)?;
    let std = -offset;
    let Some(tail) = tail else { return Some(Rule { std, dst: None }) };
    // The summer offset is an hour more than standard time unless the rule gives one.
    let dst_offset = if after_offset.is_empty() {
        std + 3600
    } else {
        let rest = take_name(after_offset)?;
        if rest.is_empty() { std + 3600 } else { -take_offset(rest)?.0 }
    };
    let mut parts = tail.split(',');
    let start = parse_switch(parts.next()?)?;
    let end = parse_switch(parts.next()?)?;
    Some(Rule { std, dst: Some((dst_offset, start, end)) })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn civil_dates_round_trip() {
        assert_eq!(days_from_civil(1970, 1, 1), 0);
        assert_eq!(days_from_civil(2000, 3, 1), 11_017);
        for day in (-100_000..100_000).step_by(37) {
            let (y, m, d) = civil_from_days(day);
            assert_eq!(days_from_civil(y, m, d), day);
        }
        // 2026-12-23 is a Wednesday.
        assert_eq!(weekday(days_from_civil(2026, 12, 23)), 2);
        assert_eq!(days_in_month(2028, 2), 29);
        assert_eq!(days_in_month(2026, 2), 28);
    }

    #[test]
    fn stamps_are_numbers_only() {
        let t = days_from_civil(2026, 5, 17) * DAY + 13 * 3600 + 5 * 60 + 9;
        assert_eq!(stamp(t), "20260517T130509Z");
        assert_eq!(date_stamp(t), "20260517");
    }

    #[test]
    fn european_summer_time_switches_with_the_rule() {
        let zone = Zone::from_posix("CET-1CEST,M3.5.0,M10.5.0/3").unwrap();
        // 2026: summer time starts on 29 March at 01:00 UTC and ends on 25 October at 01:00 UTC.
        let march = days_from_civil(2026, 3, 29) * DAY;
        assert_eq!(zone.offset_at(march + 3600 - 1), 3600);
        assert_eq!(zone.offset_at(march + 3600), 7200);
        let october = days_from_civil(2026, 10, 25) * DAY;
        assert_eq!(zone.offset_at(october + 3600 - 1), 7200);
        assert_eq!(zone.offset_at(october + 3600), 3600);
    }

    #[test]
    fn wall_times_convert_across_the_change() {
        let zone = Zone::from_posix("CET-1CEST,M3.5.0,M10.5.0/3").unwrap();
        let day = days_from_civil(2026, 7, 1) * DAY;
        // 09:00 in summer is 07:00 UTC; in winter 09:00 is 08:00 UTC.
        assert_eq!(zone.to_utc(day + 9 * 3600), day + 7 * 3600);
        let winter = days_from_civil(2026, 1, 15) * DAY;
        assert_eq!(zone.to_utc(winter + 9 * 3600), winter + 8 * 3600);
    }

    #[test]
    fn a_skipped_hour_reads_with_the_offset_before_it() {
        let zone = Zone::from_posix("CET-1CEST,M3.5.0,M10.5.0/3").unwrap();
        // 02:30 on 29 March 2026 does not exist; it is read as 01:30 UTC (the winter offset).
        let gap = days_from_civil(2026, 3, 29) * DAY + 2 * 3600 + 1800;
        assert_eq!(zone.to_utc(gap), gap - 3600);
    }

    #[test]
    fn a_repeated_hour_takes_the_first_time() {
        let zone = Zone::from_posix("CET-1CEST,M3.5.0,M10.5.0/3").unwrap();
        // 02:30 on 25 October 2026 happens twice; the first one is in summer time (00:30 UTC).
        let repeated = days_from_civil(2026, 10, 25) * DAY + 2 * 3600 + 1800;
        assert_eq!(zone.to_utc(repeated), repeated - 7200);
    }

    #[test]
    fn southern_hemisphere_rules_work() {
        let zone = Zone::from_posix("AEST-10AEDT,M10.1.0,M4.1.0/3").unwrap();
        let january = days_from_civil(2026, 1, 10) * DAY;
        assert_eq!(zone.offset_at(january), 11 * 3600);
        let july = days_from_civil(2026, 7, 10) * DAY;
        assert_eq!(zone.offset_at(july), 10 * 3600);
    }

    #[test]
    fn huge_posix_offsets_and_switch_times_are_refused_not_overflowed() {
        assert!(Zone::from_posix("XXX99999999999999999999").is_none());
        assert!(Zone::from_posix("XXX9999999999999").is_none());
        assert!(Zone::from_posix("CET-1CEST,M3.5.0/99999999999999,M10.5.0/3").is_none());
        assert!(Zone::from_posix("CET-1CEST,M3.5.0/é,M10.5.0/3").is_none());
    }

    #[test]
    fn names_that_could_leave_zoneinfo_are_refused() {
        assert!(named("../etc/passwd").is_none());
        assert!(named("/etc/localtime").is_none());
        assert!(named("").is_none());
        assert!(named("Bad Name").is_none());
    }

    #[test]
    fn a_fixed_offset_file_parses() {
        // Version 1 header, one transition-free type of +3600 seconds named "XXX".
        let mut b = Vec::new();
        b.extend_from_slice(b"TZif1");
        b.extend_from_slice(&[0; 15]);
        for count in [0u32, 0, 0, 0, 1, 4] {
            b.extend_from_slice(&count.to_be_bytes());
        }
        b.extend_from_slice(&3600i32.to_be_bytes());
        b.extend_from_slice(&[0, 0]);
        b.extend_from_slice(b"XXX\0");
        let zone = parse_tzif(&b).unwrap();
        assert_eq!(zone.offset_at(0), 3600);
        assert!(parse_tzif(b"not a zone").is_none());
    }
}
