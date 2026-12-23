//! The macOS launchers: one Mac app per installed web app in `~/Applications/Barebone`, with its own Dock icon, name and place in Spotlight.
//! Each holds a copy of Barebone's program, which sees from its bundle which web app it is ([`own_app`]) and runs only
//! that one, bridge included. The copy costs no disk space (APFS shares it). Barebone.app installs, updates and removes
//! them.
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
    let plist = own_bundle().and_then(|b| fs::read_to_string(b.join("Contents/Info.plist")).ok()).unwrap_or_default();
    let barebone = value(&plist, "BareboneApp").ok_or("Barebone.app was not found")?;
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
    exe: PathBuf,
    /// Changes with every build, so the copies are renewed.
    build: String,
    /// Barebone.app's own reasons for the macOS permission questions, as Info.plist lines.
    usage: String,
}

pub struct Launchers {
    folder: PathBuf,
    barebone: Source,
    /// One update at a time.
    busy: Mutex<()>,
}

impl Launchers {
    /// None in a web app's own process, when this process does not run from Barebone.app (`cargo run`), and with its own
    /// data folder but no `BAREBONE_APPS_DIR`. Without launchers, apps open in this process.
    pub fn new(_data_dir: &Path) -> Option<Arc<Self>> {
        let bundle = own_bundle()?;
        if owner(&bundle).is_some() {
            return None;
        }
        let folder = match std::env::var_os("BAREBONE_APPS_DIR") {
            Some(dir) => PathBuf::from(dir),
            None if std::env::var_os("BAREBONE_DATA_DIR").is_some() => return None,
            None => PathBuf::from(std::env::var_os("HOME")?).join("Applications/Barebone"),
        };
        let exe = std::env::current_exe().ok()?;
        let digest = Sha256::digest(fs::read(&exe).ok()?);
        let build = digest[..8].iter().map(|b| format!("{b:02x}")).collect();
        let plist = fs::read_to_string(bundle.join("Contents/Info.plist")).ok()?;
        let usage = plist.lines().filter(|l| l.contains("UsageDescription</key>")).map(|l| format!("{l}\n")).collect();
        Some(Arc::new(Self { folder, barebone: Source { bundle, exe, build, usage }, busy: Mutex::new(()) }))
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

    fn write_all(&self, apps: &[App], icon: &dyn Fn(&App) -> Option<Vec<u8>>) -> Result<(), String> {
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
        fs::copy(&self.barebone.exe, programs.join(PROGRAM))?;
        fs::write(&info, plist)?;
        if let Err(e) = run(Command::new("/usr/bin/codesign").args(["--force", "--sign", "-"]).arg(bundle)) {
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
  <key>BareboneApp</key><string>{app}</string>
  <key>BareboneBuild</key><string>{build}</string>
{usage}  <key>NSAppTransportSecurity</key><dict><key>NSAllowsLocalNetworking</key><true/></dict>
</dict>
</plist>
"#,
        id = xml(&app.id),
        app = xml(&barebone.bundle.to_string_lossy()),
        build = barebone.build,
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
        let barebone = Source {
            bundle: "/Apps/A & B/Barebone.app".into(),
            exe: "/usr/bin/true".into(),
            build: "1".into(),
            usage: String::new(),
        };
        Launchers { folder: folder.join("Barebone"), barebone, busy: Mutex::new(()) }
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
    fn a_new_build_renews_the_program() {
        let dir = tempfile::tempdir().unwrap();
        let mut l = launchers(dir.path());
        let program = l.folder.join("Store.app/Contents/MacOS").join(PROGRAM);
        let made = |l: &Launchers| {
            l.write_all(&[app("1", "Store")], &|_| None).unwrap();
            std::os::unix::fs::MetadataExt::ino(&fs::metadata(&program).unwrap())
        };
        let first = made(&l);
        assert_eq!(made(&l), first);
        l.barebone.build = "2".into();
        assert_ne!(made(&l), first);
        assert!(run(Command::new("/usr/bin/codesign").arg("-v").arg(l.folder.join("Store.app"))).is_ok());
    }

    #[test]
    fn site_text_is_escaped() {
        let dir = tempfile::tempdir().unwrap();
        let plist = info_plist(&app("1", "</string><&"), &launchers(dir.path()).barebone);
        assert!(plist.contains("<string>&lt;/string&gt;&lt;&amp;</string>"));
        assert_eq!(value(&plist, "BareboneApp").as_deref(), Some("/Apps/A & B/Barebone.app"));
        assert_eq!(file_name("..."), None);
    }
}
