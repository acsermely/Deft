//! alarms.*: notifications at a set time, also when the app and Barebone are closed. macOS keeps its own alarms; Linux
//! keeps them in `alarms.json` and runs one systemd user timer for the earliest (see `alarms/linux.rs`).
use super::Call;
use crate::types::Outcome;
#[cfg(not(target_os = "linux"))]
use super::{notifications::mac, text};
#[cfg(not(target_os = "linux"))]
use crate::types::BridgeError;
#[cfg(not(target_os = "linux"))]
use serde_json::{json, Value};
#[cfg(target_os = "linux")]
use std::time::Duration;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::{forget, init, process, watch};

pub fn invoke(call: &Call) -> Outcome {
    #[cfg(target_os = "linux")]
    return linux::invoke(call);
    #[cfg(not(target_os = "linux"))]
    match call.method {
        "alarms.schedule" => {
            let at = call.args.get("triggerAt").and_then(Value::as_f64).unwrap_or(0.0);
            let url = call.args.get("url").and_then(Value::as_str);
            let id = mac::schedule(call, text(call.args, "title")?, text(call.args, "body")?, url, at)?;
            Ok(json!({ "id": id, "exact": true }))
        }
        "alarms.cancel" => {
            mac::unschedule(&call.app.id, text(call.args, "id")?)?;
            Ok(Value::Null)
        }
        "alarms.list" => mac::scheduled(&call.app.id),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// Drops the alarms of an uninstalled app. macOS keeps its alarms in the system, so there is nothing to do.
#[cfg(not(target_os = "linux"))]
pub fn forget(_app: &str) {}

/// Sets the data folder that the Linux alarms live in. Called once, when the service starts.
#[cfg(not(target_os = "linux"))]
pub fn init(_dir: &std::path::Path) {}

/// Watches the alarms file for the app's process. macOS tells the page itself, so there is nothing to watch.
#[cfg(not(target_os = "linux"))]
pub fn watch(_dir: &std::path::Path, _app: &str, _keep: impl Fn() -> bool + Send + 'static) {}

/// Runs a command as a child process with no shell, `LC_ALL=C`, and gives up after `limit`. Output is capped.
#[cfg(target_os = "linux")]
pub(crate) fn run_program(program: &str, args: &[&str], limit: Duration) -> std::io::Result<std::process::Output> {
    use std::{io::Read, process::{Command, Stdio}, thread, time::Instant};
    let mut child = Command::new(program)
        .args(args)
        .env("LC_ALL", "C")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()?;
    // Read on other threads, or a program with a full pipe would never end.
    fn capped<R: Read + Send + 'static>(pipe: Option<R>) -> thread::JoinHandle<Vec<u8>> {
        thread::spawn(move || {
            let mut out = Vec::new();
            if let Some(pipe) = pipe {
                let _ = pipe.take(64 * 1024).read_to_end(&mut out);
            }
            out
        })
    }
    let (out, err) = (capped(child.stdout.take()), capped(child.stderr.take()));
    let start = Instant::now();
    let status = loop {
        if let Some(status) = child.try_wait()? {
            break status;
        }
        if start.elapsed() > limit {
            let _ = child.kill();
            let _ = child.wait();
            return Err(std::io::Error::new(std::io::ErrorKind::TimedOut, format!("{program} did not answer")));
        }
        thread::sleep(Duration::from_millis(20));
    };
    let stdout = out.join().unwrap_or_default();
    let stderr = err.join().unwrap_or_default();
    Ok(std::process::Output { status, stdout, stderr })
}
