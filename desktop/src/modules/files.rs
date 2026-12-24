//! File access for web apps: one folder the user picked, or with files.all the home folder. Every path from the page is
//! relative to it.
use super::{holds, Call};
use crate::{
    types::{BridgeError, Outcome},
};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};
use std::fs::{self, File, OpenOptions};
use std::io::{BufRead, BufReader, Read, Write};
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

/// Whole-file reads, edits and file payloads stop at this size, as on Android.
const MAX_FILE: u64 = 5 * 1024 * 1024;
const RESULTS_DEFAULT: usize = 200;
const RESULTS_MAX: usize = 1000;
const PATTERN_MAX: usize = 1000;
const CONTEXT_MAX: usize = 5;
const WALK_MAX_ENTRIES: usize = 20_000;
const WALK_MAX_DEPTH: usize = 32;
/// The longest line a ranged read returns whole. A longer one is refused, not buffered without limit; 16 MB is more than
/// any text file has per line, and the cap keeps a read's memory bounded.
const LINE_MAX: usize = 16 * 1024 * 1024;

pub fn invoke(call: &Call) -> Outcome {
    let method = call.method.strip_prefix("files.").unwrap_or(call.method);
    match method {
        "pickTree" => pick_tree(call),
        "saveAs" => save_as(call),
        "pickMedia" => pick_media(call),
        "share" | "openWith" => {
            let path = resolve(&root_of(call)?, &text(call.args, "path")?)?;
            if !path.is_file() {
                return Err(invalid("path must be a file"));
            }
            if method == "share" { share(call, path) } else { open_with(&path) }
        }
        "allowAll" => {
            ask_system();
            Ok(json!({ "granted": true }))
        }
        "listVolumes" | "listDir" | "stat" | "read" | "grep" | "glob" | "write" | "edit" | "append" | "mkdir"
        | "copy" | "move" | "rename" | "delete" => {
            run(&root_of(call)?, method, call.args)
        }
        _ => Err(BridgeError::new("unsupported", format!("No files method {method}"))),
    }
}

/// macOS asks once for each of these folders. Listing them now brings its questions right after the user's own yes.
/// Linux has no such question, so there is nothing to ask for.
#[cfg(target_os = "macos")]
pub fn ask_system() {
    if let Some(home) = home() {
        for folder in ["Desktop", "Documents", "Downloads"] {
            let _ = fs::read_dir(home.join(folder));
        }
    }
}

#[cfg(not(target_os = "macos"))]
pub fn ask_system() {}

/// What the app's paths are inside of.
fn root_of(call: &Call) -> Result<PathBuf, BridgeError> {
    let all = holds(call, "files.all");
    let root = if all { home() } else { call.store.folder(&call.app.id) };
    root.ok_or_else(|| BridgeError::new("not_granted", "Pick a folder first"))
}

/// Documents and media: what opening can only show. A page may have written the file itself, and the desktop runs
/// some kinds when they are opened (.command, .app, .terminal on macOS; .desktop, scripts, AppImage and HTML on
/// Linux), so any other kind is shown in the file manager instead.
fn only_shows(path: &Path) -> bool {
    const KINDS: &str = "pdf txt md csv tsv json log rtf png jpg jpeg gif webp heic tif tiff bmp mp3 m4a wav aac flac \
                         aiff mp4 m4v mov webm mkv epub doc docx xls xlsx ppt pptx odt ods odp pages numbers key";
    let ext = path.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase();
    !ext.is_empty() && KINDS.split_whitespace().any(|k| k == ext)
}

#[cfg(target_os = "macos")]
fn open_with(path: &Path) -> Outcome {
    let mut open = std::process::Command::new("/usr/bin/open");
    if !only_shows(path) {
        open.arg("-R");
    }
    match open.arg(path).status() {
        Ok(status) if status.success() => Ok(Value::Null),
        _ => Err(BridgeError::new("unavailable", "No app opens this file")),
    }
}

/// Linux: a document or media file opens in its app; any other kind is selected in the file manager instead, so an
/// executable or a desktop entry is never run from here. The path is absolute (it comes from a canonical root) and
/// goes to the program as an argument, never through a shell.
#[cfg(target_os = "linux")]
fn open_with(path: &Path) -> Outcome {
    if only_shows(path) {
        if launch(path) {
            return Ok(Value::Null);
        }
        return Err(BridgeError::new("unavailable", "No app opens this file"));
    }
    if show_in_manager(path) {
        return Ok(Value::Null);
    }
    // No file manager answered on the bus: open the folder that holds the file instead.
    match path.parent() {
        Some(dir) if launch(dir) => Ok(Value::Null),
        _ => Err(BridgeError::new("unavailable", "No app shows this file")),
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn open_with(_: &Path) -> Outcome {
    Err(BridgeError::new("unsupported", "Opening files is not available on this platform"))
}

/// Hands a path to the desktop's opener: xdg-open, or gio open where xdg-open is missing.
#[cfg(target_os = "linux")]
fn launch(path: &Path) -> bool {
    use std::process::{Command, Stdio};
    let run = |program: &str, args: &[&str]| {
        Command::new(program)
            .args(args)
            .arg(path)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .is_ok_and(|s| s.success())
    };
    run("xdg-open", &[]) || run("gio", &["open"])
}

/// Selects the file in the file manager over D-Bus (org.freedesktop.FileManager1). False when no file manager answers.
#[cfg(target_os = "linux")]
fn show_in_manager(path: &Path) -> bool {
    let Ok(bus) = zbus::blocking::Connection::session() else { return false };
    bus.call_method(
        Some("org.freedesktop.FileManager1"),
        "/org/freedesktop/FileManager1",
        Some("org.freedesktop.FileManager1"),
        "ShowItems",
        &(vec![file_uri(path)], ""),
    )
    .is_ok()
}

/// A file:// address for an absolute path. Every byte outside the unreserved set and "/" is percent-encoded, so a
/// name with spaces, a line break or a "%" reaches the file manager as the same file.
#[cfg(target_os = "linux")]
fn file_uri(path: &Path) -> String {
    use std::os::unix::ffi::OsStrExt;
    let mut uri = String::from("file://");
    for &b in path.as_os_str().as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_' | b'~' | b'/') {
            uri.push(b as char);
        } else {
            uri.push_str(&format!("%{b:02X}"));
        }
    }
    uri
}

/// The picked file comes back as a `data:` address: the page's own origin is a real website here, which Barebone can't
/// add files to.
fn pick_media(call: &Call) -> Outcome {
    const MAX: u64 = 16 * 1024 * 1024;
    let mime = call.args.get("mime").and_then(Value::as_str).unwrap_or("*/*");
    let kind = |m: &str| ["image/", "video/", "audio/"].iter().any(|k| m.starts_with(k)) && m != "image/svg+xml";
    if mime != "*/*" && !kind(mime) {
        return Err(invalid("mime must be under image/, video/ or audio/"));
    }
    let wanted = |m: &str| kind(m) && (mime == "*/*" || mime == m || mime.strip_suffix('*').is_some_and(|k| m.starts_with(k)));
    let types = MEDIA.iter().copied().filter(|ext| wanted(mime_of(Path::new(&format!("a.{ext}"))))).collect();
    let path = call.ui.pick_file(call.app, types).ok_or_else(|| BridgeError::new("cancelled", "Nothing was picked"))?;
    let found = mime_of(&path);
    if !wanted(found) {
        return Err(invalid("That file is of another kind"));
    }
    if fs::metadata(&path).map_or(0, |m| m.len()) > MAX {
        return Err(invalid("The file is over 16 MB; use files.pickTree for big files"));
    }
    let data = fs::read(&path).map_err(|_| failed("Could not read the file"))?;
    Ok(json!({ "mime": found, "url": format!("data:{found};base64,{}", STANDARD.encode(data)) }))
}

const MEDIA: [&str; 17] = [
    "png", "jpg", "jpeg", "gif", "webp", "heic", "tif", "tiff", "bmp", "mp3", "m4a", "wav", "flac", "mp4", "m4v", "mov", "webm",
];

#[cfg(target_os = "linux")]
mod email;

#[cfg(target_os = "macos")]
mod mac {
    use super::*;

    /// The macOS share menu, at the pointer.
    pub fn share(call: &Call, path: PathBuf) -> Outcome {
        use objc2::{rc::Retained, runtime::AnyObject, AnyThread, MainThreadMarker};
        use objc2_app_kit::{NSApplication, NSSharingServicePicker};
        use objc2_foundation::{NSArray, NSPoint, NSRect, NSRectEdge, NSSize, NSString, NSURL};
        let (tx, rx) = std::sync::mpsc::channel();
        call.ui.on_main(Box::new(move || {
            let Some(mtm) = MainThreadMarker::new() else { return };
            let app = NSApplication::sharedApplication(mtm);
            let window = app.keyWindow().or_else(|| app.mainWindow());
            let Some((window, view)) = window.and_then(|w| w.contentView().map(|v| (w, v))) else { return };
            let url = NSURL::fileURLWithPath(&NSString::from_str(&path.to_string_lossy()));
            let items: Retained<NSArray> = NSArray::from_retained_slice(&[Retained::<AnyObject>::from(url)]);
            let at = view.convertPoint_fromView(window.mouseLocationOutsideOfEventStream(), None);
            let spot = NSRect::new(NSPoint::new(at.x, at.y), NSSize::new(1.0, 1.0));
            unsafe { NSSharingServicePicker::initWithItems(NSSharingServicePicker::alloc(), &items) }
                .showRelativeToRect_ofView_preferredEdge(spot, &view, NSRectEdge::MinY);
            let _ = tx.send(());
        }));
        rx.try_recv().map(|_| Value::Null).map_err(|_| BridgeError::new("unavailable", "The app is not on the screen"))
    }
}

/// The share menu of the platform: the macOS share sheet, the e-mail portal on Linux.
#[cfg(target_os = "macos")]
fn share(call: &Call, path: PathBuf) -> Outcome {
    mac::share(call, path)
}

#[cfg(target_os = "linux")]
fn share(call: &Call, path: PathBuf) -> Outcome {
    email::share(call, path)
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn share(_: &Call, _: PathBuf) -> Outcome {
    Err(BridgeError::new("unsupported", "Sharing is not available on this platform"))
}

fn run(root: &Path, method: &str, args: &Map<String, Value>) -> Outcome {
    match method {
        "listVolumes" => list_volumes(root),
        "listDir" => list_dir(root, &text(args, "path")?),
        "stat" => stat(root, &text(args, "path")?),
        "read" => read(root, args),
        "grep" => grep(root, args),
        "glob" => glob(root, args),
        "write" => write(root, args),
        "edit" => edit(root, args),
        "append" => append(root, args),
        "mkdir" => mkdir(root, &text(args, "path")?),
        "copy" => copy(root, &text(args, "from")?, &text(args, "to")?),
        "move" => move_entry(root, &text(args, "from")?, &text(args, "to")?),
        "rename" => rename(root, &text(args, "path")?, &text(args, "name")?),
        "delete" => delete(root, &text(args, "path")?),
        _ => Err(BridgeError::new("unsupported", format!("No files method {method}"))),
    }
}

fn pick_tree(call: &Call) -> Outcome {
    let picked = call
        .ui
        .pick_folder(call.app)
        .ok_or_else(|| BridgeError::new("cancelled", "No folder picked"))?;
    let root = fs::canonicalize(&picked).map_err(|_| failed("Could not open the folder"))?;
    if !root.is_dir() {
        return Err(invalid("not a folder"));
    }
    if reaches(&root, call.store.dir()) {
        return Err(invalid("This folder holds Barebone's own data; pick another one"));
    }
    call.store
        .set_folder(&call.app.id, root.clone())
        .map_err(|_| failed("Could not remember the folder"))?;
    Ok(json!({ "handle": handle_for(&root) }))
}

/// Whether an app with the folder `root` could get at `data`, where the grants are. From the home folder up, `private`
/// keeps it out.
fn reaches(root: &Path, data: &Path) -> bool {
    let data = fs::canonicalize(data).unwrap_or_else(|_| data.to_path_buf());
    root.starts_with(&data) || (data.starts_with(root) && !home().is_some_and(|home| home.starts_with(root)))
}

/// "tree-" and 16 hex digits of sha256 of the canonical folder path: the page's handle for the folder.
fn handle_for(root: &Path) -> String {
    let digest = Sha256::digest(root.to_string_lossy().as_bytes());
    let hex: String = digest.iter().take(8).map(|b| format!("{b:02x}")).collect();
    format!("tree-{hex}")
}

fn save_as(call: &Call) -> Outcome {
    let raw = text(call.args, "name")?;
    let name = save_name(&raw)?;
    let bytes = payload(call.args)?;
    let path = call
        .ui
        .save_file(call.app, name)
        .ok_or_else(|| BridgeError::new("cancelled", "Save cancelled"))?;
    fs::write(&path, &bytes).map_err(|_| failed("Could not save the file"))?;
    Ok(json!({ "name": name }))
}

/// The file name a save dialog suggests: the last segment of the name the page gave.
fn save_name(name: &str) -> Result<&str, BridgeError> {
    let last = name.rsplit(['/', '\\']).next().unwrap_or("");
    if last.is_empty() || last == "." || last == ".." {
        Err(invalid("name required"))
    } else {
        Ok(last)
    }
}

fn list_volumes(root: &Path) -> Outcome {
    let croot = canonical_root(root)?;
    let name = croot.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    Ok(json!([{ "path": "", "name": name, "handle": handle_for(&croot) }]))
}

fn list_dir(root: &Path, rel: &str) -> Outcome {
    let base = segments(rel)?.join("/");
    let dir = resolve(root, rel)?;
    if !dir.is_dir() {
        return Err(invalid("not a directory"));
    }
    let croot = canonical_root(root)?;
    let read_dir = fs::read_dir(&dir).map_err(|_| failed("Could not list the folder"))?;
    let rules = Private::new();
    let mut items: Vec<(String, Value)> = Vec::new();
    for entry in read_dir.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let path = entry.path();
        let Ok(link) = fs::symlink_metadata(&path) else { continue };
        if rules.holds(&croot, &dir.join(&name)) {
            continue;
        }
        // a link that leaves the folder, or dangles, is not listed
        if link.file_type().is_symlink() {
            match fs::canonicalize(&path) {
                Ok(target) if target.starts_with(&croot) && !rules.holds(&croot, &target) => {}
                _ => continue,
            }
        }
        let Ok(meta) = fs::metadata(&path) else { continue };
        let is_dir = meta.is_dir();
        let size = if is_dir { 0 } else { meta.len() };
        let child = join_rel(&base, &name);
        items.push((
            name.to_lowercase(),
            json!({ "name": name, "path": child, "isDir": is_dir, "size": size }),
        ));
    }
    items.sort_by(|a, b| a.0.cmp(&b.0));
    Ok(Value::Array(items.into_iter().map(|(_, v)| v).collect()))
}

fn stat(root: &Path, rel: &str) -> Outcome {
    let path_out = segments(rel)?.join("/");
    let path = match resolve(root, rel) {
        Ok(p) => p,
        // a missing folder on the way means the entry does not exist
        Err(e) if e.code == "failed" => {
            return Ok(json!({ "path": path_out, "exists": false, "isDir": false, "size": 0 }));
        }
        Err(e) => return Err(e),
    };
    match fs::metadata(&path) {
        Ok(meta) => {
            let size = if meta.is_dir() { 0 } else { meta.len() };
            Ok(json!({ "path": path_out, "exists": true, "isDir": meta.is_dir(), "size": size }))
        }
        Err(_) => Ok(json!({ "path": path_out, "exists": false, "isDir": false, "size": 0 })),
    }
}

fn read(root: &Path, args: &Map<String, Value>) -> Outcome {
    let path = existing_file(root, &text(args, "path")?)?;
    let mime = mime_of(&path);
    let offset = number(args, "offset")?;
    let limit = number(args, "limit")?;
    if offset.is_none() && limit.is_none() {
        let bytes = read_capped(&path)?;
        return Ok(json!({ "data": bytes_json(&bytes), "mime": mime }));
    }
    let offset = offset.unwrap_or(1);
    if offset < 1 || limit == Some(0) {
        return Err(invalid("offset and limit must be 1 or more"));
    }
    // ranged reads stream the file, so they are not held to the whole-file cap
    let file = File::open(&path).map_err(|_| failed("Could not read the file"))?;
    let (bytes, total, truncated) = read_lines(file, offset, limit)?;
    Ok(json!({
        "data": bytes_json(&bytes),
        "mime": mime,
        "totalLines": total,
        "truncated": truncated,
    }))
}

/// A file's bytes when it is at most MAX_FILE, else None. The size is checked before reading, and the read stops one
/// byte past the limit, so a file that grows after the check is still refused.
fn read_small(path: &Path) -> Option<Vec<u8>> {
    let file = File::open(path).ok()?;
    if file.metadata().ok()?.len() > MAX_FILE {
        return None;
    }
    let mut bytes = Vec::new();
    file.take(MAX_FILE + 1).read_to_end(&mut bytes).ok()?;
    (bytes.len() as u64 <= MAX_FILE).then_some(bytes)
}

/// Lines `offset` (1-based) to `offset + limit - 1` with their line breaks, the line count, and whether lines follow.
fn read_lines(file: File, offset: usize, limit: Option<usize>) -> Result<(Vec<u8>, usize, bool), BridgeError> {
    let mut reader = BufReader::new(file);
    let end = limit.map(|l| offset.saturating_add(l));
    let mut out = Vec::new();
    let mut total = 0usize;
    loop {
        let keep = total + 1 >= offset && end.is_none_or(|e| total + 1 < e);
        if !next_line(&mut reader, keep, &mut out)? {
            break;
        }
        total += 1;
    }
    let truncated = limit.is_some_and(|l| (offset - 1).saturating_add(l) < total);
    Ok((out, total, truncated))
}

/// Reads one line with its break and returns true, or returns false at the end of the file. A line that is kept is
/// appended to `out`; a line that is skipped is passed over in the reader's buffer, never stored.
fn next_line(reader: &mut impl BufRead, keep: bool, out: &mut Vec<u8>) -> Result<bool, BridgeError> {
    let mut read_any = false;
    let mut kept = 0usize;
    loop {
        let buf = reader.fill_buf().map_err(|_| failed("Could not read the file"))?;
        if buf.is_empty() {
            return Ok(read_any);
        }
        read_any = true;
        let (used, done) = match buf.iter().position(|b| *b == b'\n') {
            Some(i) => (i + 1, true),
            None => (buf.len(), false),
        };
        if keep {
            kept += used;
            if kept > LINE_MAX {
                return Err(invalid("a line is longer than 16MB, so it can't be read by range"));
            }
            out.extend_from_slice(&buf[..used]);
        }
        reader.consume(used);
        if done {
            return Ok(true);
        }
    }
}

fn grep(root: &Path, args: &Map<String, Value>) -> Outcome {
    let rel = text(args, "path")?;
    let start = search_start(root, &rel)?;
    let prefix = search_prefix(&rel, &start)?;
    let (files, complete) = collect(&start, flag(args, "hidden"));
    grep_in(files, complete, &prefix, args)
}

/// `files`: path below `prefix`, and where the file is. `complete`: they are all there are.
pub(crate) fn grep_in(files: Vec<(String, PathBuf)>, complete: bool, prefix: &str, args: &Map<String, Value>) -> Outcome {
    let pattern = text(args, "pattern")?;
    if pattern.is_empty() || pattern.len() > PATTERN_MAX {
        return Err(invalid("pattern must be 1 to 1000 characters"));
    }
    let source = if flag_or(args, "regex", true) { pattern } else { regex::escape(&pattern) };
    let re = regex::RegexBuilder::new(&source)
        .case_insensitive(flag(args, "ignoreCase"))
        .build()
        .map_err(|_| invalid("invalid pattern"))?;
    let filter = optional_glob(args)?;
    let max = results_cap(args)?;
    let context = number(args, "context")?.unwrap_or(0);
    if context > CONTEXT_MAX {
        return Err(invalid("context must be 0 to 5"));
    }

    let mut matches: Vec<Value> = Vec::new();
    let mut truncated = !complete;
    'files: for (under, abs) in files {
        if let Some(f) = &filter {
            if !f.is_match(&under) {
                continue;
            }
        }
        // binary files (NUL bytes) and oversized ones are not searched
        let Some(bytes) = read_small(&abs) else { continue };
        if bytes.contains(&0) {
            continue;
        }
        let content = String::from_utf8_lossy(&bytes);
        let lines: Vec<&str> = content.lines().collect();
        let path = join_rel(prefix, &under);
        for (i, line) in lines.iter().enumerate() {
            if !re.is_match(line) {
                continue;
            }
            if matches.len() == max {
                truncated = true;
                break 'files;
            }
            let mut hit = json!({ "path": path, "line": i + 1, "text": line });
            if context > 0 {
                let before = &lines[i.saturating_sub(context)..i];
                let after = &lines[i + 1..(i + 1 + context).min(lines.len())];
                if !before.is_empty() {
                    hit["before"] = json!(before);
                }
                if !after.is_empty() {
                    hit["after"] = json!(after);
                }
            }
            matches.push(hit);
        }
    }
    Ok(json!({ "matches": matches, "truncated": truncated }))
}

fn glob(root: &Path, args: &Map<String, Value>) -> Outcome {
    let rel = text(args, "path")?;
    let start = search_start(root, &rel)?;
    let prefix = search_prefix(&rel, &start)?;
    let (files, complete) = collect(&start, flag(args, "hidden"));
    glob_in(files, complete, &prefix, args)
}

/// As `grep_in`.
pub(crate) fn glob_in(files: Vec<(String, PathBuf)>, complete: bool, prefix: &str, args: &Map<String, Value>) -> Outcome {
    let matcher = compile_glob(&text(args, "pattern")?)?;
    let max = results_cap(args)?;
    let mut hits: Vec<(SystemTime, String)> = files
        .into_iter()
        .filter(|(under, _)| matcher.is_match(under))
        .map(|(under, abs)| {
            let modified = fs::metadata(&abs).and_then(|m| m.modified()).unwrap_or(UNIX_EPOCH);
            (modified, join_rel(prefix, &under))
        })
        .collect();
    // newest first, as on Android
    hits.sort_by_key(|hit| std::cmp::Reverse(hit.0));
    let truncated = !complete || hits.len() > max;
    let paths: Vec<String> = hits.into_iter().take(max).map(|(_, p)| p).collect();
    Ok(json!({ "paths": paths, "truncated": truncated }))
}

fn write(root: &Path, args: &Map<String, Value>) -> Outcome {
    let path = file_target(root, &text(args, "path")?)?;
    let bytes = payload(args)?;
    write_atomic(&path, &bytes)?;
    Ok(Value::Null)
}

fn edit(root: &Path, args: &Map<String, Value>) -> Outcome {
    let path = existing_file(root, &text(args, "path")?)?;
    let old = text(args, "oldText")?;
    let new = text(args, "newText")?;
    let content = String::from_utf8(read_capped(&path)?).map_err(|_| invalid("not a UTF-8 text file"))?;
    let (edited, replacements) = replaced(&content, &old, &new, flag(args, "replaceAll"))?;
    write_atomic(&path, edited.as_bytes())?;
    Ok(json!({ "replacements": replacements }))
}

/// The text after an edit, and how many places changed.
pub(crate) fn replaced(content: &str, old: &str, new: &str, all: bool) -> Result<(String, usize), BridgeError> {
    if old.is_empty() {
        return Err(invalid("oldText must not be empty"));
    }
    let count = content.matches(old).count();
    if count == 0 {
        return Err(invalid("oldText not found"));
    }
    if count > 1 && !all {
        return Err(invalid(&format!(
            "oldText found {count} times; add surrounding text to make it unique or set replaceAll"
        )));
    }
    let edited = if all { content.replace(old, new) } else { content.replacen(old, new, 1) };
    if edited.len() as u64 > MAX_FILE {
        return Err(invalid("file larger than 5MB"));
    }
    Ok((edited, if all { count } else { 1 }))
}

fn append(root: &Path, args: &Map<String, Value>) -> Outcome {
    let path = file_target(root, &text(args, "path")?)?;
    let bytes = payload(args)?;
    let mut file = OpenOptions::new()
        .create(true)
        .append(true)
        .open(&path)
        .map_err(|_| failed("Could not open the file"))?;
    file.write_all(&bytes).map_err(|_| failed("Could not append to the file"))?;
    Ok(Value::Null)
}

fn mkdir(root: &Path, rel: &str) -> Outcome {
    let (dir, name) = parent_of(root, &segments(rel)?)?;
    fs::create_dir(dir.join(name)).map_err(create_error)?;
    Ok(Value::Null)
}

fn copy(root: &Path, from: &str, to: &str) -> Outcome {
    if segments(from)?.is_empty() {
        return Err(invalid("the folder itself cannot be copied"));
    }
    let src = resolve(root, from)?;
    let (dst_dir, name) = parent_of(root, &segments(to)?)?;
    let dst = dst_dir.join(name);
    if fs::symlink_metadata(&dst).is_ok() {
        return Err(invalid("target already exists"));
    }
    let meta = fs::metadata(&src).map_err(|_| failed("No such file or folder"))?;
    if meta.is_dir() {
        if dst_dir.starts_with(&src) {
            return Err(invalid("cannot copy a folder into itself"));
        }
        copy_tree(&src, &dst)?;
    } else {
        fs::copy(&src, &dst).map_err(|_| failed("Could not copy the file"))?;
    }
    Ok(Value::Null)
}

/// Copies a folder tree. Links are skipped, never followed, so nothing is copied from outside the folder.
fn copy_tree(src: &Path, dst: &Path) -> Result<(), BridgeError> {
    fs::create_dir(dst).map_err(create_error)?;
    let entries = fs::read_dir(src).map_err(|_| failed("Could not read the folder"))?;
    for entry in entries {
        let entry = entry.map_err(|_| failed("Could not read the folder"))?;
        let kind = entry.file_type().map_err(|_| failed("Could not read the folder"))?;
        let from = entry.path();
        let to = dst.join(entry.file_name());
        if kind.is_symlink() {
            continue;
        } else if kind.is_dir() {
            copy_tree(&from, &to)?;
        } else if kind.is_file() {
            fs::copy(&from, &to).map_err(|_| failed("Could not copy the file"))?;
        }
    }
    Ok(())
}

fn move_entry(root: &Path, from: &str, to: &str) -> Outcome {
    let src = resolve_entry(root, from)?;
    let (dst_dir, name) = parent_of(root, &segments(to)?)?;
    relocate(&src, &dst_dir.join(name))
}

fn rename(root: &Path, rel: &str, name: &str) -> Outcome {
    let name = plain_name(name)?;
    let src = resolve_entry(root, rel)?;
    let dst = src.with_file_name(name);
    if private(&canonical_root(root)?, &dst) {
        return Err(outside());
    }
    relocate(&src, &dst)
}

fn relocate(src: &Path, dst: &Path) -> Outcome {
    let meta = fs::symlink_metadata(src).map_err(|_| failed("No such file or folder"))?;
    // A new spelling of the same name ("a.txt" to "A.txt") finds the file itself.
    let same = |other: &fs::Metadata| other.dev() == meta.dev() && other.ino() == meta.ino();
    if fs::symlink_metadata(dst).is_ok_and(|there| !same(&there)) {
        return Err(invalid("target already exists"));
    }
    if meta.is_dir() && src != dst && dst.starts_with(src) {
        return Err(invalid("cannot move a folder into itself"));
    }
    fs::rename(src, dst).map_err(|_| failed("Could not move it"))?;
    Ok(Value::Null)
}

fn delete(root: &Path, rel: &str) -> Outcome {
    trash_path(&delete_target(root, rel)?)
}

/// The entry a delete sends away: the link itself, never what it points to, and never the folder.
fn delete_target(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    let path = resolve_entry(root, rel)?;
    if fs::symlink_metadata(&path).is_err() {
        return Err(failed("No such file or folder"));
    }
    Ok(path)
}

// The Trash, not unlink: a mistaken delete stays recoverable. The trash crate moves the entry only; when it fails
// nothing is removed, and the error is returned. On Linux it uses the freedesktop Trash.
#[cfg(any(target_os = "macos", target_os = "linux"))]
pub(crate) fn trash_path(path: &Path) -> Outcome {
    trash::delete(path).map_err(|_| failed("Could not move it to the Trash"))?;
    Ok(Value::Null)
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
pub(crate) fn trash_path(_path: &Path) -> Outcome {
    Err(failed("Deleting is not built for this platform yet"))
}

// ---- paths: the security boundary ----

/// Splits a page path into its plain segments. Anything that could leave the folder is refused.
fn segments(rel: &str) -> Result<Vec<&str>, BridgeError> {
    if rel.starts_with('/') || rel.contains('\0') {
        return Err(outside());
    }
    let mut out = Vec::new();
    for seg in rel.split('/') {
        match seg {
            "" => {}
            "." | ".." => return Err(outside()),
            _ => out.push(seg),
        }
    }
    Ok(out)
}

#[cfg(not(test))]
fn home() -> Option<PathBuf> {
    fs::canonicalize(std::env::var_os("HOME")?).ok()
}

#[cfg(test)]
thread_local!(static HOME: std::cell::RefCell<Option<PathBuf>> = const { std::cell::RefCell::new(None) });
#[cfg(test)]
fn home() -> Option<PathBuf> {
    HOME.with(|h| h.borrow().clone())
}

/// What an app never reaches through the home folder: Library, with other apps' data and Barebone's own grants;
/// Applications, where a changed program would run with its own permissions; and the hidden entries directly in home,
/// with keys, passwords and the scripts a shell runs. On Linux the visible `snap` folder is kept out too: it holds
/// other apps' data. A folder in there that the user picked by hand is their choice. `path` must have its folder
/// resolved; macOS ignores case, so this does too. Barebone's own data folder is kept out wherever it is.
fn private(croot: &Path, path: &Path) -> bool {
    Private::new().holds(croot, path)
}

/// The home folder and Barebone's data folders, resolved once for a whole listing or walk, so each entry does not
/// resolve them again.
struct Private {
    home: Option<PathBuf>,
    data: Vec<PathBuf>,
}

impl Private {
    fn new() -> Self {
        let home = home();
        let data = home.as_deref().map(data_dirs).unwrap_or_default();
        Self { home, data }
    }

    fn holds(&self, croot: &Path, path: &Path) -> bool {
        private_in(croot, path, self.home.as_deref(), &self.data)
    }
}

fn private_in(croot: &Path, path: &Path, home: Option<&Path>, data: &[PathBuf]) -> bool {
    let lower = |p: &Path| PathBuf::from(p.to_string_lossy().to_lowercase());
    let path = lower(path);
    // Not for a root inside the data folder: that is the Agent's own app, or a folder picked by hand.
    let root = lower(croot);
    if data.iter().map(|d| lower(d)).any(|d| d.starts_with(&root) && path.starts_with(&d)) {
        return true;
    }
    let Some(home) = home else { return false };
    if !home.starts_with(croot) {
        return false;
    }
    match path.strip_prefix(lower(home)).ok().and_then(|p| p.components().next()) {
        Some(first) => {
            let first = first.as_os_str().to_string_lossy();
            first.starts_with('.')
                || first == "library"
                || first == "applications"
                || (cfg!(target_os = "linux") && first == "snap")
        }
        None => false,
    }
}

/// Where Barebone may keep its grants and audit log: $BAREBONE_DATA_DIR, the XDG data folder and the Mac folder, each
/// as written and as it resolves. Kept out of reach by path, so a data folder inside a visible folder is still hidden.
fn data_dirs(home: &Path) -> Vec<PathBuf> {
    let mut raw = Vec::new();
    if let Some(dir) = std::env::var_os("BAREBONE_DATA_DIR").filter(|d| !d.is_empty()) {
        raw.push(PathBuf::from(dir));
    }
    let xdg = std::env::var_os("XDG_DATA_HOME").filter(|d| !d.is_empty()).map(PathBuf::from);
    let xdg = xdg.unwrap_or_else(|| home.join(".local/share"));
    raw.push(xdg.join("Barebone"));
    raw.push(xdg.join("barebone"));
    raw.push(home.join("Library/Application Support/Barebone"));
    raw.into_iter()
        .flat_map(|p| {
            let resolved = fs::canonicalize(&p).ok();
            std::iter::once(p).chain(resolved)
        })
        .collect()
}

fn canonical_root(root: &Path) -> Result<PathBuf, BridgeError> {
    fs::canonicalize(root).map_err(|_| failed("The picked folder is no longer available"))
}

/// The folder that holds the last segment, canonical and inside the root, and that last name.
/// Every link on the way is resolved, so a link pointing out is refused here.
fn parent_of(root: &Path, segs: &[&str]) -> Result<(PathBuf, String), BridgeError> {
    let (name, dirs) = segs.split_last().ok_or_else(|| invalid("the folder itself cannot be changed"))?;
    let croot = canonical_root(root)?;
    let mut dir = croot.clone();
    for d in dirs {
        dir.push(d);
    }
    let dir = fs::canonicalize(&dir).map_err(|_| failed("No such folder"))?;
    if !dir.starts_with(&croot) || private(&croot, &dir.join(name)) {
        return Err(outside());
    }
    Ok((dir, name.to_string()))
}

/// The real file a page path names, for reads and writes. A link is followed only to a target still inside the
/// folder, so a dangling link is refused. A new file is fine as long as its folder exists.
fn resolve(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    let segs = segments(rel)?;
    if segs.is_empty() {
        return canonical_root(root);
    }
    let (dir, name) = parent_of(root, &segs)?;
    let path = dir.join(&name);
    match fs::symlink_metadata(&path) {
        Ok(meta) if meta.file_type().is_symlink() => {
            let target = fs::canonicalize(&path).map_err(|_| outside())?;
            let croot = canonical_root(root)?;
            if target.starts_with(&croot) && !private(&croot, &target) {
                Ok(target)
            } else {
                Err(outside())
            }
        }
        _ => Ok(path),
    }
}

/// The entry itself, for delete, move and rename: the link is not followed, only its folder is checked.
fn resolve_entry(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    let (dir, name) = parent_of(root, &segments(rel)?)?;
    Ok(dir.join(name))
}

fn file_target(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    if segments(rel)?.is_empty() {
        return Err(invalid("the folder itself is not a file"));
    }
    resolve(root, rel)
}

fn existing_file(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    let path = resolve(root, rel)?;
    match fs::metadata(&path) {
        Ok(meta) if meta.is_file() => Ok(path),
        Ok(_) => Err(invalid("not a file")),
        Err(_) => Err(failed("No such file")),
    }
}

/// The page path that the names below `start` hang from. A file start is named by its own last segment.
fn search_prefix(rel: &str, start: &Path) -> Result<String, BridgeError> {
    let mut segs = segments(rel)?;
    if start.is_file() {
        segs.pop();
    }
    Ok(segs.join("/"))
}

/// The folder or file a search starts at; it must exist.
fn search_start(root: &Path, rel: &str) -> Result<PathBuf, BridgeError> {
    let path = resolve(root, rel)?;
    if path.exists() {
        Ok(path)
    } else {
        Err(failed("No such file or folder"))
    }
}

fn plain_name(name: &str) -> Result<&str, BridgeError> {
    if name.is_empty() || name == "." || name == ".." || name.contains('/') || name.contains('\0') {
        Err(invalid("name must be one plain file name"))
    } else {
        Ok(name)
    }
}

/// Writes to a temp file next to the target, then renames it over the target, so a failed write leaves the old file.
pub(crate) fn write_atomic(path: &Path, bytes: &[u8]) -> Result<(), BridgeError> {
    let dir = path.parent().ok_or_else(|| failed("Could not write the file"))?;
    let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0);
    let tmp = dir.join(format!(".barebone-{}-{nanos}.tmp", std::process::id()));
    let result = (|| -> std::io::Result<()> {
        let mut file = File::create_new(&tmp)?;
        file.write_all(bytes)?;
        file.sync_all()?;
        if let Ok(meta) = fs::metadata(path) {
            fs::set_permissions(&tmp, meta.permissions())?;
        }
        fs::rename(&tmp, path)
    })();
    if result.is_err() {
        let _ = fs::remove_file(&tmp);
    }
    result.map_err(|_| failed("Could not write the file"))
}

pub(crate) fn read_capped(path: &Path) -> Result<Vec<u8>, BridgeError> {
    let size = fs::metadata(path).map(|m| m.len()).map_err(|_| failed("Could not read the file"))?;
    if size > MAX_FILE {
        return Err(invalid("file larger than 5MB"));
    }
    fs::read(path).map_err(|_| failed("Could not read the file"))
}

// ---- search ----

/// Regular files under `start` as (path below `start`, absolute path), in name order. Links are never followed.
/// The bool is false when the walk stopped at its limits.
pub(crate) fn collect(start: &Path, hidden: bool) -> (Vec<(String, PathBuf)>, bool) {
    if start.is_file() {
        let name = start.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        return (vec![(name, start.to_path_buf())], true);
    }
    let rules = Private::new();
    let mut walk = Walk { top: start, hidden, seen: 0, rules: &rules, out: Vec::new() };
    // The start is itself allowed, so only a walk from home or above can meet something private.
    let complete = walk.dir(start, "", 0);
    (walk.out, complete)
}

/// The state of one walk: where it started, its options, the entries met so far, and the rules that apply.
struct Walk<'a> {
    top: &'a Path,
    hidden: bool,
    seen: usize,
    rules: &'a Private,
    out: Vec<(String, PathBuf)>,
}

impl Walk<'_> {
    /// Adds the files under `dir`, and then its folders. False when a limit stopped the walk.
    fn dir(&mut self, dir: &Path, under: &str, depth: usize) -> bool {
        if depth > WALK_MAX_DEPTH {
            return false;
        }
        let Ok(read_dir) = fs::read_dir(dir) else { return true };
        let mut entries: Vec<fs::DirEntry> = read_dir.flatten().collect();
        entries.sort_by_key(|e| e.file_name());
        for entry in entries {
            self.seen += 1;
            if self.seen > WALK_MAX_ENTRIES {
                return false;
            }
            let name = entry.file_name().to_string_lossy().into_owned();
            if !self.hidden && name.starts_with('.') {
                continue;
            }
            let Ok(kind) = entry.file_type() else { continue };
            if self.rules.holds(self.top, &entry.path()) {
                continue;
            }
            let child = join_rel(under, &name);
            if kind.is_dir() {
                if !self.dir(&entry.path(), &child, depth + 1) {
                    return false;
                }
            } else if kind.is_file() {
                self.out.push((child, entry.path()));
            }
        }
        true
    }
}

fn compile_glob(pattern: &str) -> Result<globset::GlobMatcher, BridgeError> {
    let pattern = pattern.trim().trim_start_matches('/');
    if pattern.is_empty() {
        return Err(invalid("pattern required"));
    }
    // without a slash the pattern names a file at any depth, as on Android
    let pattern = if pattern.contains('/') { pattern.to_string() } else { format!("**/{pattern}") };
    let glob = globset::GlobBuilder::new(&pattern)
        .literal_separator(true)
        .build()
        .map_err(|_| invalid("invalid glob pattern"))?;
    Ok(glob.compile_matcher())
}

fn optional_glob(args: &Map<String, Value>) -> Result<Option<globset::GlobMatcher>, BridgeError> {
    match args.get("glob").and_then(Value::as_str).filter(|g| !g.trim().is_empty()) {
        Some(g) => compile_glob(g).map(Some),
        None => Ok(None),
    }
}

fn results_cap(args: &Map<String, Value>) -> Result<usize, BridgeError> {
    let n = number(args, "maxResults")?.unwrap_or(RESULTS_DEFAULT);
    if n == 0 {
        return Err(invalid("maxResults must be 1 or more"));
    }
    Ok(n.min(RESULTS_MAX))
}

// ---- payloads and small helpers ----

/// The bytes of `data` ({"$bytes": base64}) or of `content` (text). Exactly one of them.
fn payload(args: &Map<String, Value>) -> Result<Vec<u8>, BridgeError> {
    match (args.get("data"), args.get("content")) {
        (Some(data), None) => {
            let b64 = data.get("$bytes").and_then(Value::as_str).ok_or_else(|| invalid("data must be bytes"))?;
            STANDARD.decode(b64).map_err(|_| invalid("data is not valid base64"))
        }
        (None, Some(content)) => content
            .as_str()
            .map(|s| s.as_bytes().to_vec())
            .ok_or_else(|| invalid("content must be text")),
        _ => Err(invalid("give exactly one of data or content")),
    }
}

fn bytes_json(bytes: &[u8]) -> Value {
    json!({ "$bytes": STANDARD.encode(bytes) })
}

pub(crate) fn mime_of(path: &Path) -> &'static str {
    let ext = path.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "txt" | "log" => "text/plain",
        "md" => "text/markdown",
        "html" | "htm" => "text/html",
        "css" => "text/css",
        "csv" => "text/csv",
        "js" | "mjs" => "text/javascript",
        "json" => "application/json",
        "xml" => "application/xml",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "heic" => "image/heic",
        "tif" | "tiff" => "image/tiff",
        "bmp" => "image/bmp",
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "wav" => "audio/wav",
        "flac" => "audio/flac",
        "mp4" | "m4v" => "video/mp4",
        "mov" => "video/quicktime",
        "webm" => "video/webm",
        "pdf" => "application/pdf",
        _ => "application/octet-stream",
    }
}

fn join_rel(base: &str, name: &str) -> String {
    if base.is_empty() {
        name.to_string()
    } else {
        format!("{base}/{name}")
    }
}

fn create_error(e: std::io::Error) -> BridgeError {
    if e.kind() == std::io::ErrorKind::AlreadyExists {
        invalid("already exists")
    } else {
        failed("Could not create the folder")
    }
}

fn text(args: &Map<String, Value>, key: &str) -> Result<String, BridgeError> {
    args.get(key)
        .and_then(Value::as_str)
        .map(str::to_owned)
        .ok_or_else(|| invalid(&format!("{key} required")))
}

fn flag(args: &Map<String, Value>, key: &str) -> bool {
    flag_or(args, key, false)
}

fn flag_or(args: &Map<String, Value>, key: &str, default: bool) -> bool {
    args.get(key).and_then(Value::as_bool).unwrap_or(default)
}

fn number(args: &Map<String, Value>, key: &str) -> Result<Option<usize>, BridgeError> {
    match args.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(v) => v
            .as_u64()
            .and_then(|n| usize::try_from(n).ok())
            .map(Some)
            .ok_or_else(|| invalid(&format!("{key} must be a whole number"))),
    }
}

fn invalid(msg: &str) -> BridgeError {
    BridgeError::new("invalid_args", msg)
}

fn failed(msg: &str) -> BridgeError {
    BridgeError::new("failed", msg)
}

fn outside() -> BridgeError {
    BridgeError::new("not_granted", "path not in granted tree")
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::engine::general_purpose::STANDARD;
    use serde_json::json;
    use std::os::unix::fs::symlink;

    struct Fixture {
        _base: tempfile::TempDir,
        root: PathBuf,
        outside: PathBuf,
    }

    /// A granted folder `granted/` and a folder `outside/` beside it, holding `secret.txt`.
    fn fixture() -> Fixture {
        let base = tempfile::tempdir().unwrap();
        let root = base.path().join("granted");
        let outside = base.path().join("outside");
        fs::create_dir(&root).unwrap();
        fs::create_dir(&outside).unwrap();
        fs::write(outside.join("secret.txt"), "secret").unwrap();
        Fixture {
            root: fs::canonicalize(&root).unwrap(),
            outside: fs::canonicalize(&outside).unwrap(),
            _base: base,
        }
    }

    fn args(v: Value) -> Map<String, Value> {
        v.as_object().cloned().unwrap()
    }

    fn ok(root: &Path, method: &str, v: Value) -> Value {
        run(root, method, &args(v)).unwrap_or_else(|e| panic!("{method} failed: {} {}", e.code, e.message))
    }

    fn code(root: &Path, method: &str, v: Value) -> &'static str {
        run(root, method, &args(v)).expect_err(method).code
    }

    fn bytes_of(v: &Value) -> Vec<u8> {
        STANDARD.decode(v["data"]["$bytes"].as_str().unwrap()).unwrap()
    }

    fn paths_of(v: &Value, key: &str) -> Vec<String> {
        let mut out: Vec<String> = v[key]
            .as_array()
            .unwrap()
            .iter()
            .map(|p| p.as_str().map(str::to_owned).unwrap_or_else(|| p["path"].as_str().unwrap().to_owned()))
            .collect();
        out.sort();
        out
    }

    #[test]
    fn segments_refuse_escapes_and_skip_empty_parts() {
        assert_eq!(segments("a//b/").unwrap(), vec!["a", "b"]);
        assert!(segments("").unwrap().is_empty());
        for bad in ["..", "a/../b", "./a", "/etc/passwd", "a\0b"] {
            assert_eq!(segments(bad).unwrap_err().code, "not_granted", "{bad:?}");
        }
    }

    #[test]
    fn only_documents_and_media_open_in_an_app() {
        for good in ["a.pdf", "a.PNG", "x/b.docx"] {
            assert!(only_shows(Path::new(good)), "{good}");
        }
        for bad in [
            "a.command", "a.app", "a.terminal", "a.sh", "a.html", "a.webloc", "a.pdf.command", "pdf", ".pdf", "a.dmg",
            "a.desktop", "a.AppImage", "a.svg", "a.xhtml", "a.htm", "a.js", "a.py", "a.run", "a.bin",
        ] {
            assert!(!only_shows(Path::new(bad)), "{bad}");
        }
    }

    #[test]
    fn resolve_keeps_paths_inside_the_root() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "x").unwrap();
        assert_eq!(resolve(&f.root, "").unwrap(), f.root);
        assert_eq!(resolve(&f.root, "a.txt").unwrap(), f.root.join("a.txt"));
        assert_eq!(resolve(&f.root, "new.txt").unwrap(), f.root.join("new.txt"));
        assert_eq!(resolve(&f.root, "missing/new.txt").unwrap_err().code, "failed");
    }

    #[test]
    fn every_method_refuses_dot_dot_and_absolute_paths() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "x").unwrap();
        let cases = [
            ("listDir", json!({"path": "../outside"}), "not_granted"),
            ("stat", json!({"path": "/etc/passwd"}), "not_granted"),
            ("read", json!({"path": "../outside/secret.txt"}), "not_granted"),
            ("write", json!({"path": "../x.txt", "content": "x"}), "not_granted"),
            ("append", json!({"path": "a/../../x", "content": "x"}), "not_granted"),
            ("mkdir", json!({"path": "../made"}), "not_granted"),
            ("copy", json!({"from": "a.txt", "to": "../copied.txt"}), "not_granted"),
            ("move", json!({"from": "a.txt", "to": "/tmp/x"}), "not_granted"),
            ("rename", json!({"path": "a.txt", "name": ".."}), "invalid_args"),
            ("delete", json!({"path": "./a.txt"}), "not_granted"),
            ("grep", json!({"path": "../outside", "pattern": "x"}), "not_granted"),
            ("glob", json!({"path": "/", "pattern": "*"}), "not_granted"),
            ("edit", json!({"path": "../outside/secret.txt", "oldText": "s", "newText": "t"}), "not_granted"),
        ];
        for (method, v, expected) in cases {
            assert_eq!(code(&f.root, method, v), expected, "{method}");
        }
        assert!(!f.root.parent().unwrap().join("x.txt").exists());
        assert!(!f.root.parent().unwrap().join("made").exists());
        assert!(!f.root.parent().unwrap().join("copied.txt").exists());
        assert_eq!(fs::read_to_string(f.outside.join("secret.txt")).unwrap(), "secret");
    }

    #[test]
    fn symlink_file_out_of_the_root_is_refused() {
        let f = fixture();
        symlink(f.outside.join("secret.txt"), f.root.join("link.txt")).unwrap();
        assert_eq!(code(&f.root, "read", json!({"path": "link.txt"})), "not_granted");
        assert_eq!(code(&f.root, "stat", json!({"path": "link.txt"})), "not_granted");
        assert_eq!(code(&f.root, "write", json!({"path": "link.txt", "content": "hacked"})), "not_granted");
        assert_eq!(
            code(&f.root, "edit", json!({"path": "link.txt", "oldText": "secret", "newText": "x"})),
            "not_granted"
        );
        assert_eq!(fs::read_to_string(f.outside.join("secret.txt")).unwrap(), "secret");
    }

    #[test]
    fn symlink_folder_out_of_the_root_is_refused_and_not_listed() {
        let f = fixture();
        symlink(&f.outside, f.root.join("out")).unwrap();
        assert_eq!(code(&f.root, "listDir", json!({"path": "out"})), "not_granted");
        assert_eq!(code(&f.root, "read", json!({"path": "out/secret.txt"})), "not_granted");
        assert_eq!(code(&f.root, "write", json!({"path": "out/new.txt", "content": "x"})), "not_granted");
        assert_eq!(code(&f.root, "mkdir", json!({"path": "out/dir"})), "not_granted");
        assert!(!f.outside.join("new.txt").exists());
        assert_eq!(ok(&f.root, "listDir", json!({"path": ""})), json!([]));
    }

    #[test]
    fn dangling_symlink_cannot_be_written_through() {
        let f = fixture();
        symlink(f.outside.join("missing.txt"), f.root.join("dangling")).unwrap();
        assert_eq!(code(&f.root, "write", json!({"path": "dangling", "content": "x"})), "not_granted");
        assert_eq!(code(&f.root, "append", json!({"path": "dangling", "content": "x"})), "not_granted");
        assert!(!f.outside.join("missing.txt").exists());
    }

    #[test]
    fn symlink_inside_the_root_is_followed_for_writes() {
        let f = fixture();
        fs::write(f.root.join("real.txt"), "one").unwrap();
        symlink(f.root.join("real.txt"), f.root.join("alias.txt")).unwrap();
        ok(&f.root, "write", json!({"path": "alias.txt", "content": "two"}));
        assert_eq!(fs::read_to_string(f.root.join("real.txt")).unwrap(), "two");
        assert!(fs::symlink_metadata(f.root.join("alias.txt")).unwrap().file_type().is_symlink());
    }

    #[test]
    fn copy_never_goes_through_a_symlink_out_of_the_root() {
        let f = fixture();
        symlink(f.outside.join("secret.txt"), f.root.join("link.txt")).unwrap();
        symlink(&f.outside, f.root.join("out")).unwrap();
        assert_eq!(code(&f.root, "copy", json!({"from": "link.txt", "to": "copied.txt"})), "not_granted");
        assert_eq!(code(&f.root, "copy", json!({"from": "out", "to": "copied"})), "not_granted");
        assert!(!f.root.join("copied.txt").exists());

        // a folder holding a link out: the link is skipped, not followed
        fs::create_dir(f.root.join("dir")).unwrap();
        fs::write(f.root.join("dir/inside.txt"), "in").unwrap();
        symlink(f.outside.join("secret.txt"), f.root.join("dir/escape.txt")).unwrap();
        ok(&f.root, "copy", json!({"from": "dir", "to": "dir2"}));
        assert_eq!(fs::read_to_string(f.root.join("dir2/inside.txt")).unwrap(), "in");
        assert!(fs::symlink_metadata(f.root.join("dir2/escape.txt")).is_err());
    }

    #[test]
    fn delete_rename_and_move_act_on_the_link_not_its_target() {
        let f = fixture();
        fs::create_dir(f.root.join("sub")).unwrap();
        symlink(f.outside.join("secret.txt"), f.root.join("link.txt")).unwrap();
        // what delete would send to the Trash is the link inside the root
        assert_eq!(delete_target(&f.root, "link.txt").unwrap(), f.root.join("link.txt"));
        ok(&f.root, "rename", json!({"path": "link.txt", "name": "moved.txt"}));
        assert!(fs::symlink_metadata(f.root.join("moved.txt")).unwrap().file_type().is_symlink());
        ok(&f.root, "move", json!({"from": "moved.txt", "to": "sub/moved.txt"}));
        assert!(fs::symlink_metadata(f.root.join("sub/moved.txt")).unwrap().file_type().is_symlink());
        assert_eq!(fs::read_to_string(f.outside.join("secret.txt")).unwrap(), "secret");
    }

    #[test]
    fn a_dangling_link_can_be_deleted_as_a_link() {
        let f = fixture();
        symlink(f.outside.join("gone.txt"), f.root.join("dangling")).unwrap();
        assert_eq!(delete_target(&f.root, "dangling").unwrap(), f.root.join("dangling"));
    }

    #[test]
    fn the_folder_itself_is_never_deleted_moved_renamed_copied_or_written() {
        let f = fixture();
        assert_eq!(delete_target(&f.root, "").unwrap_err().code, "invalid_args");
        assert_eq!(code(&f.root, "move", json!({"from": "", "to": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "rename", json!({"path": "", "name": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "copy", json!({"from": "", "to": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "write", json!({"path": "", "content": "x"})), "invalid_args");
    }

    #[test]
    fn list_volumes_names_the_folder_with_the_pick_handle() {
        let f = fixture();
        assert_eq!(
            ok(&f.root, "listVolumes", json!({})),
            json!([{"path": "", "name": "granted", "handle": handle_for(&f.root)}])
        );
    }

    #[test]
    fn handle_is_tree_and_16_hex_digits_and_stable() {
        let h = handle_for(Path::new("/a/b"));
        assert!(h.starts_with("tree-"));
        assert_eq!(h.len(), 5 + 16);
        assert!(h[5..].chars().all(|c| c.is_ascii_hexdigit()));
        assert_eq!(h, handle_for(Path::new("/a/b")));
        assert_ne!(h, handle_for(Path::new("/a/c")));
    }

    #[test]
    fn list_dir_sorts_by_lowercase_name_and_sizes_folders_as_zero() {
        let f = fixture();
        fs::write(f.root.join("b.txt"), "12345").unwrap();
        fs::create_dir(f.root.join("Alpha")).unwrap();
        fs::write(f.root.join("Alpha/inner.txt"), "").unwrap();
        fs::write(f.root.join("a.txt"), "1").unwrap();
        assert_eq!(
            ok(&f.root, "listDir", json!({"path": ""})),
            json!([
                {"name": "a.txt", "path": "a.txt", "isDir": false, "size": 1},
                {"name": "Alpha", "path": "Alpha", "isDir": true, "size": 0},
                {"name": "b.txt", "path": "b.txt", "isDir": false, "size": 5},
            ])
        );
        assert_eq!(
            ok(&f.root, "listDir", json!({"path": "Alpha"})),
            json!([{"name": "inner.txt", "path": "Alpha/inner.txt", "isDir": false, "size": 0}])
        );
        assert_eq!(code(&f.root, "listDir", json!({"path": "a.txt"})), "invalid_args");
    }

    #[test]
    fn stat_reports_missing_entries_without_an_error() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "abc").unwrap();
        assert_eq!(
            ok(&f.root, "stat", json!({"path": "a.txt"})),
            json!({"path": "a.txt", "exists": true, "isDir": false, "size": 3})
        );
        assert_eq!(
            ok(&f.root, "stat", json!({"path": "nope.txt"})),
            json!({"path": "nope.txt", "exists": false, "isDir": false, "size": 0})
        );
        assert_eq!(
            ok(&f.root, "stat", json!({"path": "no/such/x.txt"})),
            json!({"path": "no/such/x.txt", "exists": false, "isDir": false, "size": 0})
        );
    }

    #[test]
    fn read_returns_bytes_mime_and_line_ranges() {
        let f = fixture();
        fs::write(f.root.join("n.txt"), "one\ntwo\nthree\n").unwrap();
        let whole = ok(&f.root, "read", json!({"path": "n.txt"}));
        assert_eq!(bytes_of(&whole), b"one\ntwo\nthree\n");
        assert_eq!(whole["mime"], "text/plain");
        assert!(whole.get("totalLines").is_none());

        let mid = ok(&f.root, "read", json!({"path": "n.txt", "offset": 2, "limit": 1}));
        assert_eq!(bytes_of(&mid), b"two\n");
        assert_eq!(mid["totalLines"], 3);
        assert_eq!(mid["truncated"], true);

        let tail = ok(&f.root, "read", json!({"path": "n.txt", "offset": 3}));
        assert_eq!(bytes_of(&tail), b"three\n");
        assert_eq!(tail["truncated"], false);

        let past = ok(&f.root, "read", json!({"path": "n.txt", "offset": 9}));
        assert_eq!(bytes_of(&past), b"");
        assert_eq!(past["truncated"], false);

        assert_eq!(code(&f.root, "read", json!({"path": "n.txt", "offset": 0})), "invalid_args");
        assert_eq!(code(&f.root, "read", json!({"path": "n.txt", "limit": 0})), "invalid_args");
        assert_eq!(code(&f.root, "read", json!({"path": ""})), "invalid_args");
        assert_eq!(code(&f.root, "read", json!({"path": "missing.txt"})), "failed");
    }

    #[test]
    fn whole_reads_and_edits_stop_at_5mb_but_ranged_reads_stream() {
        let f = fixture();
        fs::File::create(f.root.join("big.txt")).unwrap().set_len(MAX_FILE + 1).unwrap();
        assert_eq!(code(&f.root, "read", json!({"path": "big.txt"})), "invalid_args");
        assert_eq!(
            code(&f.root, "edit", json!({"path": "big.txt", "oldText": "a", "newText": "b"})),
            "invalid_args"
        );
        ok(&f.root, "read", json!({"path": "big.txt", "offset": 1, "limit": 1}));
    }

    #[test]
    fn ranged_reads_skip_long_lines_without_storing_them() {
        let mut out = Vec::new();
        let mut reader = std::io::Cursor::new(b"one\ntwo\nthree".to_vec());
        assert!(next_line(&mut reader, false, &mut out).unwrap());
        assert!(out.is_empty(), "a skipped line is not kept");
        assert!(next_line(&mut reader, true, &mut out).unwrap());
        assert_eq!(out, b"two\n");
        assert!(next_line(&mut reader, true, &mut out).unwrap());
        assert!(!next_line(&mut reader, true, &mut out).unwrap(), "end of file");
        assert_eq!(out, b"two\nthree");
    }

    #[test]
    fn a_kept_line_over_the_cap_is_refused() {
        let long = vec![b'a'; LINE_MAX + 1];
        let mut out = Vec::new();
        let err = next_line(&mut std::io::Cursor::new(long), true, &mut out).unwrap_err();
        assert_eq!(err.code, "invalid_args");
    }

    #[test]
    fn files_over_the_cap_are_not_read_for_search() {
        let f = fixture();
        fs::write(f.root.join("small.txt"), "needle\n").unwrap();
        fs::File::create(f.root.join("big.txt")).unwrap().set_len(MAX_FILE + 1).unwrap();
        assert!(read_small(&f.root.join("big.txt")).is_none());
        assert_eq!(read_small(&f.root.join("small.txt")).unwrap(), b"needle\n");
    }

    #[test]
    fn mime_comes_from_the_extension() {
        assert_eq!(mime_of(Path::new("a.HTML")), "text/html");
        assert_eq!(mime_of(Path::new("a.png")), "image/png");
        assert_eq!(mime_of(Path::new("a.unknown")), "application/octet-stream");
        assert_eq!(mime_of(Path::new("noext")), "application/octet-stream");
    }

    #[test]
    fn grep_matches_lines_and_respects_its_options() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "Hello\nworld\nhello again\n").unwrap();
        fs::write(f.root.join(".hidden.txt"), "hello hidden\n").unwrap();
        fs::write(f.root.join("bin.dat"), b"hello\0zero").unwrap();
        fs::create_dir(f.root.join("sub")).unwrap();
        fs::write(f.root.join("sub/b.md"), "say hello\n").unwrap();
        // a link out must not be searched
        symlink(f.outside.join("secret.txt"), f.root.join("link.txt")).unwrap();
        symlink(&f.outside, f.root.join("out")).unwrap();

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "hello"}));
        assert_eq!(
            r["matches"],
            json!([
                {"path": "a.txt", "line": 3, "text": "hello again"},
                {"path": "sub/b.md", "line": 1, "text": "say hello"},
            ])
        );
        assert_eq!(r["truncated"], false);

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "hello", "ignoreCase": true}));
        assert_eq!(r["matches"].as_array().unwrap().len(), 3);

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "hello", "ignoreCase": true, "hidden": true}));
        assert_eq!(r["matches"].as_array().unwrap().len(), 4);

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "secret"}));
        assert_eq!(r["matches"], json!([]));

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "h.llo", "regex": false}));
        assert_eq!(r["matches"], json!([]));
        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "h.llo"}));
        assert_eq!(r["matches"].as_array().unwrap().len(), 2);

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "hello", "glob": "*.md"}));
        assert_eq!(r["matches"], json!([{"path": "sub/b.md", "line": 1, "text": "say hello"}]));

        let r = ok(&f.root, "grep", json!({"path": "", "pattern": "hello", "ignoreCase": true, "maxResults": 2}));
        assert_eq!(r["matches"].as_array().unwrap().len(), 2);
        assert_eq!(r["truncated"], true);

        let r = ok(&f.root, "grep", json!({"path": "sub", "pattern": "hello"}));
        assert_eq!(r["matches"], json!([{"path": "sub/b.md", "line": 1, "text": "say hello"}]));

        fs::write(f.root.join("c.txt"), "a\nb\nTARGET\nd\n").unwrap();
        let r = ok(&f.root, "grep", json!({"path": "c.txt", "pattern": "TARGET", "context": 1}));
        assert_eq!(
            r["matches"],
            json!([{"path": "c.txt", "line": 3, "text": "TARGET", "before": ["b"], "after": ["d"]}])
        );

        assert_eq!(code(&f.root, "grep", json!({"path": "", "pattern": "("})), "invalid_args");
        assert_eq!(code(&f.root, "grep", json!({"path": "", "pattern": "x", "context": 6})), "invalid_args");
        assert_eq!(code(&f.root, "grep", json!({"path": "", "pattern": "x", "maxResults": 0})), "invalid_args");
        assert_eq!(code(&f.root, "grep", json!({"path": "nope", "pattern": "x"})), "failed");
    }

    #[test]
    fn glob_finds_names_at_any_depth_and_skips_hidden_and_links() {
        let f = fixture();
        fs::create_dir_all(f.root.join("notes/deep")).unwrap();
        fs::write(f.root.join("a.md"), "").unwrap();
        fs::write(f.root.join("notes/deep/b.md"), "").unwrap();
        fs::write(f.root.join("notes/c.txt"), "").unwrap();
        fs::write(f.root.join(".secret.md"), "").unwrap();
        symlink(f.outside.join("secret.txt"), f.root.join("link.md")).unwrap();

        let r = ok(&f.root, "glob", json!({"path": "", "pattern": "*.md"}));
        assert_eq!(paths_of(&r, "paths"), vec!["a.md", "notes/deep/b.md"]);
        assert_eq!(r["truncated"], false);

        let r = ok(&f.root, "glob", json!({"path": "", "pattern": "*.md", "hidden": true}));
        assert_eq!(paths_of(&r, "paths"), vec![".secret.md", "a.md", "notes/deep/b.md"]);

        // a slash keeps the match relative to the searched folder
        let r = ok(&f.root, "glob", json!({"path": "notes", "pattern": "**/*.md"}));
        assert_eq!(paths_of(&r, "paths"), vec!["notes/deep/b.md"]);

        let r = ok(&f.root, "glob", json!({"path": "", "pattern": "*", "maxResults": 1}));
        assert_eq!(r["paths"].as_array().unwrap().len(), 1);
        assert_eq!(r["truncated"], true);

        assert_eq!(code(&f.root, "glob", json!({"path": "", "pattern": ""})), "invalid_args");
    }

    #[test]
    fn write_takes_bytes_or_text_and_leaves_no_temp_file() {
        let f = fixture();
        ok(&f.root, "write", json!({"path": "t.txt", "content": "text"}));
        ok(&f.root, "write", json!({"path": "b.bin", "data": {"$bytes": STANDARD.encode([0u8, 255, 1])}}));
        assert_eq!(fs::read_to_string(f.root.join("t.txt")).unwrap(), "text");
        assert_eq!(fs::read(f.root.join("b.bin")).unwrap(), vec![0u8, 255, 1]);
        ok(&f.root, "write", json!({"path": "t.txt", "content": "again"}));
        assert_eq!(fs::read_to_string(f.root.join("t.txt")).unwrap(), "again");

        assert_eq!(
            code(&f.root, "write", json!({"path": "x", "data": {"$bytes": "AA=="}, "content": "x"})),
            "invalid_args"
        );
        assert_eq!(code(&f.root, "write", json!({"path": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "write", json!({"path": "x", "data": {"$bytes": "%%%"}})), "invalid_args");
        assert_eq!(code(&f.root, "write", json!({"path": "missing/x.txt", "content": "x"})), "failed");

        // writing over a folder fails and removes its temp file
        fs::create_dir(f.root.join("sub")).unwrap();
        assert_eq!(code(&f.root, "write", json!({"path": "sub", "content": "x"})), "failed");
        let mut names: Vec<String> = fs::read_dir(&f.root)
            .unwrap()
            .map(|e| e.unwrap().file_name().to_string_lossy().into_owned())
            .collect();
        names.sort();
        assert_eq!(names, vec!["b.bin", "sub", "t.txt"]);
    }

    #[test]
    fn edit_replaces_one_unique_match_or_all_with_replace_all() {
        let f = fixture();
        fs::write(f.root.join("e.txt"), "a b a\nc").unwrap();
        assert_eq!(code(&f.root, "edit", json!({"path": "e.txt", "oldText": "a", "newText": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "edit", json!({"path": "e.txt", "oldText": "zz", "newText": "x"})), "invalid_args");
        assert_eq!(code(&f.root, "edit", json!({"path": "e.txt", "oldText": "", "newText": "x"})), "invalid_args");
        assert_eq!(
            ok(&f.root, "edit", json!({"path": "e.txt", "oldText": "c", "newText": "d"})),
            json!({"replacements": 1})
        );
        assert_eq!(
            ok(&f.root, "edit", json!({"path": "e.txt", "oldText": "a", "newText": "x", "replaceAll": true})),
            json!({"replacements": 2})
        );
        assert_eq!(fs::read_to_string(f.root.join("e.txt")).unwrap(), "x b x\nd");

        fs::write(f.root.join("bin"), [0xffu8, 0xfe]).unwrap();
        assert_eq!(code(&f.root, "edit", json!({"path": "bin", "oldText": "a", "newText": "b"})), "invalid_args");
    }

    #[test]
    fn append_creates_the_file_then_adds_to_it() {
        let f = fixture();
        ok(&f.root, "append", json!({"path": "log.txt", "content": "a"}));
        ok(&f.root, "append", json!({"path": "log.txt", "content": "b"}));
        assert_eq!(fs::read_to_string(f.root.join("log.txt")).unwrap(), "ab");
        assert_eq!(code(&f.root, "append", json!({"path": "nodir/log.txt", "content": "x"})), "failed");
    }

    #[test]
    fn mkdir_creates_one_level_and_refuses_an_existing_name() {
        let f = fixture();
        ok(&f.root, "mkdir", json!({"path": "d"}));
        assert!(f.root.join("d").is_dir());
        assert_eq!(code(&f.root, "mkdir", json!({"path": "d"})), "invalid_args");
        assert_eq!(code(&f.root, "mkdir", json!({"path": "x/y"})), "failed");
    }

    #[test]
    fn copy_copies_files_and_folders_but_never_into_itself() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "file").unwrap();
        fs::create_dir(f.root.join("d")).unwrap();
        fs::write(f.root.join("d/inner.txt"), "inner").unwrap();
        ok(&f.root, "copy", json!({"from": "a.txt", "to": "b.txt"}));
        assert_eq!(fs::read_to_string(f.root.join("b.txt")).unwrap(), "file");
        ok(&f.root, "copy", json!({"from": "d", "to": "d2"}));
        assert_eq!(fs::read_to_string(f.root.join("d2/inner.txt")).unwrap(), "inner");
        assert_eq!(code(&f.root, "copy", json!({"from": "a.txt", "to": "b.txt"})), "invalid_args");
        assert_eq!(code(&f.root, "copy", json!({"from": "d", "to": "d/inside"})), "invalid_args");
        assert_eq!(code(&f.root, "copy", json!({"from": "missing", "to": "x"})), "failed");
    }

    #[test]
    fn move_moves_into_folders_and_refuses_existing_targets() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "file").unwrap();
        fs::create_dir(f.root.join("sub")).unwrap();
        ok(&f.root, "move", json!({"from": "a.txt", "to": "sub/a.txt"}));
        assert!(!f.root.join("a.txt").exists());
        assert_eq!(fs::read_to_string(f.root.join("sub/a.txt")).unwrap(), "file");
        fs::write(f.root.join("a.txt"), "again").unwrap();
        assert_eq!(code(&f.root, "move", json!({"from": "a.txt", "to": "sub/a.txt"})), "invalid_args");
        assert_eq!(code(&f.root, "move", json!({"from": "missing", "to": "x"})), "failed");
        assert_eq!(code(&f.root, "move", json!({"from": "sub", "to": "sub/inside"})), "invalid_args");
    }

    #[test]
    fn rename_takes_one_plain_name() {
        let f = fixture();
        fs::write(f.root.join("a.txt"), "x").unwrap();
        ok(&f.root, "rename", json!({"path": "a.txt", "name": "b.txt"}));
        assert!(f.root.join("b.txt").exists());
        for bad in ["", ".", "..", "x/y"] {
            assert_eq!(code(&f.root, "rename", json!({"path": "b.txt", "name": bad})), "invalid_args", "{bad:?}");
        }
        fs::write(f.root.join("c.txt"), "y").unwrap();
        assert_eq!(code(&f.root, "rename", json!({"path": "b.txt", "name": "c.txt"})), "invalid_args");
    }

    #[test]
    fn delete_target_refuses_missing_entries() {
        let f = fixture();
        assert_eq!(delete_target(&f.root, "missing").unwrap_err().code, "failed");
        assert_eq!(delete_target(&f.root, "../outside/secret.txt").unwrap_err().code, "not_granted");
    }

    #[test]
    fn save_name_uses_the_last_segment() {
        assert_eq!(save_name("docs/report.pdf").unwrap(), "report.pdf");
        assert_eq!(save_name("a\\b.txt").unwrap(), "b.txt");
        assert_eq!(save_name("dir/").unwrap_err().code, "invalid_args");
        assert_eq!(save_name("..").unwrap_err().code, "invalid_args");
    }

    #[test]
    fn unknown_methods_are_unsupported() {
        let f = fixture();
        assert_eq!(code(&f.root, "share", json!({})), "unsupported");
    }

    #[test]
    fn io_failures_do_not_name_the_absolute_path() {
        let f = fixture();
        let e = run(&f.root, "write", &args(json!({"path": "nodir/x.txt", "content": "x"}))).unwrap_err();
        assert_eq!(e.code, "failed");
        assert!(!e.message.contains(f.root.to_string_lossy().as_ref()));
    }

    /// With files.all the root is the home folder: everything but Library and the hidden entries at its top.
    #[test]
    fn barebones_own_folder_is_not_picked() {
        let f = fixture();
        let data = f.root.join("Library/Barebone");
        fs::create_dir_all(&data).unwrap();
        HOME.with(|h| *h.borrow_mut() = Some(f.root.clone()));
        assert!(reaches(&data, &data) && reaches(&f.root.join("Library"), &data));
        assert!(!reaches(&f.root, &data) && !reaches(&f.root.join("Documents"), &data));
    }

    #[test]
    fn home_keeps_library_and_hidden_entries_out() {
        let f = fixture();
        for dir in ["Applications", "Library", ".ssh", "Documents", "Documents/app", "Documents/app/.git"] {
            fs::create_dir(f.root.join(dir)).unwrap();
        }
        for file in ["Library/grants.json", ".ssh/id", ".zshrc", "Documents/a.txt", "Documents/app/.git/config"] {
            fs::write(f.root.join(file), "text").unwrap();
        }
        symlink(f.root.join("Library"), f.root.join("lib")).unwrap();
        symlink(f.root.join(".zshrc"), f.root.join("rc")).unwrap();
        // Linux folders are case-sensitive: a lower-case "library" is a folder of its own, and it is kept out too.
        #[cfg(target_os = "linux")]
        {
            fs::create_dir(f.root.join("library")).unwrap();
            fs::write(f.root.join("library/grants.json"), "text").unwrap();
        }
        HOME.with(|h| *h.borrow_mut() = Some(f.root.clone()));

        for path in ["Applications/x", "Library/grants.json", "library/grants.json", ".ssh/id", ".zshrc", "lib/grants.json", "rc"] {
            assert_eq!(code(&f.root, "read", json!({ "path": path })), "not_granted", "{path}");
            assert_eq!(code(&f.root, "write", json!({ "path": path, "content": "x" })), "not_granted", "{path}");
        }
        for path in ["Library", "LIBRARY", ".ssh", ".new"] {
            assert_eq!(code(&f.root, "mkdir", json!({ "path": path })), "not_granted", "{path}");
            assert_eq!(code(&f.root, "delete", json!({ "path": path })), "not_granted", "{path}");
            assert_eq!(code(&f.root, "listDir", json!({ "path": path })), "not_granted", "{path}");
            assert_eq!(code(&f.root, "move", json!({ "from": "Documents/a.txt", "to": path })), "not_granted", "{path}");
            assert_eq!(code(&f.root, "copy", json!({ "from": path, "to": "Documents/copy" })), "not_granted", "{path}");
        }
        assert_eq!(code(&f.root, "rename", json!({ "path": "Documents", "name": ".zprofile" })), "not_granted");

        let names = ok(&f.root, "listDir", json!({ "path": "" }));
        assert_eq!(names.as_array().unwrap().iter().map(|n| n["name"].as_str().unwrap()).collect::<Vec<_>>(), ["Documents"]);
        let found = ok(&f.root, "glob", json!({ "path": "", "pattern": "**/*", "hidden": true }));
        let mut paths: Vec<_> = found["paths"].as_array().unwrap().iter().map(|p| p.as_str().unwrap()).collect();
        paths.sort();
        assert_eq!(paths, ["Documents/a.txt", "Documents/app/.git/config"]);
        ok(&f.root, "write", json!({ "path": "Documents/app/.env", "content": "x" }));

        // A folder the user picked inside Library works, and one above home keeps home's rule.
        assert_eq!(ok(&f.root.join("Library"), "stat", json!({ "path": "grants.json" }))["exists"], true);
        let above = f.root.parent().unwrap();
        assert_eq!(code(above, "read", json!({ "path": "granted/.zshrc" })), "not_granted");
        assert_eq!(code(above, "grep", json!({ "path": "granted/Library", "pattern": "text" })), "not_granted");
        let above = ok(above, "grep", json!({ "path": "", "pattern": "text", "hidden": true }));
        assert_eq!(above["matches"].as_array().unwrap().len(), 2);
    }
    #[cfg(target_os = "linux")]
    #[test]
    fn linux_keeps_snap_and_every_hidden_entry_out_of_home() {
        let f = fixture();
        let home = f.root.clone();
        let inside = [
            "snap/firefox/x", "Snap/x", ".config/x", ".local/share/Barebone/grants.json", ".ssh/id", "Library",
        ];
        for path in inside {
            assert!(private_in(&home, &home.join(path), Some(&home), &[]), "{path}");
        }
        for path in ["Documents/snapshots", "snapshot.txt", "Downloads/.env"] {
            assert!(!private_in(&home, &home.join(path), Some(&home), &[]), "{path}");
        }
    }

    #[test]
    fn barebone_data_folder_is_kept_out_wherever_it_is() {
        let f = fixture();
        let home = f.root.clone();
        // a data folder in a visible folder, set by BAREBONE_DATA_DIR or XDG_DATA_HOME
        let data = vec![home.join("Notes/bb-data")];
        for path in ["Notes/bb-data", "Notes/bb-data/grants.json", "NOTES/BB-DATA/audit.jsonl"] {
            assert!(private_in(&home, &home.join(path), Some(&home), &data), "{path}");
        }
        assert!(!private_in(&home, &home.join("Notes/other.txt"), Some(&home), &data));
        // the folder is refused even when the root is not home (a picked folder above it)
        assert!(private_in(&home.join("Notes"), &home.join("Notes/bb-data/x"), Some(&home), &data));
        assert!(private_in(&data[0], &data[0].join("grants.json"), Some(&home), &data));
        // The Agent works on its apps in there: from their own folder nothing is hidden.
        let app = data[0].join("local/notes");
        assert!(!private_in(&app, &app.join("index.html"), Some(&home), &data));
    }

    #[test]
    fn the_agent_sees_its_apps_in_the_data_folder() {
        let f = fixture();
        let app = f.root.join(".local/share/barebone/local/notes");
        fs::create_dir_all(&app).unwrap();
        fs::write(app.join("index.html"), "x").unwrap();
        assert_eq!(collect(&app, false).0.len(), 1);
    }

    #[test]
    fn data_dirs_lists_the_xdg_and_mac_folders_inside_home() {
        let f = fixture();
        let dirs = data_dirs(&f.root);
        assert!(dirs.contains(&f.root.join(".local/share/Barebone")));
        assert!(dirs.contains(&f.root.join(".local/share/barebone")));
        assert!(dirs.contains(&f.root.join("Library/Application Support/Barebone")));
    }

    #[test]
    fn file_uri_percent_encodes_everything_but_plain_path_bytes() {
        #[cfg(target_os = "linux")]
        assert_eq!(file_uri(Path::new("/tmp/a b%\n~é.txt")), "file:///tmp/a%20b%25%0A~%C3%A9.txt");
    }

    #[test]
    fn a_failed_trash_is_an_error_and_removes_nothing() {
        let f = fixture();
        assert_eq!(trash_path(&f.root.join("missing")).unwrap_err().code, "failed");
        assert!(f.outside.join("secret.txt").exists());
    }
}
