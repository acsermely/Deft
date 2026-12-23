//! The single-instance socket: one JSON line per command, answered with `ok` or `error <message>`.
use super::{Command, UserEvent};
use std::io::{BufRead, BufReader, Read, Write};
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;
use std::sync::mpsc;
use std::thread;
use std::time::Duration;
use tao::event_loop::EventLoopProxy;

const MAX_LINE: usize = 8 * 1024;

/// Sends `command` to the service at `path`. None = nothing answers there.
pub fn send(path: &Path, command: &Command) -> Option<Result<(), String>> {
    let stream = UnixStream::connect(path).ok()?;
    let _ = stream.set_read_timeout(Some(Duration::from_secs(60)));
    #[cfg_attr(not(target_os = "linux"), allow(unused_mut))]
    let Ok(mut line) = serde_json::to_value(command) else { return Some(Err("bad command".into())) };
    // The desktop gave this process the right to come to the front (the user clicked something). The window belongs to
    // the other process, so the right goes there.
    #[cfg(target_os = "linux")]
    if let Some(token) = crate::launchers::start_token() {
        line["token"] = token.into();
    }
    if writeln!(&stream, "{line}").is_err() {
        return Some(Err("the service closed the connection".into()));
    }
    Some(match read_line(&stream) {
        Ok(answer) if answer == "ok" => Ok(()),
        Ok(answer) => Err(answer.strip_prefix("error ").unwrap_or(&answer).to_string()),
        Err(e) => Err(e),
    })
}

/// Accepts connections for the life of the service; each one is handled on its own thread.
pub(super) fn serve(listener: UnixListener, proxy: EventLoopProxy<UserEvent>) {
    for stream in listener.incoming().flatten() {
        let proxy = proxy.clone();
        thread::spawn(move || handle(stream, &proxy));
    }
}

fn handle(stream: UnixStream, proxy: &EventLoopProxy<UserEvent>) {
    // A slow client must not hold a connection open; two seconds is plenty for one line.
    let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
    let answer = read_line(&stream).and_then(|line| {
        let mut line: serde_json::Value = serde_json::from_str(&line).map_err(|e| format!("bad command: {e}"))?;
        let token = line.as_object_mut().and_then(|line| line.remove("token"));
        let command: Command = serde_json::from_value(line).map_err(|e| format!("bad command: {e}"))?;
        #[cfg(target_os = "linux")]
        crate::ui::set_token(token.as_ref().and_then(|token| token.as_str()).map(str::to_string));
        #[cfg(not(target_os = "linux"))]
        drop(token);
        let (tx, rx) = mpsc::channel();
        proxy.send_event(UserEvent::Command(command, tx)).map_err(|_| "the service is closing".to_string())?;
        rx.recv().unwrap_or_else(|_| Err("the service is closing".into()))
    });
    let line = match answer {
        Ok(()) => "ok".to_string(),
        Err(e) => format!("error {}", e.replace('\n', " ")),
    };
    let _ = writeln!(&stream, "{line}");
}

/// One line without its newline, at most `MAX_LINE` bytes.
fn read_line(stream: &UnixStream) -> Result<String, String> {
    let mut reader = BufReader::new(stream.take(MAX_LINE as u64 + 1));
    let mut buf = Vec::new();
    reader.read_until(b'\n', &mut buf).map_err(|e| format!("read: {e}"))?;
    if !buf.ends_with(b"\n") || buf.len() - 1 > MAX_LINE {
        return Err("line too long or unfinished".into());
    }
    buf.pop();
    String::from_utf8(buf).map_err(|_| "line is not UTF-8".to_string())
}
