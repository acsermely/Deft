//! The macOS launchers: one Mac app per installed web app in `~/Applications/Barebone`, with its own Dock icon, name and place in Spotlight.
//! Each holds the launcher (../../launcher), a small program that loads Barebone's library from the data folder. The library
//! sees from the bundle which web app it is ([`own_app`]) and runs only that one, bridge included. Barebone.app installs,
//! updates and removes them.
//!
//! macOS ties the permissions the user gave a web app to its bundle's signature. So an update of Barebone replaces only
//! the library: a bundle is written again only when something in its Info.plist changes.
use crate::{registry, types::App, ui::clean};
use sha2::{Digest, Sha256};
use std::{
    collections::HashSet,
    fs,
    path::{Path, PathBuf},
    process::{Command, Stdio},
    sync::{Arc, Mutex},
    thread,
};

/// Starts the bundle id of every launcher. Only bundles that carry it are ever changed or removed.
const BUNDLE_ID: &str = "app.barebone.web.";
/// The program inside each bundle.
const PROGRAM: &str = "barebone";
/// Raise it when the launcher or its entitlements must change: each bundle is then written again, and macOS asks for
/// every permission again. It is a number and not a hash because two builds of the same launcher can differ.
const LAUNCHER: u32 = 1;
/// The key built into this build's launcher. It is in each Info.plist, so a build with another key renews the launchers;
/// the old ones would refuse its library.
const PUBLIC_KEY: &str = match option_env!("BAREBONE_PUBLIC_KEY") {
    Some(key) => key,
    None => "",
};
const LIBRARY: &str = "libbarebone.dylib";

/// The web app this process is, when it runs from that app's own bundle.
pub fn own_app() -> Option<String> {
    owner(&own_bundle()?)
}

fn own_bundle() -> Option<PathBuf> {
    let exe = std::env::current_exe().ok()?;
    Some(exe.ancestors().find(|p| p.extension().is_some_and(|e| e == "app"))?.to_path_buf())
}

/// From one web app's process: opens another installed one.
pub fn open_other(id: &str) -> Result<(), String> {
    let folder = own_bundle().and_then(|b| b.parent().map(Path::to_path_buf)).ok_or("Barebone's apps were moved")?;
    let entries = fs::read_dir(&folder).map_err(|e| e.to_string())?;
    let bundle = entries.flatten().map(|e| e.path()).find(|p| owner(p).as_deref() == Some(id));
    open(&bundle.ok_or("Start Barebone once, then try again")?, None)
}

/// From one web app's process: has Barebone.app ask to install `address`.
pub fn ask_install(address: &str) -> Result<(), String> {
    let link = url::Url::parse_with_params("barebone://install", [("src", address)]).map_err(|e| e.to_string())?;
    open_barebone(Some(link.as_str()))
}

/// From one web app's process: starts Barebone.app if it does not run.
pub fn open_barebone(link: Option<&str>) -> Result<(), String> {
    let barebone = fs::read_to_string(crate::cli::data_dir()?.join("lib/barebone-app")).map_err(|_| "Barebone.app was not found")?;
    open(Path::new(&barebone), link)
}

/// Opens `bundle`, with `link` if there is one. A bundle that already runs comes to the front.
fn open(bundle: &Path, link: Option<&str>) -> Result<(), String> {
    let mut open = Command::new("/usr/bin/open");
    // `open` starts apps without our environment; a separate data folder (tests) has to follow.
    if let Some(dir) = std::env::var_os("BAREBONE_DATA_DIR") {
        let mut pair = std::ffi::OsString::from("BAREBONE_DATA_DIR=");
        pair.push(dir);
        open.arg("--env").arg(pair);
    }
    run(open.arg("-a").arg(bundle).args(link))
}

fn run(command: &mut Command) -> Result<(), String> {
    let out = command.output().map_err(|e| e.to_string())?;
    if out.status.success() { Ok(()) } else { Err(String::from_utf8_lossy(&out.stderr).trim().to_string()) }
}

/// What every bundle needs from Barebone.app.
struct Source {
    bundle: PathBuf,
    /// Barebone.app's own reasons for the macOS permission questions, as Info.plist lines.
    usage: String,
}

impl Source {
    fn launcher(&self) -> PathBuf {
        self.bundle.join("Contents/Helpers/launcher")
    }

    fn entitlements(&self) -> PathBuf {
        self.bundle.join("Contents/Resources/launcher.entitlements")
    }
}

pub struct Launchers {
    folder: PathBuf,
    /// `lib` in the data folder: a folder for the library's build, `current` linking to it, and Barebone.app's path.
    lib: PathBuf,
    barebone: Source,
    /// One update at a time.
    busy: Mutex<()>,
}

impl Launchers {
    /// None in a web app's own process, when this process does not run from Barebone.app (`cargo run`), and with its own
    /// data folder but no `BAREBONE_APPS_DIR`. Without launchers, apps open in this process.
    pub fn new(data_dir: &Path) -> Option<Arc<Self>> {
        let bundle = own_bundle()?;
        if owner(&bundle).is_some() {
            return None;
        }
        let folder = match std::env::var_os("BAREBONE_APPS_DIR") {
            Some(dir) => PathBuf::from(dir),
            None if std::env::var_os("BAREBONE_DATA_DIR").is_some() => return None,
            None => PathBuf::from(std::env::var_os("HOME")?).join("Applications/Barebone"),
        };
        let lib = data_dir.join("lib");
        let plist = fs::read_to_string(bundle.join("Contents/Info.plist")).ok()?;
        let usage = plist.lines().filter(|l| l.contains("UsageDescription</key>")).map(|l| format!("{l}\n")).collect();
        Some(Arc::new(Self { folder, lib, barebone: Source { bundle, usage }, busy: Mutex::new(()) }))
    }

    /// Makes the folder match the installed apps, on a thread of its own (it fetches missing icons).
    pub fn update(self: &Arc<Self>, list: impl FnOnce() -> Vec<App> + Send + 'static) {
        let this = self.clone();
        thread::spawn(move || {
            let _busy = this.busy.lock().unwrap_or_else(|e| e.into_inner());
            if let Err(e) = this.write_all(&list(), &registry::fetch_icon) {
                eprintln!("launchers: {e}");
            }
        });
    }

    /// Opens the app `id`, making its bundle first when it is missing or old. Not on the main thread.
    pub fn open(&self, id: &str, apps: &[App]) -> Result<(), String> {
        let _busy = self.busy.lock().unwrap_or_else(|e| e.into_inner());
        // Only this app's icon is worth waiting for.
        self.write_all(apps, &|app| if app.id == id { registry::fetch_icon(app) } else { None })?;
        let entries = fs::read_dir(&self.folder).map_err(|e| e.to_string())?;
        let bundle = entries.flatten().map(|e| e.path()).find(|p| owner(p).as_deref() == Some(id));
        open(&bundle.ok_or("The app could not be created")?, None)
    }

    /// Asks the app's process to quit, if it runs.
    pub fn quit(&self, id: &str) {
        let bundle_id = objc2_foundation::NSString::from_str(&format!("{BUNDLE_ID}{id}"));
        for app in objc2_app_kit::NSRunningApplication::runningApplicationsWithBundleIdentifier(&bundle_id) {
            app.terminate();
        }
    }

    /// Puts this Barebone.app's library where the launchers load it from. The library and its signature change in one
    /// step (the link), and never in place: macOS stops a running program whose file changes under it.
    fn write_library(&self) -> std::io::Result<()> {
        let source = self.barebone.bundle.join("Contents/Frameworks").join(LIBRARY);
        let code = fs::read(&source)?;
        let build: String = Sha256::digest(&code)[..8].iter().map(|b| format!("{b:02x}")).collect();
        let (folder, current) = (self.lib.join(&build), self.lib.join("current"));
        fs::create_dir_all(&folder)?;
        let app = self.barebone.bundle.to_string_lossy();
        replace(&self.lib.join("barebone-app"), |new| fs::write(new, app.as_bytes()))?;
        let signature = format!("{LIBRARY}.sig");
        // Compared with what is there, so a damaged copy is repaired at the next start.
        for (name, bytes) in [(LIBRARY, &code), (&signature, &fs::read(self.barebone.bundle.join("Contents/Resources").join(&signature))?)] {
            let path = folder.join(name);
            if !fs::read(&path).is_ok_and(|old| old == *bytes) {
                replace(&path, |new| fs::write(new, bytes))?;
            }
        }
        if !fs::read_link(&current).is_ok_and(|old| old == Path::new(&build)) {
            replace(&current, |new| std::os::unix::fs::symlink(&build, new))?;
        }
        for entry in fs::read_dir(&self.lib)?.flatten() {
            if entry.file_type()?.is_dir() && entry.file_name() != *build {
                fs::remove_dir_all(entry.path())?;
            }
        }
        Ok(())
    }

    fn write_all(&self, apps: &[App], icon: &dyn Fn(&App) -> Option<Vec<u8>>) -> Result<(), String> {
        self.write_library().map_err(|e| format!("library: {e}"))?;
        let mut keep = HashSet::new();
        for app in apps {
            let Some(bundle) = self.place(app, &keep) else { continue };
            self.write(app, &bundle, icon).map_err(|e| format!("{}: {e}", bundle.display()))?;
            keep.insert(bundle);
        }
        for entry in fs::read_dir(&self.folder).into_iter().flatten().flatten() {
            let path = entry.path();
            if !keep.contains(&path) && owner(&path).is_some() {
                fs::remove_dir_all(&path).map_err(|e| format!("{}: {e}", path.display()))?;
            }
        }
        Ok(())
    }

    /// Where the app's launcher goes: under its name, or name and site when another app or a stranger has that name.
    fn place(&self, app: &App, taken: &HashSet<PathBuf>) -> Option<PathBuf> {
        let name = file_name(&app.name).unwrap_or_else(|| app.id.clone());
        let site = app.origin.split("://").last().unwrap_or("").replace(':', "-");
        [name.clone(), format!("{name} ({site})"), format!("{name} ({})", app.id)]
            .into_iter()
            .map(|name| self.folder.join(format!("{name}.app")))
            // macOS takes "Notes" and "notes" for one name.
            .find(|path| !taken.iter().any(|t| t.as_os_str().to_string_lossy().to_lowercase() == path.to_string_lossy().to_lowercase()) && (fs::symlink_metadata(path).is_err() || owner(path).is_some()))
    }

    fn write(&self, app: &App, bundle: &Path, icon: &dyn Fn(&App) -> Option<Vec<u8>>) -> std::io::Result<()> {
        // Another app's bundle under this name: start over, so its icon goes too.
        if owner(bundle).is_some_and(|id| id != app.id) {
            fs::remove_dir_all(bundle)?;
        }
        let contents = bundle.join("Contents");
        let (info, programs, icns) =
            (contents.join("Info.plist"), contents.join("MacOS"), contents.join("Resources/AppIcon.icns"));
        let plist = info_plist(app, &self.barebone);
        let current = programs.exists() && fs::read_to_string(&info).is_ok_and(|old| old == plist);
        let image = if icns.exists() { None } else { icon(app) };
        if current && image.is_none() {
            return Ok(());
        }
        fs::create_dir_all(contents.join("Resources"))?;
        if let Some(image) = image {
            save_icon(&image, &icns)?;
        }
        // A new file, never written in place: macOS stops a running program whose file changes under it.
        if programs.exists() {
            fs::remove_dir_all(&programs)?;
        }
        fs::create_dir(&programs)?;
        fs::copy(self.barebone.launcher(), programs.join(PROGRAM))?;
        fs::write(&info, plist)?;
        // The hardened runtime keeps other programs from putting their code into this one (DYLD_INSERT_LIBRARIES), past
        // the launcher's check. The entitlements let it load our library and ask for the camera, contacts and so on.
        let mut sign = Command::new("/usr/bin/codesign");
        sign.args(["--force", "--sign", "-", "--options", "runtime", "--entitlements"]).arg(self.barebone.entitlements());
        if let Err(e) = run(sign.arg(bundle)) {
            // Without its program the bundle counts as old, so the next update tries again.
            fs::remove_dir_all(&programs)?;
            return Err(std::io::Error::other(e));
        }
        // Have Finder, the Dock and Spotlight look at it now.
        fs::File::open(bundle)?.set_modified(std::time::SystemTime::now())?;
        let _ = Command::new("/usr/bin/mdimport").arg(bundle).stdout(Stdio::null()).stderr(Stdio::null()).status();
        Ok(())
    }
}

/// Makes a new file or link with `make`, then puts it at `path` in one step.
fn replace(path: &Path, make: impl FnOnce(&Path) -> std::io::Result<()>) -> std::io::Result<()> {
    let mut new = path.as_os_str().to_owned();
    new.push(".new");
    let new = PathBuf::from(new);
    if fs::symlink_metadata(&new).is_ok() {
        fs::remove_file(&new)?;
    }
    make(&new)?;
    fs::rename(&new, path)
}

/// The web app id a launcher belongs to; None when the bundle is not one of ours.
fn owner(bundle: &Path) -> Option<String> {
    let plist = fs::read_to_string(bundle.join("Contents/Info.plist")).ok()?;
    value(&plist, "CFBundleIdentifier")?.strip_prefix(BUNDLE_ID).map(str::to_string)
}

/// The string under `key` in an Info.plist written here (or by scripts/bundle-mac.sh, in the same form).
fn value(plist: &str, key: &str) -> Option<String> {
    let rest = plist.split_once(&format!("<key>{key}</key><string>"))?.1;
    let text = rest.split_once("</string>")?.0;
    Some(text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&"))
}

/// The site's name as a file name; None when nothing usable is left.
fn file_name(name: &str) -> Option<String> {
    let name = clean(name, 60).replace(['/', ':', '\\'], "-");
    let name = name.trim_start_matches(['.', ' ']).to_string();
    (!name.is_empty()).then_some(name)
}

/// Any change here makes macOS ask for every permission again.
fn info_plist(app: &App, barebone: &Source) -> String {
    let name = xml(&clean(&app.name, 60));
    format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleIdentifier</key><string>{BUNDLE_ID}{id}</string>
  <key>CFBundleName</key><string>{name}</string>
  <key>CFBundleExecutable</key><string>{PROGRAM}</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>BareboneLauncher</key><string>{LAUNCHER} {PUBLIC_KEY}</string>
{usage}  <key>NSAppTransportSecurity</key><dict><key>NSAllowsLocalNetworking</key><true/></dict>
</dict>
</plist>
"#,
        id = xml(&app.id),
        usage = barebone.usage,
    )
}

fn xml(text: &str) -> String {
    text.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

/// Turns the site's PNG into an .icns. An image macOS can't read leaves the plain icon.
fn save_icon(image: &[u8], icns: &Path) -> std::io::Result<()> {
    let png = icns.with_extension("png");
    fs::write(&png, image)?;
    let done = Command::new("/usr/bin/sips")
        .args(["-s", "format", "icns", "-z", "512", "512"])
        .arg(&png)
        .arg("--out")
        .arg(icns)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
    let _ = fs::remove_file(&png);
    done.map(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn app(id: &str, name: &str) -> App {
        App {
            id: id.into(),
            name: name.into(),
            start_url: "https://a.test/".into(),
            scope: "https://a.test/".into(),
            origin: "https://a.test".into(),
            capabilities: vec![],
        }
    }

    fn launchers(folder: &Path) -> Launchers {
        let bundle = folder.join("Barebone.app");
        for part in ["Helpers", "Frameworks", "Resources"] {
            fs::create_dir_all(bundle.join("Contents").join(part)).unwrap();
        }
        let barebone = Source { bundle, usage: String::new() };
        fs::copy("/usr/bin/true", barebone.launcher()).unwrap();
        fs::write(barebone.entitlements(), include_str!("../../launcher/launcher.entitlements")).unwrap();
        let l = Launchers { folder: folder.join("Barebone"), lib: folder.join("data/lib"), barebone, busy: Mutex::new(()) };
        release(&l, "1");
        l
    }

    /// Puts another library into Barebone.app, as an update does.
    fn release(l: &Launchers, code: &str) {
        let library = l.barebone.bundle.join("Contents/Frameworks").join(LIBRARY);
        fs::write(&library, code).unwrap();
        let signature = l.barebone.bundle.join("Contents/Resources/libbarebone.dylib.sig");
        fs::write(signature, format!("signature of {code}")).unwrap();
    }

    fn names(l: &Launchers) -> Vec<String> {
        let mut names: Vec<String> =
            fs::read_dir(&l.folder).unwrap().map(|e| e.unwrap().file_name().into_string().unwrap()).collect();
        names.sort();
        names
    }

    #[test]
    fn follows_the_installed_apps() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        l.write_all(&[app("1", "Store"), app("2", "Store"), app("3", "../a/b")], &|_| None).unwrap();
        assert_eq!(names(&l), ["-a-b.app", "Store (a.test).app", "Store.app"]);
        l.write_all(&[app("2", "Notes")], &|_| None).unwrap();
        assert_eq!(names(&l), ["Notes.app"]);
        assert_eq!(owner(&l.folder.join("Notes.app")).as_deref(), Some("2"));
    }

    #[test]
    fn leaves_other_apps_alone() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        fs::create_dir_all(l.folder.join("Store.app/Contents")).unwrap();
        fs::write(l.folder.join("Store.app/Contents/Info.plist"), "<key>CFBundleIdentifier</key><string>com.other</string>").unwrap();
        l.write_all(&[app("1", "Store")], &|_| None).unwrap();
        l.write_all(&[], &|_| None).unwrap();
        assert_eq!(names(&l), ["Store.app"]);
    }

    #[test]
    fn an_update_changes_only_the_library() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        let bundle = l.folder.join("Store.app");
        // What macOS ties the permissions to.
        let signature = || {
            l.write_all(&[app("1", "Store")], &|_| None).unwrap();
            let out = Command::new("/usr/bin/codesign").args(["-d", "-vvv"]).arg(&bundle).output().unwrap();
            let text = String::from_utf8(out.stderr).unwrap();
            assert!(text.contains("runtime"), "{text}");
            text.lines().find(|l| l.starts_with("CDHash=")).unwrap().to_string()
        };
        let library = || fs::read_to_string(l.lib.join("current").join(LIBRARY)).unwrap();
        let first = signature();
        assert_eq!(library(), "1");
        release(&l, "2");
        // A new build of the launcher alone does not reach the apps either.
        fs::copy("/usr/bin/false", l.barebone.launcher()).unwrap();
        assert_eq!(signature(), first);
        assert_eq!(library(), "2");
        assert_eq!(fs::read_to_string(l.lib.join("current/libbarebone.dylib.sig")).unwrap(), "signature of 2");
        assert_eq!(fs::read_dir(&l.lib).unwrap().count(), 3, "the old library is gone");
        assert!(run(Command::new("/usr/bin/codesign").args(["-v", "--strict"]).arg(&bundle)).is_ok());
    }

    #[test]
    fn a_damaged_library_is_repaired() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        l.write_library().unwrap();
        fs::write(l.lib.join("current").join(LIBRARY), "bad").unwrap();
        l.write_library().unwrap();
        assert_eq!(fs::read_to_string(l.lib.join("current").join(LIBRARY)).unwrap(), "1");
    }

    #[test]
    fn site_text_is_escaped() {
        let dir = tempfile::tempdir().unwrap();
        let plist = info_plist(&app("1", "</string><&"), &launchers(dir.path()).barebone);
        assert!(plist.contains("<string>&lt;/string&gt;&lt;&amp;</string>"));
        assert_eq!(value(&plist, "CFBundleName").as_deref(), Some("</string><&"));
        assert_eq!(file_name("..."), None);
    }
}
