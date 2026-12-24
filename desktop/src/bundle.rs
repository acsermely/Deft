//! Portable apps: an Agent-made app's folder as a `.barebone` file, and back. The file is an ordinary ZIP archive whose
//! entries are the folder's files at its root, with `/` separators and `manifest.json` first. Nothing else is in it:
//! the manifest's `"barebone": 1` is the format version. Saved data and permissions are never in it. This is the
//! format of the Android side, so a file made on one side opens on the other.
//!
//! A file is not signed. Import checks every entry as the app's own files are checked (`local::path`,
//! `local::check_size`) and the manifest as `local::parse` does with the catalog. It is all or nothing: the files are
//! unpacked into the data folder's `tmp`, and moved to `local/<slug>` only after the user has answered.
use crate::{
    local,
    registry::{self, Registry},
    types::App,
};
use serde_json::Value;
use std::{
    fs::{self, File},
    io::{BufReader, Read},
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};
use url::Url;
use zip::{write::SimpleFileOptions, CompressionMethod, ZipArchive, ZipWriter};

pub const MIME: &str = "application/vnd.barebone.app+zip";
pub const EXTENSION: &str = "barebone";
const MANIFEST: &str = "manifest.json";
/// Everything an app file may unpack to. Sizes in the ZIP headers are not trusted: the bytes are counted as they are read.
pub const MAX_TOTAL: u64 = 200 * 1024 * 1024;

/// The limits of an import; tests use smaller ones.
#[derive(Clone, Copy)]
struct Limits {
    files: usize,
    total: u64,
}

const LIMITS: Limits = Limits { files: local::MAX_FILES, total: MAX_TOTAL };

/// The `.barebone` file a command-line argument or a link names: a path (made absolute from `cwd`) or a `file://`
/// address, as macOS sends for a double-click. Any other address, and any file that does not end in `.barebone`, is not one (None).
pub fn file_of(raw: &str, cwd: &Path) -> Option<PathBuf> {
    let path = if raw.starts_with("file://") {
        Url::parse(raw).ok()?.to_file_path().ok()?
    } else if raw.contains("://") {
        return None;
    } else {
        cwd.join(raw)
    };
    (path.extension().and_then(|e| e.to_str()) == Some(EXTENSION)).then_some(path)
}

/// The slug an imported app gets: its manifest's `id` if the slug rules take it, else its name made into one.
pub fn slug_for(id: Option<&str>, name: &str) -> String {
    match id.and_then(|id| local::slug(id).ok()) {
        Some(slug) => slug,
        None => slug_from_name(name),
    }
}

/// The name lowercased, with each run of other characters made into one `-`, trimmed to 40 characters; `app` when
/// nothing is left or the slug rules refuse it (as for `home`).
fn slug_from_name(name: &str) -> String {
    let mut out = String::new();
    for c in name.to_lowercase().chars() {
        if c.is_ascii_lowercase() || c.is_ascii_digit() {
            out.push(c);
        } else if !out.ends_with('-') {
            out.push('-');
        }
    }
    let head: String = out.trim_matches('-').chars().take(40).collect();
    local::slug(head.trim_end_matches('-')).unwrap_or_else(|_| "app".into())
}

/// The first `<base>-2`, `<base>-3`, … that `taken` does not name, within 40 characters.
pub fn copy_slug(base: &str, taken: &dyn Fn(&str) -> bool) -> Option<String> {
    (2..1000).find_map(|n| {
        let suffix = format!("-{n}");
        let head: String = base.chars().take(40 - suffix.len()).collect();
        let candidate = format!("{}{suffix}", head.trim_end_matches('-'));
        local::slug(&candidate).ok().filter(|slug| !taken(slug))
    })
}

/// Whether an app of this slug is installed, or its folder is there.
pub fn taken(data_dir: &Path, registry: &Registry, slug: &str) -> bool {
    let id = registry::app_id(&format!("{}://{slug}/", local::SCHEME));
    local::folder(data_dir, slug).exists() || registry.get(&id).is_some()
}

/// An app file unpacked into the data folder's `tmp`, waiting for the user's answers.
pub struct Staged {
    /// The folder with the app's files.
    pub folder: PathBuf,
    /// The manifest as the file has it.
    pub manifest: String,
    /// The slug the file's app wants: before any copy or replacement.
    pub slug: String,
    /// The app as the manifest reads with that slug.
    pub app: App,
}

impl Staged {
    /// Removes the unpacked files; the answer was no.
    pub fn discard(&self) {
        let _ = fs::remove_dir_all(&self.folder);
    }
}

/// Reads and checks the app file at `file`, unpacking it into the data folder. Nothing is installed.
pub fn stage(file: &Path, data_dir: &Path, is_known: &dyn Fn(&str) -> bool) -> Result<Staged, String> {
    stage_with(file, data_dir, is_known, LIMITS)
}

fn stage_with(file: &Path, data_dir: &Path, is_known: &dyn Fn(&str) -> bool, limits: Limits) -> Result<Staged, String> {
    let folder = tmp_dir(data_dir)?.join(format!("import-{}-{}", std::process::id(), nanos()));
    fs::create_dir_all(&folder).map_err(|e| format!("{}: {e}", folder.display()))?;
    let staged = unpack(file, &folder, is_known, limits).and_then(|(manifest, slug)| {
        let app = local::parse(&manifest, &slug, is_known)?;
        Ok(Staged { folder: folder.clone(), manifest, slug, app })
    });
    if staged.is_err() {
        let _ = fs::remove_dir_all(&folder);
    }
    staged
}

fn unpack(file: &Path, folder: &Path, is_known: &dyn Fn(&str) -> bool, limits: Limits) -> Result<(String, String), String> {
    let source = File::open(file).map_err(|e| format!("{}: {e}", file.display()))?;
    let mut zip = ZipArchive::new(BufReader::new(source))
        .map_err(|_| "This is not a Barebone app file: it is not a ZIP archive.".to_string())?;
    // The reader keeps one entry per name, so the duplicates are counted in its central directory.
    if zip.has_duplicate_names() {
        return Err("A path appears twice in the file, so the file is refused.".into());
    }
    // Every entry is checked from its header before any is decompressed.
    let mut entries: Vec<(usize, String)> = Vec::new();
    for index in 0..zip.len() {
        let entry = zip.by_index_raw(index).map_err(|e| format!("The file is damaged: {e}"))?;
        if entry.is_dir() {
            continue;
        }
        let name = entry.name().map_err(|e| format!("The file is damaged: {e}"))?.to_string();
        if entry.encrypted() {
            return Err(format!("{name} is encrypted, which is not allowed."));
        }
        if entry.is_symlink() {
            return Err(format!("{name} is a link, which is not allowed."));
        }
        let path = app_path(&name)?;
        if entries.iter().any(|(_, seen)| *seen == path) {
            return Err(format!("{path} appears twice in the file, so the file is refused."));
        }
        entries.push((index, path));
        if entries.len() > limits.files {
            return Err(format!("The file has more than {} files, which is more than an app may have.", limits.files));
        }
    }
    if !entries.iter().any(|(_, path)| path == MANIFEST) {
        return Err("The file has no manifest.json at its root, so it is not an app.".into());
    }

    let mut total = 0u64;
    let mut manifest = Vec::new();
    for (index, path) in &entries {
        let mut entry = zip.by_index(*index).map_err(|e| format!("{path} could not be read: {e}"))?;
        let per_file = local::max_size(path);
        let room = limits.total - total;
        let limit = per_file.min(room);
        // One byte more than allowed, so that a file too large is seen as one.
        let mut bytes = Vec::new();
        entry
            .by_ref()
            .take(limit + 1)
            .read_to_end(&mut bytes)
            .map_err(|e| format!("{path} could not be read: {e}"))?;
        if bytes.len() as u64 > limit {
            return Err(if per_file <= room {
                local::check_size(path, bytes.len()).err().unwrap_or_default()
            } else {
                format!("The app is larger than {} bytes in all.", limits.total)
            });
        }
        total += bytes.len() as u64;
        let target = folder.join(path);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
        }
        fs::write(&target, &bytes).map_err(|e| format!("{}: {e}", target.display()))?;
        if path == MANIFEST {
            manifest = bytes;
        }
    }

    let text = String::from_utf8(manifest).map_err(|_| "manifest.json is not UTF-8 text.".to_string())?;
    let json: Value = serde_json::from_str(&text).map_err(|e| format!("manifest.json is not valid: {e}"))?;
    let slug = slug_for(
        json.get("id").and_then(Value::as_str),
        json.get("name").and_then(Value::as_str).unwrap_or(""),
    );
    local::parse(&text, &slug, is_known)?;
    Ok((text, slug))
}

/// The entry name as an app path: exactly the form `local::path` gives it, or the file is refused.
fn app_path(name: &str) -> Result<String, String> {
    match local::path(name) {
        Ok(path) if path == name => Ok(path),
        Ok(_) => Err(format!("{name} is not in its normal form, so the file is refused.")),
        Err(e) => Err(format!("{name} is not allowed: {e}.")),
    }
}

/// Moves the staged app to `local/<slug>`, which must be free.
pub fn place(staged: &Staged, data_dir: &Path, slug: &str) -> Result<(), String> {
    let live = local::folder(data_dir, slug);
    if live.exists() {
        return Err(format!("An app called {slug} already exists."));
    }
    move_into(&staged.folder, &live)
}

/// Puts the staged app in `local/<slug>` in place of the app that is there. Returns the old folder, now in `tmp` for
/// the caller to move away. If the new app cannot be put in place, the old one is back where it was.
pub fn replace(staged: &Staged, data_dir: &Path, slug: &str) -> Result<Option<PathBuf>, String> {
    let live = local::folder(data_dir, slug);
    if !live.exists() {
        move_into(&staged.folder, &live)?;
        return Ok(None);
    }
    let old = tmp_dir(data_dir)?.join(format!("replaced-{slug}-{}", nanos()));
    fs::rename(&live, &old).map_err(|e| format!("Could not move the old app aside: {e}"))?;
    if let Err(e) = move_into(&staged.folder, &live) {
        let _ = fs::rename(&old, &live);
        return Err(e);
    }
    Ok(Some(old))
}

fn move_into(from: &Path, to: &Path) -> Result<(), String> {
    if let Some(parent) = to.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
    }
    fs::rename(from, to).map_err(|e| format!("Could not put the app in place: {e}"))
}

fn tmp_dir(data_dir: &Path) -> Result<PathBuf, String> {
    let dir = data_dir.join("tmp");
    fs::create_dir_all(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    Ok(dir)
}

fn nanos() -> u128 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0)
}

/// Writes the app `slug` (its folder `folder`) to the file `out`, which must not exist unless `replace` says so. Only
/// the files the app may have are written, as import takes them: anything else in the folder is left out. A manifest
/// or a file that import would refuse is an error, not a left-out file. Returns how many files were written.
pub fn export(folder: &Path, slug: &str, out: &Path, replace: bool, is_known: &dyn Fn(&str) -> bool) -> Result<usize, String> {
    if !replace && out.exists() {
        return Err(format!("{} already exists, so nothing was written.", out.display()));
    }
    let files = collect(folder)?;
    let text = fs::read_to_string(folder.join(MANIFEST)).map_err(|e| format!("manifest.json: {e}"))?;
    local::parse(&text, slug, is_known).map_err(|e| format!("The app cannot be exported: {e}"))?;
    if files.len() > local::MAX_FILES {
        return Err(format!("The app has more than {} files.", local::MAX_FILES));
    }
    let mut total = 0u64;
    for (rel, path) in &files {
        let size = fs::metadata(path).map_err(|e| format!("{rel}: {e}"))?.len();
        local::check_size(rel, size as usize)?;
        total += size;
    }
    if total > MAX_TOTAL {
        return Err(format!("The app is larger than {MAX_TOTAL} bytes in all."));
    }

    // Written beside the target and renamed, so a failed export leaves no file that looks finished.
    let part = part_of(out);
    let file = File::options()
        .write(true)
        .create_new(true)
        .open(&part)
        .map_err(|e| format!("{}: {e}", part.display()))?;
    if let Err(e) = write_archive(file, &files) {
        let _ = fs::remove_file(&part);
        return Err(e);
    }
    if !replace && out.exists() {
        let _ = fs::remove_file(&part);
        return Err(format!("{} already exists, so nothing was written.", out.display()));
    }
    fs::rename(&part, out).map_err(|e| {
        let _ = fs::remove_file(&part);
        format!("{}: {e}", out.display())
    })?;
    Ok(files.len())
}

/// The files of the app folder that import accepts, the manifest first and then by path. Links, hidden entries and
/// anything else `local::path` refuses are not in it.
fn collect(folder: &Path) -> Result<Vec<(String, PathBuf)>, String> {
    let mut found = Vec::new();
    let mut dirs = vec![(folder.to_path_buf(), String::new())];
    while let Some((dir, prefix)) = dirs.pop() {
        let listing = fs::read_dir(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
        for entry in listing {
            let entry = entry.map_err(|e| format!("{}: {e}", dir.display()))?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let rel = if prefix.is_empty() { name.clone() } else { format!("{prefix}/{name}") };
            // file_type does not follow links: a link is never followed out of the folder.
            let kind = entry.file_type().map_err(|e| format!("{}: {e}", entry.path().display()))?;
            if kind.is_symlink() || name.starts_with('.') {
                continue;
            }
            if kind.is_dir() {
                dirs.push((entry.path(), rel));
            } else if kind.is_file() && local::path(&rel).ok().as_deref() == Some(rel.as_str()) {
                found.push((rel, entry.path()));
            }
        }
    }
    found.sort_by(|a, b| (a.0 != MANIFEST).cmp(&(b.0 != MANIFEST)).then_with(|| a.0.cmp(&b.0)));
    if found.first().map(|(rel, _)| rel.as_str()) != Some(MANIFEST) {
        return Err(format!("{} has no manifest.json, so it is not an app.", folder.display()));
    }
    Ok(found)
}

fn write_archive(file: File, files: &[(String, PathBuf)]) -> Result<(), String> {
    let mut zip = ZipWriter::new(file);
    for (rel, path) in files {
        let options = SimpleFileOptions::default()
            .compression_method(CompressionMethod::Deflated)
            .unix_permissions(0o644);
        zip.start_file(rel.as_str(), options).map_err(|e| format!("{rel}: {e}"))?;
        let mut source = File::open(path).map_err(|e| format!("{rel}: {e}"))?;
        std::io::copy(&mut source, &mut zip).map_err(|e| format!("{rel}: {e}"))?;
    }
    zip.finish().map(drop).map_err(|e| e.to_string())
}

fn part_of(out: &Path) -> PathBuf {
    let mut name = out.as_os_str().to_owned();
    name.push(".part");
    PathBuf::from(name)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Cursor, Write};

    const MANIFEST_TEXT: &str =
        r#"{"barebone":1,"name":"Notes","capabilities":[{"id":"clipboard.read","reason":"To paste your text"}]}"#;

    fn known(id: &str) -> bool {
        id == "clipboard.read"
    }

    fn options() -> SimpleFileOptions {
        SimpleFileOptions::default().compression_method(CompressionMethod::Deflated)
    }

    /// A ZIP with these entries, written by the zip crate (which refuses duplicate names, so those are made by hand).
    fn zip_of(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
        for (name, bytes) in entries {
            zip.start_file(*name, options()).unwrap();
            zip.write_all(bytes).unwrap();
        }
        zip.finish().unwrap().into_inner()
    }

    fn good_entries() -> Vec<(&'static str, Vec<u8>)> {
        vec![("manifest.json", MANIFEST_TEXT.as_bytes().to_vec()), ("index.html", b"<p>hi</p>".to_vec())]
    }

    fn as_refs<'a>(entries: &'a [(&'static str, Vec<u8>)]) -> Vec<(&'static str, &'a [u8])> {
        entries.iter().map(|(n, b)| (*n, b.as_slice())).collect()
    }

    /// Sets a bit of the general purpose flags, in every header with this signature.
    fn set_flag(mut bytes: Vec<u8>, signature: [u8; 4], offset: usize) -> Vec<u8> {
        let mut at = 0;
        while let Some(pos) = bytes[at..].windows(4).position(|w| w == signature) {
            let header = at + pos;
            bytes[header + offset] |= 1;
            at = header + 4;
        }
        bytes
    }

    fn refused(bytes: Vec<u8>, limits: Limits, expect: &str) {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("x.barebone");
        fs::write(&file, bytes).unwrap();
        let data = dir.path().join("data");
        let err = match stage_with(&file, &data, &known, limits) {
            Ok(_) => panic!("the file was accepted, expected {expect}"),
            Err(e) => e,
        };
        assert!(err.contains(expect), "{err}");
        // All or nothing: nothing is left in the data folder.
        assert!(fs::read_dir(data.join("tmp")).unwrap().next().is_none());
    }

    fn refused_default(bytes: Vec<u8>, expect: &str) {
        refused(bytes, LIMITS, expect);
    }

    #[test]
    fn a_folder_round_trips_byte_for_byte() {
        let work = tempfile::tempdir().unwrap();
        let data = tempfile::tempdir().unwrap();
        let folder = work.path().join("notes");
        fs::create_dir_all(folder.join("js")).unwrap();
        fs::create_dir_all(folder.join("img")).unwrap();
        fs::write(folder.join("manifest.json"), MANIFEST_TEXT).unwrap();
        fs::write(folder.join("index.html"), "<p>hi</p>").unwrap();
        fs::write(folder.join("js/app.js"), "console.log(1)").unwrap();
        let binary: Vec<u8> = (0..=255u8).cycle().take(70_000).collect();
        fs::write(folder.join("img/blob.png"), &binary).unwrap();
        // Left out: hidden files, and links that point outside the folder.
        fs::write(folder.join(".secret"), "no").unwrap();
        fs::write(work.path().join("outside.txt"), "no").unwrap();
        std::os::unix::fs::symlink(work.path().join("outside.txt"), folder.join("link.txt")).unwrap();

        let out = work.path().join("notes.barebone");
        assert_eq!(export(&folder, "notes", &out, false, &known).unwrap(), 4);
        assert!(export(&folder, "notes", &out, false, &known).is_err(), "an existing file is not replaced");

        let mut zip = ZipArchive::new(File::open(&out).unwrap()).unwrap();
        let first = zip.by_index_raw(0).unwrap().name().unwrap().to_string();
        assert_eq!(first, "manifest.json");

        let staged = stage(&out, data.path(), &known).unwrap();
        assert_eq!(staged.slug, "notes");
        assert_eq!(staged.app.name, "Notes");
        assert_eq!(fs::read(staged.folder.join("img/blob.png")).unwrap(), binary);
        assert_eq!(fs::read_to_string(staged.folder.join("js/app.js")).unwrap(), "console.log(1)");
        assert!(!staged.folder.join(".secret").exists() && !staged.folder.join("link.txt").exists());
        place(&staged, data.path(), &staged.slug).unwrap();
        assert!(local::folder(data.path(), "notes").join("index.html").is_file());
    }

    #[test]
    fn export_says_what_it_refuses() {
        let work = tempfile::tempdir().unwrap();
        let folder = work.path().join("pages");
        fs::create_dir_all(&folder).unwrap();
        fs::write(folder.join("index.html"), "<p>no manifest</p>").unwrap();
        let out = work.path().join("pages.barebone");
        let err = export(&folder, "pages", &out, false, &known).unwrap_err();
        assert!(err.contains("manifest.json"), "{err}");
        assert!(!out.exists() && !part_of(&out).exists());
    }

    #[test]
    fn refuses_what_is_not_a_zip() {
        refused_default(b"hello, not a zip".to_vec(), "not a ZIP archive");
    }

    #[test]
    fn refuses_paths_that_leave_the_app() {
        for (name, expect) in [("../evil.js", "../evil.js"), ("Index.html", "Index.html"), ("_barebone/v1/x.js", "_barebone")] {
            let mut entries = good_entries();
            entries.push((name, b"x".to_vec()));
            refused_default(zip_of(&as_refs(&entries)), expect);
        }
    }

    #[test]
    fn refuses_a_path_twice_even_where_a_reader_hides_it() {
        let mut bytes = zip_of(&[("a.js", b"one"), ("b.js", b"two"), ("manifest.json", MANIFEST_TEXT.as_bytes())]);
        // The same length, so the headers stay valid: both names become a.js.
        let pos: Vec<usize> = bytes.windows(4).enumerate().filter(|(_, w)| *w == b"b.js").map(|(i, _)| i).collect();
        assert_eq!(pos.len(), 2);
        bytes[pos[0]] = b'a';
        bytes[pos[1]] = b'a';
        refused_default(bytes, "appears twice");
    }

    #[test]
    fn refuses_links() {
        let mut bytes = Vec::new();
        {
            let mut zip = ZipWriter::new(Cursor::new(&mut bytes));
            zip.start_file("manifest.json", options()).unwrap();
            zip.write_all(MANIFEST_TEXT.as_bytes()).unwrap();
            zip.add_symlink("link.js", "manifest.json", options()).unwrap();
            zip.finish().unwrap();
        }
        refused_default(bytes, "link.js is a link");
    }

    #[test]
    fn refuses_encrypted_entries() {
        let bytes = zip_of(&as_refs(&good_entries()));
        let bytes = set_flag(bytes, [0x50, 0x4b, 0x03, 0x04], 6);
        let bytes = set_flag(bytes, [0x50, 0x4b, 0x01, 0x02], 8);
        refused_default(bytes, "encrypted");
    }

    #[test]
    fn refuses_a_file_without_a_root_manifest() {
        refused_default(zip_of(&[("index.html", b"<p>hi</p>"), ("sub/manifest.json", b"{}")]), "manifest.json");
    }

    #[test]
    fn refuses_too_many_files() {
        let limits = Limits { files: 2, total: MAX_TOTAL };
        refused(zip_of(&as_refs(&good_entries_plus("js/app.js"))), limits, "more than 2 files");
    }

    fn good_entries_plus(name: &'static str) -> Vec<(&'static str, Vec<u8>)> {
        let mut entries = good_entries();
        entries.push((name, b"x".to_vec()));
        entries
    }

    #[test]
    fn refuses_a_file_larger_than_its_type_allows_when_unpacked() {
        // Compresses to almost nothing: the size is counted as it is read, not from the header.
        let big = vec![0u8; local::max_size("big.js") as usize + 1];
        let mut entries = good_entries();
        entries.push(("big.js", big));
        refused_default(zip_of(&as_refs(&entries)), "larger than");
    }

    #[test]
    fn refuses_more_bytes_than_the_whole_app_may_have() {
        let limits = Limits { files: local::MAX_FILES, total: 10 };
        refused(zip_of(&as_refs(&good_entries())), limits, "larger than 10 bytes in all");
    }

    #[test]
    fn refuses_a_capability_the_catalog_does_not_know() {
        let manifest = r#"{"barebone":1,"name":"Notes","capabilities":[{"id":"nope.nothing","reason":"To do something"}]}"#;
        let mut entries = good_entries();
        entries[0].1 = manifest.as_bytes().to_vec();
        refused_default(zip_of(&as_refs(&entries)), "unknown capability");
    }

    #[test]
    fn slugs_come_from_the_id_then_the_name_then_app() {
        assert_eq!(slug_for(Some("my-notes"), "Whatever"), "my-notes");
        assert_eq!(slug_for(Some("My Notes"), "Café Notes!"), "caf-notes");
        assert_eq!(slug_for(Some("home"), "Notes"), "notes");
        assert_eq!(slug_for(None, "!!!"), "app");
        assert_eq!(slug_for(None, "Home"), "app");
        assert_eq!(slug_for(None, &"x".repeat(60)), "x".repeat(40));
    }

    #[test]
    fn copies_take_the_first_free_number_within_40_characters() {
        assert_eq!(copy_slug("notes", &|s| s == "notes-2").as_deref(), Some("notes-3"));
        let copy = copy_slug(&"a".repeat(40), &|_| false).unwrap();
        assert_eq!(copy.len(), 40);
        assert!(copy.ends_with("-2"));
    }

    #[test]
    fn replace_puts_the_old_folder_back_when_the_new_one_is_missing() {
        let data = tempfile::tempdir().unwrap();
        let live = local::folder(data.path(), "notes");
        fs::create_dir_all(&live).unwrap();
        fs::write(live.join("old.txt"), "old").unwrap();
        let staged = Staged {
            folder: data.path().join("tmp/missing"),
            manifest: MANIFEST_TEXT.into(),
            slug: "notes".into(),
            app: local::parse(MANIFEST_TEXT, "notes", &known).unwrap(),
        };
        assert!(replace(&staged, data.path(), "notes").is_err());
        assert_eq!(fs::read_to_string(live.join("old.txt")).unwrap(), "old");
    }

    #[test]
    fn replace_keeps_the_old_folder_aside() {
        let data = tempfile::tempdir().unwrap();
        let live = local::folder(data.path(), "notes");
        fs::create_dir_all(&live).unwrap();
        fs::write(live.join("old.txt"), "old").unwrap();
        let new = data.path().join("tmp/new");
        fs::create_dir_all(&new).unwrap();
        fs::write(new.join("new.txt"), "new").unwrap();
        let staged = Staged {
            folder: new,
            manifest: MANIFEST_TEXT.into(),
            slug: "notes".into(),
            app: local::parse(MANIFEST_TEXT, "notes", &known).unwrap(),
        };
        let old = replace(&staged, data.path(), "notes").unwrap().expect("the old folder");
        assert!(live.join("new.txt").is_file() && !live.join("old.txt").exists());
        assert_eq!(fs::read_to_string(old.join("old.txt")).unwrap(), "old");
    }

    #[test]
    fn file_arguments_and_links_are_read_as_files_only() {
        let cwd = Path::new("/work");
        assert_eq!(file_of("a.barebone", cwd), Some(PathBuf::from("/work/a.barebone")));
        assert_eq!(file_of("/x/b.barebone", cwd), Some(PathBuf::from("/x/b.barebone")));
        assert_eq!(file_of("file:///tmp/b%20c.barebone", cwd), Some(PathBuf::from("/tmp/b c.barebone")));
        assert_eq!(file_of("file:///tmp/a.zip", cwd), None);
        assert_eq!(file_of("a.zip", cwd), None);
        assert_eq!(file_of("https://x.example/a.barebone", cwd), None);
        assert_eq!(file_of("barebone://install?src=https%3A%2F%2Fx.example", cwd), None);
    }
}
