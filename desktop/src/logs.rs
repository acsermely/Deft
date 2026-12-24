//! The errors of the apps the Agent makes, for `develop.logs`. Each app keeps its own ring of the last [`PER_APP`]
//! entries: the errors of its page, and its failed or refused bridge calls. Every app is a process of its own and the
//! Agent is another, so the ring lives in a private file, `<data folder>/logs/<slug>.json`, that the Agent reads. The
//! file is written a moment after a change, and at once when the window closes. The Android buffer is in memory instead.
use crate::{local, modules::files};
use serde_json::{json, Value};
use std::{
    collections::VecDeque,
    fs::{self, DirBuilder, OpenOptions, Permissions},
    io::ErrorKind,
    os::unix::fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt},
    path::{Path, PathBuf},
    sync::{Arc, Mutex, MutexGuard},
    thread,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

/// Entries kept per app; the oldest goes first.
pub const PER_APP: usize = 200;
/// Characters kept of a message, and of a url.
pub const TEXT_MAX: usize = 600;
/// A file this big is not one of ours: it is read as empty.
const FILE_MAX: u64 = 1024 * 1024;
/// How long a change waits before it is written, so a burst of errors is one write.
const DELAY: Duration = Duration::from_millis(300);

#[derive(Clone, Debug, PartialEq)]
struct Entry {
    at: i64,
    level: String,
    source: String,
    message: String,
    url: Option<String>,
    line: Option<i64>,
    /// How many times the same line came in a row.
    count: i64,
}

#[derive(Default)]
struct State {
    ring: VecDeque<Entry>,
    /// The time of the newest entry dropped from the ring, or None when none was.
    dropped_at: Option<i64>,
    /// Changed since the last write.
    dirty: bool,
    /// A write is already waiting for [`DELAY`], so there is at most one.
    scheduled: bool,
}

struct Inner {
    path: PathBuf,
    /// The app's folder. Only while it has a manifest is the app installed, and only then is the file written: an
    /// app that was uninstalled must not get its file back when its window closes.
    folder: PathBuf,
    state: Mutex<State>,
}

/// The log of one agent-made app, as its open window keeps it.
pub struct Log {
    inner: Arc<Inner>,
}

impl Log {
    /// The log of `slug`, with what its file holds.
    pub fn open(data_dir: &Path, slug: &str) -> Self {
        let path = file(data_dir, slug);
        let state = load(&path);
        Self { inner: Arc::new(Inner { path, folder: local::folder(data_dir, slug), state: Mutex::new(state) }) }
    }

    /// Adds one line. `url` is already relative to the app's origin.
    pub fn add(&self, level: &str, source: &str, message: &str, url: Option<String>, line: Option<i64>) {
        self.push(now_ms(), level, source, message, url, line);
    }

    fn push(&self, at: i64, level: &str, source: &str, message: &str, url: Option<String>, line: Option<i64>) {
        let (message, url) = (clip(message), url.map(|u| clip(&u)));
        let line = line.filter(|l| *l > 0);
        let mut state = lock(&self.inner.state);
        // The same line as the last one: a count and a new time, not a new entry.
        let repeat = match state.ring.back_mut() {
            Some(last) if last.level == level && last.source == source && last.message == message && last.url == url && last.line == line => {
                last.count += 1;
                last.at = at;
                true
            }
            _ => false,
        };
        if !repeat {
            if state.ring.len() >= PER_APP {
                if let Some(old) = state.ring.pop_front() {
                    state.dropped_at = Some(state.dropped_at.map_or(old.at, |d| d.max(old.at)));
                }
            }
            state.ring.push_back(Entry {
                at,
                level: level.into(),
                source: source.into(),
                message,
                url,
                line,
                count: 1,
            });
        }
        state.dirty = true;
        self.schedule(&mut state);
    }

    /// Writes the file a moment from now, unless one is already on its way.
    fn schedule(&self, state: &mut State) {
        if state.scheduled {
            return;
        }
        state.scheduled = true;
        let inner = Arc::clone(&self.inner);
        let spawned = thread::Builder::new().name("develop-logs".into()).spawn(move || {
            thread::sleep(DELAY);
            let mut state = lock(&inner.state);
            state.scheduled = false;
            write(&inner, &mut state);
        });
        if spawned.is_err() {
            // Nothing is lost: the next change or the close writes it.
            state.scheduled = false;
        }
    }

    /// Writes what changed, now.
    pub fn flush(&self) {
        let mut state = lock(&self.inner.state);
        write(&self.inner, &mut state);
    }

    /// Empties the log and removes its file. A write still waiting finds nothing to write.
    pub fn clear(&self) {
        let mut state = lock(&self.inner.state);
        state.ring.clear();
        state.dropped_at = None;
        state.dirty = false;
        let _ = fs::remove_file(&self.inner.path);
    }
}

/// Writes the state if it changed. Holds the lock, so two writes never overlap.
fn write(inner: &Inner, state: &mut State) {
    if !state.dirty {
        return;
    }
    state.dirty = false;
    if !inner.folder.join("manifest.json").is_file() {
        return;
    }
    let bytes = serde_json::to_vec(&to_json(state)).unwrap_or_default();
    if let Err(e) = save(&inner.path, &bytes) {
        eprintln!("barebone: could not write the errors of {}: {e}", inner.path.display());
    }
}

/// Writes `bytes` whole: a folder only the user can read, and a file only the user can read or write.
fn save(path: &Path, bytes: &[u8]) -> Result<(), String> {
    let dir = path.parent().ok_or("no folder for the log")?;
    DirBuilder::new().recursive(true).mode(0o700).create(dir).map_err(|e| e.to_string())?;
    fs::set_permissions(dir, Permissions::from_mode(0o700)).map_err(|e| e.to_string())?;
    // write_atomic gives its new file the mode of the one it replaces, so an empty 0600 file comes first.
    match OpenOptions::new().write(true).create_new(true).mode(0o600).open(path) {
        Ok(_) => {}
        Err(e) if e.kind() == ErrorKind::AlreadyExists => {}
        Err(e) => return Err(e.to_string()),
    }
    fs::set_permissions(path, Permissions::from_mode(0o600)).map_err(|e| e.to_string())?;
    files::write_atomic(path, bytes).map_err(|e| e.message)
}

/// What `develop.logs` answers: the entries of `slug` after `since` (all of them when None), oldest first, and whether
/// an entry after `since` was dropped from the full list. The Agent's process reads the file this way.
pub fn read(data_dir: &Path, slug: &str, since: Option<f64>) -> Value {
    let state = load(&file(data_dir, slug));
    let after = |at: i64| since.is_none_or(|s| at as f64 > s);
    let entries: Vec<Value> = state
        .ring
        .iter()
        .filter(|e| after(e.at))
        .map(|e| {
            let message = if e.count > 1 { format!("{} (×{})", e.message, e.count) } else { e.message.clone() };
            let mut out = json!({ "at": e.at, "level": e.level, "source": e.source, "message": message });
            if let Some(url) = &e.url {
                out["url"] = json!(url);
            }
            if let Some(line) = e.line {
                out["line"] = json!(line);
            }
            out
        })
        .collect();
    let truncated = match (state.dropped_at, since) {
        (None, _) => false,
        (Some(_), None) => true,
        (Some(dropped), Some(s)) => dropped as f64 > s,
    };
    json!({ "entries": entries, "truncated": truncated })
}

/// Removes the file of `slug`: its errors, and the dropped time. A file that is not there is no error.
pub fn remove(data_dir: &Path, slug: &str) {
    let _ = fs::remove_file(file(data_dir, slug));
}

/// `url` without the app's own origin, so `barebone-app://<slug>/main.js` reads `main.js`. Other origins stay whole,
/// as Android's `localUrl` does.
pub fn local_url(url: &str, origin: &str) -> String {
    let base = origin.trim_end_matches('/');
    let prefix = |p: &str| url.get(..p.len()).is_some_and(|head| head.eq_ignore_ascii_case(p));
    if url.len() == base.len() && prefix(base) || url.len() == base.len() + 1 && prefix(&format!("{base}/")) {
        return "/".into();
    }
    if prefix(&format!("{base}/")) {
        return url[base.len() + 1..].into();
    }
    url.into()
}

fn file(data_dir: &Path, slug: &str) -> PathBuf {
    data_dir.join("logs").join(format!("{slug}.json"))
}

/// What the file holds. Missing, corrupt or too big = empty.
fn load(path: &Path) -> State {
    let small = fs::metadata(path).is_ok_and(|m| m.len() <= FILE_MAX);
    let json = small.then(|| fs::read(path).ok()).flatten().and_then(|b| serde_json::from_slice::<Value>(&b).ok());
    json.as_ref().and_then(parse).unwrap_or_default()
}

fn parse(json: &Value) -> Option<State> {
    let mut state = State {
        dropped_at: json.get("droppedAt").and_then(Value::as_i64),
        ..State::default()
    };
    for entry in json.get("entries")?.as_array()? {
        if let Some(entry) = entry_from(entry) {
            state.ring.push_back(entry);
        }
    }
    while state.ring.len() > PER_APP {
        if let Some(old) = state.ring.pop_front() {
            state.dropped_at = Some(state.dropped_at.map_or(old.at, |d| d.max(old.at)));
        }
    }
    Some(state)
}

fn entry_from(v: &Value) -> Option<Entry> {
    Some(Entry {
        at: v.get("at")?.as_i64()?,
        level: v.get("level")?.as_str()?.into(),
        source: v.get("source")?.as_str()?.into(),
        message: v.get("message")?.as_str()?.into(),
        url: v.get("url").and_then(Value::as_str).map(str::to_string),
        line: v.get("line").and_then(Value::as_i64),
        count: v.get("count").and_then(Value::as_i64).unwrap_or(1).max(1),
    })
}

fn to_json(state: &State) -> Value {
    let entries: Vec<Value> = state
        .ring
        .iter()
        .map(|e| json!({ "at": e.at, "level": e.level, "source": e.source, "message": e.message, "url": e.url, "line": e.line, "count": e.count }))
        .collect();
    json!({ "droppedAt": state.dropped_at, "entries": entries })
}

fn clip(text: &str) -> String {
    text.chars().take(TEXT_MAX).collect()
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as i64)
}

/// A poisoned lock (a panic while held) must not stop the log.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SLUG: &str = "notes";

    /// A data folder with the app installed (a manifest), so its log is written.
    fn installed() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        local::create(dir.path(), SLUG).unwrap();
        dir
    }

    fn texts(v: &Value) -> Vec<String> {
        v["entries"].as_array().unwrap().iter().map(|e| e["message"].as_str().unwrap().to_string()).collect()
    }

    #[test]
    fn a_repeated_line_is_one_entry_with_a_count() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        for _ in 0..3 {
            log.add("error", "console", "boom", Some("main.js".into()), Some(4));
        }
        log.add("error", "console", "boom", Some("main.js".into()), Some(5));
        log.flush();
        let v = read(dir.path(), SLUG, None);
        assert_eq!(texts(&v), ["boom (×3)", "boom"]);
        assert_eq!(v["entries"][0]["line"], 4);
        assert_eq!(v["entries"][0]["url"], "main.js");
        assert_eq!(v["truncated"], false);
    }

    #[test]
    fn messages_and_urls_are_cut_by_characters() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.add("warn", "console", &"é".repeat(700), Some("x".repeat(700)), Some(0));
        log.flush();
        let v = read(dir.path(), SLUG, None);
        let entry = &v["entries"][0];
        assert_eq!(entry["message"].as_str().unwrap().chars().count(), TEXT_MAX);
        assert_eq!(entry["url"].as_str().unwrap().chars().count(), TEXT_MAX);
        assert!(entry.get("line").is_none(), "a line of 0 is not a line");
    }

    #[test]
    fn the_oldest_entry_goes_and_dropped_at_is_its_time() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        for i in 0..=PER_APP {
            log.push(1000 + i as i64, "error", "console", &format!("line {i}"), None, None);
        }
        log.flush();
        let v = read(dir.path(), SLUG, None);
        assert_eq!(v["entries"].as_array().unwrap().len(), PER_APP);
        assert_eq!(texts(&v)[0], "line 1");
        assert_eq!(v["truncated"], true);
        // Entry 0 (at 1000) was dropped: a read after it sees nothing dropped, one before it sees the drop.
        assert_eq!(read(dir.path(), SLUG, Some(1000.0))["truncated"], false);
        assert_eq!(read(dir.path(), SLUG, Some(999.0))["truncated"], true);
    }

    #[test]
    fn since_gives_only_the_newer_entries() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.push(100, "error", "console", "old", None, None);
        log.push(200, "error", "bridge", "new", None, None);
        log.flush();
        assert_eq!(texts(&read(dir.path(), SLUG, Some(100.0))), ["new"]);
        assert_eq!(texts(&read(dir.path(), SLUG, Some(0.5))), ["old", "new"]);
        assert!(read(dir.path(), SLUG, Some(200.0))["entries"].as_array().unwrap().is_empty());
    }

    #[test]
    fn the_file_is_private_and_survives_a_reopen() {
        use std::os::unix::fs::PermissionsExt;
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.add("error", "crash", "the page's process crashed", None, None);
        log.flush();
        let path = file(dir.path(), SLUG);
        assert_eq!(fs::metadata(&path).unwrap().permissions().mode() & 0o777, 0o600);
        assert_eq!(fs::metadata(path.parent().unwrap()).unwrap().permissions().mode() & 0o777, 0o700);
        assert_eq!(texts(&read(dir.path(), SLUG, None)), ["the page's process crashed"]);
        let again = Log::open(dir.path(), SLUG);
        assert_eq!(again.inner.state.lock().unwrap().ring.len(), 1);
    }

    #[test]
    fn a_change_is_written_after_a_moment() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.add("error", "console", "later", None, None);
        assert!(!file(dir.path(), SLUG).exists(), "written at once");
        thread::sleep(DELAY * 3);
        assert_eq!(texts(&read(dir.path(), SLUG, None)), ["later"]);
    }

    #[test]
    fn an_uninstalled_app_gets_no_file_back() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.add("error", "console", "last words", None, None);
        fs::remove_file(local::folder(dir.path(), SLUG).join("manifest.json")).unwrap();
        log.flush();
        assert!(!file(dir.path(), SLUG).exists());
    }

    #[test]
    fn clear_removes_the_file_and_a_pending_write_does_not_bring_it_back() {
        let dir = installed();
        let log = Log::open(dir.path(), SLUG);
        log.add("error", "console", "old version", None, None);
        log.flush();
        log.add("error", "console", "pending", None, None);
        log.clear();
        thread::sleep(DELAY * 3);
        assert!(!file(dir.path(), SLUG).exists());
        let v = read(dir.path(), SLUG, None);
        assert!(v["entries"].as_array().unwrap().is_empty());
        assert_eq!(v["truncated"], false);
        assert_eq!(log.inner.state.lock().unwrap().dropped_at, None);
    }

    #[test]
    fn a_corrupt_or_huge_file_reads_as_empty() {
        let dir = installed();
        let path = file(dir.path(), SLUG);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, "{ not json").unwrap();
        assert!(read(dir.path(), SLUG, None)["entries"].as_array().unwrap().is_empty());
        fs::write(&path, vec![b' '; FILE_MAX as usize + 1]).unwrap();
        assert!(Log::open(dir.path(), SLUG).inner.state.lock().unwrap().ring.is_empty());
    }

    #[test]
    fn remove_and_a_missing_file() {
        let dir = installed();
        assert_eq!(read(dir.path(), SLUG, None), json!({ "entries": [], "truncated": false }));
        let log = Log::open(dir.path(), SLUG);
        log.add("error", "console", "x", None, None);
        log.flush();
        assert!(file(dir.path(), SLUG).exists());
        remove(dir.path(), SLUG);
        assert!(!file(dir.path(), SLUG).exists());
        remove(dir.path(), SLUG);
    }

    #[test]
    fn urls_are_relative_to_the_app() {
        let origin = "barebone-app://notes";
        assert_eq!(local_url("barebone-app://notes/main.js", origin), "main.js");
        assert_eq!(local_url("barebone-app://notes/js/app.js?v=2", origin), "js/app.js?v=2");
        assert_eq!(local_url("barebone-app://notes/", origin), "/");
        assert_eq!(local_url("barebone-app://notes", origin), "/");
        assert_eq!(local_url("https://cdn.example/lib.js", origin), "https://cdn.example/lib.js");
        assert_eq!(local_url("barebone-app://notesx/a.js", origin), "barebone-app://notesx/a.js");
    }
}
