//! develop.*: the Agent builds the apps in Barebone's data folder. Reads see the live files with the calling app's staged
//! ones laid over them; writes go to `staging/<calling app>/<slug>` (`files/<path>`, and `deleted.txt` with a path per
//! line) and `develop.apply` makes them live in one go. Nothing here grants a capability.
use super::{files, holds_text, invalid, text, wire, Call};
use crate::{catalog::Catalog, local, logs, types::{BridgeError, Outcome}};
use serde_json::{json, Map, Value};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
    sync::{Mutex, MutexGuard},
    time::UNIX_EPOCH,
};

const MAX_STAGED: u64 = 16 * 1024 * 1024;
const MAX_DIFFS: usize = 200_000;
const MAX_DIFF: usize = 20_000;

/// One change of files at a time.
static TURN: Mutex<()> = Mutex::new(());

fn turn() -> MutexGuard<'static, ()> {
    TURN.lock().unwrap_or_else(|e| e.into_inner())
}

fn failed(message: impl Into<String>) -> BridgeError {
    BridgeError::new("failed", message)
}

fn bad(message: String) -> BridgeError {
    invalid(&message)
}

pub fn invoke(call: &Call) -> Outcome {
    let data = call.store.dir();
    match call.method {
        "develop.list" => return Ok(list(data, local::slug_of(&call.app.origin))),
        // Android imports apps from a folder of the phone; a desktop has no such folder.
        "develop.importAccess" => return Ok(json!({ "granted": false, "available": false })),
        _ => {}
    }
    let slug = local::slug(text(call.args, if call.method == "develop.create" { "name" } else { "slug" })?).map_err(bad)?;
    if local::slug_of(&call.app.origin) == Some(&slug) {
        return Err(failed("This app cannot change itself"));
    }
    let live = local::folder(data, &slug);
    if call.method == "develop.create" {
        let _turn = turn();
        if live.exists() {
            return Err(bad(format!("app {slug} already exists")));
        }
        local::create(data, &slug).map_err(|e| failed(e.to_string()))?;
        logs::remove(data, &slug);
        call.ui.applied(&slug).map_err(failed)?;
        return Ok(json!({ "slug": slug }));
    }
    if !live.join("manifest.json").is_file() {
        return Err(bad(format!("unknown app {slug} (create it first)")));
    }
    let app = Workspace { live, staged: data.join("staging").join(&call.app.id).join(&slug) };
    match call.method {
        "develop.files" => Ok(app.files()),
        "develop.read" => app.read(call.args),
        "develop.grep" => files::grep_in(app.merged_list(), true, "", call.args),
        "develop.glob" => files::glob_in(app.merged_list(), true, "", call.args),
        "develop.write" => {
            let path = path(call.args)?;
            let content = text(call.args, "content")?;
            let _turn = turn();
            let created = app.write(&slug, &path, content)?;
            Ok(json!({ "path": path, "bytes": content.len(), "created": created }))
        }
        "develop.edit" => {
            let path = path(call.args)?;
            let _turn = turn();
            let content = app.text(&path)?;
            let (old, new) = (text(call.args, "oldText")?, text(call.args, "newText")?);
            let all = call.args.get("replaceAll") == Some(&json!(true));
            let (edited, count) = files::replaced(&content, old, new, all)?;
            app.write(&slug, &path, &edited)?;
            Ok(json!({ "replacements": count }))
        }
        "develop.delete" => {
            let path = path(call.args)?;
            let _turn = turn();
            app.delete(&path)?;
            Ok(Value::Null)
        }
        "develop.staged" => {
            let (mut left, mut truncated) = (MAX_DIFFS, false);
            let changes: Vec<Value> = app.changes().iter().map(|c| {
                let (mut diff, added, removed) = c.diff();
                if diff.len() > left {
                    truncated = true;
                    diff.clear();
                }
                left -= diff.len();
                json!({ "path": c.path, "state": c.state(), "added": added, "removed": removed, "diff": diff })
            }).collect();
            Ok(json!({ "changes": changes, "truncated": truncated }))
        }
        "develop.discard" => {
            let _turn = turn();
            let count = app.changes().len();
            app.forget()?;
            Ok(json!({ "discarded": count }))
        }
        "develop.apply" => apply(call, &app, &slug),
        "develop.logs" => {
            let since = match call.args.get("since") {
                None | Some(Value::Null) => None,
                Some(v) => Some(v.as_f64().ok_or_else(|| bad("since must be a number".into()))?),
            };
            Ok(logs::read(data, &slug, since))
        }
        "develop.open" => {
            if !call.ui.recent_tap(call.app) {
                return Err(BridgeError::new("denied", "Opening an app starts only from a tap: call it from a button the user just tapped"));
            }
            let id = crate::registry::app_id(&format!("{}://{slug}/", local::SCHEME));
            call.ui.open_app(&id).map_err(failed)?;
            Ok(json!({ "opened": true }))
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

fn list(data: &Path, own: Option<&str>) -> Value {
    let folders = fs::read_dir(data.join("local")).into_iter().flatten().flatten();
    let mut rows = BTreeMap::new();
    for folder in folders.map(|e| e.path()).filter(|p| p.join("manifest.json").is_file()) {
        let slug = folder.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        if own == Some(&slug) || local::slug(&slug).as_ref() != Ok(&slug) {
            continue;
        }
        let name = local::app(data, &slug, &|_| true).map(|a| a.name).unwrap_or_else(|_| slug.clone());
        let times = files::collect(&folder, false).0.into_iter().filter_map(|(_, f)| fs::metadata(f).ok()?.modified().ok());
        let latest = times.max().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_millis() as u64);
        rows.insert(slug.clone(), json!({ "slug": slug, "name": name, "updatedAt": latest, "installed": true }));
    }
    rows.into_values().collect()
}

fn path(args: &Map<String, Value>) -> Result<String, BridgeError> {
    local::path(text(args, "path")?).map_err(bad)
}

fn check_manifest(manifest: &str, slug: &str) -> Result<(), BridgeError> {
    let catalog = Catalog::builtin();
    local::parse(manifest, slug, &|id| catalog.is_known(id)).map(|_| ()).map_err(bad)
}

/// The capability ids a manifest names.
fn capabilities(manifest: &[u8]) -> Vec<String> {
    let json: Value = serde_json::from_slice(manifest).unwrap_or_default();
    let all = json.get("capabilities").and_then(Value::as_array).into_iter().flatten();
    all.filter_map(|c| c.get("id")?.as_str().map(str::to_string)).collect()
}

struct Change {
    path: String,
    /// None = the file is new.
    before: Option<Vec<u8>>,
    /// None = the file is deleted.
    after: Option<Vec<u8>>,
}

impl Change {
    fn state(&self) -> &'static str {
        match (&self.before, &self.after) {
            (None, _) => "added",
            (_, None) => "deleted",
            _ => "modified",
        }
    }

    /// Unified diff, lines added, lines removed.
    fn diff(&self) -> (String, usize, usize) {
        let read = |side: &Option<Vec<u8>>| side.as_ref().map_or(Some(String::new()), |b| holds_text(b).map(str::to_string));
        let (Some(before), Some(after)) = (read(&self.before), read(&self.after)) else {
            return (format!("binary file {}", self.state()), 0, 0);
        };
        let diff = similar::TextDiff::configure().timeout(std::time::Duration::from_millis(500)).diff_lines(&before, &after);
        let count = |tag| diff.iter_all_changes().filter(|c| c.tag() == tag).count();
        let name = |side: &str, there: bool| if there { format!("{side}/{}", self.path) } else { "/dev/null".into() };
        let mut out = diff
            .unified_diff()
            .missing_newline_hint(false)
            .header(&name("a", self.before.is_some()), &name("b", self.after.is_some()))
            .to_string();
        if let Some((cut, _)) = out.char_indices().nth(MAX_DIFF) {
            out.truncate(cut);
            out.push_str("\n... diff cut");
        }
        (out, count(similar::ChangeTag::Insert), count(similar::ChangeTag::Delete))
    }
}

struct Workspace {
    live: PathBuf,
    staged: PathBuf,
}

impl Workspace {
    fn live_files(&self) -> BTreeMap<String, PathBuf> {
        files::collect(&self.live, false).0.into_iter().collect()
    }

    fn staged_files(&self) -> BTreeMap<String, PathBuf> {
        files::collect(&self.staged.join("files"), false).0.into_iter().collect()
    }

    fn deleted(&self) -> BTreeSet<String> {
        let text = fs::read_to_string(self.staged.join("deleted.txt")).unwrap_or_default();
        text.lines().filter(|l| !l.is_empty()).map(str::to_string).collect()
    }

    fn save_deleted(&self, all: &BTreeSet<String>) -> Result<(), BridgeError> {
        let file = self.staged.join("deleted.txt");
        if all.is_empty() {
            return if file.exists() { fs::remove_file(file).map_err(|e| failed(e.to_string())) } else { Ok(()) };
        }
        put(&file, all.iter().cloned().collect::<Vec<_>>().join("\n").as_bytes())
    }

    /// The staged version: path to file, and whether that one is staged.
    fn merged(&self) -> BTreeMap<String, (PathBuf, bool)> {
        let deleted = self.deleted();
        let mut out: BTreeMap<_, _> =
            self.live_files().into_iter().filter(|(p, _)| !deleted.contains(p)).map(|(p, f)| (p, (f, false))).collect();
        out.extend(self.staged_files().into_iter().map(|(p, f)| (p, (f, true))));
        out
    }

    fn merged_list(&self) -> Vec<(String, PathBuf)> {
        self.merged().into_iter().map(|(p, (f, _))| (p, f)).collect()
    }

    fn files(&self) -> Value {
        let live = self.live_files();
        let rows: Vec<Value> = self.merged().into_iter().map(|(path, (file, staged))| {
            let state = match live.get(&path) {
                _ if !staged => "unchanged",
                None => "added",
                Some(old) if fs::read(old).ok() == fs::read(&file).ok() => "unchanged",
                Some(_) => "modified",
            };
            json!({ "path": path, "size": fs::metadata(&file).map(|m| m.len()).unwrap_or(0), "state": state })
        }).collect();
        json!({ "files": rows })
    }

    fn bytes(&self, path: &str) -> Result<(Vec<u8>, bool), BridgeError> {
        let (file, staged) = self.merged().remove(path).ok_or_else(|| bad(format!("no such file: {path}")))?;
        Ok((files::read_capped(&file)?, staged))
    }

    fn text(&self, path: &str) -> Result<String, BridgeError> {
        let (bytes, _) = self.bytes(path)?;
        holds_text(&bytes).map(str::to_string).ok_or_else(|| bad(format!("{path} is not a text file")))
    }

    fn read(&self, args: &Map<String, Value>) -> Outcome {
        let path = path(args)?;
        let (bytes, staged) = self.bytes(&path)?;
        if args.get("bytes") == Some(&json!(true)) {
            return Ok(json!({ "data": wire(&bytes), "staged": staged }));
        }
        let offset = super::int(args, "offset")?.unwrap_or(1);
        let limit = super::int(args, "limit")?;
        if offset < 1 || limit.is_some_and(|l| l < 0) {
            return Err(invalid("offset starts at 1 and limit at 0"));
        }
        let content = holds_text(&bytes).ok_or_else(|| bad(format!("{path} is not a text file")))?;
        let lines: Vec<&str> = content.split_inclusive('\n').collect();
        let from = (offset as usize - 1).min(lines.len());
        let to = limit.map_or(lines.len(), |l| from.saturating_add(l as usize).min(lines.len()));
        Ok(json!({
            "data": lines[from..to].concat(), "totalLines": lines.len(), "truncated": to < lines.len(), "staged": staged,
        }))
    }

    /// Stages a file. True when it is new.
    fn write(&self, slug: &str, path: &str, content: &str) -> Result<bool, BridgeError> {
        local::check_size(path, content.len()).map_err(bad)?;
        if path == "manifest.json" {
            check_manifest(content, slug)?;
        }
        let now = self.merged();
        let created = !now.contains_key(path);
        if created && now.len() >= local::MAX_FILES {
            return Err(bad(format!("app has {} files already", local::MAX_FILES)));
        }
        if now.keys().any(|k| k.starts_with(&format!("{path}/"))) {
            return Err(bad(format!("{path} is a folder")));
        }
        if let Some(parent) = path.match_indices('/').map(|(i, _)| &path[..i]).find(|p| now.contains_key(*p)) {
            return Err(bad(format!("{parent} is a file, not a folder")));
        }
        let others = self.staged_files().into_iter().filter(|(p, _)| p != path);
        let size: u64 = others.filter_map(|(_, f)| fs::metadata(f).ok()).map(|m| m.len()).sum();
        if size + content.len() as u64 > MAX_STAGED {
            return Err(bad(format!("too much staged for {slug} ({MAX_STAGED} bytes); apply or discard first")));
        }
        put(&self.staged.join("files").join(path), content.as_bytes())?;
        let mut deleted = self.deleted();
        if deleted.remove(path) {
            self.save_deleted(&deleted)?;
        }
        Ok(created)
    }

    fn delete(&self, path: &str) -> Result<(), BridgeError> {
        if path == "manifest.json" {
            return Err(invalid("manifest.json cannot be deleted"));
        }
        let (file, staged) = self.merged().remove(path).ok_or_else(|| bad(format!("no such file: {path}")))?;
        if staged {
            take(&file, &self.staged.join("files"))?;
        }
        if self.live_files().contains_key(path) {
            let mut deleted = self.deleted();
            deleted.insert(path.into());
            self.save_deleted(&deleted)?;
        }
        Ok(())
    }

    /// What differs from the live app. A staged copy equal to the live file does not.
    fn changes(&self) -> Vec<Change> {
        let live = self.live_files();
        let before = |path: &str| live.get(path).and_then(|f| fs::read(f).ok());
        let staged = self.staged_files().into_iter().filter_map(|(path, file)| {
            Some(Change { before: before(&path), after: Some(fs::read(file).ok()?), path })
        });
        let deleted = self.deleted().into_iter().map(|path| Change { before: before(&path), after: None, path });
        let mut all: Vec<Change> = staged.chain(deleted).filter(|c| c.before != c.after).collect();
        all.sort_by(|a, b| a.path.cmp(&b.path));
        all
    }

    fn forget(&self) -> Result<(), BridgeError> {
        match fs::remove_dir_all(&self.staged) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(failed(e.to_string())),
            _ => Ok(()),
        }
    }

    /// Writes `changes` to the live app, unless it moved on since they were read.
    fn make_live(&self, changes: &[Change]) -> Result<(), BridgeError> {
        let live = self.live_files();
        if let Some(c) = changes.iter().find(|c| live.get(&c.path).and_then(|f| fs::read(f).ok()) != c.before) {
            return Err(failed(format!("{} changed meanwhile. Nothing was applied; try again.", c.path)));
        }
        // The manifest last: an app never has a new manifest with the files it names missing.
        let (manifest, rest): (Vec<&Change>, Vec<&Change>) = changes.iter().partition(|c| c.path == "manifest.json");
        for change in rest.into_iter().chain(manifest) {
            let file = self.live.join(&change.path);
            match &change.after {
                Some(bytes) => put(&file, bytes)?,
                None => take(&file, &self.live)?,
            }
        }
        Ok(())
    }
}

fn put(file: &Path, bytes: &[u8]) -> Result<(), BridgeError> {
    if let Some(parent) = file.parent() {
        fs::create_dir_all(parent).map_err(|e| failed(e.to_string()))?;
    }
    files::write_atomic(file, bytes)
}

/// Removes a file and the folders below `top` that it leaves empty.
fn take(file: &Path, top: &Path) -> Result<(), BridgeError> {
    fs::remove_file(file).map_err(|e| failed(e.to_string()))?;
    for folder in file.ancestors().skip(1).take_while(|f| *f != top) {
        if fs::remove_dir(folder).is_err() {
            break;
        }
    }
    Ok(())
}

fn apply(call: &Call, app: &Workspace, slug: &str) -> Outcome {
    let changes = {
        let _turn = turn();
        app.changes()
    };
    let answer = |applied: bool, new: &[String]| json!({ "applied": applied, "changes": changes.len(), "newCapabilities": new });
    if changes.is_empty() {
        return Ok(answer(false, &[]));
    }
    let mut new = Vec::new();
    if let Some(manifest) = changes.iter().find(|c| c.path == "manifest.json") {
        let after = manifest.after.as_deref().unwrap_or_default();
        check_manifest(&String::from_utf8_lossy(after), slug)?;
        let had = capabilities(manifest.before.as_deref().unwrap_or_default());
        new = capabilities(after).into_iter().filter(|c| !had.contains(c)).collect();
    }
    if !new.is_empty() {
        if !call.ui.recent_tap(call.app) {
            let names = new.join(", ");
            let why = format!("This change adds a permission ({names}), so it needs a tap: call apply from a button the user just tapped");
            return Err(BridgeError::new("denied", why));
        }
        let catalog = Catalog::builtin();
        let list: Vec<String> = new.iter().map(|c| format!("• {}", catalog.summary(c))).collect();
        let question = format!("The app “{slug}” will be able to ask for:\n{}", list.join("\n"));
        if !call.ui.confirm(call.app, &question, "Apply") {
            return Ok(answer(false, &[]));
        }
    }
    {
        let _turn = turn();
        app.make_live(&changes)?;
        // What was staged while the user decided stays staged.
        if app.changes().is_empty() {
            app.forget()?;
        }
    }
    // The errors were for the version that was just replaced.
    logs::remove(call.store.dir(), slug);
    call.ui.applied(slug).map_err(failed)?;
    Ok(answer(true, &new))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn workspace(dir: &Path) -> Workspace {
        local::create(dir, "a").unwrap();
        Workspace { live: local::folder(dir, "a"), staged: dir.join("staging/x/a") }
    }

    fn args(v: Value) -> Map<String, Value> {
        v.as_object().cloned().unwrap()
    }

    #[test]
    fn staged_changes_go_live_together() {
        let dir = tempfile::tempdir().unwrap();
        let app = workspace(dir.path());
        assert!(app.write("a", "js/new.js", "1\n").unwrap());
        assert!(!app.write("a", "main.js", "a\nb\n").unwrap());
        app.delete("app.css").unwrap();
        assert!(!app.live.join("js/new.js").exists() && app.live.join("app.css").exists());
        assert_eq!(app.text("main.js").unwrap(), "a\nb\n");
        assert!(app.text("app.css").is_err());
        let changes = app.changes();
        let states: Vec<_> = changes.iter().map(|c| (c.path.as_str(), c.state())).collect();
        assert_eq!(states, [("app.css", "deleted"), ("js/new.js", "added"), ("main.js", "modified")]);
        assert_eq!(changes[1].diff(), ("--- /dev/null\n+++ b/js/new.js\n@@ -0,0 +1 @@\n+1\n".into(), 1, 0));
        app.make_live(&changes).unwrap();
        assert!(app.changes().is_empty());
        assert_eq!(fs::read_to_string(app.live.join("js/new.js")).unwrap(), "1\n");
        assert!(!app.live.join("app.css").exists());
    }

    #[test]
    fn a_live_change_stops_the_apply() {
        let dir = tempfile::tempdir().unwrap();
        let app = workspace(dir.path());
        app.write("a", "main.js", "mine").unwrap();
        let changes = app.changes();
        fs::write(app.live.join("main.js"), "theirs").unwrap();
        assert_eq!(app.make_live(&changes).unwrap_err().code, "failed");
        assert_eq!(fs::read_to_string(app.live.join("main.js")).unwrap(), "theirs");
    }

    #[test]
    fn delete_undoes_a_staged_file_and_its_folder() {
        let dir = tempfile::tempdir().unwrap();
        let app = workspace(dir.path());
        app.write("a", "js/x.js", "1").unwrap();
        app.delete("js/x.js").unwrap();
        assert!(app.changes().is_empty() && !app.staged.join("files/js").exists());
        app.delete("main.js").unwrap();
        app.write("a", "main.js", "back").unwrap();
        assert_eq!(app.changes()[0].state(), "modified");
    }

    #[test]
    fn writes_are_checked() {
        let dir = tempfile::tempdir().unwrap();
        let app = workspace(dir.path());
        for (path, content) in [("manifest.json", "{}"), ("main.js/x.js", ""), ("main.js", &"x".repeat(600_000))] {
            assert_eq!(app.write("a", path, content).unwrap_err().code, "invalid_args", "{path}");
        }
        assert!(app.delete("manifest.json").is_err());
    }

    #[test]
    fn reads_take_lines() {
        let dir = tempfile::tempdir().unwrap();
        let app = workspace(dir.path());
        app.write("a", "n.txt", "1\n2\n3").unwrap();
        let read = |v| app.read(&args(v)).unwrap();
        assert_eq!(read(json!({ "path": "n.txt", "offset": 2, "limit": 1 })),
            json!({ "data": "2\n", "totalLines": 3, "truncated": true, "staged": true }));
        assert_eq!(read(json!({ "path": "n.txt", "bytes": true }))["data"], wire(b"1\n2\n3"));
    }
}
