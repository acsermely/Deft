//! calendar.*: the calendars of the macOS Calendar app, through EventKit, and on Linux the calendars that Evolution Data
//! Server holds (peer of CalendarModule.kt).
// The helpers below are used by the macOS code only; elsewhere this module is the unsupported stub.
#![cfg_attr(not(target_os = "macos"), allow(dead_code))]
use super::Call;
use crate::types::{BridgeError, Outcome};
use serde_json::{Map, Value};

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
mod series;
#[cfg(target_os = "linux")]
mod zone;

const DAY: f64 = 86_400.0;

pub fn invoke(call: &Call) -> Outcome {
    let writes = matches!(call.method, "calendar.create" | "calendar.update" | "calendar.delete");
    // A change the user just clicked for goes straight through; anything else is confirmed, as on Android.
    if writes && !call.ui.recent_tap(call.app) {
        let question = match call.args.get("title").and_then(Value::as_str) {
            Some(title) => format!("Change your calendar? Event: “{title}”"),
            None => "Change an event in your calendar?".into(),
        };
        if !call.ui.confirm(call.app, &question, "Change") {
            return Err(BridgeError::new("denied", "User denied this action"));
        }
    }
    run(call)
}

/// Shows the macOS calendar question if it was never answered.
pub fn ask_system() -> Result<(), BridgeError> {
    #[cfg(target_os = "macos")]
    mac::open()?;
    Ok(())
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn run(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "The calendar is not available on this platform yet"))
}

#[cfg(target_os = "linux")]
fn run(call: &Call) -> Outcome {
    linux::run(call.method, call.args)
}

#[cfg(target_os = "macos")]
fn run(call: &Call) -> Outcome {
    mac::run(call.method, call.args)
}

/// An all-day event as the page sees it: UTC midnights, the end being the day after the last. EventKit keeps local
/// times instead, with the end inside the last day. Both are seconds, already shifted to local time.
fn all_day_out(start: f64, end: f64) -> (f64, f64) {
    let first = (start / DAY).floor() * DAY;
    (first, (((end - 1.0) / DAY).floor() * DAY + DAY).max(first + DAY))
}

/// The other way: the first and the last day of the event, from the page's UTC midnights.
fn all_day_in(start: f64, end: f64) -> (f64, f64) {
    let first = (start / DAY).floor() * DAY;
    (first, (((end - 1.0) / DAY).floor() * DAY).max(first))
}

/// Ids are text here and numbers on Android; the contract allows both.
fn id_arg(args: &Map<String, Value>, key: &str) -> Result<String, BridgeError> {
    match args.get(key) {
        Some(Value::String(s)) if !s.is_empty() => Ok(s.clone()),
        Some(Value::Number(n)) => Ok(n.to_string()),
        _ => Err(invalid(format!("{key} required"))),
    }
}

/// Epoch milliseconds as seconds.
fn time_arg(args: &Map<String, Value>, key: &str) -> Option<f64> {
    args.get(key).and_then(Value::as_f64).map(|ms| ms / 1000.0)
}

fn invalid(message: impl Into<String>) -> BridgeError {
    BridgeError::new("invalid_args", message)
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use block2::RcBlock;
    use objc2::{rc::Retained, runtime::Bool};
    use objc2_event_kit::{EKAuthorizationStatus, EKCalendar, EKEntityType, EKEvent, EKEventStore, EKSpan};
    use objc2_foundation::{NSArray, NSBundle, NSDate, NSError, NSString, NSTimeZone};
    use serde_json::json;
    use std::{sync::mpsc, time::Duration};

    pub fn run(method: &str, args: &Map<String, Value>) -> Outcome {
        let store = open()?;
        match method {
            "calendar.listCalendars" => {
                let all = unsafe { store.calendarsForEntityType(EKEntityType::Event) };
                Ok(all
                    .iter()
                    .map(|c| unsafe {
                        json!({
                            "id": c.calendarIdentifier().to_string(),
                            "name": c.title().to_string(),
                            "writable": c.allowsContentModifications(),
                        })
                    })
                    .collect())
            }
            "calendar.listEvents" => list(&store, args),
            "calendar.create" => create(&store, args),
            "calendar.update" => update(&store, args),
            "calendar.delete" => {
                let event = find(&store, args)?;
                writable(&event)?;
                unsafe { store.removeEvent_span_commit_error(&event, span(&event), true) }.map_err(failed)?;
                Ok(Value::Null)
            }
            _ => Err(BridgeError::new("unsupported", format!("No calendar method {method}"))),
        }
    }

    /// The event store, after macOS has let Barebone in. It asks the user the first time only.
    pub fn open() -> Result<Retained<EKEventStore>, BridgeError> {
        let store = unsafe { EKEventStore::new() };
        if unsafe { EKEventStore::authorizationStatusForEntityType(EKEntityType::Event) } == EKAuthorizationStatus::FullAccess {
            return Ok(store);
        }
        // macOS only asks for an app whose Info.plist says why.
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "The calendar needs the Barebone app bundle"));
        }
        let (tx, rx) = mpsc::channel();
        let done = RcBlock::new(move |granted: Bool, _err: *mut NSError| {
            let _ = tx.send(granted.as_bool());
        });
        unsafe { store.requestFullAccessToEventsWithCompletion(RcBlock::as_ptr(&done)) };
        match rx.recv_timeout(Duration::from_secs(120)) {
            // A store made before the answer sees no calendars.
            Ok(true) => Ok(unsafe { EKEventStore::new() }),
            _ => Err(BridgeError::new(
                "os_permission_missing",
                "Allow Barebone in System Settings, Privacy & Security, Calendars",
            )),
        }
    }

    fn list(store: &EKEventStore, args: &Map<String, Value>) -> Outcome {
        let start = time_arg(args, "start").ok_or_else(|| invalid("start required (epoch ms)"))?;
        let end = time_arg(args, "end").ok_or_else(|| invalid("end required (epoch ms)"))?;
        if end < start {
            return Err(invalid("end is before start"));
        }
        let limit = args.get("limit").and_then(Value::as_u64).unwrap_or(100).clamp(1, 100) as usize;
        let only = match args.get("calendarId") {
            None | Some(Value::Null) => None,
            Some(_) => Some(NSArray::from_retained_slice(&[calendar(store, args)?])),
        };
        let found = unsafe {
            let which = store.predicateForEventsWithStartDate_endDate_calendars(&date(start), &date(end), only.as_deref());
            store.eventsMatchingPredicate(&which)
        };
        let mut rows: Vec<(f64, Value)> = found.iter().map(|e| row(&e)).collect();
        rows.sort_by(|a, b| a.0.total_cmp(&b.0));
        Ok(rows.into_iter().take(limit).map(|(_, v)| v).collect())
    }

    fn row(event: &EKEvent) -> (f64, Value) {
        unsafe {
            let (mut start, mut end) = (event.startDate().timeIntervalSince1970(), event.endDate().timeIntervalSince1970());
            if event.isAllDay() {
                (start, end) = all_day_out(start + offset(start), end + offset(end));
            }
            let value = json!({
                "eventId": event.eventIdentifier().map(|s| s.to_string()).unwrap_or_default(),
                "title": event.title().to_string(),
                "dtStart": (start * 1000.0).round() as i64,
                "dtEnd": (end * 1000.0).round() as i64,
                "calendarId": event.calendar().map(|c| c.calendarIdentifier().to_string()).unwrap_or_default(),
                "description": event.notes().map(|s| s.to_string()).unwrap_or_default(),
                "allDay": event.isAllDay(),
                "recurring": event.hasRecurrenceRules(),
            });
            (start, value)
        }
    }

    fn create(store: &EKEventStore, args: &Map<String, Value>) -> Outcome {
        let calendar = calendar(store, args)?;
        let event = unsafe { EKEvent::eventWithEventStore(store) };
        unsafe { event.setCalendar(Some(&calendar)) };
        writable(&event)?;
        let start = time_arg(args, "dtStart").ok_or_else(|| invalid("dtStart required (epoch ms)"))?;
        let end = time_arg(args, "dtEnd").ok_or_else(|| invalid("dtEnd required (epoch ms)"))?;
        set_times(&event, start, end, args.get("allDay").and_then(Value::as_bool).unwrap_or(false))?;
        set_text(&event, args);
        save(store, &event)
    }

    fn update(store: &EKEventStore, args: &Map<String, Value>) -> Outcome {
        let event = find(store, args)?;
        writable(&event)?;
        let (start, end) = (time_arg(args, "dtStart"), time_arg(args, "dtEnd"));
        let all_day = args.get("allDay").and_then(Value::as_bool);
        if start.is_some() || end.is_some() || all_day.is_some() {
            // listEvents gives the times of one repeat; set on the event they would move the whole series.
            if unsafe { event.hasRecurrenceRules() } {
                return Err(invalid("this event repeats: its times cannot be changed"));
            }
            let (_, now) = row(&event);
            let current = |key: &str| now[key].as_f64().unwrap_or(0.0) / 1000.0;
            let all_day = all_day.unwrap_or(unsafe { event.isAllDay() });
            set_times(&event, start.unwrap_or(current("dtStart")), end.unwrap_or(current("dtEnd")), all_day)?;
        }
        set_text(&event, args);
        save(store, &event)
    }

    fn set_text(event: &EKEvent, args: &Map<String, Value>) {
        if let Some(title) = args.get("title").and_then(Value::as_str) {
            unsafe { event.setTitle(Some(&NSString::from_str(title))) };
        }
        if let Some(notes) = args.get("description").and_then(Value::as_str) {
            unsafe { event.setNotes(Some(&NSString::from_str(notes))) };
        }
    }

    fn set_times(event: &EKEvent, start: f64, end: f64, all_day: bool) -> Result<(), BridgeError> {
        if end < start {
            return Err(invalid("dtEnd is before dtStart"));
        }
        let (start, end) = if all_day {
            let (first, last) = all_day_in(start, end);
            (first - offset(first), last - offset(last))
        } else {
            (start, end)
        };
        unsafe {
            event.setAllDay(all_day);
            event.setStartDate(Some(&date(start)));
            event.setEndDate(Some(&date(end)));
        }
        Ok(())
    }

    fn save(store: &EKEventStore, event: &EKEvent) -> Outcome {
        unsafe { store.saveEvent_span_commit_error(event, span(event), true) }.map_err(failed)?;
        Ok(json!({ "eventId": unsafe { event.eventIdentifier() }.map(|s| s.to_string()) }))
    }

    /// A repeating event is found by its first repeat, so "future" means the whole series.
    fn span(event: &EKEvent) -> EKSpan {
        if unsafe { event.hasRecurrenceRules() } { EKSpan::FutureEvents } else { EKSpan::ThisEvent }
    }

    fn find(store: &EKEventStore, args: &Map<String, Value>) -> Result<Retained<EKEvent>, BridgeError> {
        let id = NSString::from_str(&id_arg(args, "eventId")?);
        unsafe { store.eventWithIdentifier(&id) }.ok_or_else(|| invalid("event not found"))
    }

    fn calendar(store: &EKEventStore, args: &Map<String, Value>) -> Result<Retained<EKCalendar>, BridgeError> {
        let id = NSString::from_str(&id_arg(args, "calendarId")?);
        unsafe { store.calendarWithIdentifier(&id) }.ok_or_else(|| invalid("calendar not found"))
    }

    fn writable(event: &EKEvent) -> Result<(), BridgeError> {
        match unsafe { event.calendar() } {
            Some(c) if unsafe { c.allowsContentModifications() } => Ok(()),
            _ => Err(invalid("this calendar cannot be changed")),
        }
    }

    fn date(seconds: f64) -> Retained<NSDate> {
        NSDate::dateWithTimeIntervalSince1970(seconds)
    }

    /// Local time minus UTC at that moment, in seconds.
    fn offset(seconds: f64) -> f64 {
        NSTimeZone::localTimeZone().secondsFromGMTForDate(&date(seconds)) as f64
    }

    fn failed(error: Retained<NSError>) -> BridgeError {
        BridgeError::new("failed", error.localizedDescription().to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_day_events_keep_their_dates_both_ways() {
        let day = 20_000.0 * DAY;
        // One day, as EventKit gives it: midnight to 23:59:59.
        assert_eq!(all_day_out(day, day + DAY - 1.0), (day, day + DAY));
        // Two days ending exactly at midnight, and a zero-length event.
        assert_eq!(all_day_out(day, day + 2.0 * DAY), (day, day + 2.0 * DAY));
        assert_eq!(all_day_out(day, day), (day, day + DAY));
        assert_eq!(all_day_in(day, day + DAY), (day, day));
        assert_eq!(all_day_in(day, day + 2.0 * DAY), (day, day + DAY));
        assert_eq!(all_day_in(day, day), (day, day));
    }
}
