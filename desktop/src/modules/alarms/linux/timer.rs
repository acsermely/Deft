//! The systemd user timer and its service: `barebone-alarms.timer` runs `barebone-alarms.service` (which runs
//! `barebone alarms`) at the earliest alarm's time. Units are written only into the user's unit folder, and never from
//! a cargo build or a test setup unless `BAREBONE_SYSTEMD_DIR` names a folder for them.
use super::super::run_program;
use crate::types::BridgeError;
use std::{
    env, fs,
    path::{Path, PathBuf},
    time::Duration,
};

/// The name of the units unless `BAREBONE_ALARMS_UNIT` changes it (a test uses its own, so it never touches these).
const UNIT: &str = "barebone-alarms";
/// systemctl gives up after this long: a stuck user manager is an error, not a hung process.
const SYSTEMCTL_LIMIT: Duration = Duration::from_secs(20);

/// Where this process writes the timer and service, and what the service runs.
pub struct Units {
    dir: PathBuf,
    name: String,
    exe: PathBuf,
    /// Settings the service needs too, so it finds the same data folder and unit folder (tests only).
    env: Vec<(&'static str, String)>,
}

impl Units {
    /// The units of this process. Unavailable when this program must not write units: a cargo build (not installed)
    /// or one with its own data folder, unless `BAREBONE_SYSTEMD_DIR` says where the units go. The data folder itself
    /// is not needed here: the service finds it through its environment.
    pub fn for_process() -> Result<Self, BridgeError> {
        let exe = current_exe().ok_or_else(|| unavailable("This program's path is unknown"))?;
        let name = match env::var("BAREBONE_ALARMS_UNIT") {
            Ok(name) if valid_name(&name) => name,
            Ok(_) => return Err(unavailable("BAREBONE_ALARMS_UNIT is not a valid unit name")),
            Err(_) => UNIT.to_string(),
        };
        let test_dir = env::var_os("BAREBONE_SYSTEMD_DIR").map(PathBuf::from);
        let dir = match test_dir {
            Some(dir) => dir,
            None if env::var_os("BAREBONE_DATA_DIR").is_some() || in_cargo_target(&exe) => {
                return Err(unavailable("Alarms are set up only by an installed Barebone on Linux"));
            }
            None => user_units_dir().ok_or_else(|| unavailable("There is no home folder for systemd user units"))?,
        };
        let mut vars = Vec::new();
        for key in ["BAREBONE_DATA_DIR", "BAREBONE_SYSTEMD_DIR", "BAREBONE_ALARMS_UNIT"] {
            if let Ok(value) = env::var(key) {
                vars.push((key, value));
            }
        }
        Ok(Self { dir, name, exe, env: vars })
    }

    /// Makes the timer fire at `next` (epoch ms), or removes the timer when there is no alarm left. Rewrites and
    /// reloads only when the time changed.
    pub fn set_next(&self, next: Option<i64>) -> Result<(), BridgeError> {
        let timer = self.dir.join(format!("{}.timer", self.name));
        let service = self.dir.join(format!("{}.service", self.name));
        let Some(next) = next else {
            // The service's file stays: it may be running, and systemd would forget its KillMode and end the app that
            // a click just opened.
            if timer.exists() {
                let _ = systemctl(&["disable", "--now", &format!("{}.timer", self.name)]);
                remove(&timer);
                let _ = systemctl(&["daemon-reload"]);
            }
            return Ok(());
        };
        // systemd ignores a time that is over by the time it reads the unit, so a very near one moves a little.
        let wanted_timer = self.timer_text(next.max(super::now_ms() + 3_000));
        let wanted_service = self.service_text()?;
        if fs::read_to_string(&timer).ok().as_deref() == Some(wanted_timer.as_str())
            && fs::read_to_string(&service).ok().as_deref() == Some(wanted_service.as_str())
        {
            return Ok(());
        }
        let before = (fs::read_to_string(&timer).ok(), fs::read_to_string(&service).ok());
        fs::create_dir_all(&self.dir).map_err(|e| unavailable(&format!("{}: {e}", self.dir.display())))?;
        write(&timer, &wanted_timer)?;
        write(&service, &wanted_service)?;
        let timer_unit = format!("{}.timer", self.name);
        let taken = systemctl(&["daemon-reload"])
            .and_then(|_| systemctl(&["enable", &timer_unit]))
            .and_then(|_| systemctl(&["restart", &timer_unit]));
        if let Err(message) = taken {
            // Back to what was there before, so the alarms that were set still have their timer.
            restore(&timer, before.0);
            restore(&service, before.1);
            let _ = systemctl(&["daemon-reload"]);
            return Err(unavailable(&message));
        }
        Ok(())
    }

    /// The timer: the next alarm's second in UTC, with a one-second accuracy and a catch-up after the computer was off.
    fn timer_text(&self, next: i64) -> String {
        format!(
            "[Unit]\nDescription=Barebone alarms\n\n[Timer]\nOnCalendar={}\nAccuracySec=1s\nPersistent=true\n\
             Unit={}.service\n\n[Install]\nWantedBy=timers.target\n",
            calendar_utc(next),
            self.name,
        )
    }

    fn service_text(&self) -> Result<String, BridgeError> {
        let exe = exec_quote(&self.exe.to_string_lossy())
            .ok_or_else(|| unavailable("This program's path can't be used"))?;
        let mut text =
            format!("[Unit]\nDescription=Barebone alarms\n\n[Service]\nType=simple\nExecStart={exe} alarms\n\
             # The app a click opens is a child of this service, and goes on after it.\nKillMode=process\n");
        for (key, value) in &self.env {
            let pair = exec_quote(&format!("{key}={value}"))
                .ok_or_else(|| unavailable(&format!("{key} can't be used in a unit")))?;
            text.push_str(&format!("Environment={pair}\n"));
        }
        Ok(text)
    }
}

/// `systemctl --user` with these arguments. Its error text, when it failed, names what went wrong.
fn systemctl(args: &[&str]) -> Result<(), String> {
    let mut all = vec!["--user"];
    all.extend_from_slice(args);
    match run_program("systemctl", &all, SYSTEMCTL_LIMIT) {
        Ok(out) if out.status.success() => Ok(()),
        Ok(out) => {
            let why = String::from_utf8_lossy(&out.stderr).trim().to_string();
            Err(format!("systemctl --user {} failed: {why}", args.first().copied().unwrap_or("")))
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            Err("systemctl is missing: alarms need systemd (its user manager)".into())
        }
        Err(e) => Err(format!("systemctl --user: {e}")),
    }
}

fn unavailable(message: &str) -> BridgeError {
    BridgeError::new("unavailable", message)
}

fn write(path: &Path, text: &str) -> Result<(), BridgeError> {
    crate::store::write_private(path, text.as_bytes()).map_err(|e| unavailable(&e))
}

fn restore(path: &Path, before: Option<String>) {
    match before {
        Some(text) => {
            let _ = crate::store::write_private(path, text.as_bytes());
        }
        None => remove(path),
    }
}

fn remove(path: &Path) {
    let _ = fs::remove_file(path);
}

/// A unit name: letters, digits and dashes, starting with a letter, at most 40 long.
fn valid_name(name: &str) -> bool {
    name.len() <= 40
        && name.starts_with(|c: char| c.is_ascii_lowercase())
        && name.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
}

/// Whether the program runs from a cargo build folder, which is not an installed Barebone.
fn in_cargo_target(exe: &Path) -> bool {
    exe.components().any(|c| c.as_os_str() == "target")
}

/// This program's path. After an update Linux adds " (deleted)" to it: the new file is at the old place.
fn current_exe() -> Option<PathBuf> {
    let exe = env::current_exe().ok()?;
    let replaced = exe.to_str().and_then(|path| path.strip_suffix(" (deleted)")).map(PathBuf::from);
    let exe = replaced.filter(|_| !exe.exists()).unwrap_or(exe);
    exe.is_absolute().then_some(exe)
}

/// `$XDG_CONFIG_HOME/systemd/user` (an absolute `$XDG_CONFIG_HOME` only), else `~/.config/systemd/user`.
fn user_units_dir() -> Option<PathBuf> {
    match env::var_os("XDG_CONFIG_HOME") {
        Some(dir) if Path::new(&dir).is_absolute() => Some(PathBuf::from(dir).join("systemd/user")),
        _ => Some(PathBuf::from(env::var_os("HOME")?).join(".config/systemd/user")),
    }
}

/// One word for a unit file's `ExecStart=` or `Environment=`: in double quotes, with `\`, `"`, `$` and `%` escaped the
/// way systemd reads them. None when the text has a line break or other control character.
pub(crate) fn exec_quote(text: &str) -> Option<String> {
    if text.chars().any(char::is_control) {
        return None;
    }
    let mut out = String::from("\"");
    for c in text.chars() {
        match c {
            '\\' | '"' => {
                out.push('\\');
                out.push(c);
            }
            '$' => out.push_str("$$"),
            '%' => out.push_str("%%"),
            _ => out.push(c),
        }
    }
    out.push('"');
    Some(out)
}

/// Epoch milliseconds, rounded up to the second, as systemd's calendar format in UTC: `YYYY-MM-DD HH:MM:SS UTC`.
pub(crate) fn calendar_utc(ms: i64) -> String {
    let secs = ms.div_euclid(1000) + i64::from(ms.rem_euclid(1000) != 0);
    let days = secs.div_euclid(86_400);
    let of_day = secs.rem_euclid(86_400);
    // Days since 1970-01-01 to a civil date (Howard Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = yoe + era * 400 + i64::from(month <= 2);
    format!(
        "{year:04}-{month:02}-{day:02} {:02}:{:02}:{:02} UTC",
        of_day / 3600,
        of_day % 3600 / 60,
        of_day % 60,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn calendar_is_utc_and_rounds_up_to_the_second() {
        assert_eq!(calendar_utc(0), "1970-01-01 00:00:00 UTC");
        assert_eq!(calendar_utc(1_000), "1970-01-01 00:00:01 UTC");
        assert_eq!(calendar_utc(1_001), "1970-01-01 00:00:02 UTC");
        assert_eq!(calendar_utc(1_767_000_000_000), "2025-12-29 09:20:00 UTC");
        assert_eq!(calendar_utc(951_782_400_000), "2000-02-29 00:00:00 UTC");
        assert_eq!(calendar_utc(253_402_300_799_000), "9999-12-31 23:59:59 UTC");
    }

    #[test]
    fn exec_quoting_escapes_what_systemd_reads() {
        assert_eq!(exec_quote("/opt/a \"b\"/50%$/x\\y").unwrap(), r#""/opt/a \"b\"/50%%$$/x\\y""#);
        assert!(exec_quote("/a\nb").is_none());
    }

    #[test]
    fn unit_names_are_checked() {
        assert!(valid_name("barebone-alarms-test"));
        for bad in ["", "1x", "Bad", "a b", "a/b", "a.timer", &"a".repeat(41)] {
            assert!(!valid_name(bad), "{bad}");
        }
    }

    #[test]
    fn timer_and_service_text() {
        let units = Units {
            dir: PathBuf::from("/x"),
            name: "barebone-alarms".into(),
            exe: PathBuf::from("/home/me/.local/bin/barebone"),
            env: vec![("BAREBONE_DATA_DIR", "/tmp/d".into())],
        };
        let timer = units.timer_text(1_000);
        assert!(timer.contains("OnCalendar=1970-01-01 00:00:01 UTC\n"));
        assert!(timer.contains("AccuracySec=1s\nPersistent=true\n"));
        assert!(timer.contains("WantedBy=timers.target"));
        let service = units.service_text().unwrap();
        assert!(service.contains("ExecStart=\"/home/me/.local/bin/barebone\" alarms\n"));
        assert!(service.contains("\nKillMode=process\n"));
        assert!(service.contains("Environment=\"BAREBONE_DATA_DIR=/tmp/d\"\n"));
    }
}
