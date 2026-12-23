//! Events from native code to an open page. Modules call [`emit`] from any thread; the host hands it to the app's
//! session, which checks the grant and who is listening.
use serde_json::Value;
use std::sync::OnceLock;

pub enum Message {
    Event { name: String, payload: Value },
    /// Go to this address, on the app's own origin (a notification's `url`).
    Open(String),
    /// Bring the app's window to the front as it is.
    Show,
}

type Sink = Box<dyn Fn(&str, Message) + Send + Sync>;
static SINK: OnceLock<Sink> = OnceLock::new();

/// Set once, by the host, before any page is open.
pub fn connect(sink: impl Fn(&str, Message) + Send + Sync + 'static) {
    let _ = SINK.set(Box::new(sink));
}

/// Sends `event` to app `app` (its id). Dropped when the app is not open.
pub fn emit(app: &str, event: &str, payload: Value) {
    if let Some(sink) = SINK.get() {
        sink(app, Message::Event { name: event.into(), payload });
    }
}

pub fn open(app: &str, url: &str) {
    if let Some(sink) = SINK.get() {
        sink(app, Message::Open(url.into()));
    }
}

/// Brings the app's window to the front without going anywhere.
pub fn show(app: &str) {
    if let Some(sink) = SINK.get() {
        sink(app, Message::Show);
    }
}

/// Events that report something that happened once, often before the page could subscribe (a notification opened the
/// app). The session keeps these until somebody listens; the rest are only for who is listening now.
pub fn kept(event: &str) -> bool {
    matches!(event, "alarms.fired" | "notifications.action" | "location.geofence")
}
