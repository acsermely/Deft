//! media.* on Linux. There is no photo library here, so this reads the user's XDG Pictures and Videos folders, newest
//! first. Hidden entries and links are skipped, the walk is bounded, and a file counts only when its content matches
//! its kind, not only its name. An id names a file by its path under the folder; each use checks the path again.
use super::MAX_READ;
use crate::{
    modules::wire,
    types::{BridgeError, Outcome},
};
use gtk::{gdk_pixbuf::Pixbuf, glib};
use serde_json::json;
use std::{
    fs,
    io::Read,
    path::{Component, Path, PathBuf},
    time::UNIX_EPOCH,
};

const WALK_DEPTH: usize = 8;
/// Directory entries looked at per query.
const WALK_ENTRIES: usize = 20_000;
/// Files whose content is checked per query.
const SNIFF_MAX: usize = 2_000;
const IMAGE_EXTENSIONS: [&str; 9] = ["png", "jpg", "jpeg", "gif", "webp", "heic", "tif", "tiff", "bmp"];
const VIDEO_EXTENSIONS: [&str; 4] = ["mp4", "m4v", "mov", "webm"];
/// The longest id the page can send.
const ID_MAX: usize = 4096;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Kind {
    Images,
    Video,
}

impl Kind {
    fn prefix(self) -> &'static str {
        match self {
            Kind::Images => "img:",
            Kind::Video => "vid:",
        }
    }

    fn extensions(self) -> &'static [&'static str] {
        match self {
            Kind::Images => &IMAGE_EXTENSIONS,
            Kind::Video => &VIDEO_EXTENSIONS,
        }
    }

    fn of_mime(self, mime: &str) -> bool {
        match self {
            Kind::Images => mime.starts_with("image/"),
            Kind::Video => mime.starts_with("video/"),
        }
    }
}

/// The folder of a kind, or None when XDG has none: an unset folder is the home folder itself, which is not one.
fn root_of(kind: Kind) -> Option<PathBuf> {
    let folder = match kind {
        Kind::Images => glib::UserDirectory::Pictures,
        Kind::Video => glib::UserDirectory::Videos,
    };
    let path = glib::user_special_dir(folder)?;
    let home = glib::home_dir();
    if path == home || !path.is_dir() {
        return None;
    }
    let root = fs::canonicalize(path).ok()?;
    (root != fs::canonicalize(&home).ok()?).then_some(root)
}

pub fn query(kind: &str, since: Option<i64>, limit: usize, offset: usize) -> Outcome {
    let kind = kind_of(kind)?;
    let Some(root) = root_of(kind) else { return Ok(json!([])) };
    query_in(&root, kind, since, limit, offset)
}

/// The listing of one folder. Tests pass their own folder here.
fn query_in(root: &Path, kind: Kind, since: Option<i64>, limit: usize, offset: usize) -> Outcome {
    let mut found = Vec::new();
    let mut budget = WALK_ENTRIES;
    walk(root, root, 0, &mut budget, kind, &mut found);
    found.sort_by_key(|f| std::cmp::Reverse(f.modified));
    let mut rows = Vec::new();
    let mut matched = 0;
    // Newest first, and the content of at most SNIFF_MAX files is read.
    for file in found.into_iter().take(SNIFF_MAX) {
        if since.is_some_and(|since| file.modified < since) || rows.len() == limit {
            break;
        }
        let Some(mime) = sniff(&file.path).filter(|m| kind.of_mime(m)) else { continue };
        matched += 1;
        if matched <= offset {
            continue;
        }
        let name = file.rel.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let mut row = json!({
            "id": id_of(kind, &file.rel),
            "name": name,
            "mime": mime,
            "size": file.size,
            "dateTaken": file.modified,
        });
        if kind == Kind::Images {
            if let Some((_, width, height)) = Pixbuf::file_info(&file.path) {
                row["width"] = json!(width);
                row["height"] = json!(height);
            }
        }
        rows.push(row);
    }
    Ok(json!(rows))
}

fn kind_of(kind: &str) -> Result<Kind, BridgeError> {
    match kind {
        "images" => Ok(Kind::Images),
        "video" => Ok(Kind::Video),
        _ => Err(BridgeError::new("invalid_args", "kind must be images or video")),
    }
}

/// A file the walk found, by its extension: its path under the root, when it changed, and its size.
struct Found {
    rel: PathBuf,
    path: PathBuf,
    modified: i64,
    size: u64,
}

/// Collects the files of the folder, skipping hidden names and links, to a bounded depth and entry count.
fn walk(root: &Path, dir: &Path, depth: usize, budget: &mut usize, kind: Kind, out: &mut Vec<Found>) {
    if depth > WALK_DEPTH {
        return;
    }
    let Ok(entries) = fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        if *budget == 0 {
            return;
        }
        *budget -= 1;
        let path = entry.path();
        if entry.file_name().to_string_lossy().starts_with('.') {
            continue;
        }
        // symlink_metadata does not follow a link, so a link (even one into the folder) is never walked or read.
        let Ok(meta) = fs::symlink_metadata(&path) else { continue };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            walk(root, &path, depth + 1, budget, kind, out);
        } else if meta.is_file() && has_extension(&path, kind.extensions()) {
            let Ok(rel) = path.strip_prefix(root) else { continue };
            let modified = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map_or(0, |d| d.as_millis() as i64);
            out.push(Found { rel: rel.to_path_buf(), path: path.clone(), modified, size: meta.len() });
        }
    }
}

fn has_extension(path: &Path, list: &[&str]) -> bool {
    path.extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| list.contains(&e.to_ascii_lowercase().as_str()))
}

/// The kind of a file from its first bytes: a MIME type, or None for anything else.
fn sniff(path: &Path) -> Option<&'static str> {
    let mut head = [0u8; 16];
    let read = fs::File::open(path).ok()?.read(&mut head).ok()?;
    sniff_bytes(&head[..read])
}

fn sniff_bytes(head: &[u8]) -> Option<&'static str> {
    let starts = |magic: &[u8]| head.starts_with(magic);
    if starts(b"\x89PNG") {
        Some("image/png")
    } else if starts(b"\xff\xd8\xff") {
        Some("image/jpeg")
    } else if starts(b"GIF8") {
        Some("image/gif")
    } else if starts(b"BM") {
        Some("image/bmp")
    } else if starts(b"II*\0") || starts(b"MM\0*") {
        Some("image/tiff")
    } else if starts(b"RIFF") && head.get(8..12) == Some(b"WEBP") {
        Some("image/webp")
    } else if starts(b"\x1a\x45\xdf\xa3") {
        Some("video/webm")
    } else if head.get(4..8) == Some(b"ftyp") {
        match head.get(8..12)? {
            b"heic" | b"heix" | b"mif1" | b"msf1" => Some("image/heic"),
            b"qt  " => Some("video/quicktime"),
            b"M4A " | b"M4B " => None,
            _ => Some("video/mp4"),
        }
    } else {
        None
    }
}

/// The id of a file: its kind and its path under the folder, in hex. Opaque to the page.
fn id_of(kind: Kind, rel: &Path) -> String {
    let hex: String = rel.to_string_lossy().bytes().map(|b| format!("{b:02x}")).collect();
    format!("{}{hex}", kind.prefix())
}

/// The file an id names, checked again now: a path that leaves the folder, a hidden entry, a link or a file whose
/// content does not match its kind is refused.
fn resolve(id: &str) -> Result<(Kind, PathBuf, &'static str), BridgeError> {
    let bad = || BridgeError::new("invalid_args", "No item with that id");
    if id.len() > ID_MAX {
        return Err(bad());
    }
    let (kind, hex) = if let Some(hex) = id.strip_prefix(Kind::Images.prefix()) {
        (Kind::Images, hex)
    } else if let Some(hex) = id.strip_prefix(Kind::Video.prefix()) {
        (Kind::Video, hex)
    } else {
        return Err(bad());
    };
    let rel = String::from_utf8(unhex(hex).ok_or_else(bad)?).map_err(|_| bad())?;
    let rel = PathBuf::from(rel);
    let plain = rel.components().all(|c| matches!(c, Component::Normal(name) if !name.to_string_lossy().starts_with('.')));
    if !plain || rel.as_os_str().is_empty() {
        return Err(bad());
    }
    let root = root_of(kind).ok_or_else(bad)?;
    let path = fs::canonicalize(root.join(&rel)).map_err(|_| bad())?;
    if !path.starts_with(&root) || !fs::metadata(&path).is_ok_and(|m| m.is_file()) {
        return Err(bad());
    }
    let mime = sniff(&path).filter(|m| kind.of_mime(m)).ok_or_else(bad)?;
    Ok((kind, path, mime))
}

fn unhex(hex: &str) -> Option<Vec<u8>> {
    if hex.len() % 2 == 1 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).ok()).collect()
}

/// The most pixels a picture may have to get a thumbnail: 100 megapixels decode to about 400 MB.
const MAX_PIXELS: i64 = 100_000_000;

pub fn thumbnail(id: &str, size: f64) -> Outcome {
    let (kind, path, _) = resolve(id)?;
    let size = size as i32;
    let picture = match kind {
        Kind::Images => {
            // The header gives the size without decoding, so a huge picture is refused before it takes the memory.
            let (width, height) = Pixbuf::file_info(&path)
                .map(|(_, w, h)| (i64::from(w), i64::from(h)))
                .ok_or_else(|| BridgeError::new("failed", "The picture could not be read"))?;
            if width * height > MAX_PIXELS {
                return Err(BridgeError::new("failed", "The picture is too large to make a thumbnail of"));
            }
            Pixbuf::from_file_at_scale(&path, size, size, true)
                .map_err(|_| BridgeError::new("failed", "The picture could not be read"))?
        }
        Kind::Video => cached_video_thumbnail(&path, size)?,
    };
    let picture = picture.apply_embedded_orientation().unwrap_or(picture);
    Ok(json!({ "data": wire(&square_jpeg(&picture)?) }))
}

/// The freedesktop thumbnail of a video, when a file manager or a thumbnailer made one: the cache is named by the MD5 of
/// the file's URI. Nothing is generated here.
fn cached_video_thumbnail(path: &Path, size: i32) -> Result<Pixbuf, BridgeError> {
    let unavailable = || BridgeError::new("unavailable", "There is no thumbnail for this video yet");
    let uri = glib::filename_to_uri(path, None).map_err(|_| unavailable())?;
    let mut checksum = glib::Checksum::new(glib::ChecksumType::Md5).ok_or_else(unavailable)?;
    checksum.update(uri.as_bytes());
    let name = format!("{}.png", checksum.string().ok_or_else(unavailable)?);
    let cache = glib::user_cache_dir().join("thumbnails");
    // The sizes of the freedesktop spec: normal is 128 pixels, large 256, the x-large and xx-large are bigger.
    let sizes: &[&str] = if size <= 128 {
        &["normal", "large", "x-large", "xx-large"]
    } else {
        &["large", "x-large", "xx-large", "normal"]
    };
    let file = sizes
        .iter()
        .map(|dir| cache.join(dir).join(&name))
        .find(|p| p.is_file())
        .ok_or_else(unavailable)?;
    Pixbuf::from_file(&file).map_err(|_| unavailable())
}

/// The picture cut to a square, as a JPEG.
fn square_jpeg(picture: &Pixbuf) -> Result<Vec<u8>, BridgeError> {
    let side = picture.width().min(picture.height());
    let square = picture.new_subpixbuf((picture.width() - side) / 2, (picture.height() - side) / 2, side, side);
    square
        .save_to_bufferv("jpeg", &[])
        .map_err(|_| BridgeError::new("failed", "The thumbnail could not be made"))
}

pub fn read(id: &str) -> Outcome {
    let (_, path, mime) = resolve(id)?;
    let big = || BridgeError::new("invalid_args", "too large; use files.* for big files");
    let meta = fs::metadata(&path).map_err(|_| BridgeError::new("failed", "could not read the item"))?;
    if meta.len() > MAX_READ as u64 {
        return Err(big());
    }
    let mut bytes = Vec::new();
    fs::File::open(&path)
        .and_then(|f| f.take(MAX_READ as u64 + 1).read_to_end(&mut bytes))
        .map_err(|_| BridgeError::new("failed", "could not read the item"))?;
    if bytes.len() > MAX_READ {
        return Err(big());
    }
    Ok(json!({ "data": wire(&bytes), "mime": mime }))
}

pub fn allowed() -> Result<(), BridgeError> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A scratch folder with a picture (really a PNG), a text file named as a picture, a hidden picture and a
    /// subfolder picture.
    fn folder() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        let png = [b"\x89PNG\r\n\x1a\n".as_slice(), &[0u8; 8]].concat();
        fs::write(dir.path().join("a.png"), &png).unwrap();
        fs::write(dir.path().join("fake.jpg"), b"just text").unwrap();
        fs::write(dir.path().join(".hidden.png"), &png).unwrap();
        fs::create_dir(dir.path().join("sub")).unwrap();
        fs::write(dir.path().join("sub/b.png"), &png).unwrap();
        fs::create_dir(dir.path().join(".cache")).unwrap();
        fs::write(dir.path().join(".cache/c.png"), &png).unwrap();
        dir
    }

    #[test]
    fn lists_only_real_pictures_outside_hidden_folders() {
        let dir = folder();
        let root = fs::canonicalize(dir.path()).unwrap();
        let rows = query_in(&root, Kind::Images, None, 100, 0).unwrap();
        let names: Vec<&str> = rows.as_array().unwrap().iter().map(|r| r["name"].as_str().unwrap()).collect();
        assert_eq!(names.len(), 2, "{names:?}");
        assert!(names.contains(&"a.png") && names.contains(&"b.png"));
        assert_eq!(rows[0]["mime"], "image/png");
    }

    #[test]
    fn paging_and_ids() {
        let dir = folder();
        let root = fs::canonicalize(dir.path()).unwrap();
        let first = query_in(&root, Kind::Images, None, 1, 0).unwrap();
        let second = query_in(&root, Kind::Images, None, 1, 1).unwrap();
        assert_eq!(first.as_array().unwrap().len(), 1);
        assert_ne!(first[0]["id"], second[0]["id"]);
        let id = first[0]["id"].as_str().unwrap();
        assert!(id.starts_with("img:"));
        assert!(!id.contains("a.png"), "ids are opaque");
    }

    #[test]
    fn ids_are_checked_on_use() {
        assert!(resolve("img:zz").is_err());
        assert!(resolve("vid:").is_err());
        assert!(resolve("photo").is_err());
        // A path that climbs out of the folder is refused before anything is read.
        let escape = id_of(Kind::Images, Path::new("../etc/passwd"));
        assert_eq!(resolve(&escape).unwrap_err().code, "invalid_args");
        let hidden = id_of(Kind::Images, Path::new(".ssh/id_ed25519"));
        assert_eq!(resolve(&hidden).unwrap_err().code, "invalid_args");
    }

    #[test]
    fn sniffs_content() {
        assert_eq!(sniff_bytes(b"\x89PNG\r\n\x1a\n"), Some("image/png"));
        assert_eq!(sniff_bytes(b"\xff\xd8\xff\xe0"), Some("image/jpeg"));
        assert_eq!(sniff_bytes(b"RIFF\0\0\0\0WEBPVP8 "), Some("image/webp"));
        assert_eq!(sniff_bytes(b"\0\0\0\x18ftypheic"), Some("image/heic"));
        assert_eq!(sniff_bytes(b"\0\0\0\x18ftypisom"), Some("video/mp4"));
        assert_eq!(sniff_bytes(b"\0\0\0\x14ftypM4A "), None);
        assert_eq!(sniff_bytes(b"just text"), None);
    }

    #[test]
    fn hex_round_trips() {
        assert_eq!(unhex("2f61"), Some(b"/a".to_vec()));
        assert_eq!(unhex("2"), None);
        assert_eq!(unhex("zz"), None);
    }

    /// The thumbnail's core on a real picture: a 40 by 20 PNG becomes a 20 by 20 square JPEG.
    #[test]
    fn thumbnails_are_square_jpegs() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("wide.png");
        let picture = Pixbuf::new(gtk::gdk_pixbuf::Colorspace::Rgb, false, 8, 40, 20).unwrap();
        picture.savev(&path, "png", &[]).unwrap();
        let scaled = Pixbuf::from_file_at_scale(&path, 64, 64, true).unwrap();
        let jpeg = square_jpeg(&scaled).unwrap();
        assert!(jpeg.starts_with(&[0xff, 0xd8, 0xff]));
        let back = Pixbuf::from_stream(&gtk::gio::MemoryInputStream::from_bytes(&glib::Bytes::from(&jpeg)), gtk::gio::Cancellable::NONE).unwrap();
        assert_eq!(back.width(), back.height());
        assert_eq!(back.width(), 32);
    }
}
