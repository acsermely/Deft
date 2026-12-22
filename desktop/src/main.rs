//! `barebone`: starts the service, or hands one command to the running service.
use barebone::host::{self, Command};
use std::{env, fs, os::unix::fs::DirBuilderExt, path::PathBuf, process::ExitCode};

const USAGE: &str = "usage: barebone                 start the service
       barebone install <url>   install a website after asking, then open it
       barebone open <id|name>  open an installed app";

fn main() -> ExitCode {
    let owned: Vec<String> = env::args().skip(1).collect();
    let parts: Vec<&str> = owned.iter().map(String::as_str).collect();
    let command = match parts.as_slice() {
        [] => Command::Start,
        ["install", url] => Command::Install { url: url.to_string() },
        ["open", app] => Command::Open { app: app.to_string() },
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

/// `$BAREBONE_DATA_DIR`, else `~/Library/Application Support/Barebone`. Created private (0700).
fn data_dir() -> Result<PathBuf, String> {
    let dir = match env::var_os("BAREBONE_DATA_DIR") {
        Some(dir) => PathBuf::from(dir),
        None => {
            let home = env::var_os("HOME").ok_or("HOME is not set")?;
            PathBuf::from(home).join("Library/Application Support/Barebone")
        }
    };
    if !dir.is_dir() {
        if let Some(parent) = dir.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
        }
        fs::DirBuilder::new().mode(0o700).create(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    }
    Ok(dir)
}
