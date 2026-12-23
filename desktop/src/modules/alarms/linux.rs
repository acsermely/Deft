//! The Linux alarms. They live in `alarms.json` in the data folder, so they outlive the app, Barebone and a restart of
//! the computer. One systemd user timer (timer.rs) wakes `barebone alarms` for the earliest of them, and that process
//! (run.rs) shows the due ones. Every process that touches the file takes its lock first.
mod run;
mod timer;

use super::super::{invalid, text, Call};
use crate::{
    events,
    registry::Registry,
    store::{read_optional, write_private},
    types::{BridgeError, Outcome},
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::{
    ffi::CString,
    os::{
        fd::{AsRawFd, FromRawFd, OwnedFd},
        unix::ffi::OsStrExt,
    },
    fs::{self, File},
    path::{Path, PathBuf},
    collections::BTreeSet,
    sync::{Mutex, OnceLock},
    thread,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

pub use run::process;

/// The most alarms one app may have, fired ones not yet told to the page included.
const MAX_PER_APP: usize = 100;
const MAX_TITLE: usize = 200;
const MAX_BODY: usize = 1000;
const MAX_URL: usize = 2048;
/// The latest time systemd's calendar format takes: the end of year 9999.
const MAX_AT: i64 = 253_402_300_799_000;
/// How long a running app's watcher waits at most before it checks whether the app still runs.
const WATCH_WAIT: Duration = Duration::from_secs(5);
/// The same where the system gives no notice of file changes: the file is looked at each time.
const WATCH_POLL: Duration = Duration::from_secs(1);

/// One alarm as `alarms.json` keeps it.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub(crate) struct Alarm {
    pub id: String,
    pub app: String,
    /// Epoch milliseconds.
    pub at: i64,
    pub title: String,
    pub body: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    /// It went off: shown, or dropped because its app is gone.
    #[serde(default)]
    pub fired: bool,
    /// The page has heard about it (`alarms.fired`).
    #[serde(default)]
    pub told: bool,
    /// The user clicked it: the page goes to `url` when it next runs.
    #[serde(default)]
    pub open: bool,
}

/// The data folder, set once by the service. The app's process sets it too (`BAREBONE_DATA_DIR` or the default).
static DIR: OnceLock<PathBuf> = OnceLock::new();
/// The apps that have a watcher in this process: one each, even when several apps share the service's process.
static WATCHING: Mutex<BTreeSet<String>> = Mutex::new(BTreeSet::new());

/// Sets the data folder that `forget` uses. The service calls it at start; every other entry point sets it too.
pub fn init(dir: &Path) {
    let _ = DIR.set(dir.to_path_buf());
}

pub fn invoke(call: &Call) -> Outcome {
    let dir = call.store.dir();
    init(dir);
    match call.method {
        "alarms.schedule" => schedule(call, dir),
        "alarms.cancel" => cancel(call, dir),
        "alarms.list" => list(call.app.id.as_str(), dir),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

fn schedule(call: &Call, dir: &Path) -> Outcome {
    let at = call.args.get("triggerAt").and_then(Value::as_f64).ok_or_else(|| invalid("triggerAt must be a number"))?;
    let title = checked(call.args, "title", MAX_TITLE, false)?;
    let body = checked(call.args, "body", MAX_BODY, true)?;
    let url = match call.args.get("url").filter(|u| !u.is_null()) {
        None => None,
        Some(url) => Some(same_origin(url.as_str().ok_or_else(|| invalid("url must be a string"))?, &call.app.origin)?),
    };
    let now = now_ms();
    if !at.is_finite() || at <= now as f64 || at > MAX_AT as f64 {
        return Err(invalid("triggerAt must be in the future (epoch ms)"));
    }
    let at = at.ceil() as i64;
    // Refused before anything is stored when this system cannot run the timer.
    let units = timer::Units::for_process()?;
    let id = new_id()?;
    let alarm = Alarm {
        id: id.clone(),
        app: call.app.id.clone(),
        at,
        title: title.to_string(),
        body: body.to_string(),
        url,
        fired: false,
        told: false,
        open: false,
    };
    edit(dir, |alarms| {
        if alarms.iter().filter(|a| a.app == alarm.app).count() >= MAX_PER_APP {
            return Err(invalid(&format!("at most {MAX_PER_APP} alarms at a time; cancel some first")));
        }
        alarms.push(alarm);
        Ok(())
    })
    .map_err(failed)??;
    if let Err(e) = sync(dir, &units) {
        // The alarm would never ring: take it back out rather than report a success.
        let _ = edit(dir, |alarms| alarms.retain(|a| a.id != id));
        return Err(e);
    }
    Ok(json!({ "id": id, "exact": true }))
}

fn cancel(call: &Call, dir: &Path) -> Outcome {
    let id = text(call.args, "id")?.to_string();
    let app = call.app.id.clone();
    let found = edit(dir, |alarms| {
        let before = alarms.len();
        alarms.retain(|a| !(a.app == app && a.id == id));
        alarms.len() != before
    })
    .map_err(failed)?;
    if !found {
        return Err(invalid("alarm not found"));
    }
    // The file is the truth: a timer that cannot be set now is set by the next change.
    if let Ok(units) = timer::Units::for_process() {
        let _ = sync(dir, &units);
    }
    Ok(Value::Null)
}

fn list(app: &str, dir: &Path) -> Outcome {
    let mut mine: Vec<Alarm> = read(dir).map_err(failed)?.into_iter().filter(|a| a.app == app && !a.fired).collect();
    mine.sort_by_key(|a| a.at);
    Ok(Value::Array(
        mine.into_iter()
            .map(|a| {
                let mut item = json!({ "id": a.id, "triggerAt": a.at, "title": a.title, "body": a.body });
                if let Some(url) = a.url {
                    item["url"] = json!(url);
                }
                item
            })
            .collect(),
    ))
}

/// Drops every alarm of an uninstalled app. Called by the service on uninstall, and by the app's own process.
pub fn forget(app: &str) {
    let Some(dir) = DIR.get() else { return };
    let app = app.to_string();
    if edit(dir, |alarms| alarms.retain(|a| a.app != app)).is_err() {
        return;
    }
    if let Ok(units) = timer::Units::for_process() {
        let _ = sync(dir, &units);
    }
}

/// Watches the alarms file from an app's process, and tells the page of each alarm that went off once. Runs until
/// `keep` is false. One watcher runs per app.
pub fn watch(dir: &Path, app: &str, keep: impl Fn() -> bool + Send + 'static) {
    init(dir);
    if !WATCHING.lock().unwrap_or_else(|e| e.into_inner()).insert(app.to_string()) {
        return;
    }
    let (dir, app) = (dir.to_path_buf(), app.to_string());
    thread::spawn(move || {
        // Before the first look, so no change falls between the two.
        let changes = Changes::of(&dir);
        let mut seen = stamp(&dir);
        deliver(&dir, &app);
        while keep() {
            match &changes {
                Some(changes) => changes.wait(WATCH_WAIT),
                None => thread::sleep(WATCH_POLL),
            }
            // The folder holds other files too: the alarms are read only when their own file changed.
            let now = stamp(&dir);
            if now != seen {
                seen = now;
                deliver(&dir, &app);
            }
        }
        WATCHING.lock().unwrap_or_else(|e| e.into_inner()).remove(&app);
    });
}

/// Notices of files put into a folder (inotify). Every write of the alarms ends in a rename, so each one shows here,
/// whichever process made it, and a quiet app sleeps.
struct Changes(OwnedFd);

impl Changes {
    fn of(dir: &Path) -> Option<Self> {
        let path = CString::new(dir.as_os_str().as_bytes()).ok()?;
        // SAFETY: plain system calls; the new descriptor is owned by the OwnedFd alone, and `path` ends in a NUL.
        unsafe {
            let fd = libc::inotify_init1(libc::IN_CLOEXEC | libc::IN_NONBLOCK);
            if fd < 0 {
                return None;
            }
            let fd = OwnedFd::from_raw_fd(fd);
            (libc::inotify_add_watch(fd.as_raw_fd(), path.as_ptr(), libc::IN_MOVED_TO) >= 0).then_some(Self(fd))
        }
    }

    /// Returns after a change, or after `at_most`.
    fn wait(&self, at_most: Duration) {
        let mut poll = libc::pollfd { fd: self.0.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        let mut buffer = [0u8; 4096];
        // SAFETY: `poll` and `buffer` outlive the calls, which get their true sizes. What is read is not looked at.
        unsafe {
            if libc::poll(&mut poll, 1, at_most.as_millis() as libc::c_int) > 0 {
                while libc::read(self.0.as_raw_fd(), buffer.as_mut_ptr().cast(), buffer.len()) > 0 {}
            }
        }
    }
}

/// Tells the page of this app about the alarms that went off and were not told yet, and sends it to an alarm's
/// address when the user clicked it. Each one goes out once; a finished alarm leaves the file.
fn deliver(dir: &Path, app: &str) {
    let Ok((told, opens)) = edit(dir, |alarms| take_for(alarms, app)) else { return };
    for alarm in told {
        let mut payload = json!({ "id": alarm.id, "title": alarm.title, "body": alarm.body, "triggerAt": alarm.at });
        if let Some(url) = &alarm.url {
            payload["url"] = json!(url);
        }
        events::emit(app, "alarms.fired", payload);
    }
    for url in opens {
        events::open(app, &url);
    }
}

/// What the app's page hears now: the alarms that went off and were not told (marked told), and the addresses the user
/// clicked to. Finished alarms are dropped from the list.
fn take_for(alarms: &mut Vec<Alarm>, app: &str) -> (Vec<Alarm>, Vec<String>) {
    let mut told = Vec::new();
    let mut opens = Vec::new();
    for alarm in alarms.iter_mut().filter(|a| a.app == app && a.fired) {
        if !alarm.told {
            alarm.told = true;
            told.push(alarm.clone());
        }
        if alarm.open {
            alarm.open = false;
            opens.extend(alarm.url.clone());
        }
    }
    alarms.retain(|a| !(a.app == app && a.fired && a.told && !a.open));
    (told, opens)
}

/// The alarms file's state, to see when another process changed it.
fn stamp(dir: &Path) -> Option<(u64, i64, i64, u64)> {
    use std::os::unix::fs::MetadataExt;
    fs::metadata(dir.join("alarms.json")).ok().map(|m| (m.ino(), m.mtime(), m.mtime_nsec(), m.len()))
}

/// Reads the alarms, under the lock that every writer takes. `change` runs on the copy; the file is written only when
/// it changed. The lock is released when this returns.
pub(crate) fn edit<T>(dir: &Path, change: impl FnOnce(&mut Vec<Alarm>) -> T) -> Result<T, String> {
    let lock = File::create(dir.join("alarms.lock")).map_err(|e| format!("alarms lock: {e}"))?;
    lock.lock().map_err(|e| format!("alarms lock: {e}"))?;
    let mut alarms = read(dir)?;
    let before = alarms.clone();
    let out = change(&mut alarms);
    if alarms != before {
        let text = serde_json::to_vec_pretty(&alarms).map_err(|e| e.to_string())?;
        write_private(&dir.join("alarms.json"), &text)?;
    }
    Ok(out)
}

/// The alarms as the file holds them. A missing file has none; a damaged one is an error, and is left alone.
pub(crate) fn read(dir: &Path) -> Result<Vec<Alarm>, String> {
    match read_optional(&dir.join("alarms.json"))? {
        None => Ok(Vec::new()),
        Some(text) => serde_json::from_str(&text).map_err(|e| format!("alarms.json is corrupt: {e}")),
    }
}

/// Sets the timer for the earliest alarm that has not gone off yet, and returns that time. The time is read and the
/// timer set under one lock of their own, so a process that read an older time cannot set it after a newer one. That
/// lock is taken only after the alarms lock is released (never inside it), so the two cannot deadlock. systemctl can
/// take seconds, so only this path waits for it; page calls that only read take neither lock.
fn sync(dir: &Path, units: &timer::Units) -> Result<Option<i64>, BridgeError> {
    let lock = File::create(dir.join("alarms-timer.lock")).map_err(|e| failed(format!("alarms timer lock: {e}")))?;
    lock.lock().map_err(|e| failed(format!("alarms timer lock: {e}")))?;
    let next = read(dir).map_err(failed)?.iter().filter(|a| !a.fired).map(|a| a.at).min();
    let set = units.set_next(next);
    drop(lock);
    set?;
    Ok(next)
}

fn failed(message: String) -> BridgeError {
    BridgeError::new("failed", message)
}

/// Text from the page: a string within `max` characters, with no control characters (newlines in a body are fine).
fn checked<'a>(args: &'a Map<String, Value>, key: &str, max: usize, body: bool) -> Result<&'a str, BridgeError> {
    let value = text(args, key)?;
    if value.chars().count() > max {
        return Err(invalid(&format!("{key} is at most {max} characters")));
    }
    let bad = |c: char| c.is_control() && !(body && matches!(c, '\n' | '\t'));
    if value.chars().any(bad) {
        return Err(invalid(&format!("{key} has control characters")));
    }
    Ok(value)
}

/// The address, if it is on the app's own origin.
fn same_origin(url: &str, origin: &str) -> Result<String, BridgeError> {
    let parsed = url::Url::parse(url).map_err(|_| invalid("url must be an address"))?;
    if url.len() > MAX_URL || crate::local::origin(&parsed) != origin {
        return Err(invalid("url must be on the app's own origin"));
    }
    Ok(url.to_string())
}

pub(crate) fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as i64)
}

/// A random 128-bit id as hex.
fn new_id() -> Result<String, BridgeError> {
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(|_| BridgeError::new("failed", "No random numbers"))?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

/// The app's entry from the registry, None when it is not installed (or the registry cannot be read).
pub(crate) fn installed(dir: &Path, app: &str) -> Option<crate::types::App> {
    Registry::open(dir.to_path_buf()).ok()?.get(app)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn alarm(id: &str, app: &str, at: i64) -> Alarm {
        Alarm {
            id: id.into(),
            app: app.into(),
            at,
            title: "t".into(),
            body: "b".into(),
            url: None,
            fired: false,
            told: false,
            open: false,
        }
    }

    #[test]
    fn edits_are_kept_and_unchanged_reads_write_nothing() {
        let dir = tempfile::tempdir().unwrap();
        edit(dir.path(), |a| a.push(alarm("1", "app", 5))).unwrap();
        assert_eq!(read(dir.path()).unwrap(), vec![alarm("1", "app", 5)]);
        let before = stamp(dir.path());
        edit(dir.path(), |a| a.len()).unwrap();
        assert_eq!(stamp(dir.path()), before);
        let mode = fs::metadata(dir.path().join("alarms.json")).unwrap();
        assert_eq!(std::os::unix::fs::PermissionsExt::mode(&mode.permissions()) & 0o777, 0o600);
    }

    #[test]
    fn a_damaged_file_is_an_error_and_is_left_alone() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("alarms.json"), "[ not json").unwrap();
        assert!(read(dir.path()).is_err());
        assert!(edit(dir.path(), |a| a.clear()).is_err());
        assert_eq!(fs::read_to_string(dir.path().join("alarms.json")).unwrap(), "[ not json");
    }

    #[test]
    fn text_limits_and_control_characters() {
        let args = |v: &str| -> Map<String, Value> { serde_json::from_value(json!({ "t": v })).unwrap() };
        assert!(checked(&args("ok"), "t", 2, false).is_ok());
        assert_eq!(checked(&args("abc"), "t", 2, false).unwrap_err().code, "invalid_args");
        assert_eq!(checked(&args("a\nb"), "t", 9, false).unwrap_err().code, "invalid_args");
        assert!(checked(&args("a\nb"), "t", 9, true).is_ok());
        assert_eq!(checked(&args("a\u{0}b"), "t", 9, true).unwrap_err().code, "invalid_args");
    }

    #[test]
    fn url_must_be_on_the_app_origin() {
        let origin = "https://a.example";
        assert_eq!(same_origin("https://a.example/x?y=1", origin).unwrap(), "https://a.example/x?y=1");
        for bad in ["https://b.example/", "not a url", "http://a.example/"] {
            assert_eq!(same_origin(bad, origin).unwrap_err().code, "invalid_args", "{bad}");
        }
    }

    #[test]
    fn ids_are_random_hex() {
        let (a, b) = (new_id().unwrap(), new_id().unwrap());
        assert_eq!(a.len(), 32);
        assert!(a.bytes().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(a, b);
    }

    #[test]
    fn the_page_hears_each_fired_alarm_once_and_its_click_once() {
        let mut fired = alarm("1", "app", 5);
        fired.fired = true;
        fired.url = Some("https://a.example/x".into());
        fired.open = true;
        let mut list = vec![fired, alarm("2", "app", 6), alarm("3", "other", 7)];
        let (told, opens) = take_for(&mut list, "app");
        assert_eq!(told.len(), 1);
        assert_eq!(opens, ["https://a.example/x"]);
        // Told, and the click is taken: the next look has nothing for the page, and the finished one is gone.
        assert!(list.iter().all(|a| a.id != "1"));
        let (told, opens) = take_for(&mut list, "app");
        assert!(told.is_empty() && opens.is_empty());
        assert_eq!(list.len(), 2);
    }

    #[test]
    fn a_click_waits_for_the_page_when_the_alarm_was_already_told() {
        let mut fired = alarm("1", "app", 5);
        fired.fired = true;
        fired.told = true;
        fired.open = true;
        fired.url = Some("https://a.example/".into());
        let mut list = vec![fired];
        let (told, opens) = take_for(&mut list, "app");
        assert!(told.is_empty());
        assert_eq!(opens, ["https://a.example/"]);
        assert!(list.is_empty());
    }

    #[test]
    fn a_change_of_the_file_wakes_a_watcher_at_once() {
        let dir = tempfile::tempdir().unwrap();
        let changes = Changes::of(dir.path()).unwrap();
        let start = std::time::Instant::now();
        changes.wait(Duration::from_millis(50));
        assert!(start.elapsed() >= Duration::from_millis(50), "nothing changed yet");
        edit(dir.path(), |alarms| alarms.push(alarm("1", "app", now_ms() + 1000))).unwrap();
        changes.wait(Duration::from_secs(10));
        assert!(start.elapsed() < Duration::from_secs(5));
    }

    #[test]
    fn forget_only_drops_that_app() {
        let dir = tempfile::tempdir().unwrap();
        edit(dir.path(), |a| {
            a.push(alarm("1", "gone", 5));
            a.push(alarm("2", "kept", 6));
        })
        .unwrap();
        edit(dir.path(), |a| a.retain(|x| x.app != "gone")).unwrap();
        assert_eq!(read(dir.path()).unwrap(), vec![alarm("2", "kept", 6)]);
    }
}
