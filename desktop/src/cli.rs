//! The `barebone` command: starts the service, or hands one command to the running service. The web apps' launchers on
//! macOS call it too.
use crate::{
    bundle,
    catalog::Catalog,
    host::{self, Command},
    local,
    registry::{self, Registry},
};
use std::{env, fs, os::unix::fs::DirBuilderExt, path::PathBuf};

const USAGE: &str = "usage: barebone                          start the service (Linux: and show its window)
       barebone --background              start the service without a window
       barebone <file.barebone>           install an app file after asking, then open it
       barebone <barebone://install…>     install the app of an install link after asking
       barebone install <url>             install a website after asking, then open it
       barebone install <file.barebone>   the same as opening the file
       barebone export <id|name> [file]   save an app the Agent made as a .barebone file
       barebone open <id|name>            open an installed app
       barebone uninstall <id|name>       uninstall an installed app after asking
       barebone update                    macOS: install the newest version of Barebone
       barebone list                      list the installed apps";

/// Runs the command line; the result is the exit code.
pub fn main() -> i32 {
    let owned: Vec<String> = env::args().skip(1).collect();
    let parts: Vec<&str> = owned.iter().map(String::as_str).collect();
    let cwd = env::current_dir().unwrap_or_default();
    // A `.barebone` file, by path or `file://` address, is installed; it is handed over as an absolute path.
    let file = |raw: &str| bundle::file_of(raw, &cwd).map(|path| Command::InstallFile { path: path.to_string_lossy().into_owned() });
    let command = match parts.as_slice() {
        [] => Command::Start,
        ["--background"] => Command::Background,
        // `barebone run <id>` is a web app's own process on Linux: its launcher starts it that way.
        ["run", app] | ["open", app] => Command::Open { app: app.to_string() },
        ["install", target] => file(target).unwrap_or(Command::Install { url: target.to_string() }),
        ["uninstall", app] => Command::Uninstall { app: app.to_string() },
        #[cfg(target_os = "macos")]
        ["update"] => Command::Update,
        ["list"] => return list(),
        ["export", app] => return export(app, None),
        ["export", app, out] => return export(app, Some(out)),
        [target] if file(target).is_some() => file(target).unwrap_or(Command::Start),
        // Started by the systemd timer of the alarms (see modules/alarms): not a command for people.
        #[cfg(target_os = "linux")]
        ["alarms"] => return alarms(),
        [link] if link.starts_with("barebone://") => match registry::install_link(link) {
            Some(Ok(address)) => Command::Install { url: address },
            Some(Err(e)) => {
                eprintln!("barebone: {e}");
                return 1;
            }
            None => {
                eprintln!("{USAGE}");
                return 2;
            }
        },
        _ => {
            eprintln!("{USAGE}");
            return 2;
        }
    };
    let dir = match data_dir() {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("barebone: {e}");
            return 1;
        }
    };
    match host::run(dir, command) {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("barebone: {e}");
            1
        }
    }
}

/// Shows the alarms that are due and waits for clicks on them (see modules/alarms).
#[cfg(target_os = "linux")]
fn alarms() -> i32 {
    let result = data_dir().and_then(crate::modules::alarms::process);
    match result {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("barebone: {e}");
            1
        }
    }
}

/// `barebone export <id|name> [file]`: writes an app the Agent made to a `.barebone` file, default `<slug>.barebone` in
/// the folder the command runs in. Works without the service. An existing file is not overwritten.
fn export(app: &str, file: Option<&str>) -> i32 {
    let result = (|| -> Result<PathBuf, String> {
        let dir = data_dir()?;
        let registry = Registry::open(dir.clone())?;
        let found = registry
            .get(app)
            .or_else(|| registry.list().into_iter().find(|a| a.name.eq_ignore_ascii_case(app)))
            .ok_or_else(|| format!("No installed app called {app}"))?;
        let slug = local::slug_of(&found.origin)
            .map(str::to_string)
            .ok_or_else(|| format!("{} is a website. Only apps the Agent made have files to export.", found.name))?;
        let cwd = env::current_dir().map_err(|e| e.to_string())?;
        let out = cwd.join(file.map(str::to_string).unwrap_or_else(|| format!("{slug}.{}", bundle::EXTENSION)));
        let catalog = Catalog::builtin();
        bundle::export(&local::folder(&dir, &slug), &slug, &out, false, &|id| catalog.is_known(id))?;
        Ok(out)
    })();
    match result {
        Ok(out) => {
            println!("{}", out.display());
            0
        }
        Err(e) => {
            eprintln!("barebone: {e}");
            1
        }
    }
}

/// Prints the installed apps, one per line: name, then id.
fn list() -> i32 {
    let dir = match data_dir() {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("barebone: {e}");
            return 1;
        }
    };
    match Registry::open(dir) {
        Ok(registry) => {
            for app in registry.list() {
                println!("{}\t{}", app.name, app.id);
            }
            0
        }
        Err(e) => {
            eprintln!("barebone: {e}");
            1
        }
    }
}

/// `$BAREBONE_DATA_DIR`, else the platform's place for it. Created private (0700).
/// launcher/src/main.rs has the same rule for macOS.
pub(crate) fn data_dir() -> Result<PathBuf, String> {
    let dir = match env::var_os("BAREBONE_DATA_DIR") {
        Some(dir) => PathBuf::from(dir),
        None => default_data_dir()?,
    };
    if !dir.is_dir() {
        if let Some(parent) = dir.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
        }
        fs::DirBuilder::new().mode(0o700).create(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    }
    Ok(dir)
}

/// `~/Library/Application Support/Barebone` on macOS.
#[cfg(target_os = "macos")]
fn default_data_dir() -> Result<PathBuf, String> {
    let home = env::var_os("HOME").ok_or("HOME is not set")?;
    Ok(PathBuf::from(home).join("Library/Application Support/Barebone"))
}

/// `$XDG_DATA_HOME/barebone` (an absolute `$XDG_DATA_HOME` only, as the spec says), else `~/.local/share/barebone`.
#[cfg(target_os = "linux")]
fn default_data_dir() -> Result<PathBuf, String> {
    match env::var_os("XDG_DATA_HOME") {
        Some(dir) if std::path::Path::new(&dir).is_absolute() => Ok(PathBuf::from(dir).join("barebone")),
        _ => {
            let home = env::var_os("HOME").ok_or("HOME is not set")?;
            Ok(PathBuf::from(home).join(".local/share/barebone"))
        }
    }
}
