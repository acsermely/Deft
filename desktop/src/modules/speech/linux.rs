//! speech.* on Linux, through speech-dispatcher's socket and its SSIP protocol. Each app has a connection of its own, so
//! "stop" and a new "speak" only touch that app's speech. The daemon is started on demand, as its client library does.
//! Text goes over the socket, never on a command line.
use crate::{events, modules::invalid, types::{BridgeError, Outcome}};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    env,
    io::{BufRead, BufReader, Write},
    net::Shutdown,
    os::{fd::AsRawFd, unix::net::UnixStream},
    path::{Path, PathBuf},
    process::{Command, Stdio},
    sync::{atomic::{AtomicBool, Ordering}, mpsc, Arc, LazyLock, Mutex, MutexGuard},
    thread,
    time::{Duration, Instant},
};

const REPLY_TIMEOUT: Duration = Duration::from_secs(10);
/// How long the `speech-dispatcher --spawn` command may take: it forks the daemon and exits, so this is generous.
const SPAWN_WAIT: Duration = Duration::from_secs(3);
const CLIENT_NAME: &str = "user:barebone:main";
const NOT_INSTALLED: &str = "speech-dispatcher is not installed or not running: install it to read text aloud";

/// One app's connection to the daemon. Dropping it closes the socket, which ends its reader thread.
struct Link {
    writer: Arc<UnixStream>,
    /// The reply lines of the command in flight, as the reader thread gets them.
    replies: mpsc::Receiver<String>,
}

impl Drop for Link {
    fn drop(&mut self) {
        let _ = self.writer.shutdown(Shutdown::Both);
    }
}

/// One app's speech connection. `io` is held for the whole of a command and its reply, so an app's commands run one
/// at a time and may wait on the daemon. Everything that must not wait (closing the page) reads `socket` and
/// `closed` instead, which are only ever locked briefly.
#[derive(Default)]
struct AppLink {
    io: Mutex<Option<Link>>,
    /// Another handle to the connection, kept while it is open, so it can be shut down without taking `io`.
    socket: Mutex<Option<Arc<UnixStream>>>,
    /// Set when the page closes. A connection that finishes after that is not kept.
    closed: AtomicBool,
}

/// The speech connection of each app that has spoken or listed voices, by app id. Held only to look up or remove an
/// entry, never across daemon I/O.
static LINKS: LazyLock<Mutex<HashMap<String, Arc<AppLink>>>> = LazyLock::new(Default::default);
/// The daemon's number for each utterance an app started, with the page's id: (app id, number) -> id.
static SPOKEN: LazyLock<Mutex<HashMap<(String, u64), String>>> = LazyLock::new(Default::default);

fn links() -> MutexGuard<'static, HashMap<String, Arc<AppLink>>> {
    LINKS.lock().unwrap_or_else(|e| e.into_inner())
}

fn app_link(app: &str) -> Arc<AppLink> {
    links().entry(app.to_string()).or_default().clone()
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

fn spoken() -> MutexGuard<'static, HashMap<(String, u64), String>> {
    SPOKEN.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn speak(call: &crate::modules::Call, id: &str, words: &str, lang: Option<&str>, rate: f32, pitch: f32) -> Result<(), BridgeError> {
    speak_for(&call.app.id, id, words, lang, rate, pitch)
}

fn speak_for(app: &str, id: &str, words: &str, lang: Option<&str>, rate: f32, pitch: f32) -> Result<(), BridgeError> {
    if lang.is_some_and(|lang| !valid_lang(lang)) {
        return Err(invalid("lang must be a language code such as en or en-US"));
    }
    let text = ssip_text(words);
    with_link(app, |link| {
        // The app's earlier speech is forgotten first, so its cancellation is not reported as an interruption.
        forget(app);
        if let Some(lang) = lang {
            link.command(&format!("SET self LANGUAGE {lang}"))?;
        }
        link.command(&format!("SET self RATE {}", ssip_scale(rate)))?;
        link.command(&format!("SET self PITCH {}", ssip_scale(pitch)))?;
        link.command("CANCEL self")?;
        if let Some(number) = link.speak(&text)? {
            spoken().insert((app.to_string(), number), id.to_string());
        }
        Ok(())
    })
}

/// Stops the app's own speech. Nothing happens when the app never spoke.
pub fn stop(app: &str) {
    let Some(slot) = links().get(app).cloned() else { return };
    forget(app);
    let mut io = lock(&slot.io);
    let failed = io.as_mut().is_some_and(|link| link.command("CANCEL self").is_err());
    if failed {
        drop_link(&slot, &mut io);
    }
}

pub fn voices(app: &str) -> Outcome {
    let lines = with_link(app, |link| link.command("LIST SYNTHESIS_VOICES"))?;
    let all: Vec<Value> = lines
        .iter()
        .filter_map(|line| line.split_once('-').filter(|(code, _)| code.len() == 3).map(|(_, voice)| voice))
        .filter_map(|voice| {
            // Tabs between the fields, so a name may have spaces; versions before 0.11 wrote spaces.
            let mut fields = voice.split(if voice.contains('\t') { '\t' } else { ' ' });
            let name = fields.next().filter(|name| !name.is_empty())?;
            let lang = fields.next()?;
            // speech-dispatcher's engines run on this computer.
            Some(json!({ "name": name, "lang": lang, "offline": true }))
        })
        .collect();
    Ok(Value::Array(all))
}

/// Ends the app's speech and connection when its page closes. It never waits for the daemon: a speak or stop that is
/// waiting on a reply is ended by shutting the socket, and the daemon gets its cancel from a thread of its own.
pub fn close(app: &str) {
    forget(app);
    let Some(slot) = links().remove(app) else { return };
    slot.closed.store(true, Ordering::SeqCst);
    let socket = lock(&slot.socket).take();
    if let Some(socket) = socket {
        cancel_and_shut(socket, slot);
    }
}

/// Cancels the connection's speech and ends the connection, on a thread of its own, so a slow daemon does not hold up
/// the caller. The daemon drops a command it has not read when the socket closes, so it is asked to hang up itself
/// (QUIT) after the cancel, and gets a second for that. `slot` holds the link, whose drop would shut the socket first.
fn cancel_and_shut(socket: Arc<UnixStream>, slot: Arc<AppLink>) {
    crate::modules::clean_up(move || {
        if (&*socket).write_all(b"CANCEL self\r\nQUIT\r\n").is_ok() {
            let mut gone = libc::pollfd { fd: socket.as_raw_fd(), events: libc::POLLRDHUP, revents: 0 };
            // SAFETY: one pollfd that lives through the call, with the descriptor of a socket held open here.
            unsafe { libc::poll(&mut gone, 1, 1000) };
        }
        let _ = socket.shutdown(Shutdown::Both);
        drop(slot);
    });
}

/// Forgets an app's connection after it failed. Called with the app's `io` lock held.
fn drop_link(slot: &AppLink, io: &mut MutexGuard<'_, Option<Link>>) {
    **io = None;
    *lock(&slot.socket) = None;
}

pub fn recognize(_: &crate::modules::Call, _: Option<&str>, _: bool) -> Outcome {
    Err(BridgeError::new("unsupported", "Speech recognition is not available on this platform yet"))
}

pub fn end(_: &str, _: bool) {}

pub fn allowed() -> Result<(), BridgeError> {
    Ok(())
}

/// Runs `f` on the app's connection, starting one if needed. A failed call drops the connection, so the next call
/// starts over.
fn with_link<T>(app: &str, f: impl FnOnce(&mut Link) -> Result<T, BridgeError>) -> Result<T, BridgeError> {
    let slot = app_link(app);
    let mut io = lock(&slot.io);
    if io.is_none() {
        // Connecting may start the daemon, so it is done under this app's lock only, never the shared one.
        let link = connect(app)?;
        *lock(&slot.socket) = Some(link.writer.clone());
        // The page may have closed while this connected; close() then saw no socket to shut.
        if slot.closed.load(Ordering::SeqCst) {
            drop_link(&slot, &mut io);
            return Err(BridgeError::new("unavailable", "The app closed"));
        }
        *io = Some(link);
    }
    let Some(link) = io.as_mut() else { return Err(BridgeError::new("unavailable", NOT_INSTALLED)) };
    let result = f(link);
    if result.is_err() {
        drop_link(&slot, &mut io);
    } else if slot.closed.load(Ordering::SeqCst) {
        // The page closed while this command ran, so its speech may have been queued after close() cancelled.
        let _ = link.command("CANCEL self");
    }
    result
}

fn forget(app: &str) {
    spoken().retain(|(owner, _), _| owner != app);
}

fn connect(app: &str) -> Result<Link, BridgeError> {
    let path = socket_path()?;
    let stream = match UnixStream::connect(&path) {
        Ok(stream) => stream,
        Err(_) => start_and_connect(&path)?,
    };
    connect_stream(stream, app)
}

/// The daemon's socket: $XDG_RUNTIME_DIR/speech-dispatcher/speechd.sock.
fn socket_path() -> Result<PathBuf, BridgeError> {
    let dir = env::var_os("XDG_RUNTIME_DIR")
        .filter(|dir| !dir.is_empty())
        .ok_or_else(|| BridgeError::new("unavailable", NOT_INSTALLED))?;
    Ok(PathBuf::from(dir).join("speech-dispatcher/speechd.sock"))
}

/// Starts the daemon with its own command, then waits for the socket to take connections.
fn start_and_connect(path: &Path) -> Result<UnixStream, BridgeError> {
    let mut child = Command::new("speech-dispatcher")
        .arg("--spawn")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| BridgeError::new("unavailable", NOT_INSTALLED))?;
    // The command forks the daemon and exits. One still running after the limit is stopped rather than waited for.
    let deadline = Instant::now() + SPAWN_WAIT;
    loop {
        match child.try_wait() {
            Ok(None) if Instant::now() < deadline => thread::sleep(Duration::from_millis(20)),
            Ok(Some(_)) => break,
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                break;
            }
        }
    }
    for _ in 0..20 {
        thread::sleep(Duration::from_millis(100));
        if let Ok(stream) = UnixStream::connect(path) {
            return Ok(stream);
        }
    }
    Err(BridgeError::new("unavailable", "speech-dispatcher did not start"))
}

/// Names the client and turns on the events of its messages (begin, end, cancel).
fn connect_stream(stream: UnixStream, app: &str) -> Result<Link, BridgeError> {
    let writer = stream.try_clone().map_err(|_| BridgeError::new("unavailable", NOT_INSTALLED))?;
    let (tx, replies) = mpsc::channel();
    let app = app.to_string();
    thread::spawn(move || read_lines(stream, tx, &app));
    let mut link = Link { writer: Arc::new(writer), replies };
    link.command(&format!("SET self CLIENT_NAME {CLIENT_NAME}"))?;
    link.command("SET self NOTIFICATION ALL on")?;
    Ok(link)
}

impl Link {
    fn send(&mut self, data: &str) -> Result<(), BridgeError> {
        (&*self.writer)
            .write_all(data.as_bytes())
            .and_then(|_| (&*self.writer).flush())
            .map_err(|_| BridgeError::new("unavailable", "speech-dispatcher closed the connection"))
    }

    /// The reply lines up to the final one (the line whose code is followed by a space).
    fn replies(&self) -> Result<Vec<String>, BridgeError> {
        let mut lines = Vec::new();
        loop {
            let line = self.replies.recv_timeout(REPLY_TIMEOUT).map_err(|_| {
                BridgeError::new("unavailable", "speech-dispatcher did not answer")
            })?;
            let last = is_final(&line);
            lines.push(line);
            if last {
                return Ok(lines);
            }
        }
    }

    /// Sends one command line and checks that the final reply is a success (2xx).
    fn command(&mut self, line: &str) -> Result<Vec<String>, BridgeError> {
        self.send(&format!("{line}\r\n"))?;
        let lines = self.replies()?;
        let ok = lines.last().is_some_and(|last| last.starts_with('2'));
        if ok { Ok(lines) } else { Err(BridgeError::new("failed", "speech-dispatcher refused the request")) }
    }

    /// Speaks escaped text (see [`ssip_text`]). Returns the daemon's number for the utterance when it gave one.
    fn speak(&mut self, text: &str) -> Result<Option<u64>, BridgeError> {
        self.command("SPEAK")?;
        self.send(text)?;
        let lines = self.replies()?;
        if !lines.last().is_some_and(|last| last.starts_with('2')) {
            return Err(BridgeError::new("failed", "speech-dispatcher refused the text"));
        }
        Ok(lines.iter().find_map(|line| message_number(line.strip_prefix("225-")?)))
    }
}

/// Reads the daemon's lines until the socket closes. An event is a block of `CODE-<number>` lines ending in a
/// `CODE NAME` line (for example `701 BEGIN`); other lines are replies for the command in flight.
fn read_lines(stream: UnixStream, replies: mpsc::Sender<String>, app: &str) {
    let mut block: Vec<String> = Vec::new();
    for line in BufReader::new(stream).lines() {
        let Ok(line) = line else { break };
        let line = line.trim_end_matches('\r').to_string();
        if is_event(&line) {
            let last = line.as_bytes().get(3) == Some(&b' ');
            block.push(line);
            if last {
                event(app, &block);
                block.clear();
            }
        } else if replies.send(line).is_err() {
            break;
        }
    }
}

/// An event code (700 to 799) starts an event line; replies use 100 to 599.
fn is_event(line: &str) -> bool {
    line.starts_with('7')
}

/// The daemon's message numbers an event block is about: the number after the dash of each `CODE-<number>` line.
fn event_numbers(block: &[String]) -> Vec<u64> {
    block
        .iter()
        .filter(|line| line.as_bytes().get(3) == Some(&b'-'))
        .filter_map(|line| message_number(&line[4..]))
        .collect()
}

/// A message number such as `17`, or the tail of `client-17`.
fn message_number(text: &str) -> Option<u64> {
    text.trim().rsplit('-').next()?.parse().ok()
}

/// Tells the page what happened to one of the app's utterances: `END` gives speech.done, and `CANCEL` gives
/// `interrupted` (the app's own stop forgot its utterances first, so it reports nothing). `BEGIN` needs no report.
fn event(app: &str, block: &[String]) {
    let Some(name) = block.last().and_then(|last| last.split_whitespace().nth(1)) else { return };
    let numbers = event_numbers(block);
    for number in numbers {
        let key = (app.to_string(), number);
        let ended = match name {
            "END" => spoken().remove(&key).map(|id| ("speech.done", json!({ "id": id }))),
            "CANCEL" => spoken().remove(&key).map(|id| ("speech.error", json!({ "id": id, "code": "interrupted" }))),
            _ => None,
        };
        if let Some((event, payload)) = ended {
            events::emit(app, event, payload);
            return;
        }
    }
}

fn is_final(line: &str) -> bool {
    line.len() == 3 || line.as_bytes().get(3) == Some(&b' ')
}

/// SSIP text: one line per line of the page's text, a line that starts with a dot gets a second dot, and a line with a
/// lone dot ends the text. Control characters other than tabs go.
fn ssip_text(words: &str) -> String {
    let mut out = String::new();
    for line in words.replace("\r\n", "\n").replace('\r', "\n").split('\n') {
        let clean: String = line.chars().filter(|c| !c.is_control() || *c == '\t').collect();
        if clean.starts_with('.') {
            out.push('.');
        }
        out.push_str(&clean);
        out.push_str("\r\n");
    }
    out.push_str(".\r\n");
    out
}

/// The web's rate or pitch (1 is normal, 0.25 to 4) on SSIP's scale (0 is normal, -100 to 100, one octave per 50).
fn ssip_scale(value: f32) -> i32 {
    ((value.log2() * 50.0).round() as i32).clamp(-100, 100)
}

/// A language code the daemon takes: letters, digits, dash or underscore, not starting with a dash.
fn valid_lang(lang: &str) -> bool {
    (1..=16).contains(&lang.len())
        && !lang.starts_with('-')
        && lang.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::events::{self, Message};
    use std::{os::unix::net::UnixListener, time::Instant};

    #[test]
    fn rates_map_to_ssip_scale() {
        assert_eq!([0.25, 1.0, 2.0, 4.0].map(ssip_scale), [-100, 0, 50, 100]);
    }

    #[test]
    fn text_is_escaped_and_ended() {
        assert_eq!(ssip_text("Hi\n.dot\r\n.\u{7}x"), "Hi\r\n..dot\r\n..x\r\n.\r\n");
    }

    #[test]
    fn language_codes_are_checked() {
        assert!(valid_lang("en-US"));
        assert!(!valid_lang("-en"));
        assert!(!valid_lang("en US"));
        assert!(!valid_lang(""));
    }

    #[test]
    fn events_and_numbers_are_read() {
        let block: Vec<String> = ["701-4", "701-6", "701 BEGIN"].map(String::from).to_vec();
        assert_eq!(event_numbers(&block), vec![4, 6]);
        assert_eq!(message_number("9"), Some(9));
        assert!(is_event("701-6"));
        assert!(!is_event("225 OK MESSAGE QUEUED"));
        assert!(is_final("225 OK MESSAGE QUEUED"));
        assert!(!is_final("225-17"));
    }

    /// A stand-in daemon: answers the commands this module sends and records the text of one utterance.
    fn fake_daemon(listener: UnixListener, text: mpsc::Sender<String>) {
        let (stream, _) = listener.accept().unwrap();
        let mut reader = BufReader::new(stream.try_clone().unwrap());
        let mut out = stream;
        let mut line = String::new();
        loop {
            line.clear();
            if reader.read_line(&mut line).unwrap() == 0 {
                return;
            }
            let cmd = line.trim_end().to_string();
            let reply = match cmd.as_str() {
                "SPEAK" => {
                    out.write_all(b"230 OK RECEIVING DATA\r\n").unwrap();
                    let mut body = String::new();
                    loop {
                        let mut row = String::new();
                        reader.read_line(&mut row).unwrap();
                        if row == ".\r\n" {
                            break;
                        }
                        body.push_str(&row);
                    }
                    text.send(body).unwrap();
                    "225-17\r\n225 OK MESSAGE QUEUED\r\n".to_string()
                }
                "LIST SYNTHESIS_VOICES" => "249-espeak-ng\ten\tnone\r\n249-voice\tfr\tnone\r\n249 OK VOICE LIST SENT\r\n".into(),
                _ => "200 OK\r\n".to_string(),
            };
            out.write_all(reply.as_bytes()).unwrap();
        }
    }

    #[test]
    fn speaks_and_lists_voices_over_the_socket() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("speechd.sock");
        let listener = UnixListener::bind(&path).unwrap();
        let (tx, rx) = mpsc::channel();
        thread::spawn(move || fake_daemon(listener, tx));
        let stream = UnixStream::connect(&path).unwrap();
        let mut link = connect_stream(stream, "test.app").unwrap();
        let number = link.speak(&ssip_text("Hello\n.dot")).unwrap();
        assert_eq!(number, Some(17));
        assert_eq!(rx.recv().unwrap(), "Hello\r\n..dot\r\n");
        let voices = link.command("LIST SYNTHESIS_VOICES").unwrap();
        assert!(voices.iter().any(|v| v == "249-voice\tfr\tnone"));
    }

    /// Closing the page sends the daemon a cancel and shuts the connection, and does not wait for the daemon.
    #[test]
    fn close_cancels_the_app_speech_without_waiting() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("speechd.sock");
        let listener = UnixListener::bind(&path).unwrap();
        let (tx, rx) = mpsc::channel::<String>();
        thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            let mut reader = BufReader::new(stream.try_clone().unwrap());
            let mut out = stream;
            let mut line = String::new();
            // Answers every command; the loop ends when the client shuts the connection.
            while reader.read_line(&mut line).unwrap_or(0) > 0 {
                let _ = tx.send(line.trim_end().to_string());
                line.clear();
                if out.write_all(b"200 OK\r\n").is_err() {
                    break;
                }
            }
        });
        let app = "close.speech.test";
        let link = connect_stream(UnixStream::connect(&path).unwrap(), app).unwrap();
        let slot = Arc::new(AppLink::default());
        *lock(&slot.socket) = Some(link.writer.clone());
        *lock(&slot.io) = Some(link);
        // The table holds the only reference, as in the app: close() must keep the link until the cancel is sent.
        links().insert(app.to_string(), slot);

        let started = Instant::now();
        close(app);
        assert!(started.elapsed() < Duration::from_millis(200), "close waited for the daemon");
        assert!(!links().contains_key(app));
        let deadline = Instant::now() + Duration::from_secs(2);
        let mut cancelled = false;
        while let Some(left) = deadline.checked_duration_since(Instant::now()) {
            match rx.recv_timeout(left) {
                Ok(cmd) if cmd == "CANCEL self" => {
                    cancelled = true;
                    break;
                }
                Ok(_) => {}
                Err(_) => break,
            }
        }
        assert!(cancelled, "the daemon was not told to cancel the app's speech");
    }

    /// Needs a running speech-dispatcher with a voice: speaks, waits for the end event, and checks that stop
    /// cancels the app's speech without an event for it.
    #[test]
    #[ignore = "needs a running speech-dispatcher"]
    fn live_voices_speak_and_stop() {
        let (tx, rx) = mpsc::channel::<(String, String, Value)>();
        events::connect(move |app, msg| {
            if let Message::Event { name, payload } = msg {
                let _ = tx.send((app.to_string(), name, payload));
            }
        });
        let app = "live.speech.test";
        let voices = voices(app).expect("voices");
        println!("voices listed: {}", voices.as_array().map_or(0, |a| a.len()));
        speak_for(app, "live-1", "Barebone speech test.", None, 1.0, 1.0).expect("speak");
        let done = wait_for(&rx, "speech.done", Duration::from_secs(30)).expect("an end event for live-1");
        assert_eq!(done["id"], "live-1");
        speak_for(app, "live-2", "a longer sentence that keeps going for a while so it can be stopped", None, 1.0, 1.0)
            .expect("speak again");
        thread::sleep(Duration::from_millis(300));
        while rx.try_recv().is_ok() {}
        stop(app);
        assert!(wait_for(&rx, "speech.done", Duration::from_secs(3)).is_none(), "stopped speech reported an end");
        close(app);
    }

    fn wait_for(rx: &mpsc::Receiver<(String, String, Value)>, name: &str, within: Duration) -> Option<Value> {
        let end = Instant::now() + within;
        while let Some(left) = end.checked_duration_since(Instant::now()) {
            let (_, event, payload) = rx.recv_timeout(left).ok()?;
            if event == name {
                return Some(payload);
            }
        }
        None
    }
}
