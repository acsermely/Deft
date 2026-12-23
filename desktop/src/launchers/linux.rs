//! The Linux launchers: one desktop entry per installed web app in the applications folder, with its icon, so the
//! desktop lists it and starts it as `barebone run <id>`, in a process of its own. Only entries carrying our
//! `X-Barebone-App` key are ever changed or removed.
use crate::{
    host::{net, Command},
    registry,
    types::App,
    ui::clean,
};
use std::{
    collections::{HashMap, HashSet},
    env, fs,
    os::unix::process::CommandExt,
    path::{Path, PathBuf},
    process::{Command as Process, Stdio},
    sync::{Arc, Mutex},
    thread,
    time::{Duration, Instant},
};

/// The desktop file's name starts with this, then the app id. The `w` is needed: no part of a GTK application id may
/// start with a digit, and an app id often does.
const FILE_PREFIX: &str = "app.barebone.web.w";

/// The name the desktop knows web app `id` by: its window, its desktop entry and its notifications all carry it.
pub fn desktop_id(id: &str) -> String {
    format!("{FILE_PREFIX}{id}")
}
/// The key that marks an entry as ours.
const KEY: &str = "X-Barebone-App";

/// The web app this process is: `barebone run <id>` is an app's process, and any other start is the service. The id
/// becomes part of file names, so only a real one counts.
pub fn own_app() -> Option<String> {
    let mut args = env::args().skip(1);
    if args.next()? != "run" {
        return None;
    }
    args.next().filter(|id| id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit()))
}

/// From one web app's process: opens another installed one, in its own process.
pub fn open_other(id: &str) -> Result<(), String> {
    spawn(Process::new(current_exe()?).arg("run").arg(id))
}

/// The token with which the desktop lets this process bring a window to the front, when a click started it. GTK
/// removes it from the environment once it is initialized.
pub fn start_token() -> Option<String> {
    ["XDG_ACTIVATION_TOKEN", "DESKTOP_STARTUP_ID"].iter().find_map(|name| env::var(name).ok()).filter(|t| !t.is_empty())
}

/// From one web app's process: has Barebone ask to install `address`. On the main thread, or its question may open
/// behind the app's window.
pub fn ask_install(address: &str) -> Result<(), String> {
    let link = url::Url::parse_with_params("barebone://install", [("src", address)]).map_err(|e| e.to_string())?;
    let mut command = Process::new(current_exe()?);
    command.arg(link.as_str());
    if let Some(token) = crate::ui::launch_token() {
        command.env("XDG_ACTIVATION_TOKEN", &token).env("DESKTOP_STARTUP_ID", &token);
    }
    spawn(&mut command)
}

/// Starts the service with `link` (an install link), or in the background when there is none: it then shows no window,
/// since whoever asked does not want one.
pub fn open_barebone(link: Option<&str>) -> Result<(), String> {
    let mut command = Process::new(current_exe()?);
    match link {
        Some(link) => command.arg(link),
        None => command.arg("--background"),
    };
    spawn(&mut command)
}

/// This program's path. After an update replaced the file, Linux adds " (deleted)" to the running program's path; the
/// new file is at the old place.
fn current_exe() -> Result<PathBuf, String> {
    let exe = env::current_exe().map_err(|e| format!("this program's path: {e}"))?;
    let replaced = exe.to_str().and_then(|path| path.strip_suffix(" (deleted)")).map(PathBuf::from);
    Ok(replaced.filter(|_| !exe.exists()).unwrap_or(exe))
}

/// Starts `command` detached: no terminal, its own process group, and a thread that reaps it when it ends. The
/// environment is inherited, so a separate data folder (`BAREBONE_DATA_DIR`) reaches the new process too.
fn spawn(command: &mut Process) -> Result<(), String> {
    let mut child = command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .process_group(0)
        .spawn()
        .map_err(|e| e.to_string())?;
    thread::spawn(move || {
        let _ = child.wait();
    });
    Ok(())
}

/// How long after a failed try the icon of an app is asked for again.
const RETRY: Duration = Duration::from_secs(300);

pub struct Launchers {
    /// The applications folder that desktop entries go in.
    folder: PathBuf,
    /// The data folder: its `icons` hold the PNG of each app, and its `run` the sockets of the app processes.
    data: PathBuf,
    /// One update at a time. Never held while something is fetched: opening an app waits for it.
    busy: Mutex<()>,
    /// When the icon of an app was last asked for, so that a site without one isn't asked at every update.
    tried: Mutex<HashMap<String, Instant>>,
}

impl Launchers {
    /// None when this program runs from a cargo `target` folder (not installed), inside a web app's process, or with
    /// its own data folder but no `BAREBONE_APPS_DIR`. Without launchers, apps open in this process.
    pub fn new(data_dir: &Path) -> Option<Arc<Self>> {
        let exe = current_exe().ok()?;
        if exe.components().any(|c| c.as_os_str() == "target") || own_app().is_some() {
            return None;
        }
        let folder = match env::var_os("BAREBONE_APPS_DIR") {
            Some(dir) => PathBuf::from(dir),
            None if env::var_os("BAREBONE_DATA_DIR").is_some() => return None,
            None => data_home()?.join("applications"),
        };
        Some(Arc::new(Self { folder, data: data_dir.to_path_buf(), busy: Mutex::new(()), tried: Mutex::default() }))
    }

    /// Makes the desktop entries match the installed apps, on a thread of its own. The entries come first; icons that
    /// are missing are fetched after that, and then the entries that got one are written again.
    pub fn update(self: &Arc<Self>, list: impl Fn() -> Vec<App> + Send + 'static) {
        let this = self.clone();
        thread::spawn(move || {
            if let Err(e) = this.update_with(&list, &registry::fetch_icon) {
                eprintln!("launchers: {e}");
            }
        });
    }

    fn update_with(&self, list: &dyn Fn() -> Vec<App>, icon: &dyn Fn(&App) -> Option<Vec<u8>>) -> Result<(), String> {
        let apps = {
            let _busy = self.busy.lock().unwrap_or_else(|e| e.into_inner());
            let apps = list();
            self.write_all(&apps, &|_| None)?;
            apps
        };
        let mut found = HashMap::new();
        for app in apps.iter().filter(|app| self.wants_icon(app)) {
            if let Some(png) = icon(app) {
                found.insert(app.id.clone(), png);
            }
        }
        if found.is_empty() {
            return Ok(());
        }
        // The list again: apps may have come or gone during the fetches.
        let _busy = self.busy.lock().unwrap_or_else(|e| e.into_inner());
        self.write_all(&list(), &|app| found.get(&app.id).cloned())
    }

    /// Whether to fetch the icon of `app` now: it has none, and it was not asked for within the last RETRY.
    fn wants_icon(&self, app: &App) -> bool {
        if self.data.join("icons").join(format!("{}.png", app.id)).exists() {
            return false;
        }
        let mut tried = self.tried.lock().unwrap_or_else(|e| e.into_inner());
        if tried.get(&app.id).is_some_and(|at| at.elapsed() < RETRY) {
            return false;
        }
        tried.insert(app.id.clone(), Instant::now());
        true
    }

    /// Opens the app `id` in its own process, writing its entry first when it is missing or old. An icon it lacks is
    /// left to [`Self::update`]. Not on the main thread.
    pub fn open(&self, id: &str, apps: &[App]) -> Result<(), String> {
        {
            let _busy = self.busy.lock().unwrap_or_else(|e| e.into_inner());
            self.write_all(apps, &|_| None)?;
        }
        open_other(id)
    }

    /// Asks the app's process to close, if it runs. Its window goes with it.
    pub fn quit(&self, id: &str) {
        let socket = self.data.join("run").join(format!("{id}.sock"));
        let _ = net::send(&socket, &Command::Close);
    }

    fn write_all(&self, apps: &[App], icon: &dyn Fn(&App) -> Option<Vec<u8>>) -> Result<(), String> {
        fs::create_dir_all(&self.folder).map_err(|e| format!("{}: {e}", self.folder.display()))?;
        let icons = self.data.join("icons");
        let mut changed = false;
        let mut keep = HashSet::new();
        for app in apps {
            let entry = self.folder.join(format!("{FILE_PREFIX}{}.desktop", app.id));
            // A file of that name without our key was not written by us: it is left alone.
            if entry.exists() && owner(&entry).is_none() {
                continue;
            }
            let image = icons.join(format!("{}.png", app.id));
            if !image.exists() {
                if let Some(png) = icon(app) {
                    fs::create_dir_all(&icons).map_err(|e| format!("{}: {e}", icons.display()))?;
                    write_new(&image, &png)?;
                }
            }
            let text = desktop_entry(app, &current_exe()?, image.exists().then_some(image.as_path()));
            if fs::read_to_string(&entry).ok().as_deref() != Some(text.as_str()) {
                write_new(&entry, text.as_bytes())?;
                changed = true;
            }
            keep.insert(entry);
        }
        for path in ours(&self.folder) {
            if !keep.contains(&path) {
                fs::remove_file(&path).map_err(|e| format!("{}: {e}", path.display()))?;
                changed = true;
            }
        }
        // Icons of apps that are gone.
        let wanted: HashSet<String> = apps.iter().map(|app| format!("{}.png", app.id)).collect();
        for entry in fs::read_dir(&icons).into_iter().flatten().flatten() {
            let name = entry.file_name().to_string_lossy().to_string();
            if name.ends_with(".png") && !wanted.contains(&name) {
                let _ = fs::remove_file(entry.path());
            }
        }
        if changed {
            // Tells the desktop's menus about the change. Not every system has the tool, so a failure is fine.
            let _ = Process::new("update-desktop-database")
                .arg(&self.folder)
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status();
        }
        Ok(())
    }
}

/// `$XDG_DATA_HOME` when it is an absolute path, else `~/.local/share`.
fn data_home() -> Option<PathBuf> {
    match env::var_os("XDG_DATA_HOME") {
        Some(dir) if Path::new(&dir).is_absolute() => Some(PathBuf::from(dir)),
        _ => Some(PathBuf::from(env::var_os("HOME")?).join(".local/share")),
    }
}

/// Writes `bytes` to a new file and renames it into place, so a reader never sees half of it.
fn write_new(path: &Path, bytes: &[u8]) -> Result<(), String> {
    let part = path.with_extension("part");
    fs::write(&part, bytes).map_err(|e| format!("{}: {e}", part.display()))?;
    fs::rename(&part, path).map_err(|e| format!("{}: {e}", path.display()))
}

/// The desktop entries in `folder` that carry our key.
fn ours(folder: &Path) -> Vec<PathBuf> {
    let Ok(entries) = fs::read_dir(folder) else { return vec![] };
    entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.file_name().is_some_and(|n| n.to_string_lossy().starts_with(FILE_PREFIX)))
        .filter(|p| owner(p).is_some())
        .collect()
}

/// The app id an entry belongs to; None when the file is not ours.
fn owner(entry: &Path) -> Option<String> {
    let text = fs::read_to_string(entry).ok()?;
    text.lines().find_map(|line| line.strip_prefix(KEY).and_then(|rest| rest.strip_prefix('=')).map(str::to_string))
}

/// The entry for one app. The Exec line starts this program with `run <id>`.
fn desktop_entry(app: &App, exe: &Path, icon: Option<&Path>) -> String {
    let mut entry = format!(
        "[Desktop Entry]\nType=Application\nName={}\nExec={}\nTryExec={}\nStartupWMClass={FILE_PREFIX}{}\n\
         Categories=Network;\n{KEY}={}\n",
        escape(&clean(&app.name, 60)),
        exec_value(exe, &app.id),
        // Hides the entry when Barebone is no longer on the computer.
        escape(&exe.to_string_lossy()),
        app.id,
        app.id,
    );
    if let Some(icon) = icon {
        entry.push_str(&format!("Icon={}\n", escape(&icon.to_string_lossy())));
    }
    entry
}

/// Exec's quoting (a double-quoted path, with `"`, `` ` ``, `$` and `\` escaped), then the string escaping of the
/// entry, then `%` doubled: a single `%` would start a field code.
fn exec_value(exe: &Path, id: &str) -> String {
    let mut quoted = String::from("\"");
    for c in exe.to_string_lossy().chars() {
        if matches!(c, '"' | '`' | '$' | '\\') {
            quoted.push('\\');
        }
        quoted.push(c);
    }
    quoted.push('"');
    escape(&format!("{quoted} run {id}")).replace('%', "%%")
}

/// The escaping a desktop entry's string values need: a backslash is written as two. Control characters are gone
/// already (see `clean`).
fn escape(text: &str) -> String {
    text.replace('\\', "\\\\").replace('\n', "\\n").replace('\r', "\\r").replace('\t', "\\t")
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
        Launchers { folder: folder.join("applications"), data: folder.join("data"), busy: Mutex::new(()), tried: Mutex::default() }
    }

    fn names(l: &Launchers) -> Vec<String> {
        let mut names: Vec<String> = fs::read_dir(&l.folder)
            .unwrap()
            .map(|e| e.unwrap().file_name().into_string().unwrap())
            .filter(|n| n.ends_with(".desktop"))
            .collect();
        names.sort();
        names
    }

    #[test]
    fn follows_the_installed_apps() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        l.write_all(&[app("1", "Store"), app("2", "Store")], &|_| None).unwrap();
        assert_eq!(
            names(&l),
            [format!("{FILE_PREFIX}1.desktop"), format!("{FILE_PREFIX}2.desktop")]
        );
        l.write_all(&[app("2", "Notes")], &|_| None).unwrap();
        assert_eq!(names(&l), [format!("{FILE_PREFIX}2.desktop")]);
        let text = fs::read_to_string(l.folder.join(format!("{FILE_PREFIX}2.desktop"))).unwrap();
        assert!(text.contains("Name=Notes\n"));
        assert!(text.contains("StartupWMClass=app.barebone.web.w2\n"));
        assert!(text.contains("X-Barebone-App=2\n"));
        assert_eq!(owner(&l.folder.join(format!("{FILE_PREFIX}2.desktop"))).as_deref(), Some("2"));
    }

    #[test]
    fn leaves_other_entries_alone() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        fs::create_dir_all(&l.folder).unwrap();
        // The service's own entry, written by install-linux.sh, has no key of ours.
        fs::write(l.folder.join("app.barebone.desktop.desktop"), "[Desktop Entry]\nName=Barebone\n").unwrap();
        fs::write(l.folder.join("other.desktop"), "[Desktop Entry]\nX-Barebone-App=9\n").unwrap();
        l.write_all(&[], &|_| None).unwrap();
        assert_eq!(names(&l), ["app.barebone.desktop.desktop", "other.desktop"]);
    }

    #[test]
    fn a_file_without_our_key_is_not_taken_over() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        fs::create_dir_all(&l.folder).unwrap();
        let path = l.folder.join(format!("{FILE_PREFIX}1.desktop"));
        fs::write(&path, "[Desktop Entry]\nName=Someone else\n").unwrap();
        l.write_all(&[app("1", "Store")], &|_| None).unwrap();
        assert_eq!(fs::read_to_string(&path).unwrap(), "[Desktop Entry]\nName=Someone else\n");
    }

    #[test]
    fn an_entry_of_ours_for_another_id_is_rewritten() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        fs::create_dir_all(&l.folder).unwrap();
        let path = l.folder.join(format!("{FILE_PREFIX}1.desktop"));
        fs::write(&path, "[Desktop Entry]\nX-Barebone-App=7\nName=Old\n").unwrap();
        l.write_all(&[app("1", "Store")], &|_| None).unwrap();
        let text = fs::read_to_string(&path).unwrap();
        assert!(text.contains("X-Barebone-App=1\n") && text.contains("Name=Store\n"));
    }

    #[test]
    fn the_icon_is_written_once_and_named_in_the_entry() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        let mut fetched = 0;
        let fetch = |_: &App| Some(b"\x89PNG".to_vec());
        l.write_all(&[app("3", "Store")], &fetch).unwrap();
        fetched += 1;
        let icon = l.data.join("icons/3.png");
        assert_eq!(fs::read(&icon).unwrap(), b"\x89PNG");
        let text = fs::read_to_string(l.folder.join(format!("{FILE_PREFIX}3.desktop"))).unwrap();
        assert!(text.contains(&format!("Icon={}\n", icon.display())));
        l.write_all(&[app("3", "Store")], &|_| panic!("the icon is kept")).unwrap();
        assert_eq!(fetched, 1);
        l.write_all(&[], &|_| None).unwrap();
        assert!(!icon.exists());
    }

    #[test]
    fn a_slow_or_missing_icon_holds_nothing_up() {
        let dir = tempfile::tempdir().unwrap();
        let l = launchers(dir.path());
        let entry = l.folder.join(format!("{FILE_PREFIX}1.desktop"));
        let list = || vec![app("1", "Store"), app("2", "Notes")];
        let tries = std::cell::Cell::new(0);
        let fetch = |app: &App| {
            // During a fetch the entry is there and the lock is free, so the app can be opened.
            assert!(entry.exists());
            assert!(l.busy.try_lock().is_ok());
            tries.set(tries.get() + 1);
            (app.id == "1").then(|| b"\x89PNG".to_vec())
        };
        l.update_with(&list, &fetch).unwrap();
        assert!(fs::read_to_string(&entry).unwrap().contains("Icon="));
        // The app without an icon isn't asked again at once.
        l.update_with(&list, &fetch).unwrap();
        assert_eq!(tries.get(), 2);
    }

    #[test]
    fn exec_quotes_the_path_and_doubles_percent() {
        let line = exec_value(Path::new("/opt/Bare \"bone\"/50%$/barebone"), "7");
        assert_eq!(line, r#""/opt/Bare \\"bone\\"/50%%\\$/barebone" run 7"#);
    }

    #[test]
    fn site_text_is_escaped() {
        assert_eq!(escape("a\\b\nc"), "a\\\\b\\nc");
        let entry = desktop_entry(&app("1", "x\\y"), Path::new("/bin/barebone"), None);
        assert!(entry.contains("Name=x\\\\y\n"));
        assert!(entry.contains("Exec=\"/bin/barebone\" run 1\n"));
        assert!(!entry.contains("Icon="));
    }
}
