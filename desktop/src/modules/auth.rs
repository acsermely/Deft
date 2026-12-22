//! auth.*: sign in with a website in the default browser and get the redirect back on a one-shot listener on this
//! machine's loopback interface (peer of AuthModule.kt and AuthLoopback.kt). The redirect carries the sign-in code, so
//! it is never logged.
use super::Call;
use crate::types::{BridgeError, Outcome};
use serde_json::json;
use std::{
    collections::HashMap,
    io::{BufRead, BufReader, Read, Write},
    net::{TcpListener, TcpStream},
    sync::{mpsc, Mutex, MutexGuard},
    thread,
    time::{Duration, Instant},
};

const TTL: Duration = Duration::from_secs(10 * 60);
const MAX_URL: usize = 8192;
const MAX_PER_APP: usize = 8;
/// A click in the app this long after the browser opened means the user came back without finishing.
const RETURN_GRACE: Duration = Duration::from_secs(2);

/// A prepared sign-in. It belongs to one app and is taken out when it starts, so a nonce works once.
struct Prepared {
    app: String,
    made: Instant,
    listeners: Vec<TcpListener>,
}

static PREPARED: Mutex<Option<HashMap<String, Prepared>>> = Mutex::new(None);

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "auth.prepare" => prepare(call),
        "auth.start" => start(call),
        _ => Err(BridgeError::new("unsupported", format!("No auth method {}", call.method))),
    }
}

fn prepare(call: &Call) -> Outcome {
    match call.args.get("redirect").and_then(|v| v.as_str()).unwrap_or("scheme") {
        "loopback" => {}
        "scheme" => return Err(BridgeError::new("unsupported", "Use redirect: \"loopback\" on the desktop")),
        _ => return Err(invalid("redirect must be \"scheme\" or \"loopback\"")),
    }
    let (nonce, port) = issue(&call.app.id)?;
    Ok(json!({ "nonce": nonce, "redirectUri": format!("http://localhost:{port}/cb/{nonce}") }))
}

fn issue(app: &str) -> Result<(String, u16), BridgeError> {
    let unavailable = |_| BridgeError::new("unavailable", "Could not open the local sign-in listener");
    let v4 = TcpListener::bind("127.0.0.1:0").map_err(unavailable)?;
    let port = v4.local_addr().map_err(unavailable)?.port();
    // The browser may try localhost on IPv6 first.
    let mut listeners = vec![v4];
    listeners.extend(TcpListener::bind(("::1", port)));
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(|_| BridgeError::new("failed", "No random numbers"))?;
    let nonce: String = bytes.iter().map(|b| format!("{b:02x}")).collect();

    let mut guard = lock();
    let all = guard.get_or_insert_with(HashMap::new);
    all.retain(|_, p| p.made.elapsed() < TTL);
    while all.values().filter(|p| p.app == app).count() >= MAX_PER_APP {
        let oldest = all.iter().filter(|(_, p)| p.app == app).min_by_key(|(_, p)| p.made).map(|(n, _)| n.clone());
        all.remove(&oldest.unwrap_or_default());
    }
    all.insert(nonce.clone(), Prepared { app: app.into(), made: Instant::now(), listeners });
    Ok((nonce, port))
}

/// The listeners of a sign-in `app` prepared; a second use, another app or an expired nonce gets none.
fn take(nonce: &str, app: &str) -> Option<Vec<TcpListener>> {
    let mut guard = lock();
    let all = guard.as_mut()?;
    if all.get(nonce).is_none_or(|p| p.app != app || p.made.elapsed() >= TTL) {
        return None;
    }
    all.remove(nonce).map(|p| p.listeners)
}

fn start(call: &Call) -> Outcome {
    let text = |key: &str| call.args.get(key).and_then(|v| v.as_str()).unwrap_or("");
    let (url, nonce) = (text("url"), text("nonce"));
    if let Some(problem) = url_problem(url) {
        return Err(invalid(problem));
    }
    if !call.ui.recent_tap(call.app) {
        return Err(BridgeError::new("not_granted", "Sign-in needs a tap in the app first"));
    }
    let listeners = take(nonce, &call.app.id)
        .ok_or_else(|| invalid("Sign-in was not prepared, or it already ran or expired"))?;
    let opened = std::process::Command::new(if cfg!(target_os = "macos") { "open" } else { "xdg-open" })
        .arg(url)
        .status()
        .is_ok_and(|s| s.success());
    if !opened {
        return Err(BridgeError::new("unavailable", "No browser can open the sign-in page"));
    }
    let started = Instant::now();
    let came_back = || call.ui.last_tap(call.app).is_some_and(|at| at > started + RETURN_GRACE);
    let redirect = wait(listeners, nonce, &call.app.name, TTL, &came_back)
        .ok_or_else(|| BridgeError::new("cancelled", "Sign-in was closed or timed out"))?;
    call.ui.focus(call.app);
    Ok(json!({ "url": redirect }))
}

/// Answers on `listeners` until the redirect for `nonce` arrives, and returns its full URL. None = gave up.
fn wait(
    listeners: Vec<TcpListener>,
    nonce: &str,
    app_name: &str,
    limit: Duration,
    give_up: &dyn Fn() -> bool,
) -> Option<String> {
    let port = listeners.first()?.local_addr().ok()?.port();
    for listener in &listeners {
        listener.set_nonblocking(true).ok()?;
    }
    let (tx, rx) = mpsc::channel();
    let started = Instant::now();
    while started.elapsed() < limit && !give_up() {
        for (stream, _) in listeners.iter().filter_map(|l| l.accept().ok()) {
            // A thread each, so a client that sends nothing cannot stall the real redirect.
            let (tx, nonce, name) = (tx.clone(), nonce.to_string(), app_name.to_string());
            thread::spawn(move || answer(stream, &nonce, &name, &tx));
        }
        if let Ok(target) = rx.recv_timeout(Duration::from_millis(50)) {
            return Some(format!("http://localhost:{port}{target}"));
        }
    }
    None
}

fn answer(stream: TcpStream, nonce: &str, app_name: &str, hit: &mpsc::Sender<String>) {
    let timeout = Some(Duration::from_secs(5));
    let _ = (stream.set_nonblocking(false), stream.set_read_timeout(timeout), stream.set_write_timeout(timeout));
    let mut reader = BufReader::new((&stream).take(64 * 1024));
    let mut line = Vec::new();
    let _ = reader.read_until(b'\n', &mut line);
    let target = target_of(&String::from_utf8_lossy(&line), nonce);
    // The headers must be read before closing, or the connection resets and the browser loses the page.
    let mut header = Vec::new();
    while reader.read_until(b'\n', &mut header).is_ok_and(|n| n > 2) {
        header.clear();
    }
    let (status, body) = match &target {
        Some(_) => ("200 OK", page(app_name)),
        None => ("404 Not Found", "Not found.".into()),
    };
    let _ = write!(
        &stream,
        "HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    if let Some(target) = target {
        let _ = hit.send(target);
    }
}

/// `/cb/<nonce>` with its query, when the request line is a GET of exactly that path.
fn target_of(line: &str, nonce: &str) -> Option<String> {
    let mut parts = line.split(' ');
    let (method, target) = (parts.next()?, parts.next()?.trim_end());
    let path = target.split('?').next()?;
    (method == "GET" && path == format!("/cb/{nonce}") && target.len() <= MAX_URL).then(|| target.to_string())
}

/// Shown in the browser. Nothing from the request goes in.
fn page(app_name: &str) -> String {
    let name: String = app_name.chars().map(|c| if "&<>\"'".contains(c) { ' ' } else { c }).collect();
    format!("<!doctype html><meta charset=utf-8><title>Signed in</title><body style=\"font:18px sans-serif;padding:24px\"><p>You can return to {name}.</p></body>")
}

fn url_problem(url: &str) -> Option<&'static str> {
    if url.len() > MAX_URL {
        return Some("url is too long");
    }
    match url::Url::parse(url) {
        Err(_) => Some("url is not valid"),
        Ok(u) if u.scheme() != "https" => Some("url must use https"),
        Ok(u) if !u.username().is_empty() || u.password().is_some() => Some("url may not contain user info"),
        Ok(_) => None,
    }
}

fn invalid(message: &str) -> BridgeError {
    BridgeError::new("invalid_args", message)
}

fn lock() -> MutexGuard<'static, Option<HashMap<String, Prepared>>> {
    PREPARED.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn get(port: u16, path: &str) -> String {
        let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(stream, "GET {path} HTTP/1.1\r\nHost: localhost\r\n\r\n").unwrap();
        let mut out = String::new();
        stream.read_to_string(&mut out).unwrap();
        out
    }

    #[test]
    fn the_redirect_comes_back_once_and_wrong_paths_do_not() {
        let (nonce, port) = issue("a").unwrap();
        assert!(take(&nonce, "b").is_none(), "another app's sign-in");
        let listeners = take(&nonce, "a").unwrap();
        assert!(take(&nonce, "a").is_none(), "a second use");
        let good = format!("/cb/{nonce}?code=x&state=y");
        let expected = format!("http://localhost:{port}{good}");
        let client = thread::spawn(move || (get(port, "/cb/other?code=evil"), get(port, &good)));
        let got = wait(listeners, &nonce, "A <b>", Duration::from_secs(10), &|| false);
        assert_eq!(got, Some(expected));
        let (bad, ok) = client.join().unwrap();
        assert!(bad.starts_with("HTTP/1.1 404"));
        assert!(ok.starts_with("HTTP/1.1 200") && !ok.contains("code=x") && !ok.contains("<b>"));
    }

    #[test]
    fn giving_up_ends_the_wait() {
        let (nonce, _) = issue("c").unwrap();
        assert_eq!(wait(take(&nonce, "c").unwrap(), &nonce, "C", TTL, &|| true), None);
    }

    #[test]
    fn only_plain_https_pages_open() {
        assert_eq!(url_problem("https://openrouter.ai/auth?x=1"), None);
        for bad in ["http://a.example", "file:///etc/passwd", "https://u:p@a.example", "nope"] {
            assert!(url_problem(bad).is_some(), "{bad}");
        }
    }
}
