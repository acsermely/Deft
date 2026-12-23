//! `barebone`: starts the service, or hands one command to the running service.
use barebone::{
    host::{self, Command},
    registry::{self, Registry},
};
use std::{env, fs, os::unix::fs::DirBuilderExt, path::PathBuf, process::ExitCode};

const USAGE: &str = "usage: barebone                       start the service (Linux: and show its window)
       barebone --background           start the service without a window
       barebone <barebone://install…>  install the app of an install link after asking
       barebone install <url>          install a website after asking, then open it
       barebone open <id|name>         open an installed app
       barebone uninstall <id|name>    uninstall an installed app after asking
       barebone list                   list the installed apps";

fn main() -> ExitCode {
    let owned: Vec<String> = env::args().skip(1).collect();
    let parts: Vec<&str> = owned.iter().map(String::as_str).collect();
    let command = match parts.as_slice() {
        [] => Command::Start,
        ["--background"] => Command::Background,
        // `barebone run <id>` is a web app's own process on Linux: its launcher starts it that way.
        ["run", app] | ["open", app] => Command::Open { app: app.to_string() },
        ["install", url] => Command::Install { url: url.to_string() },
        ["uninstall", app] => Command::Uninstall { app: app.to_string() },
        ["list"] => return list(),
        // Started by the systemd timer of the alarms (see modules/alarms): not a command for people.
        #[cfg(target_os = "linux")]
        ["alarms"] => return alarms(),
        [link] if link.starts_with("barebone://") => match registry::install_link(link) {
            Some(Ok(address)) => Command::Install { url: address },
            Some(Err(e)) => {
                eprintln!("barebone: {e}");
                return ExitCode::FAILURE;
            }
            None => {
                eprintln!("{USAGE}");
                return ExitCode::from(2);
            }
        },
        _ => {
            eprintln!("{USAGE}");
            return ExitCode::from(2);
        }
    };
    let dir = match data_dir() {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("barebone: {e}");
            return ExitCode::FAILURE;
        }
    };
    match host::run(dir, command) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("barebone: {e}");
            ExitCode::FAILURE
        }
    }
}

/// Shows the alarms that are due and waits for clicks on them (see modules/alarms).
#[cfg(target_os = "linux")]
fn alarms() -> ExitCode {
    let result = data_dir().and_then(barebone::modules::alarms::process);
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("barebone: {e}");
            ExitCode::FAILURE
        }
    }
}

/// Prints the installed apps, one per line: name, then id.
fn list() -> ExitCode {
    let dir = match data_dir() {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("barebone: {e}");
            return ExitCode::FAILURE;
        }
    };
    match Registry::open(dir) {
        Ok(registry) => {
            for app in registry.list() {
                println!("{}\t{}", app.name, app.id);
            }
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("barebone: {e}");
            ExitCode::FAILURE
        }
    }
}

/// `$BAREBONE_DATA_DIR`, else the platform's place for it. Created private (0700).
fn data_dir() -> Result<PathBuf, String> {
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
