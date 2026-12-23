//! calendar.* through Evolution Data Server: every enabled calendar source, read and changed through its Calendar
//! object. The text work is in ical.rs, series.rs and zone.rs; the bus assumptions are in eds.rs.
use super::super::{eds, notifications};
use super::super::text;
use super::super::eds::ical;
use super::{id_arg, invalid, series, time_arg, zone};
use crate::types::{BridgeError, Outcome};
use eds::Kind;
use serde_json::{json, Map, Value};
use std::time::{SystemTime, UNIX_EPOCH};
use zbus::blocking::{Connection, Proxy};

/// EDS "mod" values: lowercase kebab-case only ("All" is refused as not supported). Removing with "all" takes the whole
/// series with its repeats and exceptions, as the macOS code does.
const MOD_ALL: &str = "all";
/// A change sends only the series' own component (no RECURRENCE-ID). With "this" EDS keeps the moved repeats and the
/// EXDATEs of the series, which the change must not lose; with "all" it drops the moved repeats (checked on EDS 3.52).
const MOD_MASTER: &str = "this";

pub fn run(method: &str, args: &Map<String, Value>) -> Outcome {
    let bus = notifications::session_bus()?;
    match method {
        "calendar.listCalendars" => Ok(Value::Array(
            open_some(&bus, None)?
                .into_iter()
                .map(|c| json!({ "id": c.source.uid, "name": c.source.name, "writable": c.writable }))
                .collect(),
        )),
        "calendar.listEvents" => list(&bus, args),
        "calendar.create" => create(&bus, args),
        "calendar.update" => update(&bus, args),
        "calendar.delete" => {
            let (source, item) = event_ref(args)?;
            let object = writable_calendar(&bus, &source)?;
            let _: () = eds::call(&object, "RemoveObjects", &(vec![(item, String::new())], MOD_ALL, 0u32))?;
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No calendar method {method}"))),
    }
}

struct Opened {
    source: eds::Source,
    object: Proxy<'static>,
    writable: bool,
}

/// Every enabled calendar that opens, or only the one with UID `only`, which is the only one opened. One broken account
/// must not hide the others, so a failure skips that calendar.
fn open_some(bus: &Connection, only: Option<&str>) -> Result<Vec<Opened>, BridgeError> {
    let services = eds::Services::new(bus, Kind::Calendar)?;
    let mut out = Vec::new();
    for source in services.sources(bus)? {
        if only.is_some_and(|uid| uid != source.uid) {
            continue;
        }
        if let Ok(object) = services.open_source(bus, &source.uid) {
            let writable = eds::writable(&object);
            out.push(Opened { source, object, writable });
        }
    }
    Ok(out)
}

/// The calendar with this UID, if it accepts changes.
fn writable_calendar(bus: &Connection, uid: &str) -> Result<Proxy<'static>, BridgeError> {
    let services = eds::Services::new(bus, Kind::Calendar)?;
    let known = services.sources(bus)?.iter().any(|s| s.uid == uid);
    if !known {
        return Err(invalid("calendar not found"));
    }
    let object = services.open_source(bus, uid)?;
    if !eds::writable(&object) {
        return Err(invalid("this calendar cannot be changed"));
    }
    Ok(object)
}

/// The source UID and the event UID of an eventId.
fn event_ref(args: &Map<String, Value>) -> Result<(String, String), BridgeError> {
    let id = id_arg(args, "eventId")?;
    let (source, item) = eds::split_id(&id).ok_or_else(|| invalid("event not found"))?;
    Ok((source.to_string(), item.to_string()))
}

fn list(bus: &Connection, args: &Map<String, Value>) -> Outcome {
    let start = time_arg(args, "start").ok_or_else(|| invalid("start required (epoch ms)"))?;
    let end = time_arg(args, "end").ok_or_else(|| invalid("end required (epoch ms)"))?;
    if end < start {
        return Err(invalid("end is before start"));
    }
    let limit = args.get("limit").and_then(Value::as_u64).unwrap_or(100).clamp(1, 100) as usize;
    let only = match args.get("calendarId") {
        None | Some(Value::Null) => None,
        Some(_) => Some(id_arg(args, "calendarId")?),
    };
    let (from, to) = (start.floor() as i64, end.ceil() as i64);
    let calendars = open_some(bus, only.as_deref())?;
    if only.is_some() && calendars.is_empty() {
        return Err(invalid("calendar not found"));
    }
    let mut rows: Vec<(i64, Value)> = Vec::new();
    // One work budget for the whole call, so many calendars with never-matching rules cannot multiply the work.
    let mut work = series::WORK_BUDGET;
    for calendar in &calendars {
        let components = fetch(&calendar.object, from, to)?;
        for row in series::expand_within(&components, from, to, limit, &mut work) {
            let value = json!({
                "eventId": eds::join_id(&calendar.source.uid, &row.uid),
                "title": row.title,
                "dtStart": row.start.saturating_mul(1000),
                "dtEnd": row.end.saturating_mul(1000),
                "calendarId": calendar.source.uid,
                "description": row.description,
                "allDay": row.all_day,
                "recurring": row.recurring,
            });
            rows.push((row.start, value));
        }
    }
    rows.sort_by_key(|(start, _)| *start);
    Ok(Value::Array(rows.into_iter().take(limit).map(|(_, v)| v).collect()))
}

/// The event components (inner lines of each VEVENT) that may overlap `[from, to)`. The query is numbers only.
fn fetch(object: &Proxy<'_>, from: i64, to: i64) -> Result<Vec<Vec<String>>, BridgeError> {
    let query = format!("(occur-in-time-range? (make-time \"{}\") (make-time \"{}\"))", zone::stamp(from), zone::stamp(to));
    let texts: Vec<String> = eds::call(object, "GetObjectList", &(query,))?;
    let mut components = Vec::new();
    for text in texts {
        components.extend(ical::blocks(&ical::unfold(&text), "VEVENT"));
    }
    Ok(components)
}

fn create(bus: &Connection, args: &Map<String, Value>) -> Outcome {
    let calendar = id_arg(args, "calendarId")?;
    let object = writable_calendar(bus, &calendar)?;
    let title = text(args, "title")?;
    let start = time_arg(args, "dtStart").ok_or_else(|| invalid("dtStart required (epoch ms)"))?;
    let end = time_arg(args, "dtEnd").ok_or_else(|| invalid("dtEnd required (epoch ms)"))?;
    if end < start {
        return Err(invalid("dtEnd is before dtStart"));
    }
    let all_day = args.get("allDay").and_then(Value::as_bool).unwrap_or(false);
    let description = args.get("description").and_then(Value::as_str).unwrap_or("");
    let uid = new_uid()?;
    let mut event = vec![
        "BEGIN:VEVENT".to_string(),
        format!("UID:{uid}"),
        format!("DTSTAMP:{}", zone::stamp(now())),
    ];
    event.extend(times_lines(start as i64, end as i64, all_day));
    event.push(format!("SUMMARY:{}", ical::escape(title)));
    event.push(format!("DESCRIPTION:{}", ical::escape(description)));
    event.push("END:VEVENT".to_string());
    // EDS takes one bare component here: a VCALENDAR wrapper is refused as an invalid object.
    let _: Vec<String> = eds::call(&object, "CreateObjects", &(vec![ical::write(&event)], 0u32))?;
    Ok(json!({ "eventId": eds::join_id(&calendar, &uid) }))
}

fn update(bus: &Connection, args: &Map<String, Value>) -> Outcome {
    let (source, item) = event_ref(args)?;
    let object = writable_calendar(bus, &source)?;
    let text_of: String = eds::call(&object, "GetObject", &(item.clone(), String::new()))?;
    let mut lines = ical::unfold(&text_of);
    let (begin, end) = master_bounds(&lines).ok_or_else(|| invalid("event not found"))?;
    let master = lines[begin..=end].to_vec();
    let repeats = ical::find(&master, "RRULE").is_some() || ical::find(&master, "RDATE").is_some();
    let (current_start, current_end, current_all_day) =
        series::times(&master).ok_or_else(|| invalid("event not found"))?;

    let mut changes: Vec<(String, Option<String>)> = Vec::new();
    if let Some(title) = args.get("title").and_then(Value::as_str) {
        changes.push(("SUMMARY".into(), Some(format!("SUMMARY:{}", ical::escape(title)))));
    }
    if let Some(description) = args.get("description").and_then(Value::as_str) {
        changes.push(("DESCRIPTION".into(), Some(format!("DESCRIPTION:{}", ical::escape(description)))));
    }
    let times_given = ["dtStart", "dtEnd", "allDay"].iter().any(|k| args.get(*k).is_some_and(|v| !v.is_null()));
    if times_given {
        // A repeat is listed with the series' own times, so changing them would move every repeat.
        if repeats {
            return Err(invalid("this event repeats: its times cannot be changed"));
        }
        let all_day = args.get("allDay").and_then(Value::as_bool).unwrap_or(current_all_day);
        let start = time_arg(args, "dtStart").map_or(current_start, |s| s as i64);
        let end = time_arg(args, "dtEnd").map_or(current_end, |e| e as i64);
        if end < start {
            return Err(invalid("dtEnd is before dtStart"));
        }
        // The new times replace the old ones, and a DURATION would now disagree with them, so it goes too.
        changes.push(("DTSTART".into(), None));
        changes.push(("DTEND".into(), None));
        changes.push(("DURATION".into(), None));
        for line in times_lines(start, end, all_day) {
            let name = line.split([';', ':']).next().unwrap_or_default().to_string();
            changes.push((name, Some(line)));
        }
    }
    set_props(&mut lines, &changes);
    // The series' own component, bare as EDS takes it; the change is applied with MOD_MASTER, which keeps the repeats and exceptions.
    let (begin, end) = master_bounds(&lines).ok_or_else(|| invalid("event not found"))?;
    let _: () = eds::call(&object, "ModifyObjects", &(vec![ical::write(&lines[begin..=end])], MOD_MASTER, 0u32))?;
    Ok(json!({ "eventId": eds::join_id(&source, &item) }))
}

/// Sets properties of the master event: each change removes the lines of its name and, when it has a value, adds that
/// line. Every other line of the component stays as it was, unknown ones included.
fn set_props(lines: &mut Vec<String>, changes: &[(String, Option<String>)]) {
    let Some((begin, end)) = master_bounds(lines) else { return };
    let names: Vec<&str> = changes.iter().map(|(name, _)| name.as_str()).collect();
    let mut body: Vec<String> = lines[begin + 1..end]
        .iter()
        .filter(|line| ical::split(line).is_none_or(|(name, _)| !names.contains(&name.as_str())))
        .cloned()
        .collect();
    body.extend(changes.iter().filter_map(|(_, value)| value.clone()));
    lines.splice(begin + 1..end, body);
}

/// The first event without a RECURRENCE-ID: the series' own component. Its start and end line indexes.
fn master_bounds(lines: &[String]) -> Option<(usize, usize)> {
    let mut open = None;
    for (i, line) in lines.iter().enumerate() {
        if line.eq_ignore_ascii_case("BEGIN:VEVENT") {
            open = Some(i);
        } else if line.eq_ignore_ascii_case("END:VEVENT") {
            if let Some(begin) = open.take() {
                let overrides_one_repeat = lines[begin..=i]
                    .iter()
                    .any(|l| ical::split(l).is_some_and(|(name, _)| name == "RECURRENCE-ID"));
                if !overrides_one_repeat {
                    return Some((begin, i));
                }
            }
        }
    }
    None
}

/// The DTSTART and DTEND lines for a time: a date for all-day (its UTC date, the end exclusive), else UTC.
fn times_lines(start: i64, end: i64, all_day: bool) -> Vec<String> {
    if all_day {
        vec![
            format!("DTSTART;VALUE=DATE:{}", zone::date_stamp(start)),
            format!("DTEND;VALUE=DATE:{}", zone::date_stamp(end)),
        ]
    } else {
        vec![format!("DTSTART:{}", zone::stamp(start)), format!("DTEND:{}", zone::stamp(end))]
    }
}

fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64)
}

/// A new UID for an event this module creates: 16 random bytes in hex.
fn new_uid() -> Result<String, BridgeError> {
    let mut bytes = [0u8; 16];
    // Without randomness two events could get the same UID, so the call fails instead.
    getrandom::fill(&mut bytes).map_err(|_| BridgeError::new("failed", "No random numbers"))?;
    let hex: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    Ok(format!("{hex}@barebone"))
}

/// Live tests against a running Evolution Data Server (on the session bus). They change the built-in "system-calendar"
/// and remove what they create. Run with: `cargo test live_calendar -- --ignored`.
#[cfg(test)]
mod live {
    use super::*;
    use serde_json::json;

    const CALENDAR: &str = "system-calendar";

    fn args(value: Value) -> Map<String, Value> {
        value.as_object().cloned().unwrap_or_default()
    }

    fn now_ms() -> i64 {
        SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as i64)
    }

    /// The rows of listEvents for the range, as JSON.
    fn list(from_ms: i64, to_ms: i64) -> Vec<Value> {
        let rows = run("calendar.listEvents", &args(json!({ "start": from_ms, "end": to_ms, "calendarId": CALENDAR })));
        rows.expect("listEvents").as_array().cloned().unwrap_or_default()
    }

    #[test]
    #[ignore]
    fn live_calendar_round_trip() {
        let calendars = run("calendar.listCalendars", &Map::new()).expect("listCalendars");
        let system = calendars.as_array().unwrap().iter().find(|c| c["id"] == CALENDAR).expect("system-calendar");
        assert_eq!(system["writable"], true);

        // EDS keeps whole seconds, and so does the contract's listing of them, so the test uses whole seconds too.
        let start = now_ms() / 1000 * 1000 + 3_600_000;
        let end = start + 1_800_000;
        let created = run(
            "calendar.create",
            &args(json!({ "calendarId": CALENDAR, "title": "Barebone live test", "dtStart": start, "dtEnd": end,
                "description": "a, b; c\nline two", "allDay": false })),
        )
        .expect("create");
        let id = created["eventId"].as_str().unwrap().to_string();

        let found = list(start - 60_000, end + 60_000);
        let mine = found.iter().find(|r| r["eventId"] == id).expect("created event listed");
        assert_eq!(mine["title"], "Barebone live test");
        assert_eq!(mine["description"], "a, b; c\nline two");
        assert_eq!(mine["dtStart"], start);
        assert_eq!(mine["dtEnd"], end);
        assert_eq!(mine["recurring"], false);

        run("calendar.update", &args(json!({ "eventId": id, "title": "Barebone live test 2" }))).expect("update");
        let renamed = list(start - 60_000, end + 60_000);
        assert!(renamed.iter().any(|r| r["eventId"] == id && r["title"] == "Barebone live test 2"));

        // Moving the times: the event leaves its old slot and shows at the new one, with its length kept.
        let moved_start = start + 7_200_000;
        run("calendar.update", &args(json!({ "eventId": id, "dtStart": moved_start, "dtEnd": moved_start + 1_800_000 })))
            .expect("move");
        let at_old = list(start - 60_000, end + 60_000);
        assert!(!at_old.iter().any(|r| r["eventId"] == id));
        let at_new = list(moved_start - 60_000, moved_start + 1_860_000);
        let mine = at_new.iter().find(|r| r["eventId"] == id).expect("listed at the new time");
        assert_eq!(mine["dtEnd"].as_i64().unwrap() - mine["dtStart"].as_i64().unwrap(), 1_800_000);
        assert_eq!(mine["title"], "Barebone live test 2");
        assert_eq!(mine["description"], "a, b; c\nline two");

        run("calendar.delete", &args(json!({ "eventId": id }))).expect("delete");
        assert!(!list(moved_start - 60_000, moved_start + 1_860_000).iter().any(|r| r["eventId"] == id));
    }

    #[test]
    #[ignore]
    fn live_all_day_event() {
        let day = now_ms().div_euclid(86_400_000) * 86_400_000 + 5 * 86_400_000;
        let created = run(
            "calendar.create",
            &args(json!({ "calendarId": CALENDAR, "title": "Barebone live all day", "dtStart": day,
                "dtEnd": day + 86_400_000, "allDay": true })),
        )
        .expect("create all-day");
        let id = created["eventId"].as_str().unwrap().to_string();
        let mine = list(day - 1, day + 86_400_000 + 1).into_iter().find(|r| r["eventId"] == id).expect("listed");
        assert_eq!(mine["allDay"], true);
        assert_eq!(mine["dtStart"], day);
        assert_eq!(mine["dtEnd"], day + 86_400_000);
        run("calendar.delete", &args(json!({ "eventId": id }))).expect("delete");
    }

    /// A weekly series with an EXDATE, a VALARM and a moved repeat, made straight through EDS (the page API has no
    /// RRULE or RECURRENCE-ID). It is renamed through calendar.update: the moved repeat, the EXDATE and the alarm must
    /// all survive, and the moved repeat shows once, at its new time.
    #[test]
    #[ignore]
    fn live_recurring_series() {
        let bus = notifications::session_bus().expect("bus");
        let object = eds::open_source(&bus, Kind::Calendar, CALENDAR).expect("open");
        let day = 86_400_000i64;
        let first = (now_ms() / day + 7) * day;
        let at = |week: i64, hour: i64| first + week * 7 * day + hour * 3_600_000;
        let stamp = |ms: i64| zone::stamp(ms / 1000);
        let uid = format!("live-series-{}@barebone", now_ms());
        let series = format!(
            "BEGIN:VEVENT\r\nUID:{uid}\r\nDTSTAMP:{now}\r\nDTSTART:{s}\r\nDTEND:{e}\r\nRRULE:FREQ=WEEKLY;COUNT=3\r\n\
             EXDATE:{ex}\r\nSUMMARY:Series\r\nX-KEEP:yes\r\nBEGIN:VALARM\r\nACTION:DISPLAY\r\nTRIGGER:-PT10M\r\n\
             DESCRIPTION:Alarm\r\nEND:VALARM\r\nEND:VEVENT\r\n",
            now = stamp(now_ms()),
            s = stamp(at(0, 9)),
            e = stamp(at(0, 10)),
            ex = stamp(at(1, 9)),
        );
        let moved = format!(
            "BEGIN:VEVENT\r\nUID:{uid}\r\nDTSTAMP:{now}\r\nRECURRENCE-ID:{rid}\r\nDTSTART:{s}\r\nDTEND:{e}\r\n\
             SUMMARY:Moved\r\nEND:VEVENT\r\n",
            now = stamp(now_ms()),
            rid = stamp(at(2, 9)),
            s = stamp(at(2, 14)),
            e = stamp(at(2, 15)),
        );
        let _: Vec<String> = eds::call(&object, "CreateObjects", &(vec![series, moved], 0u32)).expect("create series");
        let id = eds::join_id(CALENDAR, &uid);
        let window = (first - 1000, first + 22 * day);
        let mine = |rows: Vec<Value>| -> Vec<Value> { rows.into_iter().filter(|r| r["eventId"] == id).collect() };

        let rows = mine(list(window.0, window.1));
        assert_eq!(rows.len(), 2, "{rows:?}");
        assert_eq!(rows[0]["dtStart"], at(0, 9));
        assert_eq!(rows[0]["title"], "Series");
        assert_eq!(rows[1]["dtStart"], at(2, 14));
        assert_eq!(rows[1]["title"], "Moved");
        assert!(rows.iter().all(|r| r["recurring"] == true));

        // Times of a repeating event cannot change; the title can.
        let refused = run("calendar.update", &args(json!({ "eventId": id, "dtStart": at(0, 11) })));
        assert_eq!(refused.unwrap_err().code, "invalid_args");
        run("calendar.update", &args(json!({ "eventId": id, "title": "Series renamed" }))).expect("rename series");

        // Read the stored components back: the exceptions and the alarm must still be there.
        let stored: Vec<Vec<String>> = live_components(&object, &uid, window);
        let master = stored.iter().find(|c| ical::find(c, "RECURRENCE-ID").is_none()).expect("master stored");
        assert_eq!(ical::find(master, "SUMMARY").unwrap().value, "Series renamed");
        assert!(ical::find(master, "EXDATE").is_some(), "EXDATE lost: {master:?}");
        assert!(master.iter().any(|l| l == "BEGIN:VALARM"), "VALARM lost: {master:?}");
        assert!(ical::find(master, "X-KEEP").is_some(), "unknown property lost: {master:?}");
        let kept = stored.iter().find(|c| ical::find(c, "RECURRENCE-ID").is_some()).expect("moved repeat stored");
        assert_eq!(ical::find(kept, "SUMMARY").unwrap().value, "Moved");

        let after = mine(list(window.0, window.1));
        assert_eq!(after.len(), 2, "{after:?}");
        assert_eq!(after[0]["title"], "Series renamed");
        assert_eq!(after[1]["dtStart"], at(2, 14));
        assert_eq!(after[1]["title"], "Moved");

        run("calendar.delete", &args(json!({ "eventId": id }))).expect("delete series");
        assert!(mine(list(window.0, window.1)).is_empty());
    }

    /// The components of one UID as EDS stores them, read over the same time range the tests list.
    fn live_components(object: &Proxy<'_>, uid: &str, (from, to): (i64, i64)) -> Vec<Vec<String>> {
        let query = format!("(occur-in-time-range? (make-time \"{}\") (make-time \"{}\"))", zone::stamp(from / 1000), zone::stamp(to / 1000));
        let texts: Vec<String> = eds::call(object, "GetObjectList", &(query,)).expect("GetObjectList");
        let mut out = Vec::new();
        for text in texts.iter().filter(|t| t.contains(&format!("UID:{uid}"))) {
            let lines = ical::unfold(text);
            out.extend(ical::blocks(&lines, "VEVENT"));
        }
        out
    }
}
