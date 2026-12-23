//! Per-app grants, picked folder and the audit log.
use std::{
    collections::BTreeMap,
    fs::OpenOptions,
    io::Write,
    os::unix::fs::OpenOptionsExt,
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicU64, Ordering},
        Mutex, MutexGuard,
    },
    time::{SystemTime, UNIX_EPOCH},
};

#[derive(Clone, Copy, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Grant { Granted, Denied }

/// What is stored for one app in grants.json.
#[derive(Clone, Debug, Default, PartialEq, serde::Serialize, serde::Deserialize)]
struct AppRecord {
    #[serde(default)]
    grants: BTreeMap<String, Grant>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    folder: Option<PathBuf>,
}

type Records = BTreeMap<String, AppRecord>;

pub struct Store {
    grants_path: PathBuf,
    audit_path: PathBuf,
    records: Mutex<Records>,
    /// Keeps audit lines whole when several calls log at once.
    audit_lock: Mutex<()>,
}

impl Store {
    /// Reads `<data_dir>/grants.json`; the audit log is `<data_dir>/audit.jsonl`.
    pub fn open(data_dir: PathBuf) -> Result<Self, String> {
        std::fs::create_dir_all(&data_dir)
            .map_err(|e| format!("Could not create {}: {e}", data_dir.display()))?;
        let grants_path = data_dir.join("grants.json");
        let records: Records = match read_optional(&grants_path)? {
            None => Records::new(),
            Some(text) => serde_json::from_str(&text)
                .map_err(|e| format!("{} is corrupt: {e}", grants_path.display()))?,
        };
        Ok(Self {
            audit_path: data_dir.join("audit.jsonl"),
            grants_path,
            records: Mutex::new(records),
            audit_lock: Mutex::new(()),
        })
    }

    /// None = never decided.
    pub fn grant(&self, app: &str, capability: &str) -> Option<Grant> {
        self.lock_records().get(app)?.grants.get(capability).copied()
    }

    pub fn set_grant(&self, app: &str, capability: &str, grant: Grant) -> Result<(), String> {
        self.change(|records| {
            records.entry(app.to_string()).or_default().grants.insert(capability.to_string(), grant);
        })
    }

    pub fn folder(&self, app: &str) -> Option<PathBuf> {
        self.lock_records().get(app)?.folder.clone()
    }

    pub fn set_folder(&self, app: &str, folder: PathBuf) -> Result<(), String> {
        self.change(|records| {
            records.entry(app.to_string()).or_default().folder = Some(folder);
        })
    }

    /// Forgets the app's grants and folder (uninstall).
    pub fn forget(&self, app: &str) -> Result<(), String> {
        self.change(|records| {
            records.remove(app);
        })
    }

    /// Appends one line: {time, app, capability, method, outcome}. Never arguments or results.
    /// Failures go to stderr: an audit write must not break the call it records.
    pub fn log(&self, app: &str, capability: &str, method: &str, outcome: &str) {
        let time = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);
        let line = serde_json::json!({
            "time": time,
            "app": app,
            "capability": capability,
            "method": method,
            "outcome": outcome,
        })
        .to_string();
        let _guard = self.audit_lock.lock().unwrap_or_else(|e| e.into_inner());
        let written = OpenOptions::new()
            .create(true)
            .append(true)
            .mode(0o600)
            .open(&self.audit_path)
            .and_then(|mut file| writeln!(file, "{line}"));
        if let Err(e) = written {
            eprintln!("Could not write the audit log {}: {e}", self.audit_path.display());
        }
    }

    /// As the file says now: each web app's process and Barebone itself share it. A file that can't be read leaves
    /// what was read last.
    fn lock_records(&self) -> MutexGuard<'_, Records> {
        let mut records = self.records.lock().unwrap_or_else(|e| e.into_inner());
        if let Ok(Some(now)) = read_optional(&self.grants_path).map(|t| t.and_then(|t| serde_json::from_str(&t).ok())) {
            *records = now;
        }
        records
    }

    /// Applies `edit` to a copy, writes it, and keeps it only if the write worked.
    fn change(&self, edit: impl FnOnce(&mut Records)) -> Result<(), String> {
        // One process at a time from reading to writing, or one's change would undo another's. Let go when dropped.
        let turn = std::fs::File::create(self.grants_path.with_extension("lock")).map_err(|e| e.to_string())?;
        turn.lock().map_err(|e| e.to_string())?;
        let mut records = self.lock_records();
        let mut next = records.clone();
        edit(&mut next);
        let text = serde_json::to_vec_pretty(&next).map_err(|e| e.to_string())?;
        write_private(&self.grants_path, &text)?;
        *records = next;
        Ok(())
    }
}

/// Reads a file. A missing file is None; any other failure, including bad UTF-8, is an Err.
pub(crate) fn read_optional(path: &Path) -> Result<Option<String>, String> {
    match std::fs::read_to_string(path) {
        Ok(text) => Ok(Some(text)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(format!("Could not read {}: {e}", path.display())),
    }
}

/// Replaces `path` atomically: a new 0600 temp file in the same folder, synced, then renamed over it.
/// The temp file is in the same folder so the rename never crosses filesystems.
pub(crate) fn write_private(path: &Path, bytes: &[u8]) -> Result<(), String> {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("data");
    let tmp = path.with_file_name(format!(
        ".{name}.{}.{}.tmp",
        std::process::id(),
        COUNTER.fetch_add(1, Ordering::Relaxed)
    ));
    let result = (|| -> std::io::Result<()> {
        let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600).open(&tmp)?;
        file.write_all(bytes)?;
        file.sync_all()?;
        std::fs::rename(&tmp, path)
    })();
    result.map_err(|e| {
        let _ = std::fs::remove_file(&tmp);
        format!("Could not save {}: {e}", path.display())
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn grants_and_folder_survive_reopen() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path().join("data")).unwrap();
        store.set_grant("app1", "files.read", Grant::Granted).unwrap();
        store.set_grant("app1", "files.write", Grant::Denied).unwrap();
        store.set_folder("app1", PathBuf::from("/tmp/x")).unwrap();
        drop(store);

        let store = Store::open(dir.path().join("data")).unwrap();
        assert_eq!(store.grant("app1", "files.read"), Some(Grant::Granted));
        assert_eq!(store.grant("app1", "files.write"), Some(Grant::Denied));
        assert_eq!(store.grant("app1", "files.pick"), None);
        assert_eq!(store.grant("other", "files.read"), None);
        assert_eq!(store.folder("app1"), Some(PathBuf::from("/tmp/x")));
        let mode = std::fs::metadata(dir.path().join("data/grants.json")).unwrap().permissions().mode();
        assert_eq!(mode & 0o777, 0o600);
    }

    #[test]
    fn processes_see_and_keep_each_others_changes() {
        let dir = tempfile::tempdir().unwrap();
        let [a, b] = [(); 2].map(|_| Store::open(dir.path().to_path_buf()).unwrap());
        a.set_grant("app1", "files.read", Grant::Granted).unwrap();
        b.set_grant("app2", "files.read", Grant::Denied).unwrap();
        assert_eq!(b.grant("app1", "files.read"), Some(Grant::Granted));
        assert_eq!(a.grant("app2", "files.read"), Some(Grant::Denied));
    }

    #[test]
    fn forget_removes_grants_and_folder() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path().to_path_buf()).unwrap();
        store.set_grant("app1", "files.read", Grant::Granted).unwrap();
        store.set_folder("app1", PathBuf::from("/tmp/x")).unwrap();
        store.forget("app1").unwrap();
        assert_eq!(store.grant("app1", "files.read"), None);
        assert_eq!(store.folder("app1"), None);
    }

    #[test]
    fn file_shape_is_app_grants_and_folder() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path().to_path_buf()).unwrap();
        store.set_grant("app1", "files.read", Grant::Granted).unwrap();
        store.set_folder("app1", PathBuf::from("/tmp/x")).unwrap();
        let text = std::fs::read_to_string(dir.path().join("grants.json")).unwrap();
        let value: serde_json::Value = serde_json::from_str(&text).unwrap();
        assert_eq!(value["app1"]["grants"]["files.read"], "granted");
        assert_eq!(value["app1"]["folder"], "/tmp/x");
    }

    #[test]
    fn corrupt_grants_file_is_an_error() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("grants.json"), "{ not json").unwrap();
        assert!(Store::open(dir.path().to_path_buf()).is_err());
        // The bad file is left alone, not replaced by an empty one.
        assert_eq!(std::fs::read_to_string(dir.path().join("grants.json")).unwrap(), "{ not json");
    }

    #[test]
    fn audit_appends_one_json_line_per_call() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path().to_path_buf()).unwrap();
        store.log("app1", "files.read", "list", "ok");
        store.log("app1", "files.write", "rename", "denied");
        let text = std::fs::read_to_string(dir.path().join("audit.jsonl")).unwrap();
        let lines: Vec<serde_json::Value> =
            text.lines().map(|l| serde_json::from_str(l).unwrap()).collect();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0]["app"], "app1");
        assert_eq!(lines[0]["capability"], "files.read");
        assert_eq!(lines[0]["method"], "list");
        assert_eq!(lines[0]["outcome"], "ok");
        assert!(lines[0]["time"].as_u64().unwrap() > 0);
        assert_eq!(lines[1]["outcome"], "denied");
        let mode = std::fs::metadata(dir.path().join("audit.jsonl")).unwrap().permissions().mode();
        assert_eq!(mode & 0o777, 0o600);
    }
}
