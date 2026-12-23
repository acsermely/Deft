//! Native modules, by method prefix. The bridge has checked origin, grant and arguments before any of these runs.
pub mod alarms;
pub mod apps;
pub mod audio;
pub mod auth;
pub mod ble;
pub mod calendar;
pub mod clipboard;
pub mod contacts;
pub mod develop;
pub mod files;
pub mod keystore;
pub mod location;
pub mod media;
pub mod net;
pub mod notifications;
pub mod playback;
pub mod screen;
pub mod speech;
pub mod system;
pub mod usb;
pub mod wifi;

use crate::{registry::Registry, store::{Grant, Store}, types::{App, BridgeError, Outcome, Ui}};
use serde_json::{Map, Value};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use std::{collections::HashMap, sync::{Arc, Mutex}, time::{Duration, Instant}};

pub struct Call<'a> {
    pub app: &'a App,
    pub method: &'a str,
    pub args: &'a Map<String, Value>,
    pub store: &'a Store,
    pub ui: &'a dyn Ui,
}

pub struct Modules {
    pub registry: Arc<Registry>,
}

/// Stops what app `app` (its id) left running: its page is gone or starts again.
pub fn release(app: &str) {
    audio::release(app);
    ble::release(app);
    clipboard::release(app);
    location::release(app);
    net::release(app);
    playback::release(app);
    screen::release(app);
    speech::release(app);
    usb::release(app);
}

/// A change right after a click goes straight through; any other is confirmed, as on Android.
pub(crate) fn confirm_change(call: &Call, question: &str, action: &str) -> Result<(), BridgeError> {
    if call.ui.recent_tap(call.app) || call.ui.confirm(call.app, question, action) {
        Ok(())
    } else {
        Err(BridgeError::new("denied", "User denied this action"))
    }
}

/// Whether the app declares a capability and the user allowed it.
pub(crate) fn holds(call: &Call, capability: &str) -> bool {
    call.app.capabilities.iter().any(|c| c.id == capability)
        && call.store.grant(&call.app.id, capability) == Some(Grant::Granted)
}

/// At most `calls` per app in each window of `every`.
pub struct Rate {
    calls: usize,
    every: Duration,
    used: Mutex<Option<HashMap<String, Vec<Instant>>>>,
}

impl Rate {
    pub const fn new(calls: usize, every: Duration) -> Self {
        Self { calls, every, used: Mutex::new(None) }
    }

    pub fn take(&self, app: &str) -> bool {
        let mut used = self.used.lock().unwrap_or_else(|e| e.into_inner());
        let times = used.get_or_insert_default().entry(app.into()).or_default();
        times.retain(|at| at.elapsed() < self.every);
        let free = times.len() < self.calls;
        if free {
            times.push(Instant::now());
        }
        free
    }
}

// Arguments. The catalog has checked names, required ones and types already.

pub(crate) fn invalid(message: &str) -> BridgeError {
    BridgeError::new("invalid_args", message)
}

pub(crate) fn text<'a>(args: &'a Map<String, Value>, key: &str) -> Result<&'a str, BridgeError> {
    args.get(key).and_then(Value::as_str).ok_or_else(|| invalid(&format!("{key} must be a string")))
}

/// A whole number; None when left out.
pub(crate) fn int(args: &Map<String, Value>, key: &str) -> Result<Option<i64>, BridgeError> {
    match args.get(key).filter(|v| !v.is_null()) {
        None => Ok(None),
        Some(v) => v
            .as_i64()
            .or_else(|| v.as_f64().filter(|f| f.fract() == 0.0 && f.abs() < 9e15).map(|f| f as i64))
            .map(Some)
            .ok_or_else(|| invalid(&format!("{key} must be a whole number"))),
    }
}

pub(crate) fn bytes(args: &Map<String, Value>, key: &str) -> Result<Vec<u8>, BridgeError> {
    args.get(key)
        .and_then(|v| v.get("$bytes"))
        .and_then(Value::as_str)
        .and_then(|b64| STANDARD.decode(b64).ok())
        .ok_or_else(|| invalid(&format!("{key} must be bytes")))
}

/// The bytes as text; None when they are none.
pub(crate) fn holds_text(bytes: &[u8]) -> Option<&str> {
    std::str::from_utf8(bytes).ok().filter(|t| !t.contains('\0'))
}

/// Bytes as the bridge client expects them.
pub(crate) fn wire(bytes: &[u8]) -> Value {
    serde_json::json!({ "$bytes": STANDARD.encode(bytes) })
}

/// Asks macOS now for what these capabilities need, so its questions come right after the user allowed them and not in
/// the middle of using the app. A refusal shows up as an error at the first call.
pub fn ask_system(capabilities: &[String]) {
    if capabilities.iter().any(|c| c == "files.all") {
        files::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("calendar.")) {
        let _ = calendar::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("contacts.")) {
        let _ = contacts::ask_system();
    }
    if capabilities.iter().any(|c| c == "media.read") {
        let _ = media::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("ble.")) {
        let _ = ble::ask_system();
    }
    if capabilities.iter().any(|c| c == "speech.recognize") {
        let _ = speech::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("notifications.") || c == "alarms") {
        let _ = notifications::ask_system();
    }
}

impl Modules {
    /// Blocking; runs on a worker thread.
    pub fn invoke(&self, call: &Call) -> Outcome {
        match call.method.split('.').next() {
            Some("apps") => apps::invoke(call, &self.registry.list()),
            Some("auth") => auth::invoke(call),
            Some("keystore") => keystore::invoke(call),
            Some("calendar") => calendar::invoke(call),
            Some("files") => files::invoke(call),
            Some("clipboard") => clipboard::invoke(call),
            Some("notifications") => notifications::invoke(call),
            Some("contacts") => contacts::invoke(call),
            Some("location") => location::invoke(call),
            Some("media") if matches!(call.method, "media.query" | "media.thumbnail" | "media.read") => media::invoke(call),
            Some("media") => playback::invoke(call),
            Some("alarms") => alarms::invoke(call),
            Some("audio") => audio::invoke(call),
            Some("speech") => speech::invoke(call),
            Some("display" | "pip" | "foreground") => screen::invoke(call),
            Some("net") => net::invoke(call),
            Some("ble") => ble::invoke(call),
            Some("develop") => develop::invoke(call),
            Some("usb") => usb::invoke(call),
            Some("wifi") => wifi::invoke(call),
            Some("system" | "device") => system::invoke(call),
            _ => Err(BridgeError::new("unsupported", format!("No module for {}", call.method))),
        }
    }
}
